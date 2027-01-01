package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.document.DocumentDtos.DocumentDetailResponse;
import com.sp3.foundry.platform.document.DocumentDtos.DocumentResponse;
import com.sp3.foundry.platform.document.DocumentDtos.JobResponse;
import com.sp3.foundry.platform.document.DocumentDtos.VersionResponse;
import com.sp3.foundry.platform.document.DocumentRepository.DocRow;
import com.sp3.foundry.platform.document.DocumentRepository.VersionRow;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.LimitKey;
import com.sp3.foundry.platform.subscription.QuotaService;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * Documents of the caller's own tenant (EPIC-05, FR-DOC-001..008). The tenant is always the verified token's tenant and
 * is also enforced by row-level security.
 *
 * <p>Upload order: cheap checks (name, extension, tenant and knowledge base state) → stream the file into storage with
 * the size limit enforced while streaming → decide the type from the file signature → optional malware scan → one
 * database transaction that checks quota, name and duplicate content under a lock on the knowledge base, writes the
 * rows and queues the ingestion job. If anything fails after the file was stored, the stored file is deleted again.
 * Audit entries never contain file names or content.
 */
@Service
public class DocumentService {

    static final String ACTIVE = "ACTIVE";
    static final String ARCHIVED = "ARCHIVED";
    private static final Set<String> STATUS_FILTER = Set.of(ACTIVE, ARCHIVED, "ALL");
    private static final int MAX_PAGE = 100_000;
    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

    private final DocumentRepository repository;
    private final DocumentStorage storage;
    private final MalwareScanner scanner;
    private final DocumentProperties properties;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final QuotaService quota;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    DocumentService(DocumentRepository repository, DocumentStorage storage, MalwareScanner scanner, DocumentProperties properties,
                    RlsContext rls, AuditRecorder audit, QuotaService quota, PlatformTransactionManager transactionManager) {
        this.quota = quota;
        this.repository = repository;
        this.storage = storage;
        this.scanner = scanner;
        this.properties = properties;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    /**
     * @param canManage true for a caller who holds TENANT_DOC_MANAGE: sees every document of the tenant. Everybody else sees
     *                  only the documents that knowledge.readable_documents returns for them (EPIC-07, G-03, G-04).
     */
    public PageResponse<DocumentResponse> list(UUID caller, UUID tenant, UUID kb, String status, String q, int page, int size,
                                               boolean canManage) {
        checkPaging(page, size);
        String statusFilter = statusFilter(status);
        String pattern = searchPattern(q);
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            repository.knowledgeBaseStatus(tenant, kb).orElseThrow(DocumentService::kbNotFound);
            List<DocRow> rows = repository.list(tenant, kb, statusFilter, pattern, caller, canManage, size, page * size);
            long total = repository.count(tenant, kb, statusFilter, pattern, caller, canManage);
            int pages = (int) Math.ceil(total / (double) size);
            return new PageResponse<>(rows.stream().map(DocumentService::toResponse).toList(), page, size, total, pages);
        });
    }

    /** A document that the caller may not read is reported exactly like an unknown id: 404 DOCUMENT_NOT_FOUND. */
    public DocumentDetailResponse get(UUID caller, UUID tenant, UUID id, boolean canManage) {
        return readTx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireReadable(tenant);
            DocRow row = repository.findReadable(tenant, id, caller, canManage).orElseThrow(DocumentService::notFound);
            List<VersionResponse> versions = repository.versions(tenant, id).stream().map(DocumentService::toResponse).toList();
            List<JobResponse> jobs = repository.jobs(tenant, id).stream().map(j -> new JobResponse(j.jobId(), j.versionNumber(),
                    j.status(), j.attemptCount(), j.maxAttempts(), j.errorCode(), j.createdAt(), j.finishedAt())).toList();
            return new DocumentDetailResponse(toResponse(row), versions, jobs);
        });
    }

    // ---- changes -------------------------------------------------------------------------------------------------

    public DocumentResponse upload(UUID caller, UUID tenant, UUID kb, MultipartFile file) {
        Intake intake = intake(file);
        precheck(caller, tenant, kb, null);
        StoredFile stored = store(tenant, file, intake);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                requireActiveKnowledgeBase(tenant, kb);
                checkQuota(tenant, stored.object().sizeBytes(), true);
                checkNameAndContent(tenant, kb, intake.fileName(), stored.object().sha256());
                UUID document = repository.insertDocument(tenant, intake.fileName(), caller);
                UUID version = addVersionRows(tenant, document, 1, intake, stored, caller);
                repository.setCurrentVersion(tenant, document, version, caller);
                try {
                    repository.link(tenant, kb, document, caller);
                } catch (DuplicateKeyException e) {
                    throw nameConflict();
                }
                repository.insertJob(tenant, document, version, caller);
                record(tenant, caller, "DOCUMENT_UPLOADED", document, details(kb, 1, stored, intake));
                return toResponse(repository.find(tenant, document).orElseThrow());
            });
        } catch (RuntimeException e) {
            discard(stored.object());
            throw e;
        }
    }

    public DocumentResponse addVersion(UUID caller, UUID tenant, UUID document, MultipartFile file) {
        Intake intake = intake(file);
        precheck(caller, tenant, null, document);
        StoredFile stored = store(tenant, file, intake);
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                DocRow current = repository.findForUpdate(tenant, document).orElseThrow(DocumentService::notFound);
                if (ARCHIVED.equals(current.status())) {
                    throw ApiException.conflict("DOCUMENT_ARCHIVED", "An archived document cannot get a new version. Restore it first.");
                }
                requireActiveKnowledgeBase(tenant, current.kbId());
                checkQuota(tenant, stored.object().sizeBytes(), false);
                if (repository.checksumExists(tenant, current.kbId(), stored.object().sha256())) {
                    throw duplicate();
                }
                int number = repository.nextVersionNumber(tenant, document);
                UUID version = addVersionRows(tenant, document, number, intake, stored, caller);
                repository.setCurrentVersion(tenant, document, version, caller);
                repository.insertJob(tenant, document, version, caller);
                record(tenant, caller, "DOCUMENT_VERSION_ADDED", document, details(current.kbId(), number, stored, intake));
                return toResponse(repository.find(tenant, document).orElseThrow());
            });
        } catch (RuntimeException e) {
            discard(stored.object());
            throw e;
        }
    }

    /** Queues a new job for the current version when its last processing failed. Guarded by state, not by If-Match. */
    public DocumentResponse retry(UUID caller, UUID tenant, UUID document) {
        try {
            return tx.execute(s -> {
                rls.apply(tenant, caller, false);
                requireWritable(tenant);
                DocRow current = repository.findForUpdate(tenant, document).orElseThrow(DocumentService::notFound);
                if (ARCHIVED.equals(current.status())) {
                    throw ApiException.conflict("DOCUMENT_ARCHIVED", "An archived document cannot be processed. Restore it first.");
                }
                VersionRow version = current.current();
                if (version == null || !"FAILED".equals(version.processingStatus()) || "INFECTED".equals(version.scanStatus())) {
                    throw ApiException.conflict("DOCUMENT_NOT_RETRYABLE", "Only a document whose processing failed can be retried.");
                }
                repository.requeueVersion(tenant, version.versionId());
                repository.insertJob(tenant, document, version.versionId(), caller);
                record(tenant, caller, "DOCUMENT_RETRIED", document, Map.of("versionNumber", version.versionNumber()));
                return toResponse(repository.find(tenant, document).orElseThrow());
            });
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("DOCUMENT_NOT_RETRYABLE", "Only a document whose processing failed can be retried.");
        }
    }

    public DocumentResponse archive(UUID caller, UUID tenant, UUID document, long version) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            DocRow current = lock(tenant, document, version);
            if (ARCHIVED.equals(current.status())) {
                throw ApiException.conflict("DOCUMENT_ALREADY_ARCHIVED", "This document is already archived.");
            }
            repository.archive(tenant, document, caller);
            record(tenant, caller, "DOCUMENT_ARCHIVED", document, Map.of());
            return toResponse(repository.find(tenant, document).orElseThrow());
        });
    }

    public DocumentResponse restore(UUID caller, UUID tenant, UUID document, long version) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            DocRow current = lock(tenant, document, version);
            if (!ARCHIVED.equals(current.status())) {
                throw ApiException.conflict("DOCUMENT_NOT_ARCHIVED", "This document is not archived.");
            }
            repository.restore(tenant, document, caller);
            record(tenant, caller, "DOCUMENT_RESTORED", document, Map.of());
            return toResponse(repository.find(tenant, document).orElseThrow());
        });
    }

    /**
     * Permanent deletion of an ARCHIVED document (EPIC-11, decision E-11). Chunks and vectors are removed and the document row stays as
     * a tombstone (so that citations, history and the audit trail still make sense); its stored files are removed from storage afterwards.
     * Refused while a legal hold is active, in the database as well. A file that cannot be removed now is removed by the daily housekeeping.
     */
    public void deletePermanently(UUID caller, UUID tenant, UUID document, long version) {
        List<DocumentRepository.DeletableVersion> files = tx.execute(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            DocRow current = lock(tenant, document, version);
            if (!ARCHIVED.equals(current.status())) {
                throw ApiException.conflict("DOCUMENT_NOT_ARCHIVED", "Only an archived document can be deleted for good. Archive it first.");
            }
            if (repository.legalHoldActive(tenant)) {
                throw ApiException.conflict("LEGAL_HOLD_ACTIVE", "A legal hold is active, so nothing can be permanently deleted.");
            }
            int versions = repository.versionCount(tenant, document);
            int chunks = repository.deleteDocumentChunks(tenant, document);
            repository.markDeleted(tenant, document, caller);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("versions", versions);
            details.put("chunksDeleted", chunks);
            record(tenant, caller, "DOCUMENT_DELETED", document, details);
            return repository.pendingFiles(tenant, document);
        });
        removeFiles(tenant, files);
    }

    /** Removes the stored files of deleted documents that are still in storage (housekeeping). Returns how many were removed. */
    public int sweepStoredFiles(UUID tenant) {
        List<DocumentRepository.DeletableVersion> files = tx.execute(s -> {
            rls.apply(tenant, null, false);
            return repository.pendingFiles(tenant, null);
        });
        return removeFiles(tenant, files);
    }

    private int removeFiles(UUID tenant, List<DocumentRepository.DeletableVersion> files) {
        if (files == null || files.isEmpty()) {
            return 0;
        }
        Boolean hold = tx.execute(s -> {
            rls.apply(tenant, null, false);
            return repository.legalHoldActive(tenant);
        });
        if (Boolean.TRUE.equals(hold)) {
            return 0;
        }
        int removed = 0;
        for (DocumentRepository.DeletableVersion file : files) {
            try {
                storage.delete(file.objectKey());
                tx.executeWithoutResult(s -> {
                    rls.apply(tenant, null, false);
                    repository.markFileDeleted(tenant, file.versionId());
                });
                removed++;
            } catch (IOException | RuntimeException e) {
                // the file stays listed as pending and is retried by the next housekeeping run; the key is not logged
                log.warn("A stored file of a deleted document could not be removed yet: tenant={} version={} error={}", tenant,
                        file.versionId(), e.getClass().getSimpleName());
            }
        }
        return removed;
    }

    // ---- upload helpers ------------------------------------------------------------------------------------------

    private record Intake(String fileName, String extension) {}

    private record StoredFile(StoredObject object, DetectedType type, MalwareScanner.Result scan) {}

    /** Checks what can be checked without reading the file: presence, cleaned name and a supported extension. */
    private Intake intake(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.validation("file", "A non-empty file is required.");
        }
        List<FieldIssue> issues = new ArrayList<>();
        String name = DocumentNames.clean(file.getOriginalFilename(), issues);
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
        String extension = DocumentNames.extension(name);
        if (!Set.of("pdf", "docx", "txt", "md", "markdown").contains(extension)) {
            throw unsupported();
        }
        return new Intake(name, extension);
    }

    /** Fails early, before the file is read, when the tenant or knowledge base cannot take uploads or the caller cannot see the target. */
    private void precheck(UUID caller, UUID tenant, UUID kb, UUID document) {
        readTx.executeWithoutResult(s -> {
            rls.apply(tenant, caller, false);
            requireWritable(tenant);
            UUID knowledgeBase = kb;
            if (document != null) {
                DocRow row = repository.find(tenant, document).orElseThrow(DocumentService::notFound);
                if (ARCHIVED.equals(row.status())) {
                    throw ApiException.conflict("DOCUMENT_ARCHIVED", "An archived document cannot get a new version. Restore it first.");
                }
                knowledgeBase = row.kbId();
            }
            requireActiveKnowledgeBaseStatus(repository.knowledgeBaseStatus(tenant, knowledgeBase));
        });
        if (!storage.available()) {
            throw ApiException.serviceUnavailable("STORAGE_NOT_CONFIGURED", "Document storage is not configured on this server.");
        }
    }

    private StoredFile store(UUID tenant, MultipartFile file, Intake intake) {
        StoredObject object;
        try (InputStream in = file.getInputStream()) {
            object = storage.put(tenant, in, properties.maxFileBytes());
        } catch (StorageTooLargeException e) {
            throw ApiException.payloadTooLarge("FILE_TOO_LARGE", "The file is larger than the allowed " + properties.maxFileBytes() / (1024 * 1024) + " MB.");
        } catch (IOException e) {
            log.error("Storing an upload failed", e);
            throw ApiException.serviceUnavailable("STORAGE_UNAVAILABLE", "The file could not be stored. Try again later.");
        }
        try {
            if (object.sizeBytes() < 1) {
                throw ApiException.validation("file", "A non-empty file is required.");
            }
            Optional<DetectedType> type;
            try (InputStream in = storage.open(object.objectKey())) {
                type = FileTypeDetector.detect(in, intake.extension());
            }
            if (type.isEmpty()) {
                throw unsupported();
            }
            MalwareScanner.Result scan;
            try (InputStream in = storage.open(object.objectKey())) {
                scan = scanner.scan(in);
            }
            if (scan == MalwareScanner.Result.INFECTED) {
                throw ApiException.badRequest("MALWARE_DETECTED", "The file was rejected by the virus scan.", List.of());
            }
            return new StoredFile(object, type.get(), scan);
        } catch (IOException e) {
            discard(object);
            log.error("Reading a stored upload failed", e);
            throw ApiException.serviceUnavailable("STORAGE_UNAVAILABLE", "The file could not be stored. Try again later.");
        } catch (RuntimeException e) {
            discard(object);
            throw e;
        }
    }

    private void discard(StoredObject object) {
        try {
            storage.delete(object.objectKey());
        } catch (IOException | RuntimeException e) {
            log.warn("A rejected upload could not be removed from storage: {}", object.objectKey(), e);
        }
    }

    private UUID addVersionRows(UUID tenant, UUID document, int number, Intake intake, StoredFile stored, UUID caller) {
        return repository.insertVersion(tenant, document, number, intake.fileName(), stored.type().mimeType(),
                stored.object().sizeBytes(), stored.object().sha256(), stored.object().objectKey(), stored.scan().name(), caller);
    }

    /** The plan's limits (FR-DOC-002) and a suspended subscription (U-10), inside the upload transaction. */
    private void checkQuota(UUID tenant, long newBytes, boolean newDocument) {
        quota.requireNotSuspended(tenant);
        if (newDocument) {
            quota.requireWithin(tenant, LimitKey.MAX_DOCUMENTS, repository.documentCount(tenant), 1, "DOCUMENT_QUOTA_EXCEEDED", null);
        }
        quota.requireWithin(tenant, LimitKey.MAX_STORAGE_BYTES, repository.storedBytes(tenant), newBytes, "DOCUMENT_QUOTA_EXCEEDED",
                "The storage limit for this tenant is reached.");
    }

    private void checkNameAndContent(UUID tenant, UUID kb, String fileName, String checksum) {
        if (repository.nameExists(tenant, kb, fileName)) {
            throw nameConflict();
        }
        if (repository.checksumExists(tenant, kb, checksum)) {
            throw duplicate();
        }
    }

    private static Map<String, Object> details(UUID kb, int versionNumber, StoredFile stored, Intake intake) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("knowledgeBaseId", kb.toString());
        d.put("versionNumber", versionNumber);
        d.put("mimeType", stored.type().mimeType());
        d.put("sizeBytes", stored.object().sizeBytes());
        return d;
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** Locks the row, so two concurrent changes cannot both pass the version check. */
    private DocRow lock(UUID tenant, UUID id, long version) {
        DocRow row = repository.findForUpdate(tenant, id).orElseThrow(DocumentService::notFound);
        if (row.version() != version) {
            throw ApiException.conflict("DOCUMENT_VERSION_CONFLICT", "The document was changed by someone else. Reload it and try again.");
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
            throw ApiException.conflict("TENANT_NOT_ACTIVE", "Documents can only be changed while the tenant is active.");
        }
    }

    private void requireActiveKnowledgeBase(UUID tenant, UUID kb) {
        requireActiveKnowledgeBaseStatus(repository.lockKnowledgeBase(tenant, kb));
    }

    private static void requireActiveKnowledgeBaseStatus(Optional<String> status) {
        String s = status.orElseThrow(DocumentService::kbNotFound);
        if (!ACTIVE.equals(s)) {
            throw ApiException.conflict("KB_ARCHIVED", "Documents cannot be added to an archived knowledge base. Restore it first.");
        }
    }

    private void record(UUID tenant, UUID actor, String action, UUID id, Map<String, Object> details) {
        audit.record(new AuditEvent(tenant, actor, action, "DOCUMENT", id.toString(), AuditOutcome.SUCCESS, details));
        log.info("{} actor={} resource={}", action, actor, id);
    }

    static VersionResponse toResponse(VersionRow v) {
        return new VersionResponse(v.versionId(), v.versionNumber(), v.originalFileName(), v.mimeType(), v.sizeBytes(), v.checksum(),
                v.scanStatus(), v.processingStatus(), v.errorCode(), v.pageCount(), v.chunkCount(), v.createdAt());
    }

    static DocumentResponse toResponse(DocRow r) {
        return new DocumentResponse(r.documentId(), r.kbId(), r.fileName(), r.status(), r.accessMode(),
                r.current() == null ? null : toResponse(r.current()), r.createdAt(), r.updatedAt(), r.archivedAt(), r.version());
    }

    private static ApiException notFound() {
        return ApiException.notFound("DOCUMENT_NOT_FOUND", "The document was not found.");
    }

    private static ApiException kbNotFound() {
        return ApiException.notFound("KB_NOT_FOUND", "The knowledge base was not found.");
    }

    private static ApiException unsupported() {
        return ApiException.badRequest("UNSUPPORTED_FILE_TYPE",
                "Only PDF, DOCX, plain text (.txt) and Markdown (.md) files are supported, and the content must match the file extension.", List.of());
    }

    private static ApiException nameConflict() {
        return ApiException.conflict("DOCUMENT_NAME_CONFLICT",
                "A document with this file name already exists in the knowledge base. To replace its content, upload a new version of that document.");
    }

    private static ApiException duplicate() {
        return ApiException.conflict("DOCUMENT_DUPLICATE", "A document with identical content already exists in this knowledge base.");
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
