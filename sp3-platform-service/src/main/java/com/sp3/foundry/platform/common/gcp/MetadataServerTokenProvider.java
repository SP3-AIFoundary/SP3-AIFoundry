package com.sp3.foundry.platform.common.gcp;

import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Gets the access token of the service account the Cloud Run service runs as, from the metadata server. No key file and no secret
 * is involved: the identity is the service account attached to the service (decision G-09, least privilege per deployable).
 * The token is cached until shortly before it expires.
 */
@Component
@Profile("cloud")
public class MetadataServerTokenProvider implements GoogleAccessTokenProvider {

    private static final Duration SAFETY_MARGIN = Duration.ofSeconds(60);

    private final GcpProperties properties;
    private final HttpClient client;
    private final Clock clock;
    private final ObjectMapper json = new ObjectMapper();
    private String cached;
    private Instant expiresAt = Instant.EPOCH;

    @Autowired
    public MetadataServerTokenProvider(GcpProperties properties) {
        this(properties, Clock.systemUTC());
    }

    MetadataServerTokenProvider(GcpProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    public synchronized String token() {
        Instant now = clock.instant();
        if (cached != null && now.isBefore(expiresAt.minus(SAFETY_MARGIN))) {
            return cached;
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.metadataTokenUrl()))
                .header("Metadata-Flavor", "Google")
                .timeout(properties.requestTimeout())
                .GET()
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new GcpException("The metadata server refused the token request (HTTP " + response.statusCode() + ").");
            }
            JsonNode body = json.readTree(response.body());
            String token = body.path("access_token").asText("");
            long seconds = body.path("expires_in").asLong(0);
            if (token.isBlank() || seconds <= 0) {
                throw new GcpException("The metadata server answer has no usable token.");
            }
            cached = token;
            expiresAt = now.plusSeconds(seconds);
            return token;
        } catch (IOException e) {
            throw new GcpException("The metadata server could not be reached.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GcpException("Interrupted while asking the metadata server for a token.", e);
        }
    }
}
