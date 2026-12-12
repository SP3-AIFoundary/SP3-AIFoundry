package com.sp3.foundry.platform.tenant.dto;

import com.sp3.foundry.platform.tenant.Tenant;
import com.sp3.foundry.platform.tenant.TenantStatus;
import com.sp3.foundry.platform.tenant.TenantStatusPolicy;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * API representation of a tenant. {@code allowedTransitions} is derived from the lifecycle policy so the UI
 * never has to duplicate the matrix.
 */
public record TenantResponse(
        UUID tenantId,
        String name,
        String slug,
        TenantStatus status,
        String description,
        String ownerContactEmail,
        Instant createdAt,
        Instant updatedAt,
        UUID createdBy,
        UUID updatedBy,
        long version,
        List<TenantStatus> allowedTransitions) {

    public static TenantResponse from(Tenant t, TenantStatusPolicy policy) {
        return new TenantResponse(
                t.getId(), t.getName(), t.getSlug(), t.getStatus(), t.getDescription(), t.getOwnerContactEmail(),
                t.getCreatedAt(), t.getUpdatedAt(), t.getCreatedBy(), t.getUpdatedBy(), t.getVersion(),
                policy.allowedTargets(t.getStatus()).stream().sorted().toList());
    }
}
