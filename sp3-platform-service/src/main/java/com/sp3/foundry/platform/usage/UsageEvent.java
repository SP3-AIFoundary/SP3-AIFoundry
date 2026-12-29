package com.sp3.foundry.platform.usage;

import java.util.UUID;

/**
 * One model request, as facts only: who, which assistant, what kind, which model, how many tokens, how it ended. There is
 * deliberately no field for a question, answer, passage or credential. {@code tokensReported} is false when the provider returned
 * no counts (the zeros then mean "unknown", never "free"). A REJECTED request never reached a model.
 */
public record UsageEvent(UUID tenantId, UUID userId, UUID assistantId, UsageKind kind, String providerCode, String modelCode,
                         long inputTokens, long outputTokens, boolean tokensReported, Status status, String errorCode,
                         Long latencyMs, String traceId) {

    public enum Status { SUCCESS, FAILED, REJECTED }

    public static UsageEvent success(UUID tenant, UUID user, UUID assistant, UsageKind kind, String provider, String model,
                                     Long inputTokens, Long outputTokens, long latencyMs, String trace) {
        boolean reported = inputTokens != null || outputTokens != null;
        return new UsageEvent(tenant, user, assistant, kind, provider, model, inputTokens == null ? 0 : Math.max(0, inputTokens),
                outputTokens == null ? 0 : Math.max(0, outputTokens), reported, Status.SUCCESS, null, latencyMs, trace);
    }

    public static UsageEvent failure(UUID tenant, UUID user, UUID assistant, UsageKind kind, String provider, String model,
                                     String errorCode, Long latencyMs, String trace) {
        return new UsageEvent(tenant, user, assistant, kind, provider, model, 0, 0, false, Status.FAILED, errorCode, latencyMs, trace);
    }

    public static UsageEvent rejection(UUID tenant, UUID user, UUID assistant, UsageKind kind, String errorCode, String trace) {
        return new UsageEvent(tenant, user, assistant, kind, null, null, 0, 0, false, Status.REJECTED, errorCode, null, trace);
    }
}
