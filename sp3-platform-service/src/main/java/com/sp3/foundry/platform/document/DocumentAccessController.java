package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.document.DocumentAccessDtos.AccessRequest;
import com.sp3.foundry.platform.document.DocumentAccessDtos.AccessResponse;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Who may read a document (EPIC-07). The tenant is the one in the verified token; there is no tenant parameter. */
@RestController
@RequestMapping("/api/v1/documents/{id}/access")
@Tag(name = "Document access", description = "Open a document to the whole tenant or restrict it to users and departments (EPIC-07)")
@SecurityRequirement(name = "bearerAuth")
public class DocumentAccessController {

    private final DocumentAccessService service;
    private final CallerContext caller;

    public DocumentAccessController(DocumentAccessService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping
    @PreAuthorize(DocumentPermissions.CAN_MANAGE_DOC)
    @Operation(summary = "Who may read this document",
            description = "mode TENANT: everybody in the tenant who can read documents. mode RESTRICTED: only the listed users and the members of the listed departments. "
                    + "The ETag is the document version to send as If-Match when changing it. 404 DOCUMENT_NOT_FOUND for unknown ids and ids of other tenants alike.")
    public ResponseEntity<AccessResponse> get(@PathVariable UUID id) {
        return ok(service.get(caller.userId(), caller.requireTenantId(), id));
    }

    @PutMapping
    @PreAuthorize(DocumentPermissions.CAN_MANAGE_DOC)
    @Operation(summary = "Replace who may read this document",
            description = "The list is replaced as a whole. TENANT needs no principals; RESTRICTED needs 1..100 users and/or departments, "
                    + "each a member or existing department of this tenant (400 VALIDATION_FAILED otherwise). Takes effect at once. "
                    + "Requires the If-Match header with the ETag from the last read; 409 DOCUMENT_VERSION_CONFLICT if it is stale. "
                    + "Managing a document does not give you its text: owners and admins who are not on a restricted list do not see it in search.")
    public ResponseEntity<AccessResponse> put(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch, @RequestBody AccessRequest body) {
        long version = DocumentIfMatch.parse(ifMatch);
        return ok(service.replace(caller.userId(), caller.requireTenantId(), id, version, body));
    }

    private static ResponseEntity<AccessResponse> ok(AccessResponse body) {
        return ResponseEntity.ok().eTag(DocumentIfMatch.etag(body.version())).body(body);
    }
}
