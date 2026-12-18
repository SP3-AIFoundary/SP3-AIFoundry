package com.sp3.foundry.platform.knowledge;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.knowledge.KnowledgeBaseRepository.Row;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.CreateKnowledgeBaseRequest;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.KnowledgeBaseResponse;
import com.sp3.foundry.platform.knowledge.KnowledgeDtos.UpdateKnowledgeBaseRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Knowledge bases of the caller's own tenant (EPIC-04, FR-KB-001/002). The tenant is always the verified token's
 * tenant and is also enforced by row-level security. Rules (decisions C-04..C-07, C-11): names are unique per tenant
 * ignoring case across active and archived bases; archived bases cannot be edited until restored; changes need an
 * ACTIVE tenant; reading is refused only for CLOSED tenants; every change carries the version as If-Match.
 * Audit entries never contain the name or description, only the resource id and which fields changed.
 */
@Service
public class KnowledgeBaseService {

    static final String ACTIVE = "ACTIVE";
    static final String ARCHIVED = "ARCHIVED";
    private static final Set<String> STATUS_FILTER = Set.of(ACTIVE, ARCHIVED, "ALL");
    private static final int MAX_PAGE = 100_000;
    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseService.class);

    private final KnowledgeBaseRepository repository;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public KnowledgeBaseService(KnowledgeBaseRepository repository, RlsContext rls, AuditRecorder audit,
                                PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public PageResponse<KnowledgeBaseResponse> list(UUID caller, UUID tenant, String status, String q, int page, int size) {
        checkPaging(page, size);
        String statusFilter = statusFilter(status);
        String pattern = searchPattern(q);
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            List<Row> rows = repository.list(tenant, statusFilter, pattern, size, page * size);
            long total = repository.count(tenant, statusFilter, pattern);
            int pages = (int) Math.ceil(total / (double) size);
            return new PageResponse<>(rows.stream().map(KnowledgeBaseService::toResponse).toList(), page, size, total, pages);
        });
    }

    public KnowledgeBaseResponse get(UUID caller, UUID tenant, UUID id) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            return toResponse(repository.find(tenant, id).orElseThrow(KnowledgeBaseService::notFound));
        });
    }

    // ---- changes -------------------------------------------------------------------------------------------------

    public KnowledgeBaseResponse create(UUID caller, UUID tenant, CreateKnowledgeBaseRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        String name = KnowledgeText.name(request == null ? null : request.name(), issues);
        String description = KnowledgeText.description(request == null ? null : request.description(), issues);
        failIf(issues);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                UUID id = repository.insert(tenant, name, description, caller);
                record(tenant, caller, "KB_CREATED", id, Map.of());
                return toResponse(repository.find(tenant, id).orElseThrow());
            });
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
    }

    public KnowledgeBaseResponse update(UUID caller, UUID tenant, UUID id, long version, UpdateKnowledgeBaseRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        String newName = request == null || request.name() == null ? null : KnowledgeText.name(request.name(), issues);
        boolean descriptionGiven = request != null && request.description() != null;
        String newDescription = descriptionGiven ? KnowledgeText.description(request.description(), issues) : null;
        failIf(issues);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                Row current = lock(tenant, id, version);
                if (ARCHIVED.equals(current.status())) {
                    throw ApiException.conflict("KB_ARCHIVED", "An archived knowledge base cannot be edited. Restore it first.");
                }
                String name = newName == null ? current.name() : newName;
                String description = descriptionGiven ? newDescription : current.description();
                List<String> changed = new ArrayList<>();
                if (!name.equals(current.name())) {
                    changed.add("name");
                }
                if (!java.util.Objects.equals(description, current.description())) {
                    changed.add("description");
                }
                if (!changed.isEmpty()) {
                    repository.update(tenant, id, name, description, caller);
                    record(tenant, caller, "KB_UPDATED", id, Map.of("changed", changed));
                }
                return toResponse(repository.find(tenant, id).orElseThrow());
            });
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
    }

    public KnowledgeBaseResponse archive(UUID caller, UUID tenant, UUID id, long version) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            Row current = lock(tenant, id, version);
            if (ARCHIVED.equals(current.status())) {
                throw ApiException.conflict("KB_ALREADY_ARCHIVED", "This knowledge base is already archived.");
            }
            repository.archive(tenant, id, caller);
            record(tenant, caller, "KB_ARCHIVED", id, Map.of());
            return toResponse(repository.find(tenant, id).orElseThrow());
        });
    }

    public KnowledgeBaseResponse restore(UUID caller, UUID tenant, UUID id, long version) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            Row current = lock(tenant, id, version);
            if (!ARCHIVED.equals(current.status())) {
                throw ApiException.conflict("KB_NOT_ARCHIVED", "This knowledge base is not archived.");
            }
            repository.restore(tenant, id, caller);
            record(tenant, caller, "KB_RESTORED", id, Map.of());
            return toResponse(repository.find(tenant, id).orElseThrow());
        });
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** Locks the row, so two concurrent changes cannot both pass the version check. */
    private Row lock(UUID tenant, UUID id, long version) {
        Row row = repository.findForUpdate(tenant, id).orElseThrow(KnowledgeBaseService::notFound);
        if (row.version() != version) {
            throw ApiException.conflict("KB_VERSION_CONFLICT", "The knowledge base was changed by someone else. Reload it and try again.");
        }
        return row;
    }

    private String tenantStatus(UUID tenant) {
        return repository.tenantStatus(tenant)
                .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action."));
    }

    private void requireReadable(UUID tenant) {
        if ("CLOSED".equals(tenantStatus(tenant))) {
            throw ApiException.forbidden("TENANT_CLOSED", "This tenant is closed.");
        }
    }

    private void requireWritable(UUID tenant) {
        if (!"ACTIVE".equals(tenantStatus(tenant))) {
            throw ApiException.conflict("TENANT_NOT_ACTIVE", "Knowledge bases can only be changed while the tenant is active.");
        }
    }

    private void record(UUID tenant, UUID actor, String action, UUID id, Map<String, Object> details) {
        audit.record(new AuditEvent(tenant, actor, action, "KNOWLEDGE_BASE", id.toString(), AuditOutcome.SUCCESS, details));
        log.info("{} actor={} resource={}", action, actor, id);
    }

    private static KnowledgeBaseResponse toResponse(Row r) {
        return new KnowledgeBaseResponse(r.id(), r.name(), r.description(), r.status(), r.createdAt(), r.updatedAt(),
                r.archivedAt(), r.version());
    }

    private static ApiException notFound() {
        return ApiException.notFound("KB_NOT_FOUND", "The knowledge base was not found.");
    }

    private static ApiException nameConflict() {
        return ApiException.conflict("KB_NAME_CONFLICT", "A knowledge base with this name already exists. Names are not case-sensitive and archived bases keep theirs.");
    }

    private static void failIf(List<FieldIssue> issues) {
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
    }

    private static void checkPaging(int page, int size) {
        if (page < 0 || page > MAX_PAGE) {
            throw ApiException.validation("page", "Must be between 0 and " + MAX_PAGE + ".");
        }
        if (size < 1 || size > 100) {
            throw ApiException.validation("size", "Must be between 1 and 100.");
        }
    }

    /** ACTIVE (the default), ARCHIVED, or ALL (returned as no filter). */
    static String statusFilter(String status) {
        if (status == null || status.isBlank()) {
            return ACTIVE;
        }
        if (!STATUS_FILTER.contains(status)) {
            throw ApiException.validation("status", "Must be one of ACTIVE, ARCHIVED, ALL.");
        }
        return "ALL".equals(status) ? null : status;
    }

    /** Case-insensitive "contains" pattern with LIKE wildcards in the user's text escaped. */
    static String searchPattern(String q) {
        if (q == null || q.isBlank()) {
            return null;
        }
        String text = q.strip();
        if (text.length() > 100) {
            throw ApiException.validation("q", "Must be at most 100 characters.");
        }
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
