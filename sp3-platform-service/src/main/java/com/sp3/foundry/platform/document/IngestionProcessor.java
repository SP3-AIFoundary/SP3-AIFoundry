package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.document.DocumentRepository.Claim;
import com.sp3.foundry.platform.document.DocumentRepository.Stored;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Processes ingestion jobs (EPIC-05, FR-DOC-004/006/007, FR-RAG-001 text part): lease a job, read the stored file,
 * extract text, split it into chunks and store them, then mark the version READY. The file is read and parsed outside of
 * any database transaction, so a slow parse never holds a connection or a lock.
 *
 * <p>A file that cannot be read as a document (damaged, encrypted, scanned, wrong content) fails at once with a safe code.
 * A transient problem (storage unreachable, unexpected error) is retried with a growing delay until the job's attempt
 * limit, then fails. Results are written only while this worker still owns the lease. Logs and audit entries carry ids and
 * codes, never file names or content.
 */
@Component
class IngestionProcessor {

    static final String STORAGE_READ_FAILED = "STORAGE_READ_FAILED";
    static final String PROCESSING_ERROR = "PROCESSING_ERROR";

    private static final Logger log = LoggerFactory.getLogger(IngestionProcessor.class);

    private final DocumentRepository repository;
    private final DocumentStorage storage;
    private final DocumentProperties properties;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final List<TextExtractor> extractors;
    private final String workerId = "worker-" + UUID.randomUUID().toString().substring(0, 8);

    IngestionProcessor(DocumentRepository repository, DocumentStorage storage, DocumentProperties properties, RlsContext rls,
                       AuditRecorder audit, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.storage = storage;
        this.properties = properties;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.extractors = List.of(new PlainTextExtractor(), new PdfTextExtractor(properties.maxPdfPages(), properties.maxExtractedChars()),
                new DocxTextExtractor(properties.maxExtractedChars()));
    }

    /** Claims and processes at most one job. Returns false when nothing was due. */
    boolean runOnce() {
        Optional<Claim> claim = tx.execute(s -> repository.claim(workerId, properties.leaseSeconds()));
        if (claim == null || claim.isEmpty()) {
            return false;
        }
        process(claim.get());
        return true;
    }

    private void process(Claim claim) {
        UUID tenant = claim.tenantId();
        Stored stored = tx.execute(s -> {
            rls.apply(tenant, null, false);
            return repository.stored(tenant, claim.versionId()).orElse(null);
        });
        if (stored == null) {
            finish(claim, Outcome.permanent(ExtractionException.FAILED));
            return;
        }
        finish(claim, extract(stored));
    }

    private record Outcome(List<TextChunker.Chunk> chunks, Integer pages, String errorCode, boolean retryable) {
        static Outcome success(List<TextChunker.Chunk> chunks, Integer pages) {
            return new Outcome(chunks, pages, null, false);
        }

        static Outcome permanent(String code) {
            return new Outcome(null, null, code, false);
        }

        static Outcome transientFailure(String code) {
            return new Outcome(null, null, code, true);
        }

        boolean ok() {
            return errorCode == null;
        }
    }

    private Outcome extract(Stored stored) {
        try (InputStream in = storage.open(stored.objectKey())) {
            DetectedType type = DetectedType.fromMime(stored.mimeType());
            TextExtractor extractor = extractors.stream().filter(e -> e.supports(type)).findFirst().orElseThrow();
            ExtractionResult result = extractor.extract(in, properties.maxFileBytes());
            List<TextChunker.Chunk> chunks = TextChunker.chunk(result.segments(), properties.chunkSize(), properties.chunkOverlap());
            if (chunks.isEmpty()) {
                return Outcome.permanent(ExtractionException.NO_TEXT);
            }
            return Outcome.success(chunks, result.pageCount());
        } catch (ExtractionException e) {
            log.info("Extraction refused a file: code={} reason={}", e.code(), e.getMessage());
            return Outcome.permanent(e.code());
        } catch (IOException e) {
            log.warn("Reading a stored file failed", e);
            return Outcome.transientFailure(STORAGE_READ_FAILED);
        } catch (RuntimeException e) {
            log.error("Unexpected error while extracting text", e);
            return Outcome.transientFailure(PROCESSING_ERROR);
        }
    }

    private void finish(Claim claim, Outcome outcome) {
        UUID tenant = claim.tenantId();
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, null, false);
            if (!repository.ownsJob(tenant, claim, workerId)) {
                // the lease expired and another worker took over: this result must not overwrite theirs
                log.warn("Ingestion job {} was taken over by another worker; discarding this result", claim.jobId());
                return;
            }
            if (outcome.ok()) {
                repository.deleteChunks(tenant, claim.versionId());
                repository.insertChunks(tenant, claim.documentId(), claim.versionId(), outcome.chunks());
                repository.versionReady(tenant, claim.versionId(), outcome.pages(), outcome.chunks().size());
                repository.jobSucceeded(tenant, claim.jobId());
                repository.attemptFinished(tenant, claim.jobId(), claim.attemptNumber(), true, null);
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("chunks", outcome.chunks().size());
                details.put("attempt", claim.attemptNumber());
                record(tenant, "INGESTION_COMPLETED", claim, AuditOutcome.SUCCESS, details);
            } else if (outcome.retryable() && claim.attemptNumber() < repository.maxAttempts(tenant, claim.jobId())) {
                repository.attemptFinished(tenant, claim.jobId(), claim.attemptNumber(), false, outcome.errorCode());
                repository.requeueVersion(tenant, claim.versionId());
                repository.jobRescheduled(tenant, claim.jobId(), backoff(claim.attemptNumber()));
                log.info("Ingestion job {} attempt {} failed with {}; retrying", claim.jobId(), claim.attemptNumber(), outcome.errorCode());
            } else {
                repository.attemptFinished(tenant, claim.jobId(), claim.attemptNumber(), false, outcome.errorCode());
                repository.versionFailed(tenant, claim.versionId(), outcome.errorCode());
                repository.jobFailed(tenant, claim.jobId(), outcome.errorCode());
                record(tenant, "INGESTION_FAILED", claim, AuditOutcome.FAILURE,
                        Map.of("code", outcome.errorCode(), "attempt", claim.attemptNumber()));
            }
        });
    }

    /** Delay before the next attempt: the configured base, doubled for every attempt already made. */
    int backoff(int attemptsMade) {
        long seconds = (long) properties.retryBackoffSeconds() << Math.min(Math.max(attemptsMade - 1, 0), 10);
        return (int) Math.min(seconds, 3600);
    }

    private void record(UUID tenant, String action, Claim claim, AuditOutcome outcome, Map<String, Object> details) {
        audit.record(new AuditEvent(tenant, null, action, "DOCUMENT", claim.documentId().toString(), outcome, details));
        log.info("{} job={} resource={}", action, claim.jobId(), claim.documentId());
    }
}
