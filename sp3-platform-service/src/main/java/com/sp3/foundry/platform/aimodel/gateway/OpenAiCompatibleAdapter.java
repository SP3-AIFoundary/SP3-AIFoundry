package com.sp3.foundry.platform.aimodel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Base for providers that expose the OpenAI Chat Completions wire format (OpenAI itself and NVIDIA's hosted API).
 * Subclasses supply the provider code, base URL and the few places where the two differ.
 */
abstract class OpenAiCompatibleAdapter extends HttpJsonAdapter {

    private final String baseUrl;

    protected OpenAiCompatibleAdapter(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    /** Name of the request field that limits the reply length. */
    protected abstract String maxTokensField();

    /** Fixed extra request fields the provider needs. */
    protected Map<String, Object> extraBody() { return Map.of(); }

    @Override
    public ChatResult chat(String modelCode, ChatRequest request, Credential credential, int connectTimeoutMs, int readTimeoutMs) {
        List<Map<String, String>> messages = new ArrayList<>();
        for (ChatMessage m : request.messages()) {
            messages.add(Map.of("role", m.role().name().toLowerCase(Locale.ROOT), "content", m.content()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", modelCode);
        body.put("messages", messages);
        if (request.maxOutputTokens() != null) body.put(maxTokensField(), request.maxOutputTokens());
        if (request.temperature() != null) body.put("temperature", request.temperature());
        body.putAll(extraBody());

        JsonNode reply = postJson(URI.create(baseUrl + "/v1/chat/completions"),
                Map.of("Authorization", "Bearer " + credential.reveal()), body, connectTimeoutMs, readTimeoutMs);

        // Only the final answer is used. A model that spends its whole token budget on reasoning returns no content.
        JsonNode content = reply.path("choices").path(0).path("message").path("content");
        if (!content.isTextual()) {
            throw new GatewayException(GatewayErrorCode.PROVIDER_ERROR);
        }
        JsonNode usage = reply.path("usage");
        return new ChatResult(content.asText(),
                new Usage(tokens(usage.get("prompt_tokens")), tokens(usage.get("completion_tokens"))),
                providerCode(), modelCode, 0);
    }
}
