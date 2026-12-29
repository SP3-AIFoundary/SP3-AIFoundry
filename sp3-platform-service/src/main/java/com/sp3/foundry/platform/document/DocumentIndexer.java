package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.aimodel.EmbeddingModels;
import com.sp3.foundry.platform.aimodel.EmbeddingModels.EmbeddingTarget;
import com.sp3.foundry.platform.aimodel.gateway.EmbeddingRequest;
import com.sp3.foundry.platform.aimodel.gateway.EmbeddingResult;
import com.sp3.foundry.platform.aimodel.gateway.GatewayErrorCode;
import com.sp3.foundry.platform.aimodel.gateway.GatewayException;
import com.sp3.foundry.platform.aimodel.gateway.ModelGateway;
import com.sp3.foundry.platform.document.IndexingRepository.ChunkText;
import com.sp3.foundry.platform.document.IndexingRepository.Claim;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.QuotaService;
import com.sp3.foundry.platform.usage.UsageEvent;
import com.sp3.foundry.platform.usage.UsageKind;
import com.sp3.foundry.platform.usage.UsageRecorder;
import java.util.ArrayList;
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
 * Turns the chunks of a READY version into vectors (EPIC-06, FR-RAG-002): lease a version, read its chunks, call the
 * embedding model through the gateway in batches, then store all vectors and mark the version INDEXED in one short
 * transaction. No database transaction is open while the provider is being called, and the lease is extended after every
 * batch. A result is written only while this worker still owns the lease, the version is still READY and the knowledge base
 * still uses the model that was claimed.
 *
 * <p>Transient provider problems (timeout, unavailable, rate limit, open breaker, unexpected reply) are retried with a growing
 * delay; the database closes a version that has used all attempts. A problem that retrying cannot fix fails the version at
 * once with a safe code: {@code EMBEDDING_NOT_CONFIGURED} (model, provider, key or adapter unusable),
 * {@code EMBEDDING_DIMENSION_MISMATCH} or {@code EMBEDDING_FAILED}. A failed version can be retried like any failed document.
 * Logs and audit entries carry ids, counts and codes only: never chunk text, vectors or credentials.
 */
@Component
class DocumentIndexer {

    static final String NOT_CONFIGURED = "EMBEDDING_NOT_CONFIGURED";
    static final String DIMENSION_MISMATCH = "EMBEDDING_DIMENSION_MISMATCH";
    static final String FAILED = "EMBEDDING_FAILED";

    private static final Logger log = LoggerFactory.getLogger(DocumentIndexer.class);

    private final IndexingRepository repository;
    private final EmbeddingModels models;
    private final ModelGateway gateway;
    private final IndexingProperties properties;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final QuotaService quota;
    private final UsageRecorder usage;
    private final TransactionTemplate tx;
    private final String workerId = "indexer-" + UUID.randomUUID().toString().substring(0, 8);

    DocumentIndexer(IndexingRepository repository, EmbeddingModels models, ModelGateway gateway, IndexingProperties properties,
                    RlsContext rls, AuditRecorder audit, QuotaService quota, UsageRecorder usage,
                    PlatformTransactionManager transactionManager) {
        this.quota = quota;
        this.usage = usage;
        this.repository = repository;
        this.models = models;
        this.gateway = gateway;
        this.properties = properties;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Claims and indexes at most one version. Returns false when nothing was due. */
    boolean runOnce() {
        Optional<Claim> claim = tx.execute(s -> repository.claim(workerId, properties.leaseSeconds(), properties.maxAttempts()));
        if (claim == null || claim.isEmpty()) {
            return false;
        }
        process(claim.get());
        return true;
    }

    private record Prepared(EmbeddingTarget target, List<ChunkText> chunks) {}

    private void process(Claim claim) {
        UUID tenant = claim.tenantId();
        Prepared prepared = tx.execute(s -> {
            rls.apply(tenant, null, false);
            Optional<EmbeddingTarget> target = models.target(tenant, claim.configId());
            if (target.isEmpty()) {
                return null;
            }
            return new Prepared(target.get(), repository.chunks(tenant, claim.versionId()));
        });
        if (prepared == null) {
            fail(claim, NOT_CONFIGURED);
            return;
        }
        if (prepared.chunks().isEmpty()) {
            fail(claim, FAILED);
            return;
        }
        if (prepared.target().dimensions() != EmbeddingModels.SUPPORTED_DIMENSIONS) {
            fail(claim, DIMENSION_MISMATCH);
            return;
        }

        // the plan's embedding allowance and a suspended subscription (EPIC-10): the version fails with that code and can be indexed again later
        Optional<String> refused = quota.admitBackground(tenant, UsageKind.EMBEDDING_INDEX);
        if (refused.isPresent()) {
            fail(claim, refused.get());
            return;
        }
        String provider = prepared.target().gatewayTarget().settings().providerCode();
        List<float[]> vectors = new ArrayList<>(prepared.chunks().size());
        long tokens = 0;
        try {
            List<ChunkText> all = prepared.chunks();
            for (int from = 0; from < all.size(); from += properties.batchSize()) {
                List<ChunkText> batch = all.subList(from, Math.min(all.size(), from + properties.batchSize()));
                EmbeddingResult result = gateway.embed(prepared.target().gatewayTarget(),
                        new EmbeddingRequest(batch.stream().map(ChunkText::content).toList(), EmbeddingRequest.InputType.PASSAGE));
                if (result.vectors().size() != batch.size()) {
                    fail(claim, FAILED);
                    return;
                }
                for (float[] vector : result.vectors()) {
                    if (vector.length != EmbeddingModels.SUPPORTED_DIMENSIONS) {
                        fail(claim, DIMENSION_MISMATCH);
                        return;
                    }
                }
                usage.record(UsageEvent.success(tenant, null, null, UsageKind.EMBEDDING_INDEX, provider, prepared.target().modelCode(),
                        result.inputTokens() > 0 ? result.inputTokens() : null, null, result.latencyMs(), null));
                vectors.addAll(result.vectors());
                tokens += result.inputTokens();
                tx.executeWithoutResult(s -> {
                    rls.apply(tenant, null, false);
                    repository.extendLease(tenant, claim.versionId(), workerId, properties.leaseSeconds());
                });
            }
        } catch (GatewayException e) {
            usage.record(UsageEvent.failure(tenant, null, null, UsageKind.EMBEDDING_INDEX, provider, prepared.target().modelCode(), e.code().name(),
                    null, null));
            handleGatewayFailure(claim, e.code());
            return;
        } catch (RuntimeException e) {
            log.error("Unexpected error while embedding version {}", claim.versionId(), e);
            retryLater(claim, FAILED);
            return;
        }
        store(claim, prepared, vectors, tokens);
    }

    private void handleGatewayFailure(Claim claim, GatewayErrorCode code) {
        log.warn("Embedding version {} failed: gateway error {}", claim.versionId(), code);
        switch (code) {
            case AUTH_FAILED, SECRET_UNAVAILABLE, NO_ADAPTER -> fail(claim, NOT_CONFIGURED);
            case BAD_REQUEST -> fail(claim, FAILED);
            default -> retryLater(claim, FAILED);
        }
    }

    private void store(Claim claim, Prepared prepared, List<float[]> vectors, long tokens) {
        UUID tenant = claim.tenantId();
        boolean stored = Boolean.TRUE.equals(tx.execute(s -> {
            rls.apply(tenant, null, false);
            if (!repository.stillOwnedLocked(tenant, claim, workerId)) {
                return false;
            }
            repository.deleteVectors(tenant, claim.versionId());
            for (int i = 0; i < vectors.size(); i++) {
                repository.insertVector(tenant, claim.documentId(), claim.versionId(), prepared.chunks().get(i).chunkId(),
                        prepared.target().modelCode(), VectorText.of(vectors.get(i)));
            }
            repository.indexed(tenant, claim.versionId());
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("chunks", vectors.size());
            details.put("model", prepared.target().modelCode());
            details.put("inputTokens", tokens);
            details.put("attempt", claim.attemptNumber());
            audit.record(new AuditEvent(tenant, null, "INDEXING_COMPLETED", "DOCUMENT", claim.documentId().toString(),
                    AuditOutcome.SUCCESS, details));
            return true;
        }));
        if (stored) {
            log.info("INDEXING_COMPLETED version={} chunks={} inputTokens={}", claim.versionId(), vectors.size(), tokens);
        } else {
            log.warn("Indexing of version {} was overtaken (lease, status or model changed); discarding this result", claim.versionId());
            tx.executeWithoutResult(s -> {
                rls.apply(tenant, null, false);
                repository.release(tenant, claim.versionId(), workerId);
            });
        }
    }

    private void fail(Claim claim, String code) {
        UUID tenant = claim.tenantId();
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, null, false);
            if (!repository.stillOwned(tenant, claim, workerId)) {
                repository.release(tenant, claim.versionId(), workerId);
                return;
            }
            repository.failed(tenant, claim.versionId(), code);
            audit.record(new AuditEvent(tenant, null, "INDEXING_FAILED", "DOCUMENT", claim.documentId().toString(),
                    AuditOutcome.FAILURE, Map.of("code", code, "attempt", claim.attemptNumber())));
        });
        log.info("INDEXING_FAILED version={} code={}", claim.versionId(), code);
    }

    private void retryLater(Claim claim, String code) {
        UUID tenant = claim.tenantId();
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, null, false);
            if (!repository.stillOwned(tenant, claim, workerId)) {
                repository.release(tenant, claim.versionId(), workerId);
                return;
            }
            repository.retryLater(tenant, claim.versionId(), backoff(claim.attemptNumber()));
        });
        log.info("Indexing of version {} attempt {} will be retried after {}", claim.versionId(), claim.attemptNumber(), code);
    }

    /** Delay before the next attempt: the configured base, doubled for every attempt already made. */
    int backoff(int attemptsMade) {
        long seconds = (long) properties.backoffSeconds() << Math.min(Math.max(attemptsMade - 1, 0), 10);
        return (int) Math.min(seconds, 3600);
    }
}
