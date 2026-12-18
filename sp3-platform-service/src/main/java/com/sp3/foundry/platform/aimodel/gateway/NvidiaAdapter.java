package com.sp3.foundry.platform.aimodel.gateway;

import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * NVIDIA's hosted API (build.nvidia.com, OpenAI-compatible): {@code POST https://integrate.api.nvidia.com/v1/chat/completions}
 * with an NVIDIA API key as bearer token. Provider code {@code NVIDIA}; the catalogue model code for Nemotron 3 Ultra is
 * {@code nvidia/nemotron-3-ultra-550b-a55b}. NVIDIA's reference says streaming is ON by default, so this adapter sends
 * {@code stream:false} explicitly. Reasoning effort is left at the model's default.
 */
@Component
public class NvidiaAdapter extends OpenAiCompatibleAdapter {

    static final String DEFAULT_BASE_URL = "https://integrate.api.nvidia.com";

    public NvidiaAdapter() {
        this(DEFAULT_BASE_URL);
    }

    NvidiaAdapter(String baseUrl) {
        super(baseUrl);
    }

    @Override
    public String providerCode() { return "NVIDIA"; }

    @Override
    protected String maxTokensField() { return "max_tokens"; }

    @Override
    protected Map<String, Object> extraBody() { return Map.of("stream", false); }
}
