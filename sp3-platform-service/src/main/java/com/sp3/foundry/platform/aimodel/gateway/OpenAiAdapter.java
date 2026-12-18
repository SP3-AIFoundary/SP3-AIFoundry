package com.sp3.foundry.platform.aimodel.gateway;

import org.springframework.stereotype.Component;

/** OpenAI Chat Completions ({@code POST /v1/chat/completions}, bearer key). Provider code {@code OPENAI}. */
@Component
public class OpenAiAdapter extends OpenAiCompatibleAdapter {

    static final String DEFAULT_BASE_URL = "https://api.openai.com";

    public OpenAiAdapter() {
        this(DEFAULT_BASE_URL);
    }

    OpenAiAdapter(String baseUrl) {
        super(baseUrl);
    }

    @Override
    public String providerCode() { return "OPENAI"; }

    @Override
    protected String maxTokensField() { return "max_completion_tokens"; }
}
