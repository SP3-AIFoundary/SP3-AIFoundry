package com.sp3.foundry.platform.aimodel.gateway;

public record ChatResult(String content, Usage usage, String providerCode, String modelCode, long latencyMs) {}
