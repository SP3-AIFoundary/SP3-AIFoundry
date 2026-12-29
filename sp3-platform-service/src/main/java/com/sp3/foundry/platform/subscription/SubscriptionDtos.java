package com.sp3.foundry.platform.subscription;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response bodies of the plan and subscription APIs (EPIC-10). */
public final class SubscriptionDtos {

    private SubscriptionDtos() {}

    /**
     * Creates a plan. {@code limits} may hold only the keys of {@link LimitKey} (whole numbers from 0) and overage_policy (BLOCK or
     * ALLOW); a key left out means no limit from this plan.
     */
    public record PlanRequest(String code, String name, String description, Map<String, Object> limits) {}

    /** Changes a plan. Fields left out stay as they are; {@code limits}, when given, replaces the whole limit object. The code never changes. */
    public record PlanUpdateRequest(String name, String description, Map<String, Object> limits, String status) {}

    public record PlanResponse(UUID id, String code, String name, String description, Map<String, Object> limits, String status,
                               long subscribers, Instant createdAt, Instant updatedAt, long version) {}

    /** Puts a tenant on a plan. status is TRIAL, ACTIVE (default) or SUSPENDED; limitOverrides replace the plan's value for this tenant only. */
    public record AssignRequest(UUID planId, String status, Map<String, Object> limitOverrides) {}

    public record TenantSubscriptionResponse(UUID tenantId, UUID planId, String planCode, String planName, String status, boolean fallback,
                                             Instant startAt, Instant endAt, Map<String, Object> planLimits,
                                             Map<String, Object> limitOverrides, Map<String, Object> effectiveLimits, Long version) {}

    // ---- the tenant's own view -----------------------------------------------------------------------------------

    public record PlanInfo(String code, String name) {}

    public record Period(LocalDate from, LocalDate toExclusive) {}

    /**
     * One limit with how much of it is used. {@code limit} null means unlimited. {@code level} is NONE (no limit), OK, WARNING (from 80 %) or
     * REACHED. {@code used} is null for a rate limit, which has no running total.
     */
    public record LimitMeter(String key, String label, Long limit, boolean overridden, Long used, Integer percent, String level) {}

    public record SubscriptionView(PlanInfo plan, String status, boolean fallback, Instant startAt, Instant endAt, String overagePolicy,
                                   Period period, List<LimitMeter> limits, String note) {}
}
