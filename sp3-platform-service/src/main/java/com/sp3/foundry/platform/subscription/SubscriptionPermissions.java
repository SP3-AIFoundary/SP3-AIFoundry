package com.sp3.foundry.platform.subscription;

/** Permission codes (seeded by V29, decision U-13) and the method-security expressions of the plan, subscription and usage APIs. */
public final class SubscriptionPermissions {

    public static final String PLATFORM_PLAN_MANAGE = "PLATFORM_PLAN_MANAGE";
    public static final String PLATFORM_USAGE_READ = "PLATFORM_USAGE_READ";
    public static final String TENANT_SUBSCRIPTION_READ = "TENANT_SUBSCRIPTION_READ";
    public static final String TENANT_USAGE_READ = "TENANT_USAGE_READ";

    public static final String CAN_MANAGE_PLANS = "hasAuthority('" + PLATFORM_PLAN_MANAGE + "')";
    public static final String CAN_READ_PLATFORM_USAGE = "hasAuthority('" + PLATFORM_USAGE_READ + "')";
    public static final String CAN_READ_SUBSCRIPTION = "hasAuthority('" + TENANT_SUBSCRIPTION_READ + "')";
    public static final String CAN_READ_USAGE = "hasAuthority('" + TENANT_USAGE_READ + "')";

    private SubscriptionPermissions() {}
}
