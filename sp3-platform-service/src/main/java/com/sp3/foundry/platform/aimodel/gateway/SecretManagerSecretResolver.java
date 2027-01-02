package com.sp3.foundry.platform.aimodel.gateway;

import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.common.gcp.GcpException;
import com.sp3.foundry.platform.common.gcp.GcpProperties;
import com.sp3.foundry.platform.common.gcp.GoogleAccessTokenProvider;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Resolves {@code projects/<project>/secrets/<name>[/versions/<n|latest>]} with the Secret Manager API (EPIC-12). The service account of
 * the service needs only the Secret Accessor role on the secrets it is meant to read. A value is kept in memory for a short time
 * ({@code sp3.gcp.secret-cache-ttl}) so a rotated key is picked up without a restart. The value, the response body and the token are never
 * logged; failures only report the HTTP status and the secret NAME, and callers receive SECRET_UNAVAILABLE.
 */
@Component
@Profile("cloud")
public class SecretManagerSecretResolver implements SecretResolver {

    private static final Logger log = LoggerFactory.getLogger(SecretManagerSecretResolver.class);
    private static final Pattern REFERENCE = Pattern.compile(
            "^projects/([a-z][a-z0-9-]{4,28}[a-z0-9]|[0-9]{1,20})/secrets/[A-Za-z0-9_-]{1,255}(/versions/([0-9]+|latest))?$");

    private record Cached(Credential credential, Instant expiresAt) {}

    private final GcpProperties properties;
    private final GoogleAccessTokenProvider tokens;
    private final Clock clock;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    @Autowired
    public SecretManagerSecretResolver(GcpProperties properties, GoogleAccessTokenProvider tokens) {
        this(properties, tokens, Clock.systemUTC());
    }

    SecretManagerSecretResolver(GcpProperties properties, GoogleAccessTokenProvider tokens, Clock clock) {
        this.properties = properties;
        this.tokens = tokens;
        this.clock = clock;
    }

    @Override
    public boolean supports(String reference) {
        return reference != null && REFERENCE.matcher(reference).matches();
    }

    @Override
    public Credential resolve(String reference) {
        if (!supports(reference)) {
            throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
        }
        Instant now = clock.instant();
        Cached hit = cache.get(reference);
        if (hit != null && now.isBefore(hit.expiresAt())) {
            return hit.credential();
        }
        String versioned = reference.contains("/versions/") ? reference : reference + "/versions/latest";
        String base = properties.secretManagerUrl().endsWith("/")
                ? properties.secretManagerUrl().substring(0, properties.secretManagerUrl().length() - 1)
                : properties.secretManagerUrl();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/v1/" + versioned + ":access"))
                    .header("Authorization", "Bearer " + tokens.token())
                    .timeout(properties.requestTimeout())
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Secret Manager refused to give a secret: name={} status={}", reference, response.statusCode());
                throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
            }
            JsonNode data = json.readTree(response.body()).path("payload").path("data");
            if (!data.isTextual() || data.asText().isBlank()) {
                throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
            }
            String value = new String(Base64.getDecoder().decode(data.asText()), StandardCharsets.UTF_8).strip();
            Credential credential = new Credential(value);
            cache.put(reference, new Cached(credential, now.plus(properties.secretCacheTtl())));
            return credential;
        } catch (GatewayException e) {
            throw e;
        } catch (GcpException e) {
            log.warn("No access token for Secret Manager: name={}", reference);
            throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Secret Manager could not be read: name={} reason={}", reference, e.getClass().getSimpleName());
            throw new GatewayException(GatewayErrorCode.SECRET_UNAVAILABLE);
        }
    }
}
