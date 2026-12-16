package com.sp3.foundry.platform.aimodel.gateway;

/** Token usage reported by the provider. Persisting it is EPIC-10's job (B-07). */
public record Usage(long inputTokens, long outputTokens) {}
