package com.sp3.foundry.platform.aimodel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Google Gemini {@code generateContent} ({@code POST /v1beta/models/{model}:generateContent}). The key goes in the
 * {@code x-goog-api-key} header, never in the URL, so it cannot end up in access logs. Provider code {@code GEMINI}.
 */
@Component
public class GeminiAdapter extends HttpJsonAdapter {

    static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com";

    private final String baseUrl;

    public GeminiAdapter() {
        this(DEFAULT_BASE_URL);
    }

    GeminiAdapter(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Override
    public String providerCode() { return "GEMINI"; }

    @Override
    public ChatResult chat(String modelCode, ChatRequest request, Credential credential, int connectTimeoutMs, int readTimeoutMs) {
        List<Map<String, Object>> contents = new ArrayList<>();
        List<Map<String, String>> systemParts = new ArrayList<>();
        for (ChatMessage m : request.messages()) {
            if (m.role() == ChatMessage.Role.SYSTEM) {
                systemParts.add(Map.of("text", m.content()));
            } else {
                String role = m.role() == ChatMessage.Role.ASSISTANT ? "model" : "user";
                contents.add(Map.of("role", role, "parts", List.of(Map.of("text", m.content()))));
            }
        }
        if (contents.isEmpty()) {
            throw new GatewayException(GatewayErrorCode.BAD_REQUEST);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contents", contents);
        if (!systemParts.isEmpty()) body.put("systemInstruction", Map.of("parts", systemParts));
        Map<String, Object> generation = new LinkedHashMap<>();
        if (request.maxOutputTokens() != null) generation.put("maxOutputTokens", request.maxOutputTokens());
        if (request.temperature() != null) generation.put("temperature", request.temperature());
        if (!generation.isEmpty()) body.put("generationConfig", generation);

        String path = "/v1beta/models/" + URLEncoder.encode(modelCode, StandardCharsets.UTF_8) + ":generateContent";
        JsonNode reply = postJson(URI.create(baseUrl + path), Map.of("x-goog-api-key", credential.reveal()), body,
                connectTimeoutMs, readTimeoutMs);

        if (reply.path("promptFeedback").hasNonNull("blockReason")) {
            throw new GatewayException(GatewayErrorCode.BAD_REQUEST);
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode part : reply.path("candidates").path(0).path("content").path("parts")) {
            if (part.path("text").isTextual()) text.append(part.path("text").asText());
        }
        if (text.isEmpty()) {
            throw new GatewayException(GatewayErrorCode.PROVIDER_ERROR);
        }
        JsonNode usage = reply.path("usageMetadata");
        return new ChatResult(text.toString(),
                new Usage(tokens(usage.get("promptTokenCount")), tokens(usage.get("candidatesTokenCount"))),
                providerCode(), modelCode, 0);
    }
}
