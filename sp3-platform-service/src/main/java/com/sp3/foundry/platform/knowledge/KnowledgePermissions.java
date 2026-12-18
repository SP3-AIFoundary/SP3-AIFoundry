package com.sp3.foundry.platform.knowledge;

/** Permission codes (seeded by V15) and the method-security expressions of the knowledge-base APIs. */
public final class KnowledgePermissions {

    public static final String TENANT_KB_READ = "TENANT_KB_READ";
    public static final String TENANT_KB_MANAGE = "TENANT_KB_MANAGE";

    public static final String CAN_READ_KB = "hasAnyAuthority('" + TENANT_KB_READ + "','" + TENANT_KB_MANAGE + "')";
    public static final String CAN_MANAGE_KB = "hasAuthority('" + TENANT_KB_MANAGE + "')";

    private KnowledgePermissions() {}
}
