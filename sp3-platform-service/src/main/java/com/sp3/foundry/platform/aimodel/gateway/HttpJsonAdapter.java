package com.sp3.foundry.platform.aimodel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Shared HTTP plumbing for provider adapters: one JSON POST with a connect and a read timeout, and one mapping from
 * HTTP and I/O failures to {@link GatewayErrorCode}. The response body of a failed call is never read into a message
 * or log, because providers can echo parts of the request.
 */
abstract class HttpJsonAdapter implements ProviderAdapter {

    private static final ObjectMapper JSON = new ObjectMapper();

    protected static ObjectMapper json() { return JSON; }

    protected JsonNode postJson(URI uri, Map<String, String> headers, Object body, int connectTimeoutMs, int readTimeoutMs) {
        final String payload;
        try {
            payload = JSON.writeValueAsString(body);
        } catch (IOException e) {
            throw new GatewayException(GatewayErrorCode.PROVIDER_ERROR);
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(readTimeoutMs))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        headers.forEach(request::header);
        try {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status / 100 != 2) {
                throw new GatewayException(codeForStatus(status));
            }
            return JSON.readTree(response.body());
        } catch (HttpTimeoutException e) {
            throw new GatewayException(GatewayErrorCode.TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GatewayException(GatewayErrorCode.PROVIDER_ERROR);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new GatewayException(GatewayErrorCode.PROVIDER_ERROR);
        } catch (IOException e) {
            throw new GatewayException(GatewayErrorCode.PROVIDER_UNAVAILABLE);
        }
    }

    static GatewayErrorCode codeForStatus(int status) {
        if (status == 401 || status == 403) return GatewayErrorCode.AUTH_FAILED;
        if (status == 429) return GatewayErrorCode.RATE_LIMITED;
        if (status == 408) return GatewayErrorCode.TIMEOUT;
        if (status >= 500) return GatewayErrorCode.PROVIDER_UNAVAILABLE;
        return GatewayErrorCode.BAD_REQUEST;
    }

    protected static long tokens(JsonNode node) {
        return node != null && node.canConvertToLong() ? Math.max(0, node.asLong()) : 0;
    }
}
