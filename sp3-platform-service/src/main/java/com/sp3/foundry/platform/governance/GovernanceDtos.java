package com.sp3.foundry.platform.governance;

import java.time.Instant;

/** Request and response shapes of the governance APIs (EPIC-11): retention periods, platform bounds and the legal hold. */
public final class GovernanceDtos {

    /** Allowed range of one retention period in days; null means "no bound". */
    public record Bound(Integer minDays, Integer maxDays) {}

    public record Bounds(Bound conversation, Bound usageRecord) {}

    /**
     * Retention periods of a tenant. A null period means "keep" (nothing is ever deleted for it). {@code version} is 0 until the
     * tenant sets a period for the first time; it is the ETag.
     */
    public record RetentionView(Integer conversationDays, Integer usageRecordDays, Bounds bounds, long version, Instant updatedAt,
            String note) {}

    /** Both fields are required in the body; null means "keep". */
    public record RetentionRequest(Integer conversationDays, Integer usageRecordDays) {}

    public record BoundsView(Bounds bounds, long version, Instant updatedAt) {}

    public record BoundsRequest(Bound conversation, Bound usageRecord) {}

    /** {@code placedByName} is "SP3 platform operator" when a platform administrator placed it and a tenant is looking. */
    public record LegalHoldView(boolean active, String reason, Instant placedAt, String placedByName, Instant liftedAt, String liftedByName,
            long version, String note) {}

    /** {@code reason} is required when placing the hold (1..500 characters, no control characters) and ignored when lifting. */
    public record LegalHoldRequest(Boolean active, String reason) {}

    public record TenantGovernanceView(RetentionView retention, LegalHoldView legalHold) {}

    private GovernanceDtos() {}
}
