package com.sp3.foundry.platform.document;

import java.util.List;
import java.util.UUID;

/** API shapes of the document access endpoints (EPIC-07). */
public final class DocumentAccessDtos {

    private DocumentAccessDtos() {}

    /** A user or department in a request. {@code type} is USER or DEPARTMENT. */
    public record PrincipalRef(String type, UUID id) {}

    /**
     * @param mode       TENANT (everybody in the tenant who can read documents) or RESTRICTED (only the listed principals)
     * @param principals must be empty or absent for TENANT, and 1..100 entries for RESTRICTED
     */
    public record AccessRequest(String mode, List<PrincipalRef> principals) {}

    /** A principal in a response, with a readable name ({@code email} only for users). */
    public record PrincipalResponse(String type, UUID id, String name, String email) {}

    public record AccessResponse(UUID documentId, String mode, List<PrincipalResponse> principals, long version) {}
}
