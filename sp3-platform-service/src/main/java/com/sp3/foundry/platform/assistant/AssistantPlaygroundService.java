package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.assistant.AssistantDtos.PlaygroundRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.PlaygroundResponse;
import com.sp3.foundry.platform.assistant.AssistantRepository.AssistantRow;
import com.sp3.foundry.platform.assistant.AssistantRepository.KbLink;
import com.sp3.foundry.platform.assistant.AssistantRepository.VersionRow;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.SearchResponse;
import com.sp3.foundry.platform.retrieval.RetrievalService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The assistant playground (EPIC-08, decision H-10): a retrieval preview with the settings of one version. It runs the real
 * permission-aware retrieval of EPIC-07 as the caller, with the version's knowledge bases and retrieval limit, and judges
 * "sufficient evidence" with the version's minimum similarity. No chat model is called (that arrives with EPIC-09), so nothing is
 * generated and no instructions are used. Managers who are not allowed to read a document do not see it here either.
 *
 * <p>The question is sent to the embedding provider like any retrieval question (decision F-12) and is never logged or audited:
 * the audit entry holds the version, counts and the verdict only.
 */
@Service
public class AssistantPlaygroundService {

    private final AssistantRepository repository;
    private final RetrievalService retrieval;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    AssistantPlaygroundService(AssistantRepository repository, RetrievalService retrieval, RlsContext rls, AuditRecorder audit,
                               PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.retrieval = retrieval;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    /** What the playground runs against. */
    private record Target(AssistantRow assistant, VersionRow version, List<UUID> knowledgeBases) {}

    public PlaygroundResponse search(UUID caller, UUID tenant, UUID id, PlaygroundRequest request) {
        if (request == null) {
            throw ApiException.validation("body", "A request body is required.");
        }
        String source = request.source() == null || request.source().isBlank() ? null : request.source().trim();
        if (source != null && !"DRAFT".equals(source) && !"PUBLISHED".equals(source)) {
            throw ApiException.validation("source", "Must be DRAFT or PUBLISHED.");
        }
        Target target = readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            String tenantStatus = repository.tenantStatus(tenant)
                    .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action."));
            if ("CLOSED".equals(tenantStatus)) {
                throw ApiException.forbidden("TENANT_CLOSED", "This tenant is closed.");
            }
            AssistantRow assistant = repository.find(tenant, id).orElseThrow(AssistantService::notFound);
            if ("ARCHIVED".equals(assistant.status())) {
                throw ApiException.conflict("ASSISTANT_ARCHIVED", "An archived assistant cannot be tried. Restore it first.");
            }
            VersionRow draft = repository.draft(tenant, id).orElse(null);
            VersionRow published = assistant.currentVersionId() == null ? null
                    : repository.version(tenant, assistant.currentVersionId()).orElse(null);
            VersionRow version;
            if ("DRAFT".equals(source)) {
                version = draft;
                if (version == null) {
                    throw ApiException.conflict("ASSISTANT_NO_DRAFT", "This assistant has no draft. Make a change first.");
                }
            } else if ("PUBLISHED".equals(source)) {
                version = published;
                if (version == null) {
                    throw ApiException.conflict("ASSISTANT_NOT_PUBLISHED", "This assistant has not been published yet.");
                }
            } else {
                version = draft != null ? draft : published;
            }
            if (version == null) {
                throw ApiException.conflict("ASSISTANT_NO_DRAFT", "This assistant has nothing to try yet.");
            }
            List<UUID> kbs = repository.knowledgeBases(tenant, List.of(version.versionId())).stream().map(KbLink::kbId).toList();
            if (kbs.isEmpty()) {
                throw ApiException.conflict("ASSISTANT_HAS_NO_KNOWLEDGE_BASES", "Choose at least one knowledge base first.");
            }
            return new Target(assistant, version, kbs);
        });
        // no transaction is open while the question is embedded
        SearchResponse found = retrieval.retrieve(caller, tenant, target.knowledgeBases(), request.query(), target.version().retrievalLimit(), id, true);
        Double minimum = target.version().minSimilarity() == null ? null : target.version().minSimilarity().doubleValue();
        boolean sufficient = found.sufficient() && (minimum == null || (found.bestScore() != null && found.bestScore() >= minimum));
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, caller, false);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("versionNumber", target.version().number());
            details.put("state", target.version().state());
            details.put("knowledgeBases", target.knowledgeBases().size());
            details.put("results", found.results().size());
            details.put("sufficient", sufficient);
            audit.record(new AuditEvent(tenant, caller, "ASSISTANT_PLAYGROUND_USED", "ASSISTANT", id.toString(), AuditOutcome.SUCCESS, details));
        });
        return new PlaygroundResponse(id, target.version().number(), target.version().state(), found.results(), found.bestScore(),
                sufficient, target.version().abstainMessage());
    }
}
