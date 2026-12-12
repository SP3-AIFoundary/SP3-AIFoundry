package com.sp3.foundry.platform.security;

/**
 * Authority names used by EPIC-01.
 *
 * <p>ASSUMPTION: the permission catalogue belongs to EPIC-02 (Authentication and RBAC). These two names are
 * the minimum EPIC-01 needs and must be reconciled with EPIC-02's catalogue and its token-claim-to-authority
 * mapping. Until EPIC-02 maps claims to these authorities, no real caller holds them (deny by default).
 */
public final class Permissions {

    /** Create tenants, edit tenant details and change lifecycle status. */
    public static final String TENANT_MANAGE = "PLATFORM_TENANT_MANAGE";

    /** View tenants (listing and detail) without modifying them. */
    public static final String TENANT_READ = "PLATFORM_TENANT_READ";

    /** SpEL expression: read access (MANAGE also implies the ability to read). */
    public static final String CAN_READ =
            "hasAnyAuthority('" + TENANT_READ + "','" + TENANT_MANAGE + "')";

    /** SpEL expression: write access. */
    public static final String CAN_MANAGE = "hasAuthority('" + TENANT_MANAGE + "')";

    private Permissions() {}
}
