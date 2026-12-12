package com.sp3.foundry.platform.tenant;

/** Documented lifecycle states (FR-TEN-002). Values match the CHECK constraint ck_tenants_status. */
public enum TenantStatus {
    PENDING,
    ACTIVE,
    SUSPENDED,
    CLOSED
}
