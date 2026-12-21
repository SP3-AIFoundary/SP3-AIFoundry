package com.sp3.foundry.platform.knowledge;

import com.sp3.foundry.platform.common.api.ApiError;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.CreateKnowledgeBaseRequest;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.EmbeddingStatusResponse;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.KnowledgeBaseResponse;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.ReindexRequest;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.SetEmbeddingModelRequest;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.UpdateKnowledgeBaseRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Knowledge bases of the caller's own tenant (EPIC-04). There is deliberately no tenant parameter: the tenant is the
 * one in the verified token, so a caller cannot address another tenant by any request value.
 */
@RestController
@RequestMapping("/api/v1/knowledge-bases")
@Tag(name = "Knowledge bases", description = "Create, edit, archive and restore the knowledge bases of the signed-in user's tenant (EPIC-04)")
@SecurityRequirement(name = "bearerAuth")
public class KnowledgeBaseController {

    private static final String IF_MATCH_NOTE = " Requires the If-Match header with the ETag from the last read; 409 KB_VERSION_CONFLICT if it is stale.";

    private final KnowledgeBaseService service;
    private final CallerContext caller;

    public KnowledgeBaseController(KnowledgeBaseService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @GetMapping
    @PreAuthorize(KnowledgePermissions.CAN_READ_KB)
    @Operation(summary = "List the knowledge bases of the own tenant",
            description = "Filters: status (ACTIVE by default, ARCHIVED or ALL) and q (name contains, not case-sensitive). Sorted by name. Page size 1..100.")
    public PageResponse<KnowledgeBaseResponse> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(caller.userId(), caller.requireTenantId(), status, q, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(KnowledgePermissions.CAN_READ_KB)
    @Operation(summary = "Get one knowledge base",
            description = "404 KB_NOT_FOUND for unknown ids and for ids of other tenants alike. The ETag is the version to send as If-Match on changes.")
    public ResponseEntity<KnowledgeBaseResponse> get(@PathVariable UUID id) {
        return ok(service.get(caller.userId(), caller.requireTenantId(), id));
    }

    @PostMapping
    @PreAuthorize(KnowledgePermissions.CAN_MANAGE_KB)
    @Operation(summary = "Create a knowledge base",
            description = "Name 1..200 characters, description up to 2000. 409 KB_NAME_CONFLICT if the name is taken (ignoring case, archived bases included).")
    @ApiResponse(responseCode = "409", description = "Name taken or tenant not active", content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<KnowledgeBaseResponse> create(@RequestBody CreateKnowledgeBaseRequest request) {
        KnowledgeBaseResponse body = service.create(caller.userId(), caller.requireTenantId(), request);
        return ResponseEntity.created(URI.create("/api/v1/knowledge-bases/" + body.knowledgeBaseId()))
                .eTag(KnowledgeIfMatch.etag(body.version())).body(body);
    }

    @PatchMapping("/{id}")
    @PreAuthorize(KnowledgePermissions.CAN_MANAGE_KB)
    @Operation(summary = "Change the name or description",
            description = "Omitted fields are unchanged; an empty description clears it. 409 KB_ARCHIVED for archived bases." + IF_MATCH_NOTE)
    public ResponseEntity<KnowledgeBaseResponse> update(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody UpdateKnowledgeBaseRequest request) {
        return ok(service.update(caller.userId(), caller.requireTenantId(), id, KnowledgeIfMatch.parse(ifMatch), request));
    }

    @PostMapping("/{id}/archive")
    @PreAuthorize(KnowledgePermissions.CAN_MANAGE_KB)
    @Operation(summary = "Archive a knowledge base",
            description = "Reversible; nothing is deleted. 409 KB_ALREADY_ARCHIVED if it is already archived." + IF_MATCH_NOTE)
    public ResponseEntity<KnowledgeBaseResponse> archive(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.archive(caller.userId(), caller.requireTenantId(), id, KnowledgeIfMatch.parse(ifMatch)));
    }

    @PostMapping("/{id}/restore")
    @PreAuthorize(KnowledgePermissions.CAN_MANAGE_KB)
    @Operation(summary = "Restore an archived knowledge base",
            description = "409 KB_NOT_ARCHIVED if it is not archived." + IF_MATCH_NOTE)
    public ResponseEntity<KnowledgeBaseResponse> restore(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ok(service.restore(caller.userId(), caller.requireTenantId(), id, KnowledgeIfMatch.parse(ifMatch)));
    }

    @GetMapping("/{id}/embedding")
    @PreAuthorize(KnowledgePermissions.CAN_READ_KB)
    @Operation(summary = "Embedding model and indexing progress of a knowledge base",
            description = "Which embedding model the base uses (none until one is chosen) and how many documents are indexed, waiting, processing or failed. The ETag is the knowledge base version.")
    public ResponseEntity<EmbeddingStatusResponse> embedding(@PathVariable UUID id) {
        return okStatus(service.embeddingStatus(caller.userId(), caller.requireTenantId(), id));
    }

    @PutMapping("/{id}/embedding-model")
    @PreAuthorize(KnowledgePermissions.CAN_MANAGE_KB)
    @Operation(summary = "Choose the embedding model of a knowledge base",
            description = "modelId comes from GET /api/v1/models?purpose=EMBEDDING and must have 1024 dimensions. 409 EMBEDDING_MODEL_LOCKED when vectors from another model exist: use re-index. Documents that are READY are indexed in the background." + IF_MATCH_NOTE)
    public ResponseEntity<EmbeddingStatusResponse> setEmbeddingModel(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody SetEmbeddingModelRequest request) {
        return okStatus(service.setEmbeddingModel(caller.userId(), caller.requireTenantId(), id, KnowledgeIfMatch.parse(ifMatch),
                request == null ? null : request.modelId()));
    }

    @PostMapping("/{id}/reindex")
    @PreAuthorize(KnowledgePermissions.CAN_MANAGE_KB)
    @Operation(summary = "Re-index a knowledge base",
            description = "Deletes the vectors of the base and indexes its documents again, optionally with another model (modelId). 409 EMBEDDING_MODEL_REQUIRED when no model is chosen and none is given." + IF_MATCH_NOTE)
    public ResponseEntity<EmbeddingStatusResponse> reindex(@PathVariable UUID id,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody(required = false) ReindexRequest request) {
        return okStatus(service.reindex(caller.userId(), caller.requireTenantId(), id, KnowledgeIfMatch.parse(ifMatch),
                request == null ? null : request.modelId()));
    }

    private static ResponseEntity<EmbeddingStatusResponse> okStatus(EmbeddingStatusResponse body) {
        return ResponseEntity.ok().eTag(KnowledgeIfMatch.etag(body.version())).body(body);
    }

    private static ResponseEntity<KnowledgeBaseResponse> ok(KnowledgeBaseResponse body) {
        return ResponseEntity.ok().eTag(KnowledgeIfMatch.etag(body.version())).body(body);
    }
}
