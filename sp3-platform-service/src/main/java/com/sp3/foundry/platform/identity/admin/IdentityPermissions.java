package com.sp3.foundry.platform.identity.admin;

/** Permission codes (seeded by V9) and the method-security expressions of the identity management APIs. */
public final class IdentityPermissions {

    public static final String TENANT_USER_READ = "TENANT_USER_READ";
    public static final String TENANT_USER_MANAGE = "TENANT_USER_MANAGE";
    public static final String TENANT_ROLE_READ = "TENANT_ROLE_READ";
    public static final String PLATFORM_TENANT_MANAGE = "PLATFORM_TENANT_MANAGE";
    public static final String PLATFORM_TENANT_USER_READ = "PLATFORM_TENANT_USER_READ";
    public static final String PLATFORM_USER_READ = "PLATFORM_USER_READ";
    public static final String PLATFORM_USER_MANAGE = "PLATFORM_USER_MANAGE";

    public static final String CAN_READ_TENANT_USERS =
            "hasAnyAuthority('" + TENANT_USER_READ + "','" + TENANT_USER_MANAGE + "')";
    public static final String CAN_MANAGE_TENANT_USERS = "hasAuthority('" + TENANT_USER_MANAGE + "')";
    public static final String CAN_READ_TENANT_ROLES = "hasAuthority('" + TENANT_ROLE_READ + "')";
    public static final String CAN_MANAGE_TENANTS = "hasAuthority('" + PLATFORM_TENANT_MANAGE + "')";
    public static final String CAN_READ_PLATFORM_TENANT_USERS = "hasAuthority('" + PLATFORM_TENANT_USER_READ + "')";
    public static final String CAN_READ_PLATFORM_USERS =
            "hasAnyAuthority('" + PLATFORM_USER_READ + "','" + PLATFORM_USER_MANAGE + "')";
    public static final String CAN_MANAGE_PLATFORM_USERS = "hasAuthority('" + PLATFORM_USER_MANAGE + "')";

    private IdentityPermissions() {}
}
