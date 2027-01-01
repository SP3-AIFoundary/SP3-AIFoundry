package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.api.ApiError;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.document.DocumentDtos.DocumentDetailResponse;
import com.sp3.foundry.platform.document.DocumentDtos.DocumentResponse;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import com.sp3.foundry.platform.governance.GovernancePermissions;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Documents of the caller's own tenant (EPIC-05). There is no tenant parameter: the tenant is the one in the verified
 * token. Responses never contain storage keys, paths or file content; originals cannot be downloaded (decision E-14).
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Documents", description = "Upload documents into knowledge bases and follow their processing (EPIC-05)")
@SecurityRequirement(name = "bearerAuth")
public class DocumentController {

    private static final String IF_MATCH_NOTE = " Requires the If-Match header with the ETag from the last read; 409 DOCUMENT_VERSION_CONFLICT if it is stale.";

    private final DocumentService service;
    private final CallerContext caller;

    public DocumentController(DocumentService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping("/knowledge-bases/{kbId}/documents")
    @PreAuthorize(DocumentPermissions.CAN_READ_DOC)
    @Operation(summary = "List the documents of a knowledge base",
            description = "Filters: status (ACTIVE by default, ARCHIVED or ALL) and q (file name contains, not case-sensitive). Sorted by file name. Page size 1..100. "
                    + "Documents restricted to other people are not listed (people with TENANT_DOC_MANAGE see all).")
    public PageResponse<DocumentResponse> list(@PathVariable UUID kbId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(caller.userId(), caller.requireTenantId(), kbId, status, q, page, size, canManage());
    }

    @PostMapping(value = "/knowledge-bases/{kbId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(DocumentPermissions.CAN_MANAGE_DOC)
    @Operation(summary = "Upload a document",
            description = "Multipart form with one part named 'file'. PDF, DOCX, TXT and Markdown up to the configured size (25 MB by default); "
                    + "the type is decided from the file content. The document is queued for processing: poll it until processingStatus is READY or FAILED.")
    @ApiResponse(responseCode = "409", description = "DOCUMENT_NAME_CONFLICT, DOCUMENT_DUPLICATE, DOCUMENT_QUOTA_EXCEEDED, KB_ARCHIVED or TENANT_NOT_ACTIVE",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "413", description = "FILE_TOO_LARGE", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<DocumentResponse> upload(@PathVariable UUID kbId, @RequestPart("file") MultipartFile file) {
        DocumentResponse body = service.upload(caller.userId(), caller.requireTenantId(), kbId, file);
        return ResponseEntity.created(URI.create("/api/v1/documents/" + body.documentId()))
                .eTag(DocumentIfMatch.etag(body.version())).body(body);
    }

    @GetMapping("/documents/{id}")
    @PreAuthorize(DocumentPermissions.CAN_READ_DOC)
    @Operation(summary = "Get one document with its versions and processing history",
            description = "404 DOCUMENT_NOT_FOUND for unknown ids, ids of other tenants and documents restricted to other people alike. The ETag is the version to send as If-Match on archive and restore.")
    public ResponseEntity<DocumentDetailResponse> get(@PathVariable UUID id) {
        DocumentDetailResponse body = service.get(caller.userId(), caller.requireTenantId(), id, canManage());
        return ResponseEntity.ok().eTag(DocumentIfMatch.etag(body.document().version())).body(body);
    }

    @PostMapping(value = "/documents/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(DocumentPermissions.CAN_MANAGE_DOC)
    @Operation(summary = "Upload a new version of a document",
            description = "Same rules as an upload. The new version becomes the current one and is queued for processing; older versions are kept.")
    public ResponseEntity<DocumentResponse> addVersion(@PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ok(service.addVersion(caller.userId(), caller.requireTenantId(), id, file));
    }

    @PostMapping("/documents/{id}/retry")
    @PreAuthorize(DocumentPermissions.CAN_MANAGE_DOC)
    @Operation(summary = "Retry processing of a failed document",
            description = "409 DOCUMENT_NOT_RETRYABLE unless the current version failed and no job is open.")
    public ResponseEntity<DocumentResponse> retry(@PathVariable UUID id) {
        return ok(service.retry(caller.userId(), caller.requireTenantId(), id));
    }

    @PostMapping("/documents/{id}/archive")
    @PreAuthorize(DocumentPermissions.CAN_MANAGE_DOC)
    @Operation(summary = "Archive a document", description = "Reversible; nothing is deleted. 409 DOCUMENT_ALREADY_ARCHIVED if it is archived." + IF_MATCH_NOTE)
    public ResponseEntity<DocumentResponse> archive(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.archive(caller.userId(), caller.requireTenantId(), id, DocumentIfMatch.parse(ifMatch)));
    }

    @PostMapping("/documents/{id}/restore")
    @PreAuthorize(DocumentPermissions.CAN_MANAGE_DOC)
    @Operation(summary = "Restore an archived document", description = "409 DOCUMENT_NOT_ARCHIVED if it is not archived." + IF_MATCH_NOTE)
    public ResponseEntity<DocumentResponse> restore(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.restore(caller.userId(), caller.requireTenantId(), id, DocumentIfMatch.parse(ifMatch)));
    }

    @DeleteMapping("/documents/{id}")
    @PreAuthorize(GovernancePermissions.CAN_MANAGE_GOVERNANCE)
    @Operation(summary = "Permanently delete an archived document",
            description = "Needs TENANT_GOVERNANCE_MANAGE (tenant owner). Only an ARCHIVED document can be deleted (409 DOCUMENT_NOT_ARCHIVED); refused while a legal hold is active "
                    + "(409 LEGAL_HOLD_ACTIVE). Chunks, vectors and stored files are removed; a tombstone row stays for history. Cannot be undone. 204 on success." + IF_MATCH_NOTE)
    public ResponseEntity<Void> deletePermanently(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        service.deletePermanently(caller.userId(), caller.requireTenantId(), id, DocumentIfMatch.parse(ifMatch));
        return ResponseEntity.noContent().build();
    }

    /** People who manage documents see all of them; everybody else only what the document access rule lets them read (EPIC-07). */
    private boolean canManage() {
        return caller.hasAuthority(DocumentPermissions.TENANT_DOC_MANAGE);
    }

    private static ResponseEntity<DocumentResponse> ok(DocumentResponse body) {
        return ResponseEntity.ok().eTag(DocumentIfMatch.etag(body.version())).body(body);
    }
}
