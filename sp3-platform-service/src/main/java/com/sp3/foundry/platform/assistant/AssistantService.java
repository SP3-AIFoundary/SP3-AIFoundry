package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.assistant.AssistantDtos.AssistantDetail;
import com.sp3.foundry.platform.assistant.AssistantDtos.AssistantSummary;
import com.sp3.foundry.platform.assistant.AssistantDtos.AvailableAssistant;
import com.sp3.foundry.platform.assistant.AssistantDtos.Issue;
import com.sp3.foundry.platform.assistant.AssistantDtos.KnowledgeBaseRef;
import com.sp3.foundry.platform.assistant.AssistantDtos.ModelRef;
import com.sp3.foundry.platform.assistant.AssistantDtos.UpdateAssistantRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.VersionResponse;
import com.sp3.foundry.platform.assistant.AssistantDtos.VersionSummary;
import com.sp3.foundry.platform.assistant.AssistantRepository.AssistantRow;
import com.sp3.foundry.platform.assistant.AssistantRepository.KbLink;
import com.sp3.foundry.platform.assistant.AssistantRepository.VersionRow;
import com.sp3.foundry.platform.assistant.AssistantRules.Basics;
import com.sp3.foundry.platform.assistant.AssistantRules.DraftInput;
import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.LimitKey;
import com.sp3.foundry.platform.subscription.QuotaService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Assistants of the caller's own tenant (EPIC-08, FR-AST-001..004). The tenant is always the verified token's tenant and is also
 * enforced by row-level security.
 *
 * <p>Rules (decisions H-02..H-14): an assistant has one editable DRAFT and immutable PUBLISHED / SUPERSEDED versions; editing a
 * published assistant creates the draft from the live version; publishing makes the draft live and supersedes the old live
 * version; a draft may be incomplete but cannot be published until instructions, a usable chat model and 1..10 usable knowledge
 * bases with one common embedding model are set; archiving is reversible and nothing is deleted; every change carries the
 * assistant version as If-Match. Audit entries hold ids, counts and the names of changed fields, never names, instructions or
 * messages.
 */
@Service
public class AssistantService {

    private static final int MAX_PAGE = 100_000;
    private static final Set<String> STATUS_FILTER = Set.of("OPEN", "DRAFT", "PUBLISHED", "ARCHIVED", "ALL");
    private static final Logger log = LoggerFactory.getLogger(AssistantService.class);

    private final AssistantRepository repository;
    private final AssistantProperties properties;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final QuotaService quota;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    AssistantService(AssistantRepository repository, AssistantProperties properties, RlsContext rls, AuditRecorder audit,
                     QuotaService quota, PlatformTransactionManager transactionManager) {
        this.quota = quota;
        this.repository = repository;
        this.properties = properties;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public PageResponse<AssistantSummary> list(UUID caller, UUID tenant, String status, String q, int page, int size) {
        checkPaging(page, size);
        String statusFilter = statusFilter(status);
        String pattern = searchPattern(q);
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            List<AssistantRow> rows = repository.list(tenant, statusFilter, pattern, size, page * size);
            long total = repository.count(tenant, statusFilter, pattern);
            int pages = (int) Math.ceil(total / (double) size);
            return new PageResponse<>(summaries(tenant, rows), page, size, total, pages);
        });
    }

    public AssistantDetail get(UUID caller, UUID tenant, UUID id) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            return detail(tenant, repository.find(tenant, id).orElseThrow(AssistantService::notFound));
        });
    }

    public List<VersionSummary> versions(UUID caller, UUID tenant, UUID id) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            repository.find(tenant, id).orElseThrow(AssistantService::notFound);
            return repository.versions(tenant, id).stream()
                    .map(v -> new VersionSummary(v.versionId(), v.number(), v.state(), v.createdAt(), v.publishedAt())).toList();
        });
    }

    public VersionResponse versionDetail(UUID caller, UUID tenant, UUID id, int number) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            repository.find(tenant, id).orElseThrow(AssistantService::notFound);
            VersionRow row = repository.versionByNumber(tenant, id, number).orElseThrow(AssistantService::versionNotFound);
            return view(row, repository.knowledgeBases(tenant, List.of(row.versionId())));
        });
    }

    /** The assistants the caller may use now (decision H-13). Needs TENANT_ASSISTANT_USE (checked by the controller). */
    public List<AvailableAssistant> available(UUID caller, UUID tenant) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            List<AssistantRow> rows = repository.usable(tenant, caller);
            Set<UUID> attention = needingAttention(tenant, rows);
            return rows.stream().map(r -> new AvailableAssistant(r.id(), r.name(), r.description(), !attention.contains(r.id()))).toList();
        });
    }

    // ---- changes -------------------------------------------------------------------------------------------------

    public AssistantDetail create(UUID caller, UUID tenant, String rawName, String rawDescription) {
        Basics basics = AssistantRules.basics(rawName, rawDescription);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                quota.requireWithin(tenant, LimitKey.MAX_ASSISTANTS, repository.countOpen(tenant), 1, "ASSISTANT_LIMIT_REACHED",
                        "Your tenant already has the most assistants its plan allows. Archive one first or ask for a larger plan.");
                UUID id = repository.insert(tenant, basics.name(), basics.description(), caller);
                repository.insertEmptyDraft(tenant, id, 1, caller);
                record(tenant, caller, "ASSISTANT_CREATED", id, Map.of());
                return detail(tenant, repository.find(tenant, id).orElseThrow());
            });
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
    }

    public AssistantDetail update(UUID caller, UUID tenant, UUID id, long version, UpdateAssistantRequest request) {
        DraftInput input = AssistantRules.draft(request);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                AssistantRow current = lock(tenant, id, version);
                requireNotArchived(current);
                UUID modelConfig = null;
                if (input.modelId() != null) {
                    modelConfig = repository.usableChatConfig(tenant, input.modelId()).orElseThrow(() -> ApiException.validation("modelId",
                            "This model is not enabled for chat in your tenant."));
                }
                if (repository.countActiveKnowledgeBases(tenant, input.knowledgeBaseIds()) != input.knowledgeBaseIds().size()) {
                    throw ApiException.validation("knowledgeBaseIds", "Every knowledge base must be an active knowledge base of your tenant.");
                }
                VersionRow draft = repository.draft(tenant, id).orElse(null);
                VersionRow base = draft != null ? draft : current.currentVersionId() == null ? null
                        : repository.version(tenant, current.currentVersionId()).orElseThrow();
                List<UUID> baseKbs = base == null ? List.of() : repository.knowledgeBases(tenant, List.of(base.versionId())).stream()
                        .map(KbLink::kbId).toList();
                List<String> changed = changes(current, base, baseKbs, input, modelConfig);
                if (changed.isEmpty()) {
                    return detail(tenant, current);
                }
                boolean draftCreated = draft == null;
                if (draft == null) {
                    draft = repository.version(tenant, base != null
                            ? repository.insertDraftCopy(tenant, id, repository.nextVersionNumber(tenant, id), base.versionId(), caller)
                            : repository.insertEmptyDraft(tenant, id, repository.nextVersionNumber(tenant, id), caller)).orElseThrow();
                }
                repository.updateDraft(tenant, draft.versionId(), input.instructions(), modelConfig, input.maxOutputTokens(),
                        input.temperature(), input.retrievalLimit(), input.minSimilarity(), input.abstainMessage(), caller);
                repository.replaceKnowledgeBases(tenant, draft.versionId(), input.knowledgeBaseIds());
                if (changed.contains("name") || changed.contains("description")) {
                    repository.updateDetails(tenant, id, input.name(), input.description(), caller);
                } else {
                    repository.touch(tenant, id, caller);
                }
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("changed", changed);
                details.put("draftCreated", draftCreated);
                record(tenant, caller, "ASSISTANT_UPDATED", id, details);
                return detail(tenant, repository.find(tenant, id).orElseThrow());
            });
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
    }

    public AssistantDetail publish(UUID caller, UUID tenant, UUID id, long version) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            AssistantRow current = lock(tenant, id, version);
            requireNotArchived(current);
            VersionRow draft = repository.draft(tenant, id).orElseThrow(() -> ApiException.conflict("ASSISTANT_NO_DRAFT",
                    "There is nothing to publish: make a change first."));
            List<KbLink> kbs = repository.knowledgeBases(tenant, List.of(draft.versionId()));
            List<Issue> issues = AssistantReadiness.check(draft, kbs);
            if (!issues.isEmpty()) {
                throw ApiException.conflict("ASSISTANT_NOT_READY", "The assistant cannot be published yet.",
                        issues.stream().map(i -> new FieldIssue(i.field(), i.message())).toList());
            }
            if (current.currentVersionId() != null) {
                repository.supersede(tenant, current.currentVersionId());
            }
            repository.publish(tenant, draft.versionId(), caller);
            repository.setCurrentVersion(tenant, id, draft.versionId(), caller);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("versionNumber", draft.number());
            details.put("knowledgeBases", kbs.size());
            details.put("accessMode", current.accessMode());
            record(tenant, caller, "ASSISTANT_PUBLISHED", id, details);
            return detail(tenant, repository.find(tenant, id).orElseThrow());
        });
    }

    public AssistantDetail archive(UUID caller, UUID tenant, UUID id, long version) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            AssistantRow current = lock(tenant, id, version);
            if ("ARCHIVED".equals(current.status())) {
                throw ApiException.conflict("ASSISTANT_ALREADY_ARCHIVED", "This assistant is already archived.");
            }
            repository.archive(tenant, id, current.status(), caller);
            record(tenant, caller, "ASSISTANT_ARCHIVED", id, Map.of("previousStatus", current.status()));
            return detail(tenant, repository.find(tenant, id).orElseThrow());
        });
    }

    public AssistantDetail restore(UUID caller, UUID tenant, UUID id, long version) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            AssistantRow current = lock(tenant, id, version);
            if (!"ARCHIVED".equals(current.status())) {
                throw ApiException.conflict("ASSISTANT_NOT_ARCHIVED", "This assistant is not archived.");
            }
            quota.requireWithin(tenant, LimitKey.MAX_ASSISTANTS, repository.countOpen(tenant), 1, "ASSISTANT_LIMIT_REACHED",
                    "Your tenant already has the most assistants its plan allows. Archive one first or ask for a larger plan.");
            repository.restore(tenant, id, current.statusBeforeArchive(), caller);
            record(tenant, caller, "ASSISTANT_RESTORED", id, Map.of("status", current.statusBeforeArchive()));
            return detail(tenant, repository.find(tenant, id).orElseThrow());
        });
    }

    /** Replaces the draft with a copy of an earlier version (decision H-02). Any existing draft is discarded. */
    public AssistantDetail copyToDraft(UUID caller, UUID tenant, UUID id, long version, int number) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            AssistantRow current = lock(tenant, id, version);
            requireNotArchived(current);
            VersionRow source = repository.versionByNumber(tenant, id, number).orElseThrow(AssistantService::versionNotFound);
            if ("DRAFT".equals(source.state())) {
                throw ApiException.conflict("ASSISTANT_VERSION_IS_DRAFT", "This version is the draft already.");
            }
            repository.deleteDraft(tenant, id);
            repository.insertDraftCopy(tenant, id, repository.nextVersionNumber(tenant, id), source.versionId(), caller);
            repository.touch(tenant, id, caller);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("changed", List.of("draft"));
            details.put("copiedFromVersion", number);
            record(tenant, caller, "ASSISTANT_UPDATED", id, details);
            return detail(tenant, repository.find(tenant, id).orElseThrow());
        });
    }

    // ---- building responses ---------------------------------------------------------------------------------------

    /** The names of the fields a request changes, compared with the draft (or else the live version, or else nothing). */
    private static List<String> changes(AssistantRow assistant, VersionRow base, List<UUID> baseKbs, DraftInput in, UUID modelConfig) {
        List<String> changed = new ArrayList<>();
        if (!in.name().equals(assistant.name())) {
            changed.add("name");
        }
        if (!Objects.equals(in.description(), assistant.description())) {
            changed.add("description");
        }
        String instructions = base == null ? "" : base.instructions();
        if (!in.instructions().equals(instructions)) {
            changed.add("instructions");
        }
        if (!Objects.equals(modelConfig, base == null ? null : base.modelConfigId())) {
            changed.add("model");
        }
        if (!Objects.equals(in.maxOutputTokens(), base == null ? null : base.maxOutputTokens())) {
            changed.add("maxOutputTokens");
        }
        if (!sameNumber(in.temperature(), base == null ? null : base.temperature())) {
            changed.add("temperature");
        }
        if (in.retrievalLimit() != (base == null ? AssistantRules.DEFAULT_RETRIEVAL_LIMIT : base.retrievalLimit())) {
            changed.add("retrievalLimit");
        }
        if (!sameNumber(in.minSimilarity(), base == null ? null : base.minSimilarity())) {
            changed.add("minSimilarity");
        }
        if (!Objects.equals(in.abstainMessage(), base == null ? null : base.abstainMessage())) {
            changed.add("abstainMessage");
        }
        if (!new HashSet<>(in.knowledgeBaseIds()).equals(new HashSet<>(baseKbs))) {
            changed.add("knowledgeBases");
        }
        return changed;
    }

    private static boolean sameNumber(java.math.BigDecimal a, java.math.BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private AssistantDetail detail(UUID tenant, AssistantRow row) {
        VersionRow published = row.currentVersionId() == null ? null : repository.version(tenant, row.currentVersionId()).orElse(null);
        VersionRow draft = repository.draft(tenant, row.id()).orElse(null);
        List<UUID> ids = new ArrayList<>();
        if (published != null) {
            ids.add(published.versionId());
        }
        if (draft != null) {
            ids.add(draft.versionId());
        }
        List<KbLink> links = repository.knowledgeBases(tenant, ids);
        List<KbLink> publishedKbs = published == null ? List.of() : links.stream().filter(l -> l.versionId().equals(published.versionId())).toList();
        List<KbLink> draftKbs = draft == null ? List.of() : links.stream().filter(l -> l.versionId().equals(draft.versionId())).toList();
        List<Issue> publishedIssues = published == null || "ARCHIVED".equals(row.status()) ? List.of()
                : AssistantReadiness.check(published, publishedKbs);
        List<Issue> draftIssues = draft == null ? List.of() : AssistantReadiness.check(draft, draftKbs);
        AssistantSummary summary = summary(row, published, draft != null, !publishedIssues.isEmpty());
        return new AssistantDetail(summary, published == null ? null : view(published, publishedKbs),
                draft == null ? null : view(draft, draftKbs), draftIssues, publishedIssues);
    }

    private List<AssistantSummary> summaries(UUID tenant, List<AssistantRow> rows) {
        Set<UUID> drafts = new HashSet<>(repository.withDraft(tenant, rows.stream().map(AssistantRow::id).toList()));
        Map<UUID, VersionRow> current = repository.currentVersions(tenant,
                rows.stream().map(AssistantRow::currentVersionId).filter(Objects::nonNull).toList())
                .stream().collect(Collectors.toMap(VersionRow::versionId, v -> v));
        Set<UUID> attention = needingAttention(tenant, rows);
        return rows.stream().map(r -> summary(r, r.currentVersionId() == null ? null : current.get(r.currentVersionId()),
                drafts.contains(r.id()), attention.contains(r.id()))).toList();
    }

    /** The assistants (not archived) whose live version has at least one issue. */
    private Set<UUID> needingAttention(UUID tenant, List<AssistantRow> rows) {
        List<AssistantRow> live = rows.stream().filter(r -> r.currentVersionId() != null && !"ARCHIVED".equals(r.status())).toList();
        if (live.isEmpty()) {
            return Set.of();
        }
        List<UUID> versionIds = live.stream().map(AssistantRow::currentVersionId).toList();
        Map<UUID, VersionRow> versions = repository.currentVersions(tenant, versionIds).stream()
                .collect(Collectors.toMap(VersionRow::versionId, v -> v));
        Map<UUID, List<KbLink>> kbs = repository.knowledgeBases(tenant, versionIds).stream().collect(Collectors.groupingBy(KbLink::versionId));
        Set<UUID> result = new HashSet<>();
        for (AssistantRow r : live) {
            VersionRow v = versions.get(r.currentVersionId());
            if (v == null || !AssistantReadiness.check(v, kbs.getOrDefault(v.versionId(), List.of())).isEmpty()) {
                result.add(r.id());
            }
        }
        return result;
    }

    private static AssistantSummary summary(AssistantRow r, VersionRow published, boolean hasDraft, boolean needsAttention) {
        return new AssistantSummary(r.id(), r.name(), r.description(), r.status(), r.accessMode(),
                published == null ? null : published.number(), hasDraft, needsAttention, r.createdAt(), r.updatedAt(), r.archivedAt(),
                r.version());
    }

    static VersionResponse view(VersionRow v, List<KbLink> kbs) {
        ModelRef model = v.modelId() == null ? null : new ModelRef(v.modelId(), v.modelName(), v.providerCode(), v.chatUsable());
        return new VersionResponse(v.versionId(), v.number(), v.state(), v.instructions(), model, v.maxOutputTokens(),
                v.temperature() == null ? null : v.temperature().doubleValue(), v.retrievalLimit(),
                v.minSimilarity() == null ? null : v.minSimilarity().doubleValue(), v.abstainMessage(),
                kbs.stream().filter(k -> k.versionId().equals(v.versionId()))
                        .map(k -> new KnowledgeBaseRef(k.kbId(), k.name(), k.status())).toList(),
                v.createdAt(), v.updatedAt(), v.publishedAt());
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** Locks the row, so two concurrent changes cannot both pass the version check. */
    private AssistantRow lock(UUID tenant, UUID id, long version) {
        AssistantRow row = repository.findForUpdate(tenant, id).orElseThrow(AssistantService::notFound);
        if (row.version() != version) {
            throw ApiException.conflict("ASSISTANT_VERSION_CONFLICT", "The assistant was changed by someone else. Reload it and try again.");
        }
        return row;
    }

    private static void requireNotArchived(AssistantRow row) {
        if ("ARCHIVED".equals(row.status())) {
            throw ApiException.conflict("ASSISTANT_ARCHIVED", "An archived assistant cannot be changed. Restore it first.");
        }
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
            throw ApiException.conflict("TENANT_NOT_ACTIVE", "Assistants can only be changed while the tenant is active.");
        }
    }

    private void record(UUID tenant, UUID actor, String action, UUID id, Map<String, Object> details) {
        audit.record(new AuditEvent(tenant, actor, action, "ASSISTANT", id.toString(), AuditOutcome.SUCCESS, details));
        log.info("{} actor={} resource={}", action, actor, id);
    }

    static ApiException notFound() {
        return ApiException.notFound("ASSISTANT_NOT_FOUND", "The assistant was not found.");
    }

    private static ApiException versionNotFound() {
        return ApiException.notFound("ASSISTANT_VERSION_NOT_FOUND", "The version was not found.");
    }

    private static ApiException nameConflict() {
        return ApiException.conflict("ASSISTANT_NAME_CONFLICT",
                "An assistant with this name already exists. Names are not case-sensitive and archived assistants keep theirs.");
    }

    private static void checkPaging(int page, int size) {
        if (page < 0 || page > MAX_PAGE) {
            throw ApiException.validation("page", "Must be between 0 and " + MAX_PAGE + ".");
        }
        if (size < 1 || size > 100) {
            throw ApiException.validation("size", "Must be between 1 and 100.");
        }
    }

    /** OPEN (draft and published, the default), DRAFT, PUBLISHED, ARCHIVED, or ALL (returned as no filter). */
    static String statusFilter(String status) {
        if (status == null || status.isBlank()) {
            return "OPEN";
        }
        if (!STATUS_FILTER.contains(status)) {
            throw ApiException.validation("status", "Must be one of OPEN, DRAFT, PUBLISHED, ARCHIVED, ALL.");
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
