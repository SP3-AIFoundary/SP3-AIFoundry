package com.sp3.foundry.platform.document;

/** Permission codes (seeded by V18) and the method-security expressions of the document APIs. */
public final class DocumentPermissions {

    public static final String TENANT_DOC_READ = "TENANT_DOC_READ";
    public static final String TENANT_DOC_MANAGE = "TENANT_DOC_MANAGE";

    public static final String CAN_READ_DOC = "hasAnyAuthority('" + TENANT_DOC_READ + "','" + TENANT_DOC_MANAGE + "')";
    public static final String CAN_MANAGE_DOC = "hasAuthority('" + TENANT_DOC_MANAGE + "')";

    private DocumentPermissions() {}
}
