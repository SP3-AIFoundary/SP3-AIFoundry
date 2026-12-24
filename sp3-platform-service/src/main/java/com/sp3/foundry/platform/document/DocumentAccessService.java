package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.document.DocumentAccessDtos.AccessRequest;
import com.sp3.foundry.platform.document.DocumentAccessDtos.AccessResponse;
import com.sp3.foundry.platform.document.DocumentAccessRepository.Locked;
import com.sp3.foundry.platform.document.DocumentAccessRules.Normalized;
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
 * Who may read a document (EPIC-07, decisions G-02..G-06). The list is replaced as a whole: the document is locked, the
 * version in If-Match is checked, the mode is set first (a database trigger refuses rules on an open document), then the rules
 * are written. Takes effect immediately for lists, detail and retrieval: nothing is cached. Audit entries carry counts only.
 *
 * <p>Needs TENANT_DOC_MANAGE (checked by the controller). Owners and admins who are not on a restricted document's list still
 * manage it but do not see its text in retrieval (G-03).
 */
@Service
public class DocumentAccessService {

    private final DocumentAccessRepository repository;
    private final DocumentRepository documents;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    DocumentAccessService(DocumentAccessRepository repository, DocumentRepository documents, RlsContext rls, AuditRecorder audit,
                          PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.documents = documents;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    public AccessResponse get(UUID caller, UUID tenant, UUID document) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            return response(tenant, document);
        });
    }

    public AccessResponse replace(UUID caller, UUID tenant, UUID document, long version, AccessRequest request) {
        Normalized wanted = DocumentAccessRules.normalize(request);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            Locked current = repository.find(tenant, document, true).orElseThrow(DocumentAccessService::notFound);
            if (current.version() != version) {
                throw ApiException.conflict("DOCUMENT_VERSION_CONFLICT", "The document was changed by someone else. Reload it and try again.");
            }
            if (repository.countUsableMembers(tenant, wanted.userIds()) != wanted.userIds().size()) {
                throw ApiException.validation("principals", "Every listed user must be an active or invited member of this tenant.");
            }
            if (repository.countDepartments(tenant, wanted.departmentIds()) != wanted.departmentIds().size()) {
                throw ApiException.validation("principals", "Every listed department must exist in this tenant.");
            }
            repository.deleteRules(tenant, document);
            repository.setMode(tenant, document, wanted.mode(), caller);
            for (UUID user : wanted.userIds()) {
                repository.insertUserRule(tenant, document, user, caller);
            }
            for (UUID department : wanted.departmentIds()) {
                repository.insertDepartmentRule(tenant, document, department, caller);
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("previousMode", current.accessMode());
            details.put("mode", wanted.mode());
            details.put("users", wanted.userIds().size());
            details.put("departments", wanted.departmentIds().size());
            audit.record(new AuditEvent(tenant, caller, "DOCUMENT_ACCESS_CHANGED", "DOCUMENT", document.toString(),
                    AuditOutcome.SUCCESS, details));
            return response(tenant, document);
        });
    }

    private AccessResponse response(UUID tenant, UUID document) {
        Locked row = repository.find(tenant, document, false).orElseThrow(DocumentAccessService::notFound);
        return new AccessResponse(document, row.accessMode(), repository.principals(tenant, document), row.version());
    }

    private void requireReadable(UUID tenant) {
        if ("CLOSED".equals(tenantStatus(tenant))) {
            throw ApiException.forbidden("TENANT_CLOSED", "This tenant is closed.");
        }
    }

    private void requireWritable(UUID tenant) {
        if (!"ACTIVE".equals(tenantStatus(tenant))) {
            throw ApiException.conflict("TENANT_NOT_ACTIVE", "Documents can only be changed while the tenant is active.");
        }
    }

    private String tenantStatus(UUID tenant) {
        return documents.tenantStatus(tenant)
                .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action."));
    }

    private static ApiException notFound() {
        return ApiException.notFound("DOCUMENT_NOT_FOUND", "The document was not found.");
    }
}
