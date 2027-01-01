package com.sp3.foundry.platform.governance;

/** Permission codes (seeded by V31) and the method-security expressions of the audit and governance APIs (EPIC-11). */
public final class GovernancePermissions {

    public static final String PLATFORM_AUDIT_READ = "PLATFORM_AUDIT_READ";
    public static final String PLATFORM_GOVERNANCE_MANAGE = "PLATFORM_GOVERNANCE_MANAGE";
    public static final String TENANT_AUDIT_READ = "TENANT_AUDIT_READ";
    public static final String TENANT_GOVERNANCE_READ = "TENANT_GOVERNANCE_READ";
    public static final String TENANT_GOVERNANCE_MANAGE = "TENANT_GOVERNANCE_MANAGE";

    public static final String CAN_READ_PLATFORM_AUDIT = "hasAuthority('" + PLATFORM_AUDIT_READ + "')";
    public static final String CAN_MANAGE_PLATFORM_GOVERNANCE = "hasAuthority('" + PLATFORM_GOVERNANCE_MANAGE + "')";
    public static final String CAN_READ_AUDIT = "hasAuthority('" + TENANT_AUDIT_READ + "')";
    /** Managing implies reading. */
    public static final String CAN_READ_GOVERNANCE = "hasAnyAuthority('" + TENANT_GOVERNANCE_READ + "','" + TENANT_GOVERNANCE_MANAGE + "')";
    public static final String CAN_MANAGE_GOVERNANCE = "hasAuthority('" + TENANT_GOVERNANCE_MANAGE + "')";

    private GovernancePermissions() {}
}
