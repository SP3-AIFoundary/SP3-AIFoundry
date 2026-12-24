package com.sp3.foundry.platform.retrieval;

import com.sp3.foundry.platform.identity.admin.CallerContext;
import com.sp3.foundry.platform.knowledge.KnowledgePermissions;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.SearchRequest;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.SearchResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A test tool for knowledge-base managers (EPIC-07, decision G-07): ask a question and see which chunks would be found. The
 * document access rules apply to the caller exactly as to anybody else. The tenant is the one in the verified token.
 */
@RestController
@RequestMapping("/api/v1/retrieval")
@Tag(name = "Retrieval", description = "Find the chunks that answer a question, limited to what the caller may read (EPIC-07)")
@SecurityRequirement(name = "bearerAuth")
public class RetrievalController {

    private final RetrievalService service;
    private final CallerContext caller;

    public RetrievalController(RetrievalService service, CallerContext caller) {
        this.service = service;
        this.caller = caller;
    }

    @PostMapping("/search")
    @PreAuthorize(KnowledgePermissions.CAN_MANAGE_KB)
    @Operation(summary = "Search knowledge bases with a question",
            description = "Returns the nearest chunks the caller may read, best first, each with its source (document, version, page, section). "
                    + "All listed knowledge bases must exist in the tenant, be active and use the same embedding model. "
                    + "sufficient=false means that nothing readable was found (or the best score is below the configured minimum): do not answer from it. "
                    + "Errors: 400 VALIDATION_FAILED, 404 KB_NOT_FOUND, 409 KB_ARCHIVED, EMBEDDING_MODEL_REQUIRED, EMBEDDING_MODELS_DIFFER, EMBEDDING_NOT_CONFIGURED, "
                    + "503 EMBEDDING_UNAVAILABLE. The question is sent to the embedding provider and is never logged. The text of the chunks is untrusted document content.")
    public SearchResponse search(@RequestBody SearchRequest body) {
        return service.retrieve(caller.userId(), caller.requireTenantId(), body == null ? null : body.knowledgeBaseIds(),
                body == null ? null : body.query(), body == null ? null : body.limit());
    }
}
