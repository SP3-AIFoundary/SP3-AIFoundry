package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.assistant.AssistantDtos.AccessRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.AccessResponse;
import com.sp3.foundry.platform.assistant.AssistantDtos.PrincipalResponse;
import com.sp3.foundry.platform.assistant.AssistantRepository.AssistantRow;
import com.sp3.foundry.platform.assistant.AssistantRules.Access;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Who may use an assistant (EPIC-08, decisions H-03..H-05). The mode is ALL (every tenant member who holds TENANT_ASSISTANT_USE)
 * or RESTRICTED to listed roles and departments. The list is replaced as a whole: the assistant is locked, the version in If-Match
 * is checked, the old rows are removed, the mode is set (a database trigger refuses rows on an open assistant), then the rows are
 * written. It takes effect at once because nothing is cached and the rule is evaluated by the database on every use. It is not
 * part of the published version, so changing it never needs a new version. Owners and admins are not exempt (H-05). Audit entries
 * carry counts only. Needs TENANT_ASSISTANT_MANAGE (checked by the controller).
 */
@Service
public class AssistantAccessService {

    private final AssistantRepository repository;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    AssistantAccessService(AssistantRepository repository, RlsContext rls, AuditRecorder audit,
                           PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    /** The roles that can be named in an access policy (no tenant data, so no row-level context is needed). */
    public java.util.List<AssistantDtos.RoleOption> roleOptions() {
        return repository.tenantRoles();
    }

    public AccessResponse get(UUID caller, UUID tenant, UUID assistant) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            if ("CLOSED".equals(tenantStatus(tenant))) {
                throw ApiException.forbidden("TENANT_CLOSED", "This tenant is closed.");
            }
            return response(tenant, assistant);
        });
    }

    public AccessResponse replace(UUID caller, UUID tenant, UUID assistant, long version, AccessRequest request) {
        Access wanted = AssistantRules.access(request);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            if (!"ACTIVE".equals(tenantStatus(tenant))) {
                throw ApiException.conflict("TENANT_NOT_ACTIVE", "Assistants can only be changed while the tenant is active.");
            }
            AssistantRow current = repository.findForUpdate(tenant, assistant).orElseThrow(AssistantService::notFound);
            if (current.version() != version) {
                throw ApiException.conflict("ASSISTANT_VERSION_CONFLICT", "The assistant was changed by someone else. Reload it and try again.");
            }
            if ("ARCHIVED".equals(current.status())) {
                throw ApiException.conflict("ASSISTANT_ARCHIVED", "An archived assistant cannot be changed. Restore it first.");
            }
            if (repository.countTenantRoles(wanted.roleIds()) != wanted.roleIds().size()) {
                throw ApiException.validation("principals", "Every listed role must be a role of a tenant.");
            }
            if (repository.countDepartments(tenant, wanted.departmentIds()) != wanted.departmentIds().size()) {
                throw ApiException.validation("principals", "Every listed department must exist in this tenant.");
            }
            repository.deleteAccess(tenant, assistant);
            repository.setAccessMode(tenant, assistant, wanted.mode(), caller);
            for (UUID role : wanted.roleIds()) {
                repository.insertRoleAccess(tenant, assistant, role, caller);
            }
            for (UUID department : wanted.departmentIds()) {
                repository.insertDepartmentAccess(tenant, assistant, department, caller);
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("previousMode", current.accessMode());
            details.put("mode", wanted.mode());
            details.put("roles", wanted.roleIds().size());
            details.put("departments", wanted.departmentIds().size());
            audit.record(new AuditEvent(tenant, caller, "ASSISTANT_ACCESS_CHANGED", "ASSISTANT", assistant.toString(),
                    AuditOutcome.SUCCESS, details));
            return response(tenant, assistant);
        });
    }

    private AccessResponse response(UUID tenant, UUID assistant) {
        AssistantRow row = repository.find(tenant, assistant).orElseThrow(AssistantService::notFound);
        return new AccessResponse(assistant, row.accessMode(),
                repository.principals(tenant, assistant).stream().map(p -> new PrincipalResponse(p.type(), p.id(), p.name())).toList(),
                row.version());
    }

    private String tenantStatus(UUID tenant) {
        return repository.tenantStatus(tenant)
                .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action."));
    }
}
