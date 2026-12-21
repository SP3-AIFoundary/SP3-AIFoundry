package com.sp3.foundry.platform.document;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the indexing worker (EPIC-06). Except {@link #claim}, every call runs inside a transaction on which
 * RlsContext.apply was called for the version's tenant. Vector values are sent as text and cast by the database, so only the
 * statements of this class and {@link ChunkSearchRepository} know about the pgvector type.
 */
@Repository
class IndexingRepository {

    record Claim(UUID tenantId, UUID documentId, UUID versionId, UUID kbId, UUID configId, int attemptNumber) {}

    record ChunkText(UUID chunkId, String content) {}

    private final JdbcClient jdbc;

    IndexingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Claim> claim(String worker, int leaseSeconds, int maxAttempts) {
        return jdbc.sql("SELECT out_tenant_id, out_document_id, out_version_id, out_kb_id, out_config_id, out_attempt_number "
                        + "FROM knowledge.claim_indexing_version(:worker, :lease, :max)")
                .param("worker", worker).param("lease", leaseSeconds).param("max", maxAttempts)
                .query((rs, n) -> new Claim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getInt(6)))
                .optional();
    }

    /** True while this worker still owns the lease, the version is still READY, and the knowledge base still uses the claimed model. */
    boolean stillOwned(UUID tenant, Claim claim, String worker) {
        Long n = jdbc.sql("SELECT count(*) FROM knowledge.document_versions v "
                        + "JOIN knowledge.knowledge_bases b ON b.tenant_id = v.tenant_id AND b.kb_id = :kb "
                        + "WHERE v.tenant_id = :tenant AND v.version_id = :version AND v.processing_status = 'READY' "
                        + "AND v.index_locked_by = :worker AND v.index_lease_until > now() AND b.embedding_config_id = :config")
                .param("tenant", tenant).param("version", claim.versionId()).param("worker", worker).param("kb", claim.kbId())
                .param("config", claim.configId()).query(Long.class).single();
        return n != null && n == 1;
    }

    /** Locks the knowledge base row against a concurrent model change or re-index, then checks {@link #stillOwned}. */
    boolean stillOwnedLocked(UUID tenant, Claim claim, String worker) {
        jdbc.sql("SELECT kb_id FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND kb_id = :kb FOR SHARE")
                .param("tenant", tenant).param("kb", claim.kbId()).query(UUID.class).optional();
        return stillOwned(tenant, claim, worker);
    }

    List<ChunkText> chunks(UUID tenant, UUID version) {
        return jdbc.sql("SELECT chunk_id, content FROM knowledge.document_chunks WHERE tenant_id = :tenant AND version_id = :version "
                        + "ORDER BY chunk_number")
                .param("tenant", tenant).param("version", version)
                .query((rs, n) -> new ChunkText(rs.getObject(1, UUID.class), rs.getString(2))).list();
    }

    void extendLease(UUID tenant, UUID version, String worker, int leaseSeconds) {
        jdbc.sql("UPDATE knowledge.document_versions SET index_lease_until = now() + make_interval(secs => :lease) "
                        + "WHERE tenant_id = :tenant AND version_id = :version AND index_locked_by = :worker")
                .param("lease", leaseSeconds).param("tenant", tenant).param("version", version).param("worker", worker).update();
    }

    void deleteVectors(UUID tenant, UUID version) {
        jdbc.sql("DELETE FROM knowledge.chunk_embeddings WHERE tenant_id = :tenant AND version_id = :version")
                .param("tenant", tenant).param("version", version).update();
    }

    void insertVector(UUID tenant, UUID document, UUID version, UUID chunk, String modelCode, String vectorText) {
        jdbc.sql("INSERT INTO knowledge.chunk_embeddings (chunk_id, tenant_id, document_id, version_id, embedding_model_code, embedding) "
                        + "VALUES (:chunk, :tenant, :document, :version, :model, CAST(:vector AS public.vector))")
                .param("chunk", chunk).param("tenant", tenant).param("document", document).param("version", version)
                .param("model", modelCode).param("vector", vectorText).update();
    }

    void indexed(UUID tenant, UUID version) {
        jdbc.sql("UPDATE knowledge.document_versions SET processing_status = 'INDEXED', indexed_at = now(), error_code = NULL, "
                        + "index_locked_by = NULL, index_lease_until = NULL, index_next_attempt_at = NULL "
                        + "WHERE tenant_id = :tenant AND version_id = :version")
                .param("tenant", tenant).param("version", version).update();
    }

    /** Back to the queue: release the lease and wait before the next try. */
    void retryLater(UUID tenant, UUID version, int delaySeconds) {
        jdbc.sql("UPDATE knowledge.document_versions SET index_locked_by = NULL, index_lease_until = NULL, "
                        + "index_next_attempt_at = now() + make_interval(secs => :delay) WHERE tenant_id = :tenant AND version_id = :version")
                .param("delay", delaySeconds).param("tenant", tenant).param("version", version).update();
    }

    void failed(UUID tenant, UUID version, String errorCode) {
        jdbc.sql("UPDATE knowledge.document_versions SET processing_status = 'FAILED', error_code = :code, "
                        + "index_locked_by = NULL, index_lease_until = NULL, index_next_attempt_at = NULL "
                        + "WHERE tenant_id = :tenant AND version_id = :version")
                .param("code", errorCode).param("tenant", tenant).param("version", version).update();
    }

    /** The claim no longer applies (model changed, document archived): free the version without counting the attempt. */
    void release(UUID tenant, UUID version, String worker) {
        jdbc.sql("UPDATE knowledge.document_versions SET index_locked_by = NULL, index_lease_until = NULL, "
                        + "index_attempts = greatest(index_attempts - 1, 0) "
                        + "WHERE tenant_id = :tenant AND version_id = :version AND index_locked_by = :worker")
                .param("tenant", tenant).param("version", version).param("worker", worker).update();
    }
}
