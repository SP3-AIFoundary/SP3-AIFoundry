package com.sp3.foundry.platform.retrieval;

import com.sp3.foundry.platform.aimodel.EmbeddingModels;
import com.sp3.foundry.platform.aimodel.EmbeddingModels.EmbeddingTarget;
import com.sp3.foundry.platform.aimodel.gateway.EmbeddingRequest;
import com.sp3.foundry.platform.aimodel.gateway.EmbeddingResult;
import com.sp3.foundry.platform.aimodel.gateway.GatewayException;
import com.sp3.foundry.platform.aimodel.gateway.ModelGateway;
import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.document.ChunkSearchRepository;
import com.sp3.foundry.platform.document.ChunkSearchRepository.ScoredChunk;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.QuotaService;
import com.sp3.foundry.platform.usage.UsageEvent;
import com.sp3.foundry.platform.usage.UsageKind;
import com.sp3.foundry.platform.usage.UsageRecorder;
import com.sp3.foundry.platform.common.web.TraceContext;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.EvidenceChunk;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.SearchResponse;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.Source;
import com.sp3.foundry.platform.retrieval.RetrievalRepository.KnowledgeBaseInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Permission-aware retrieval (EPIC-07, FR-RAG-003/004/006/007). Given a user's question and the knowledge bases to search, it
 * returns the nearest chunks <b>that this user may read</b>, each with a source reference.
 *
 * <p>Order of work: validate the request → one short transaction that checks the tenant, the knowledge bases (all must exist in
 * this tenant, be ACTIVE and use the same embedding model) and resolves the model → embed the question through the gateway with
 * no transaction open → one short transaction that runs the search with the tenant, knowledge-base, document-status, current-version
 * and <b>document-access</b> filters inside the query, and writes the audit entry.
 *
 * <p>Fail closed: any problem resolving the model or the embedding is an error, never a search without the access filter; the
 * search cannot be called without a user. The question and the text of chunks are never logged or audited (the audit entry has
 * counts only). The question is sent to the embedding provider, like chunk text at indexing (decision F-12).
 *
 * <p>Other code (chat, EPIC-09) calls {@link #retrieve}; the HTTP endpoint is a test tool for knowledge-base managers.
 */
@Service
public class RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    private final RetrievalRepository repository;
    private final EmbeddingModels models;
    private final ModelGateway gateway;
    private final ChunkSearchRepository search;
    private final RetrievalProperties properties;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final QuotaService quota;
    private final UsageRecorder usage;
    private final TransactionTemplate tx;

    RetrievalService(RetrievalRepository repository, EmbeddingModels models, ModelGateway gateway, ChunkSearchRepository search,
                     RetrievalProperties properties, RlsContext rls, AuditRecorder audit, QuotaService quota, UsageRecorder usage,
                     PlatformTransactionManager transactionManager) {
        this.quota = quota;
        this.usage = usage;
        this.repository = repository;
        this.models = models;
        this.gateway = gateway;
        this.search = search;
        this.properties = properties;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** A validated request. */
    record Checked(List<UUID> knowledgeBases, String query, int limit) {}

    /** A question from the retrieval API: counted against the plan's limits like any model request (EPIC-10). */
    public SearchResponse retrieve(UUID caller, UUID tenant, List<UUID> knowledgeBaseIds, String query, Integer limit) {
        return retrieve(caller, tenant, knowledgeBaseIds, query, limit, null, true);
    }

    /**
     * {@code admit = false} is for the chat, which has already been admitted as one request (so one question counts once against the
     * rate limit). {@code assistantId} only labels the usage record.
     */
    public SearchResponse retrieve(UUID caller, UUID tenant, List<UUID> knowledgeBaseIds, String query, Integer limit, UUID assistantId,
                                   boolean admit) {
        Checked request = check(knowledgeBaseIds, query, limit);
        if (admit) {
            quota.admit(tenant, caller, assistantId, UsageKind.EMBEDDING_QUERY);
        }
        EmbeddingTarget target = tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return resolveModel(tenant, request.knowledgeBases());
        });
        float[] vector = embedQuestion(target, request.query(), tenant, caller, assistantId);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            List<ScoredChunk> hits = search.nearest(tenant, caller, request.knowledgeBases(), vector, request.limit(), target.modelCode());
            SearchResponse response = toResponse(hits);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("knowledgeBases", request.knowledgeBases().size());
            details.put("results", hits.size());
            details.put("sufficient", response.sufficient());
            audit.record(new AuditEvent(tenant, caller, "RETRIEVAL_PERFORMED", "TENANT", tenant.toString(), AuditOutcome.SUCCESS, details));
            return response;
        });
    }

    // ---- steps ---------------------------------------------------------------------------------------------------

    Checked check(List<UUID> knowledgeBaseIds, String query, Integer limit) {
        List<FieldIssue> issues = new ArrayList<>();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            issues.add(new FieldIssue("query", "A question is required."));
        } else if (q.length() > properties.maxQueryChars()) {
            issues.add(new FieldIssue("query", "The question can have at most " + properties.maxQueryChars() + " characters."));
        }
        Set<UUID> kbs = new LinkedHashSet<>();
        if (knowledgeBaseIds == null || knowledgeBaseIds.isEmpty()) {
            issues.add(new FieldIssue("knowledgeBaseIds", "At least one knowledge base is required."));
        } else if (knowledgeBaseIds.size() > properties.maxKnowledgeBases()) {
            issues.add(new FieldIssue("knowledgeBaseIds", "At most " + properties.maxKnowledgeBases() + " knowledge bases can be searched at once."));
        } else {
            for (UUID id : knowledgeBaseIds) {
                if (id == null || !kbs.add(id)) {
                    issues.add(new FieldIssue("knowledgeBaseIds", "Every knowledge base must be listed once."));
                    break;
                }
            }
        }
        int n = limit == null ? properties.defaultLimit() : limit;
        if (n < 1 || n > properties.maxLimit()) {
            issues.add(new FieldIssue("limit", "The limit must be between 1 and " + properties.maxLimit() + "."));
        }
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
        return new Checked(List.copyOf(kbs), q, n);
    }

    private EmbeddingTarget resolveModel(UUID tenant, List<UUID> kbIds) {
        String tenantStatus = repository.tenantStatus(tenant)
                .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action."));
        if ("CLOSED".equals(tenantStatus)) {
            throw ApiException.forbidden("TENANT_CLOSED", "This tenant is closed.");
        }
        List<KnowledgeBaseInfo> found = repository.knowledgeBases(tenant, kbIds);
        if (found.size() != kbIds.size()) {
            // unknown ids and ids of other tenants look the same
            throw ApiException.notFound("KB_NOT_FOUND", "A knowledge base was not found.");
        }
        if (found.stream().anyMatch(k -> !"ACTIVE".equals(k.status()))) {
            throw ApiException.conflict("KB_ARCHIVED", "An archived knowledge base cannot be searched. Restore it first.");
        }
        Set<UUID> configs = new LinkedHashSet<>();
        for (KnowledgeBaseInfo k : found) {
            if (k.embeddingConfigId() == null) {
                throw ApiException.conflict("EMBEDDING_MODEL_REQUIRED", "Choose an embedding model for every knowledge base first.");
            }
            configs.add(k.embeddingConfigId());
        }
        if (configs.size() != 1) {
            throw ApiException.conflict("EMBEDDING_MODELS_DIFFER",
                    "These knowledge bases use different embedding models and cannot be searched together.");
        }
        EmbeddingTarget target = models.target(tenant, configs.iterator().next())
                .orElseThrow(() -> notConfigured());
        if (target.dimensions() != EmbeddingModels.SUPPORTED_DIMENSIONS) {
            throw ApiException.conflict("EMBEDDING_DIMENSION_MISMATCH", "The embedding model of these knowledge bases cannot be used.");
        }
        return target;
    }

    private float[] embedQuestion(EmbeddingTarget target, String question, UUID tenant, UUID caller, UUID assistantId) {
        String provider = target.gatewayTarget().settings().providerCode();
        try {
            EmbeddingResult result = gateway.embed(target.gatewayTarget(),
                    new EmbeddingRequest(List.of(question), EmbeddingRequest.InputType.QUERY));
            usage.record(UsageEvent.success(tenant, caller, assistantId, UsageKind.EMBEDDING_QUERY, provider, target.modelCode(),
                    result.inputTokens() > 0 ? result.inputTokens() : null, null, result.latencyMs(), TraceContext.current()));
            if (result.vectors().size() != 1 || result.vectors().get(0).length != EmbeddingModels.SUPPORTED_DIMENSIONS) {
                log.warn("Retrieval: the embedding model returned an unexpected result shape");
                throw unavailable();
            }
            return result.vectors().get(0);
        } catch (GatewayException e) {
            log.warn("Retrieval: embedding the question failed: gateway error {}", e.code());
            usage.record(UsageEvent.failure(tenant, caller, assistantId, UsageKind.EMBEDDING_QUERY, provider, target.modelCode(), e.code().name(),
                    null, TraceContext.current()));
            switch (e.code()) {
                case AUTH_FAILED, SECRET_UNAVAILABLE, NO_ADAPTER -> throw notConfigured();
                default -> throw unavailable();
            }
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("Retrieval: unexpected error while embedding the question", e);
            throw unavailable();
        }
    }

    private SearchResponse toResponse(List<ScoredChunk> hits) {
        List<EvidenceChunk> items = new ArrayList<>(hits.size());
        int rank = 1;
        for (ScoredChunk h : hits) {
            items.add(new EvidenceChunk(rank++, h.similarity(), h.content(),
                    new Source(h.documentId(), h.fileName(), h.versionNumber(), h.pageNumber(), h.sectionPath(), h.chunkId(),
                            h.knowledgeBaseId())));
        }
        Double best = items.isEmpty() ? null : items.get(0).score();
        return new SearchResponse(items, best, sufficient(best, properties.minSimilarity()));
    }

    /** Evidence is sufficient when something readable was found and, if a minimum is configured, the best hit reaches it. */
    static boolean sufficient(Double bestScore, Double minSimilarity) {
        if (bestScore == null) {
            return false;
        }
        return minSimilarity == null || bestScore >= minSimilarity;
    }

    private static ApiException notConfigured() {
        return ApiException.conflict("EMBEDDING_NOT_CONFIGURED", "The embedding model of these knowledge bases is not available.");
    }

    private static ApiException unavailable() {
        return ApiException.serviceUnavailable("EMBEDDING_UNAVAILABLE", "The question could not be processed right now. Try again later.");
    }
}
