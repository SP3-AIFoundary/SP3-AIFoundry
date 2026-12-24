package com.sp3.foundry.platform.department;

import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.department.DepartmentDtos.DepartmentDetailResponse;
import com.sp3.foundry.platform.department.DepartmentDtos.DepartmentResponse;
import com.sp3.foundry.platform.department.DepartmentRepository.Row;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Departments of the caller's own tenant (EPIC-07, decision G-01): named groups of users that a document can be restricted to.
 * The tenant is always the verified token's tenant and is also enforced by row-level security. A department that still
 * protects a document or an assistant (EPIC-08) cannot be deleted (409 DEPARTMENT_IN_USE): it would leave the document with no reader group. Audit
 * entries carry ids and counts only.
 */
@Service
public class DepartmentService {

    private final DepartmentRepository repository;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    DepartmentService(DepartmentRepository repository, RlsContext rls, AuditRecorder audit, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public PageResponse<DepartmentResponse> list(UUID caller, UUID tenant, String q, int page, int size) {
        DepartmentRules.checkPaging(page, size);
        String pattern = DepartmentRules.searchPattern(q);
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            List<Row> rows = repository.list(tenant, pattern, size, page * size);
            long total = repository.count(tenant, pattern);
            return new PageResponse<>(rows.stream().map(DepartmentService::toResponse).toList(), page, size, total,
                    (int) Math.ceil(total / (double) size));
        });
    }

    public DepartmentDetailResponse get(UUID caller, UUID tenant, UUID id) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            return detail(tenant, id);
        });
    }

    // ---- changes -------------------------------------------------------------------------------------------------

    public DepartmentDetailResponse create(UUID caller, UUID tenant, String name, String description) {
        DepartmentRules.Cleaned cleaned = DepartmentRules.clean(name, description);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                UUID id = repository.insert(tenant, cleaned.name(), cleaned.description(), caller);
                record(tenant, caller, "DEPARTMENT_CREATED", id, Map.of());
                return detail(tenant, id);
            });
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
    }

    public DepartmentDetailResponse update(UUID caller, UUID tenant, UUID id, long version, String name, String description) {
        DepartmentRules.Cleaned cleaned = DepartmentRules.clean(name, description);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                lock(tenant, id, version);
                repository.update(tenant, id, cleaned.name(), cleaned.description(), caller);
                record(tenant, caller, "DEPARTMENT_UPDATED", id, Map.of());
                return detail(tenant, id);
            });
        } catch (DuplicateKeyException e) {
            throw nameConflict();
        }
    }

    public void delete(UUID caller, UUID tenant, UUID id, long version) {
        try {
            tx.executeWithoutResult(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                lock(tenant, id, version);
                if (repository.documentsProtected(tenant, id) > 0 || repository.assistantsProtected(tenant, id) > 0) {
                    throw inUse();
                }
                repository.delete(tenant, id);
                record(tenant, caller, "DEPARTMENT_DELETED", id, Map.of());
            });
        } catch (DataIntegrityViolationException e) {
            // the database refuses to delete a department that an access list still names (a second line of defence)
            throw inUse();
        }
    }

    /** Replaces the member list. Members must be active or invited members of this tenant. */
    public DepartmentDetailResponse setMembers(UUID caller, UUID tenant, UUID id, long version, List<UUID> userIds) {
        List<UUID> wanted = DepartmentRules.members(userIds);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            lock(tenant, id, version);
            if (repository.countUsableMembers(tenant, wanted) != wanted.size()) {
                throw ApiException.validation("userIds", "Every listed user must be an active or invited member of this tenant.");
            }
            Set<UUID> current = repository.memberIds(tenant, id);
            List<UUID> toAdd = new ArrayList<>();
            for (UUID user : wanted) {
                if (!current.contains(user)) {
                    toAdd.add(user);
                }
            }
            List<UUID> toRemove = current.stream().filter(u -> !wanted.contains(u)).toList();
            repository.removeMembers(tenant, id, toRemove);
            for (UUID user : toAdd) {
                repository.addMember(tenant, id, user, caller);
            }
            repository.touch(tenant, id, caller);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("added", toAdd.size());
            details.put("removed", toRemove.size());
            details.put("members", wanted.size());
            record(tenant, caller, "DEPARTMENT_MEMBERS_CHANGED", id, details);
            return detail(tenant, id);
        });
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private DepartmentDetailResponse detail(UUID tenant, UUID id) {
        Row row = repository.find(tenant, id).orElseThrow(DepartmentService::notFound);
        return new DepartmentDetailResponse(toResponse(row), repository.members(tenant, id));
    }

    /** Locks the row, so two concurrent changes cannot both pass the version check. */
    private Row lock(UUID tenant, UUID id, long version) {
        Row row = repository.findForUpdate(tenant, id).orElseThrow(DepartmentService::notFound);
        if (row.version() != version) {
            throw ApiException.conflict("DEPARTMENT_VERSION_CONFLICT", "The department was changed by someone else. Reload it and try again.");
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
            throw ApiException.conflict("TENANT_NOT_ACTIVE", "Departments can only be changed while the tenant is active.");
        }
    }

    private void record(UUID tenant, UUID actor, String action, UUID id, Map<String, Object> details) {
        audit.record(new AuditEvent(tenant, actor, action, "DEPARTMENT", id.toString(), AuditOutcome.SUCCESS, details));
    }

    static DepartmentResponse toResponse(Row r) {
        return new DepartmentResponse(r.id(), r.name(), r.description(), r.memberCount(), r.createdAt(), r.updatedAt(), r.version());
    }

    private static ApiException notFound() {
        return ApiException.notFound("DEPARTMENT_NOT_FOUND", "The department was not found.");
    }

    private static ApiException nameConflict() {
        return ApiException.conflict("DEPARTMENT_NAME_CONFLICT", "A department with this name already exists.");
    }

    private static ApiException inUse() {
        return ApiException.conflict("DEPARTMENT_IN_USE",
                "This department still decides who may read some documents or use some assistants. Change the access of those first.");
    }
}
