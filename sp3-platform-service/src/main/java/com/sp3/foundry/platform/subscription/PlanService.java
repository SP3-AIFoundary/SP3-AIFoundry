package com.sp3.foundry.platform.subscription;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.AssignRequest;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.PlanRequest;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.PlanResponse;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.PlanUpdateRequest;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.TenantSubscriptionResponse;
import com.sp3.foundry.platform.subscription.SubscriptionRepository.PlanRow;
import com.sp3.foundry.platform.subscription.SubscriptionRepository.SubRow;
import com.sp3.foundry.platform.tenant.Tenant;
import com.sp3.foundry.platform.tenant.TenantService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Plans and the plan of each tenant, for platform administrators (FR-SUB-001). Every method re-verifies the caller in the database
 * and writes inside a platform-scoped transaction (the database refuses these writes otherwise); every change carries the row's
 * version (If-Match). Audit entries hold ids, codes, limit names and old and new numbers, never anything else.
 */
@Service
public class PlanService {

    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,49}$");
    private static final Set<String> ASSIGNABLE = Set.of("TRIAL", "ACTIVE", "SUSPENDED");

    private final SubscriptionRepository repository;
    private final PlatformGuard guard;
    private final TenantService tenants;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;

    PlanService(SubscriptionRepository repository, PlatformGuard guard, TenantService tenants, RlsContext rls, AuditRecorder audit,
                PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.guard = guard;
        this.tenants = tenants;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ---- plans ---------------------------------------------------------------------------------------------------

    public List<PlanResponse> list(UUID caller, String status) {
        String filter = status == null || status.isBlank() || "ALL".equalsIgnoreCase(status) ? null : status.toUpperCase();
        if (filter != null && !Set.of("ACTIVE", "RETIRED").contains(filter)) {
            throw ApiException.validation("status", "Status must be ACTIVE, RETIRED or ALL.");
        }
        return tx.execute(s -> {
            platform(caller);
            return repository.plans(filter).stream().map(p -> toResponse(p, repository.subscribers(p.id()))).toList();
        });
    }

    public PlanResponse get(UUID caller, UUID id) {
        return tx.execute(s -> {
            platform(caller);
            PlanRow plan = repository.plan(id).orElseThrow(PlanService::planNotFound);
            return toResponse(plan, repository.subscribers(id));
        });
    }

    public PlanResponse create(UUID caller, PlanRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        String code = request == null || request.code() == null ? "" : request.code().strip();
        if (!CODE.matcher(code).matches()) {
            issues.add(new FieldIssue("code", "The code must be 2 to 50 characters: capital letters, digits and underscores, starting with a letter."));
        }
        String name = name(request == null ? null : request.name(), issues);
        String description = description(request == null ? null : request.description(), issues);
        Map<String, Object> limits = LimitRules.validate(request == null ? null : request.limits(), "limits", issues);
        failIf(issues);
        try {
            return tx.execute(s -> {
                platform(caller);
                UUID id = repository.insertPlan(code, name, description, LimitRules.toJson(limits), caller);
                audit.record(new AuditEvent(null, caller, "PLAN_CREATED", "PLAN", id.toString(), AuditOutcome.SUCCESS,
                        Map.of("code", code, "limits", limitsSummary(limits))));
                return toResponse(repository.plan(id).orElseThrow(), 0);
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("PLAN_CODE_EXISTS", "A plan with this code already exists.");
        }
    }

    public PlanResponse update(UUID caller, UUID id, long version, PlanUpdateRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        String newName = request == null || request.name() == null ? null : name(request.name(), issues);
        boolean descriptionGiven = request != null && request.description() != null;
        String newDescription = descriptionGiven ? description(request.description(), issues) : null;
        boolean limitsGiven = request != null && request.limits() != null;
        Map<String, Object> newLimits = limitsGiven ? LimitRules.validate(request.limits(), "limits", issues) : null;
        String newStatus = null;
        if (request != null && request.status() != null) {
            newStatus = request.status().strip().toUpperCase();
            if (!Set.of("ACTIVE", "RETIRED").contains(newStatus)) {
                issues.add(new FieldIssue("status", "Status must be ACTIVE or RETIRED."));
            }
        }
        failIf(issues);
        String statusWanted = newStatus;
        return tx.execute(s -> {
            platform(caller);
            PlanRow current = repository.planLocked(id).orElseThrow(PlanService::planNotFound);
            if (current.version() != version) {
                throw versionConflict();
            }
            String status = statusWanted == null ? current.status() : statusWanted;
            if ("RETIRED".equals(status) && !"RETIRED".equals(current.status())) {
                if ("DEFAULT".equals(current.code())) {
                    throw ApiException.conflict("DEFAULT_PLAN_PROTECTED", "The DEFAULT plan is the fallback of every tenant and cannot be retired.");
                }
                if (repository.subscribers(id) > 0) {
                    throw ApiException.conflict("PLAN_IN_USE", "Tenants are still on this plan. Move them to another plan first.");
                }
            }
            Map<String, Object> oldLimits = LimitRules.parse(current.limitsJson());
            Map<String, Object> limits = limitsGiven ? newLimits : oldLimits;
            String name = newName == null ? current.name() : newName;
            String description = descriptionGiven ? newDescription : current.description();
            if (!repository.updatePlan(id, version, name, description, LimitRules.toJson(limits), status, caller)) {
                throw versionConflict();
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("code", current.code());
            if (!name.equals(current.name())) {
                details.put("renamed", true);
            }
            if (limitsGiven) {
                details.put("limitChanges", limitDiff(oldLimits, limits));
            }
            if (!status.equals(current.status())) {
                details.put("status", current.status() + " -> " + status);
            }
            audit.record(new AuditEvent(null, caller, "RETIRED".equals(status) && !"RETIRED".equals(current.status()) ? "PLAN_RETIRED" : "PLAN_UPDATED",
                    "PLAN", id.toString(), AuditOutcome.SUCCESS, details));
            return toResponse(repository.plan(id).orElseThrow(), repository.subscribers(id));
        });
    }

    // ---- a tenant's subscription ---------------------------------------------------------------------------------

    public TenantSubscriptionResponse subscriptionOf(UUID caller, UUID tenantId) {
        return tx.execute(s -> {
            platform(caller);
            tenants.get(tenantId);
            return currentOrFallback(tenantId);
        });
    }

    /** Puts a tenant on a plan, or changes its plan, status or overrides. The version is required when a current subscription exists. */
    public TenantSubscriptionResponse assign(UUID caller, UUID tenantId, Long version, AssignRequest request) {
        List<FieldIssue> issues = new ArrayList<>();
        if (request == null || request.planId() == null) {
            issues.add(new FieldIssue("planId", "A plan is required."));
        }
        String status = request == null || request.status() == null ? "ACTIVE" : request.status().strip().toUpperCase();
        if (!ASSIGNABLE.contains(status)) {
            issues.add(new FieldIssue("status", "Status must be TRIAL, ACTIVE or SUSPENDED."));
        }
        Map<String, Object> overrides = LimitRules.validate(request == null ? null : request.limitOverrides(), "limitOverrides", issues);
        failIf(issues);
        return tx.execute(s -> {
            platform(caller);
            Tenant tenant = tenants.get(tenantId);
            if ("CLOSED".equals(tenant.getStatus().name())) {
                throw ApiException.conflict("TENANT_CLOSED", "A closed tenant cannot be given a plan.");
            }
            PlanRow plan = repository.plan(request.planId()).orElseThrow(() -> ApiException.validation("planId", "This plan does not exist."));
            Optional<SubRow> current = repository.currentSubscriptionLocked(tenantId);
            if (current.isPresent() && !current.get().planId().equals(plan.id()) && "RETIRED".equals(plan.status())) {
                throw ApiException.conflict("PLAN_RETIRED", "A retired plan cannot be given to a tenant.");
            }
            if (current.isEmpty() && "RETIRED".equals(plan.status())) {
                throw ApiException.conflict("PLAN_RETIRED", "A retired plan cannot be given to a tenant.");
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("plan", plan.code());
            details.put("status", status);
            if (current.isEmpty()) {
                repository.insertSubscription(tenantId, plan.id(), status, LimitRules.toJson(overrides), caller);
                details.put("overrideChanges", limitDiff(Map.of(), overrides));
                audit.record(new AuditEvent(tenantId, caller, "SUBSCRIPTION_ASSIGNED", "TENANT", tenantId.toString(), AuditOutcome.SUCCESS, details));
            } else {
                SubRow old = current.get();
                if (version == null) {
                    throw ApiException.preconditionRequired("IF_MATCH_REQUIRED", "The If-Match header with the current ETag of the subscription is required.");
                }
                if (old.version() != version) {
                    throw versionConflict();
                }
                Map<String, Object> oldOverrides = LimitRules.parse(old.overridesJson());
                if (!repository.updateSubscription(old.id(), version, plan.id(), status, LimitRules.toJson(overrides), caller)) {
                    throw versionConflict();
                }
                details.put("previousPlan", old.planCode());
                details.put("previousStatus", old.status());
                details.put("overrideChanges", limitDiff(oldOverrides, overrides));
                audit.record(new AuditEvent(tenantId, caller, "SUBSCRIPTION_CHANGED", "TENANT", tenantId.toString(), AuditOutcome.SUCCESS, details));
            }
            return currentOrFallback(tenantId);
        });
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private void platform(UUID caller) {
        guard.require(caller, SubscriptionPermissions.PLATFORM_PLAN_MANAGE);
        rls.apply(null, caller, true);
    }

    private TenantSubscriptionResponse currentOrFallback(UUID tenantId) {
        Optional<SubRow> sub = repository.currentSubscription(tenantId);
        if (sub.isPresent()) {
            SubRow r = sub.get();
            Map<String, Object> plan = LimitRules.parse(r.planLimitsJson());
            Map<String, Object> overrides = LimitRules.parse(r.overridesJson());
            return new TenantSubscriptionResponse(tenantId, r.planId(), r.planCode(), r.planName(), r.status(), false, r.startAt(), r.endAt(),
                    plan, overrides, LimitRules.combine(plan, overrides), r.version());
        }
        PlanRow def = repository.defaultPlan().orElseThrow();
        Map<String, Object> plan = LimitRules.parse(def.limitsJson());
        return new TenantSubscriptionResponse(tenantId, def.id(), def.code(), def.name(), "ACTIVE", true, null, null, plan, Map.of(), plan, null);
    }

    private PlanResponse toResponse(PlanRow p, long subscribers) {
        return new PlanResponse(p.id(), p.code(), p.name(), p.description(), LimitRules.parse(p.limitsJson()), p.status(), subscribers,
                p.createdAt(), p.updatedAt(), p.version());
    }

    private static String name(String raw, List<FieldIssue> issues) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty() || name.length() > 100 || name.chars().anyMatch(Character::isISOControl)) {
            issues.add(new FieldIssue("name", "The name is required, at most 100 characters, without control characters."));
        }
        return name;
    }

    private static String description(String raw, List<FieldIssue> issues) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String d = raw.strip();
        if (d.length() > 1000) {
            issues.add(new FieldIssue("description", "The description can have at most 1000 characters."));
        }
        return d;
    }

    /** Limit names with their old and new numbers, for the audit entry. Numbers only. */
    static Map<String, String> limitDiff(Map<String, Object> before, Map<String, Object> after) {
        Map<String, String> changes = new LinkedHashMap<>();
        Set<String> keys = new TreeSet<>(before.keySet());
        keys.addAll(after.keySet());
        for (String key : keys) {
            Object a = before.get(key);
            Object b = after.get(key);
            if (!String.valueOf(a).equals(String.valueOf(b))) {
                changes.put(key, (a == null ? "none" : a) + " -> " + (b == null ? "none" : b));
            }
        }
        return changes;
    }

    private static Map<String, String> limitsSummary(Map<String, Object> limits) {
        return limitDiff(Map.of(), limits);
    }

    private static void failIf(List<FieldIssue> issues) {
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
    }

    private static ApiException planNotFound() {
        return ApiException.notFound("PLAN_NOT_FOUND", "The plan was not found.");
    }

    private static ApiException versionConflict() {
        return ApiException.conflict("SUBSCRIPTION_VERSION_CONFLICT", "It was changed by someone else. Reload it and try again.");
    }
}
