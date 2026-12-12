package com.sp3.foundry.platform.tenant;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Approved lifecycle matrix (decision D-03). This is the primary guard; the database trigger
 * platform.enforce_tenant_status_transition() is the backstop. Any change must be made in BOTH places.
 *
 * <pre>
 *   PENDING   -> ACTIVE, CLOSED
 *   ACTIVE    -> SUSPENDED, CLOSED
 *   SUSPENDED -> ACTIVE, CLOSED
 *   CLOSED    -> (terminal)
 * </pre>
 */
@org.springframework.stereotype.Component
public final class TenantStatusPolicy {

    private final Map<TenantStatus, Set<TenantStatus>> allowed = new EnumMap<>(TenantStatus.class);

    public TenantStatusPolicy() {
        allowed.put(TenantStatus.PENDING, EnumSet.of(TenantStatus.ACTIVE, TenantStatus.CLOSED));
        allowed.put(TenantStatus.ACTIVE, EnumSet.of(TenantStatus.SUSPENDED, TenantStatus.CLOSED));
        allowed.put(TenantStatus.SUSPENDED, EnumSet.of(TenantStatus.ACTIVE, TenantStatus.CLOSED));
        allowed.put(TenantStatus.CLOSED, EnumSet.noneOf(TenantStatus.class));
    }

    public boolean isAllowed(TenantStatus from, TenantStatus to) {
        return allowed.get(from).contains(to);
    }

    public Set<TenantStatus> allowedTargets(TenantStatus from) {
        return Set.copyOf(allowed.get(from));
    }

    /** Decision D-10: a reason is mandatory when suspending or closing a tenant. */
    public boolean requiresReason(TenantStatus target) {
        return target == TenantStatus.SUSPENDED || target == TenantStatus.CLOSED;
    }
}
