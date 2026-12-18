package com.sp3.foundry.platform.aimodel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Anthropic Messages API ({@code POST /v1/messages}). The key goes in {@code x-api-key}. System messages are joined into
 * the top-level {@code system} field. {@code max_tokens} is mandatory for this API, so 1024 is used when the caller sets
 * none. Provider code {@code ANTHROPIC}.
 */
@Component
public class AnthropicAdapter extends HttpJsonAdapter {

    static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
    static final String API_VERSION = "2023-06-01";
    static final int DEFAULT_MAX_TOKENS = 1024;

    private final String baseUrl;

    public AnthropicAdapter() {
        this(DEFAULT_BASE_URL);
    }

    AnthropicAdapter(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Override
    public String providerCode() { return "ANTHROPIC"; }

    @Override
    public ChatResult chat(String modelCode, ChatRequest request, Credential credential, int connectTimeoutMs, int readTimeoutMs) {
        List<String> system = new ArrayList<>();
        List<Map<String, String>> messages = new ArrayList<>();
        for (ChatMessage m : request.messages()) {
            if (m.role() == ChatMessage.Role.SYSTEM) {
                system.add(m.content());
            } else {
                messages.add(Map.of("role", m.role().name().toLowerCase(Locale.ROOT), "content", m.content()));
            }
        }
        if (messages.isEmpty()) {
            throw new GatewayException(GatewayErrorCode.BAD_REQUEST);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelCode);
        body.put("max_tokens", request.maxOutputTokens() != null ? request.maxOutputTokens() : DEFAULT_MAX_TOKENS);
        if (!system.isEmpty()) body.put("system", String.join("\n\n", system));
        body.put("messages", messages);
        if (request.temperature() != null) body.put("temperature", request.temperature());

        JsonNode reply = postJson(URI.create(baseUrl + "/v1/messages"),
                Map.of("x-api-key", credential.reveal(), "anthropic-version", API_VERSION), body, connectTimeoutMs, readTimeoutMs);

        StringBuilder text = new StringBuilder();
        for (JsonNode block : reply.path("content")) {
            if ("text".equals(block.path("type").asText()) && block.path("text").isTextual()) {
                text.append(block.path("text").asText());
            }
        }
        if (text.isEmpty()) {
            throw new GatewayException(GatewayErrorCode.PROVIDER_ERROR);
        }
        JsonNode usage = reply.path("usage");
        return new ChatResult(text.toString(),
                new Usage(tokens(usage.get("input_tokens")), tokens(usage.get("output_tokens"))),
                providerCode(), modelCode, 0);
    }
}
