package com.sp3.foundry.platform.tenant.dto;

import com.sp3.foundry.platform.tenant.TenantStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** {@code reason} is mandatory for SUSPENDED and CLOSED (decision D-10); enforced in the service. */
public record ChangeTenantStatusRequest(
        @NotNull TenantStatus status,
        @Size(max = 500) String reason) {}
