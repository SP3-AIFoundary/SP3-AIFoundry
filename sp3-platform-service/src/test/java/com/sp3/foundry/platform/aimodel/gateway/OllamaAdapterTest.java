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
import org.springframework.context.annotation.Profile;

/** Plays the documented wire format of Ollama's OpenAI-compatible endpoints over real HTTP. It does not prove a real Ollama accepts it. */
class OllamaAdapterTest {

    private static final Credential KEY = new Credential("not-used");
    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer server;
    private String base;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = "{}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().toString());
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

    @Test
    @DisplayName("embeds through /v1/embeddings, in request order, with the model code and no provider-specific extras")
    void embeds() throws Exception {
        reply = "{\"data\":[{\"index\":1,\"embedding\":[0.4,0.5]},{\"index\":0,\"embedding\":[0.1,0.2]}],\"usage\":{\"prompt_tokens\":7}}";
        OllamaAdapter adapter = new OllamaAdapter(base + "/");
        EmbeddingResult r = adapter.embed("bge-m3", new EmbeddingRequest(List.of("a", "b"), EmbeddingRequest.InputType.PASSAGE), KEY, 2000, 5000);
        assertThat(path.get()).isEqualTo("/v1/embeddings");
        JsonNode sent = JSON.readTree(body.get());
        assertThat(sent.get("model").asText()).isEqualTo("bge-m3");
        assertThat(sent.get("input").size()).isEqualTo(2);
        assertThat(sent.has("input_type")).isFalse();
        assertThat(sent.has("dimensions")).isFalse();
        assertThat(r.vectors().get(0)).containsExactly(0.1f, 0.2f);
        assertThat(r.vectors().get(1)).containsExactly(0.4f, 0.5f);
        assertThat(r.inputTokens()).isEqualTo(7);
        assertThat(r.providerCode()).isEqualTo("OLLAMA");
    }

    @Test
    @DisplayName("chats through /v1/chat/completions without streaming")
    void chats() throws Exception {
        reply = "{\"choices\":[{\"message\":{\"content\":\"hello\"}}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":1}}";
        ChatResult r = new OllamaAdapter(base).chat("llama3.2", new ChatRequest(List.of(new ChatMessage(ChatMessage.Role.USER, "hi")), 50, null), KEY, 2000, 5000);
        assertThat(path.get()).isEqualTo("/v1/chat/completions");
        assertThat(JSON.readTree(body.get()).get("stream").asBoolean(true)).isFalse();
        assertThat(r.content()).isEqualTo("hello");
        assertThat(r.usage().inputTokens()).isEqualTo(3);
    }

    @Test
    @DisplayName("a missing model (404) is a refused request; a stopped server is unavailable")
    void failures() {
        status = 404;
        reply = "{\"error\":\"model not found\"}";
        assertThatThrownBy(() -> new OllamaAdapter(base).embed("nope", new EmbeddingRequest(List.of("a"), EmbeddingRequest.InputType.QUERY), KEY, 2000, 5000))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.BAD_REQUEST));
        server.stop(0);
        assertThatThrownBy(() -> new OllamaAdapter(base).embed("bge-m3", new EmbeddingRequest(List.of("a"), EmbeddingRequest.InputType.QUERY), KEY, 500, 1000))
                .isInstanceOfSatisfying(GatewayException.class, e -> assertThat(e.code()).isEqualTo(GatewayErrorCode.PROVIDER_UNAVAILABLE));
    }

    @Test
    @DisplayName("exists only in the local profile")
    void localOnly() {
        Profile profile = OllamaAdapter.class.getAnnotation(Profile.class);
        assertThat(profile).isNotNull();
        assertThat(profile.value()).containsExactly("local");
    }
}
