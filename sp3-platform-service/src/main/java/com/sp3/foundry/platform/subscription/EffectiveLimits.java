package com.sp3.foundry.platform.subscription;

import java.util.Map;
import java.util.OptionalLong;

/**
 * The limits in force for one tenant: the plan's limits with the tenant's overrides on top (decision U-03). {@code values} holds
 * only the numeric keys that are set; {@code fallback} is true when the tenant has no current subscription and is treated as
 * being on the DEFAULT plan.
 */
public record EffectiveLimits(String planCode, String planName, String status, boolean fallback, Map<String, Long> values,
                              Map<String, Boolean> overridden, boolean overageAllowed, java.time.Instant startAt,
                              java.time.Instant endAt, Long subscriptionVersion) {

    public OptionalLong limit(LimitKey key) {
        Long v = values.get(key.json());
        return v == null ? OptionalLong.empty() : OptionalLong.of(v);
    }

    public boolean isOverridden(LimitKey key) {
        return Boolean.TRUE.equals(overridden.get(key.json()));
    }

    public boolean suspended() {
        return "SUSPENDED".equals(status);
    }
}
