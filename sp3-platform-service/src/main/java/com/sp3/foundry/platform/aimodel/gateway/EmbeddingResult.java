package com.sp3.foundry.platform.aimodel.gateway;

import java.util.List;

/** One vector per input text, in the order of the request, and the input tokens the provider counted (for cost tracking, EPIC-10). */
public record EmbeddingResult(List<float[]> vectors, long inputTokens, String providerCode, String modelCode, long latencyMs) {}
