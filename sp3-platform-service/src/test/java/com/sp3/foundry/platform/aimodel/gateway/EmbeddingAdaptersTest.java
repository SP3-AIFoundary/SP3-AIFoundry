package com.sp3.foundry.platform.aimodel.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Runs the embedding calls of the real OpenAI-compatible adapters over real HTTP against a local server that plays the
 * documented wire format of {@code POST /v1/embeddings}. Proves request shape, ordering by index, token usage and error
 * mapping. It does NOT prove that NVIDIA or OpenAI accept the request: that needs a live key (see EPIC-06-backend-embeddings.md).
 */
class EmbeddingAdaptersTest {

    private static final Credential KEY = new Credential("test-key-value-123");
    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer server;
    private String base;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = "{}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().toString());
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static final EmbeddingRequest TWO = new EmbeddingRequest(List.of("first text", "second text"), EmbeddingRequest.InputType.PASSAGE);

    private static String twoVectors(boolean reversed) {
        String a = "{\"index\":0,\"embedding\":[0.1,0.2,0.3]}";
        String b = "{\"index\":1,\"embedding\":[0.4,0.5,0.6]}";
        return "{\"data\":[" + (reversed ? b + "," + a : a + "," + b) + "],\"usage\":{\"prompt_tokens\":12,\"total_tokens\":12}}";
    }

    @Test
    @DisplayName("NVIDIA: path, bearer key, model, input list, input_type passage and truncate END; vectors and tokens parsed")
    void nvidiaPassage() throws IOException {
        reply = twoVectors(false);
        EmbeddingResult result = new NvidiaAdapter(base).embed("nvidia/nv-embedqa-e5-v5", TWO, KEY, 2000, 5000);

        assertThat(path.get()).isEqualTo("/v1/embeddings");
        assertThat(auth.get()).isEqualTo("Bearer test-key-value-123");
        JsonNode sent = JSON.readTree(body.get());
        assertThat(sent.get("model").asText()).isEqualTo("nvidia/nv-embedqa-e5-v5");
        assertThat(sent.get("input")).hasSize(2);
        assertThat(sent.get("input").get(1).asText()).isEqualTo("second text");
        assertThat(sent.get("input_type").asText()).isEqualTo("passage");
        assertThat(sent.get("truncate").asText()).isEqualTo("END");
        assertThat(sent.get("encoding_format").asText()).isEqualTo("float");
        assertThat(result.vectors()).hasSize(2);
        assertThat(result.vectors().get(0)).containsExactly(0.1f, 0.2f, 0.3f);
        assertThat(result.vectors().get(1)).containsExactly(0.4f, 0.5f, 0.6f);
        assertThat(result.inputTokens()).isEqualTo(12);
        assertThat(result.providerCode()).isEqualTo("NVIDIA");
    }

    @Test
    @DisplayName("NVIDIA: a question is sent as input_type query")
    void nvidiaQuery() throws IOException {
        reply = "{\"data\":[{\"index\":0,\"embedding\":[1.0]}],\"usage\":{\"prompt_tokens\":3}}";
        new NvidiaAdapter(base).embed("m", new EmbeddingRequest(List.of("what is x?"), EmbeddingRequest.InputType.QUERY), KEY, 2000, 5000);
        assertThat(JSON.readTree(body.get()).get("input_type").asText()).isEqualTo("query");
    }

    @Test
    @DisplayName("OpenAI: same endpoint without NVIDIA-only fields")
    void openAi() throws IOException {
        reply = twoVectors(false);
        EmbeddingResult result = new OpenAiAdapter(base).embed("text-embedding-3-large", TWO, KEY, 2000, 5000);
        JsonNode sent = JSON.readTree(body.get());
        assertThat(path.get()).isEqualTo("/v1/embeddings");
        assertThat(sent.has("input_type")).isFalse();
        assertThat(sent.has("truncate")).isFalse();
        assertThat(result.vectors()).hasSize(2);
    }

    @Test
    @DisplayName("answers are put back in request order by their index")
    void ordering() {
        reply = twoVectors(true);
        EmbeddingResult result = new NvidiaAdapter(base).embed("m", TWO, KEY, 2000, 5000);
        assertThat(result.vectors().get(0)).containsExactly(0.1f, 0.2f, 0.3f);
        assertThat(result.vectors().get(1)).containsExactly(0.4f, 0.5f, 0.6f);
    }

    @Test
    @DisplayName("a reply with the wrong count, a missing or repeated index or non-numbers is a provider error")
    void badReplies() {
        String[] replies = {
            "{\"data\":[{\"index\":0,\"embedding\":[1.0]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[1.0]},{\"index\":0,\"embedding\":[2.0]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[1.0]},{\"index\":5,\"embedding\":[2.0]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[1.0]},{\"index\":1,\"embedding\":[\"x\"]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[1.0]},{\"index\":1,\"embedding\":[]}]}",
            "{\"nothing\":true}"
        };
        for (String bad : replies) {
            reply = bad;
            assertThatThrownBy(() -> new NvidiaAdapter(base).embed("m", TWO, KEY, 2000, 5000))
                    .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.PROVIDER_ERROR));
        }
    }

    @Test
    @DisplayName("HTTP errors map to gateway codes and never echo the provider's answer or the key")
    void errors() {
        int[] statuses = {401, 429, 500, 400};
        GatewayErrorCode[] expected = {GatewayErrorCode.AUTH_FAILED, GatewayErrorCode.RATE_LIMITED, GatewayErrorCode.PROVIDER_UNAVAILABLE, GatewayErrorCode.BAD_REQUEST};
        for (int i = 0; i < statuses.length; i++) {
            status = statuses[i];
            reply = "{\"error\":\"echo first text test-key-value-123\"}";
            int index = i;
            assertThatThrownBy(() -> new NvidiaAdapter(base).embed("m", TWO, KEY, 2000, 5000))
                    .isInstanceOfSatisfying(GatewayException.class, e -> {
                        assertThat(e.code()).isEqualTo(expected[index]);
                        assertThat(e.getMessage()).doesNotContain("test-key-value-123").doesNotContain("first text");
                    });
        }
    }

    @Test
    @DisplayName("an empty list or a blank text is refused before any call; adapters without embeddings refuse with NO_ADAPTER")
    void requestRulesAndUnsupportedProviders() {
        assertThatThrownBy(() -> new EmbeddingRequest(List.of(), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EmbeddingRequest(List.of("ok", " "), null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new EmbeddingRequest(List.of("ok"), null).inputType()).isEqualTo(EmbeddingRequest.InputType.PASSAGE);
        assertThatThrownBy(() -> new GeminiAdapter(base).embed("m", TWO, KEY, 2000, 5000))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.NO_ADAPTER));
        assertThatThrownBy(() -> new AnthropicAdapter(base).embed("m", TWO, KEY, 2000, 5000))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.NO_ADAPTER));
    }
}
