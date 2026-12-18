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
 * Runs the real adapters over real HTTP against a local server that plays the provider's documented wire format.
 * This proves request shape, response parsing, header handling, timeouts and error mapping. It does NOT prove that
 * OpenAI or Google accept the request: that needs a live key (see EPIC-03-adapters.md).
 */
class ProviderAdaptersTest {

    private static final String KEY = "test-key-value-123";
    private static final ChatRequest REQUEST = new ChatRequest(
            List.of(new ChatMessage(ChatMessage.Role.SYSTEM, "Be brief."), new ChatMessage(ChatMessage.Role.USER, "Hi"),
                    new ChatMessage(ChatMessage.Role.ASSISTANT, "Hello"), new ChatMessage(ChatMessage.Role.USER, "Again")),
            256, 0.2);

    private HttpServer server;
    private String base;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();
    private final AtomicReference<String> googKey = new AtomicReference<>();
    private final AtomicReference<String> apiKeyHeader = new AtomicReference<>();
    private final AtomicReference<String> versionHeader = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = "{}";
    private volatile long delayMs = 0;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().toString());
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            googKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            apiKeyHeader.set(exchange.getRequestHeaders().getFirst("x-api-key"));
            versionHeader.set(exchange.getRequestHeaders().getFirst("anthropic-version"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            try {
                exchange.sendResponseHeaders(status, out.length);
                exchange.getResponseBody().write(out);
            } catch (IOException ignored) {
                // client gave up (timeout test)
            } finally {
                exchange.close();
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private OpenAiAdapter openAi() { return new OpenAiAdapter(base); }

    private GeminiAdapter gemini() { return new GeminiAdapter(base); }

    private NvidiaAdapter nvidia() { return new NvidiaAdapter(base); }

    private AnthropicAdapter anthropic() { return new AnthropicAdapter(base); }

    private static JsonNode parse(String s) throws IOException { return new ObjectMapper().readTree(s); }

    private static void assertCode(Runnable call, GatewayErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(GatewayException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.getMessage()).doesNotContain(KEY);
        });
    }

    @Test
    @DisplayName("OpenAI: sends model, roles, limits and the bearer key; reads content and token usage")
    void openAiSuccess() throws IOException {
        reply = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Hi there\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":5,\"total_tokens\":16}}";
        ChatResult result = openAi().chat("chat-model-1", REQUEST, new Credential(KEY), 2000, 5000);
        assertThat(result.content()).isEqualTo("Hi there");
        assertThat(result.usage()).isEqualTo(new Usage(11, 5));
        assertThat(path.get()).isEqualTo("/v1/chat/completions");
        assertThat(auth.get()).isEqualTo("Bearer " + KEY);
        JsonNode sent = parse(body.get());
        assertThat(sent.get("model").asText()).isEqualTo("chat-model-1");
        assertThat(sent.get("messages")).hasSize(4);
        assertThat(sent.get("messages").get(0).get("role").asText()).isEqualTo("system");
        assertThat(sent.get("messages").get(2).get("role").asText()).isEqualTo("assistant");
        assertThat(sent.get("max_completion_tokens").asInt()).isEqualTo(256);
        assertThat(sent.get("temperature").asDouble()).isEqualTo(0.2);
        assertThat(body.get()).doesNotContain(KEY);
    }

    @Test
    @DisplayName("Gemini: key in the header not the URL; system text becomes systemInstruction; roles user and model")
    void geminiSuccess() throws IOException {
        reply = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hello \"},{\"text\":\"world\"}],\"role\":\"model\"},\"finishReason\":\"STOP\"}],"
                + "\"usageMetadata\":{\"promptTokenCount\":9,\"candidatesTokenCount\":4,\"totalTokenCount\":13}}";
        ChatResult result = gemini().chat("gem-model-1", REQUEST, new Credential(KEY), 2000, 5000);
        assertThat(result.content()).isEqualTo("Hello world");
        assertThat(result.usage()).isEqualTo(new Usage(9, 4));
        assertThat(path.get()).isEqualTo("/v1beta/models/gem-model-1:generateContent");
        assertThat(path.get()).doesNotContain(KEY);
        assertThat(googKey.get()).isEqualTo(KEY);
        JsonNode sent = parse(body.get());
        assertThat(sent.get("systemInstruction").get("parts").get(0).get("text").asText()).isEqualTo("Be brief.");
        assertThat(sent.get("contents")).hasSize(3);
        assertThat(sent.get("contents").get(1).get("role").asText()).isEqualTo("model");
        assertThat(sent.get("generationConfig").get("maxOutputTokens").asInt()).isEqualTo(256);
        assertThat(body.get()).doesNotContain(KEY);
    }

    @Test
    @DisplayName("HTTP statuses map to normalised codes for both providers; the response body is never used in messages")
    void statusMapping() {
        record Case(int status, GatewayErrorCode code) {}
        for (Case c : List.of(new Case(401, GatewayErrorCode.AUTH_FAILED), new Case(403, GatewayErrorCode.AUTH_FAILED),
                new Case(429, GatewayErrorCode.RATE_LIMITED), new Case(400, GatewayErrorCode.BAD_REQUEST),
                new Case(404, GatewayErrorCode.BAD_REQUEST), new Case(500, GatewayErrorCode.PROVIDER_UNAVAILABLE),
                new Case(503, GatewayErrorCode.PROVIDER_UNAVAILABLE))) {
            status = c.status();
            reply = "{\"error\":{\"message\":\"echo " + KEY + "\"}}";
            assertCode(() -> openAi().chat("m", REQUEST, new Credential(KEY), 2000, 5000), c.code());
            assertCode(() -> gemini().chat("m", REQUEST, new Credential(KEY), 2000, 5000), c.code());
        }
    }

    @Test
    @DisplayName("a slow provider ends in TIMEOUT after the read timeout")
    void readTimeout() {
        delayMs = 1500;
        long started = System.nanoTime();
        assertCode(() -> openAi().chat("m", REQUEST, new Credential(KEY), 2000, 300), GatewayErrorCode.TIMEOUT);
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(1400);
    }

    @Test
    @DisplayName("an unreachable provider is PROVIDER_UNAVAILABLE or TIMEOUT, never a raw exception")
    void unreachable() {
        int port = server.getAddress().getPort();
        server.stop(0);
        assertThatThrownBy(() -> new OpenAiAdapter("http://127.0.0.1:" + port).chat("m", REQUEST, new Credential(KEY), 500, 500))
                .isInstanceOfSatisfying(GatewayException.class,
                        e -> assertThat(e.code()).isIn(GatewayErrorCode.PROVIDER_UNAVAILABLE, GatewayErrorCode.TIMEOUT));
    }

    @Test
    @DisplayName("malformed or empty replies are PROVIDER_ERROR; a blocked Gemini prompt is BAD_REQUEST")
    void badReplies() {
        reply = "not json";
        assertCode(() -> openAi().chat("m", REQUEST, new Credential(KEY), 2000, 5000), GatewayErrorCode.PROVIDER_ERROR);
        assertCode(() -> gemini().chat("m", REQUEST, new Credential(KEY), 2000, 5000), GatewayErrorCode.PROVIDER_ERROR);

        reply = "{\"choices\":[]}";
        assertCode(() -> openAi().chat("m", REQUEST, new Credential(KEY), 2000, 5000), GatewayErrorCode.PROVIDER_ERROR);

        reply = "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}";
        assertCode(() -> gemini().chat("m", REQUEST, new Credential(KEY), 2000, 5000), GatewayErrorCode.BAD_REQUEST);
    }

    @Test
    @DisplayName("missing usage is reported as zero tokens rather than failing the call")
    void missingUsage() {
        reply = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}";
        assertThat(openAi().chat("m", REQUEST, new Credential(KEY), 2000, 5000).usage()).isEqualTo(new Usage(0, 0));
    }

    @Test
    @DisplayName("Gemini needs at least one non-system message")
    void geminiNeedsContent() {
        ChatRequest onlySystem = new ChatRequest(List.of(new ChatMessage(ChatMessage.Role.SYSTEM, "x")), null, null);
        assertCode(() -> gemini().chat("m", onlySystem, new Credential(KEY), 2000, 5000), GatewayErrorCode.BAD_REQUEST);
    }

    @Test
    @DisplayName("NVIDIA (Nemotron): OpenAI-compatible call with max_tokens and an explicit stream:false; bearer key")
    void nvidiaSuccess() throws IOException {
        reply = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":2,\"total_tokens\":9}}";
        ChatResult result = nvidia().chat("nvidia/nemotron-3-ultra-550b-a55b", REQUEST, new Credential(KEY), 2000, 5000);
        assertThat(result.content()).isEqualTo("ok");
        assertThat(result.usage()).isEqualTo(new Usage(7, 2));
        assertThat(result.providerCode()).isEqualTo("NVIDIA");
        assertThat(path.get()).isEqualTo("/v1/chat/completions");
        assertThat(auth.get()).isEqualTo("Bearer " + KEY);
        JsonNode sent = parse(body.get());
        assertThat(sent.get("model").asText()).isEqualTo("nvidia/nemotron-3-ultra-550b-a55b");
        assertThat(sent.get("stream").asBoolean()).isFalse();
        assertThat(sent.get("max_tokens").asInt()).isEqualTo(256);
        assertThat(sent.has("max_completion_tokens")).isFalse();
        assertThat(body.get()).doesNotContain(KEY);
    }

    @Test
    @DisplayName("NVIDIA: a reply with no final content (budget spent on reasoning) is PROVIDER_ERROR, not an empty answer")
    void nvidiaNoContent() {
        reply = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,\"reasoning_content\":\"thinking\"},\"finish_reason\":\"length\"}]}";
        assertCode(() -> nvidia().chat("m", REQUEST, new Credential(KEY), 2000, 5000), GatewayErrorCode.PROVIDER_ERROR);
    }

    @Test
    @DisplayName("Anthropic: x-api-key and version headers, system joined into the system field, max_tokens always sent")
    void anthropicSuccess() throws IOException {
        reply = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"Hel\"},{\"type\":\"text\",\"text\":\"lo\"}],"
                + "\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":12,\"output_tokens\":3}}";
        ChatResult result = anthropic().chat("claude-model-1", REQUEST, new Credential(KEY), 2000, 5000);
        assertThat(result.content()).isEqualTo("Hello");
        assertThat(result.usage()).isEqualTo(new Usage(12, 3));
        assertThat(path.get()).isEqualTo("/v1/messages");
        assertThat(apiKeyHeader.get()).isEqualTo(KEY);
        assertThat(versionHeader.get()).isEqualTo("2023-06-01");
        assertThat(auth.get()).isNull();
        JsonNode sent = parse(body.get());
        assertThat(sent.get("system").asText()).isEqualTo("Be brief.");
        assertThat(sent.get("messages")).hasSize(3);
        assertThat(sent.get("messages").get(1).get("role").asText()).isEqualTo("assistant");
        assertThat(sent.get("max_tokens").asInt()).isEqualTo(256);
        assertThat(body.get()).doesNotContain(KEY);

        ChatRequest noLimit = new ChatRequest(List.of(new ChatMessage(ChatMessage.Role.USER, "Hi")), null, null);
        anthropic().chat("claude-model-1", noLimit, new Credential(KEY), 2000, 5000);
        assertThat(parse(body.get()).get("max_tokens").asInt()).isEqualTo(1024);
        assertThat(parse(body.get()).has("system")).isFalse();
    }

    @Test
    @DisplayName("Anthropic: statuses map to normalised codes (529 overloaded counts as unavailable); bad replies are PROVIDER_ERROR")
    void anthropicErrors() {
        record Case(int status, GatewayErrorCode code) {}
        for (Case c : List.of(new Case(401, GatewayErrorCode.AUTH_FAILED), new Case(429, GatewayErrorCode.RATE_LIMITED),
                new Case(400, GatewayErrorCode.BAD_REQUEST), new Case(529, GatewayErrorCode.PROVIDER_UNAVAILABLE))) {
            status = c.status();
            reply = "{\"type\":\"error\",\"error\":{\"message\":\"echo " + KEY + "\"}}";
            assertCode(() -> anthropic().chat("m", REQUEST, new Credential(KEY), 2000, 5000), c.code());
        }
        status = 200;
        reply = "{\"content\":[]}";
        assertCode(() -> anthropic().chat("m", REQUEST, new Credential(KEY), 2000, 5000), GatewayErrorCode.PROVIDER_ERROR);
        ChatRequest onlySystem = new ChatRequest(List.of(new ChatMessage(ChatMessage.Role.SYSTEM, "x")), null, null);
        assertCode(() -> anthropic().chat("m", onlySystem, new Credential(KEY), 2000, 5000), GatewayErrorCode.BAD_REQUEST);
    }

    @Test
    @DisplayName("the adapters declare the provider codes used in the registry")
    void codes() {
        assertThat(openAi().providerCode()).isEqualTo("OPENAI");
        assertThat(gemini().providerCode()).isEqualTo("GEMINI");
        assertThat(nvidia().providerCode()).isEqualTo("NVIDIA");
        assertThat(anthropic().providerCode()).isEqualTo("ANTHROPIC");
    }
}
