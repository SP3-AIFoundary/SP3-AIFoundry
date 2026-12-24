package com.sp3.foundry.platform.assistant;

/** Permission codes (seeded by V25) and the method-security expressions of the assistant APIs. */
public final class AssistantPermissions {

    public static final String TENANT_ASSISTANT_MANAGE = "TENANT_ASSISTANT_MANAGE";
    public static final String TENANT_ASSISTANT_USE = "TENANT_ASSISTANT_USE";

    /** Configuring assistants (create, edit, publish, archive, restore, access, playground) needs the manage permission. */
    public static final String CAN_MANAGE = "hasAuthority('" + TENANT_ASSISTANT_MANAGE + "')";
    /** Listing the assistants one may use. Managers do not get this from managing: owners and admins hold both (H-01). */
    public static final String CAN_USE = "hasAuthority('" + TENANT_ASSISTANT_USE + "')";

    private AssistantPermissions() {}
}
