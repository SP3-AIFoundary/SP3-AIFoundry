package com.sp3.foundry.platform.aimodel.gateway;

/** Per-provider resilience settings (B-09), as stored in ai_model.model_providers. */
public record ProviderSettings(String providerCode, int connectTimeoutMs, int readTimeoutMs, int maxRetries,
                               int breakerFailureRatePercent, int breakerOpenSeconds) {}
