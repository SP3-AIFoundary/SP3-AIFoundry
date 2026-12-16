package com.sp3.foundry.platform.aimodel;

/** Permission codes (seeded by V12) and the method-security expressions of the model management APIs. */
public final class ModelPermissions {

    public static final String PLATFORM_MODEL_READ = "PLATFORM_MODEL_READ";
    public static final String PLATFORM_MODEL_MANAGE = "PLATFORM_MODEL_MANAGE";
    public static final String PLATFORM_TENANT_MODEL_MANAGE = "PLATFORM_TENANT_MODEL_MANAGE";
    public static final String TENANT_MODEL_READ = "TENANT_MODEL_READ";

    public static final String CAN_READ_MODELS =
            "hasAnyAuthority('" + PLATFORM_MODEL_READ + "','" + PLATFORM_MODEL_MANAGE + "')";
    public static final String CAN_MANAGE_MODELS = "hasAuthority('" + PLATFORM_MODEL_MANAGE + "')";
    public static final String CAN_MANAGE_TENANT_MODELS = "hasAuthority('" + PLATFORM_TENANT_MODEL_MANAGE + "')";
    public static final String CAN_READ_OWN_TENANT_MODELS = "hasAuthority('" + TENANT_MODEL_READ + "')";

    private ModelPermissions() {}
}
