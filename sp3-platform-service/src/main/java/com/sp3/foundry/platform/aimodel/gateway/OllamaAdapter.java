package com.sp3.foundry.platform.aimodel.gateway;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * A local Ollama server ({@code http://localhost:11434}), through its OpenAI-compatible endpoints
 * {@code /v1/embeddings} and {@code /v1/chat/completions}. Provider code {@code OLLAMA}.
 *
 * <p>Only in the {@code local} profile: the platform must never call a server on its own host in a shared or production
 * setting. The address comes from {@code sp3.gateway.ollama.base-url} (default {@code http://localhost:11434}); it is operator
 * configuration, never something a tenant or a browser can set. Ollama ignores the bearer key, but the platform still needs a
 * secret reference to activate a provider, so any non-empty value in the referenced variable works.
 *
 * <p>The platform stores 1024 numbers per chunk, so use a 1024-size embedding model such as {@code bge-m3} or
 * {@code mxbai-embed-large}. {@code nomic-embed-text} returns 768 and cannot be used.
 */
@Component
@Profile("local")
public class OllamaAdapter extends OpenAiCompatibleAdapter {

    static final String DEFAULT_BASE_URL = "http://localhost:11434";

    @Autowired
    public OllamaAdapter(@Value("${sp3.gateway.ollama.base-url:" + DEFAULT_BASE_URL + "}") String baseUrl) {
        super(stripTrailingSlash(baseUrl));
    }

    @Override
    public String providerCode() { return "OLLAMA"; }

    @Override
    protected String maxTokensField() { return "max_tokens"; }

    @Override
    protected Map<String, Object> extraBody() { return Map.of("stream", false); }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
