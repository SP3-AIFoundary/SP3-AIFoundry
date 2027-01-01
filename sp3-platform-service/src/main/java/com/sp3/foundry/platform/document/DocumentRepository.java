package com.sp3.foundry.platform.document;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of documents, versions, links, jobs and chunks. Every call must run inside a transaction on which
 * RlsContext.apply was called; the explicit tenant conditions are a second line of defence next to row-level security.
 * The only statement that runs without a tenant context is {@link #claim}, which calls the SECURITY DEFINER function of V17.
 */
@Repository
class DocumentRepository {

    record VersionRow(UUID versionId, int versionNumber, String originalFileName, String mimeType, long sizeBytes,
                      String checksum, String scanStatus, String processingStatus, String errorCode, Integer pageCount,
                      Integer chunkCount, Instant createdAt) {}

    record DocRow(UUID documentId, UUID kbId, String fileName, String status, String accessMode, Instant createdAt,
                  Instant updatedAt, Instant archivedAt, long version, VersionRow current) {}

    record JobRow(UUID jobId, int versionNumber, String status, int attemptCount, int maxAttempts, String errorCode,
                  Instant createdAt, Instant finishedAt) {}

    record Claim(UUID jobId, UUID tenantId, UUID documentId, UUID versionId, int attemptNumber) {}

    record Stored(String mimeType, String objectKey, long sizeBytes) {}

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static final String VERSION_COLUMNS = "v.version_id AS v_id, v.version_number AS v_number, v.original_file_name AS v_name, "
            + "v.mime_type AS v_mime, v.size_bytes AS v_size, v.checksum_sha256 AS v_checksum, v.scan_status AS v_scan, "
            + "v.processing_status AS v_status, v.error_code AS v_error, v.page_count AS v_pages, v.chunk_count AS v_chunks, "
            + "v.created_at AS v_created";

    private static final RowMapper<VersionRow> VERSION = (rs, n) -> new VersionRow(rs.getObject("v_id", UUID.class),
            rs.getInt("v_number"), rs.getString("v_name"), rs.getString("v_mime"), rs.getLong("v_size"),
            rs.getString("v_checksum"), rs.getString("v_scan"), rs.getString("v_status"), rs.getString("v_error"),
            rs.getObject("v_pages", Integer.class), rs.getObject("v_chunks", Integer.class), instant(rs, "v_created"));

    private static final RowMapper<DocRow> DOC = (rs, n) -> new DocRow(rs.getObject("document_id", UUID.class),
            rs.getObject("kb_id", UUID.class), rs.getString("file_name"), rs.getString("status"), rs.getString("access_mode"),
            instant(rs, "created_at"), instant(rs, "updated_at"), instant(rs, "archived_at"), rs.getLong("version"),
            rs.getObject("v_id", UUID.class) == null ? null : VERSION.mapRow(rs, n));

    private static final String DOC_SELECT = "SELECT d.document_id, k.kb_id, d.file_name, d.status, d.access_mode, d.created_at, d.updated_at, "
            + "d.archived_at, d.version, " + VERSION_COLUMNS + " FROM knowledge.documents d "
            + "JOIN knowledge.kb_documents k ON k.tenant_id = d.tenant_id AND k.document_id = d.document_id "
            + "LEFT JOIN knowledge.document_versions v ON v.tenant_id = d.tenant_id AND v.version_id = d.current_version_id ";

    /**
     * The document-level access rule of EPIC-07 (G-03, G-04). People who manage documents see every document of their tenant
     * (they need to, to change access); everybody else sees only what knowledge.readable_documents returns for them.
     */
    private static final String ACCESS_FILTER = "AND (CAST(:manage AS BOOLEAN) OR d.document_id IN "
            + "(SELECT r.document_id FROM knowledge.readable_documents(:tenant, :user) r)) ";

    private static final String LIST_FILTER = "WHERE d.tenant_id = :tenant AND k.kb_id = :kb AND d.status <> 'DELETED' " + ACCESS_FILTER
            + "AND (CAST(:status AS VARCHAR) IS NULL OR d.status = CAST(:status AS VARCHAR)) "
            + "AND (CAST(:pattern AS VARCHAR) IS NULL OR lower(d.file_name) LIKE lower(CAST(:pattern AS VARCHAR)) ESCAPE '\\')";

    private final JdbcClient jdbc;
    private final JdbcTemplate template;

    DocumentRepository(JdbcClient jdbc, JdbcTemplate template) {
        this.jdbc = jdbc;
        this.template = template;
    }

    // ---- checks --------------------------------------------------------------------------------------------------

    Optional<String> tenantStatus(UUID tenant) {
        return jdbc.sql("SELECT status FROM platform.tenants WHERE tenant_id = :tenant")
                .param("tenant", tenant).query(String.class).optional();
    }

    /** Locks the knowledge base row, which serialises uploads into one knowledge base (duplicate and name checks). Returns its status. */
    Optional<String> lockKnowledgeBase(UUID tenant, UUID kb) {
        return jdbc.sql("SELECT status FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND kb_id = :kb FOR UPDATE")
                .param("tenant", tenant).param("kb", kb).query(String.class).optional();
    }

    Optional<String> knowledgeBaseStatus(UUID tenant, UUID kb) {
        return jdbc.sql("SELECT status FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND kb_id = :kb")
                .param("tenant", tenant).param("kb", kb).query(String.class).optional();
    }

    long documentCount(UUID tenant) {
        return jdbc.sql("SELECT count(*) FROM knowledge.documents WHERE tenant_id = :tenant AND status <> 'DELETED'").param("tenant", tenant)
                .query(Long.class).single();
    }

    long storedBytes(UUID tenant) {
        return jdbc.sql("SELECT coalesce(sum(size_bytes), 0) FROM knowledge.document_versions WHERE tenant_id = :tenant AND object_deleted_at IS NULL")
                .param("tenant", tenant).query(Long.class).single();
    }

    boolean nameExists(UUID tenant, UUID kb, String fileName) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM knowledge.kb_documents WHERE tenant_id = :tenant AND kb_id = :kb "
                        + "AND name_key = lower(:name))")
                .param("tenant", tenant).param("kb", kb).param("name", fileName).query(Boolean.class).single();
    }

    /** True if the current version of any document of the knowledge base has this content. */
    boolean checksumExists(UUID tenant, UUID kb, String checksum) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM knowledge.kb_documents k "
                        + "JOIN knowledge.documents d ON d.tenant_id = k.tenant_id AND d.document_id = k.document_id "
                        + "JOIN knowledge.document_versions v ON v.tenant_id = d.tenant_id AND v.version_id = d.current_version_id "
                        + "WHERE k.tenant_id = :tenant AND k.kb_id = :kb AND d.status <> 'DELETED' AND v.checksum_sha256 = :checksum)")
                .param("tenant", tenant).param("kb", kb).param("checksum", checksum).query(Boolean.class).single();
    }

    // ---- writes --------------------------------------------------------------------------------------------------

    UUID insertDocument(UUID tenant, String fileName, UUID actor) {
        return jdbc.sql("INSERT INTO knowledge.documents (tenant_id, file_name, created_by, updated_by) "
                        + "VALUES (:tenant, :name, :actor, :actor) RETURNING document_id")
                .param("tenant", tenant).param("name", fileName).param("actor", actor).query(UUID.class).single();
    }

    int nextVersionNumber(UUID tenant, UUID document) {
        return jdbc.sql("SELECT coalesce(max(version_number), 0) + 1 FROM knowledge.document_versions "
                        + "WHERE tenant_id = :tenant AND document_id = :document")
                .param("tenant", tenant).param("document", document).query(Integer.class).single();
    }

    UUID insertVersion(UUID tenant, UUID document, int number, String originalName, String mime, long size, String checksum,
                       String objectKey, String scanStatus, UUID actor) {
        return jdbc.sql("INSERT INTO knowledge.document_versions (tenant_id, document_id, version_number, original_file_name, mime_type, "
                        + "size_bytes, checksum_sha256, object_key, scan_status, processing_status, created_by) "
                        + "VALUES (:tenant, :document, :number, :name, :mime, :size, :checksum, :key, :scan, 'QUEUED', :actor) RETURNING version_id")
                .param("tenant", tenant).param("document", document).param("number", number).param("name", originalName)
                .param("mime", mime).param("size", size).param("checksum", checksum).param("key", objectKey)
                .param("scan", scanStatus).param("actor", actor).query(UUID.class).single();
    }

    void setCurrentVersion(UUID tenant, UUID document, UUID version, UUID actor) {
        jdbc.sql("UPDATE knowledge.documents SET current_version_id = :version, updated_by = :actor, version = version + 1 "
                        + "WHERE tenant_id = :tenant AND document_id = :document")
                .param("version", version).param("actor", actor).param("tenant", tenant).param("document", document).update();
    }

    void link(UUID tenant, UUID kb, UUID document, UUID actor) {
        jdbc.sql("INSERT INTO knowledge.kb_documents (tenant_id, kb_id, document_id, name_key, added_by) "
                        + "VALUES (:tenant, :kb, :document, '', :actor)")
                .param("tenant", tenant).param("kb", kb).param("document", document).param("actor", actor).update();
    }

    UUID insertJob(UUID tenant, UUID document, UUID version, UUID actor) {
        return jdbc.sql("INSERT INTO knowledge.ingestion_jobs (tenant_id, document_id, version_id, requested_by) "
                        + "VALUES (:tenant, :document, :version, :actor) RETURNING job_id")
                .param("tenant", tenant).param("document", document).param("version", version).param("actor", actor)
                .query(UUID.class).single();
    }

    void requeueVersion(UUID tenant, UUID version) {
        jdbc.sql("UPDATE knowledge.document_versions SET processing_status = 'QUEUED', error_code = NULL "
                        + "WHERE tenant_id = :tenant AND version_id = :version")
                .param("tenant", tenant).param("version", version).update();
    }

    void archive(UUID tenant, UUID document, UUID actor) {
        jdbc.sql("UPDATE knowledge.documents SET status = 'ARCHIVED', archived_by = :actor, archived_at = now(), "
                        + "updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND document_id = :document")
                .param("actor", actor).param("tenant", tenant).param("document", document).update();
    }

    void restore(UUID tenant, UUID document, UUID actor) {
        jdbc.sql("UPDATE knowledge.documents SET status = 'ACTIVE', archived_by = NULL, archived_at = NULL, "
                        + "updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND document_id = :document")
                .param("actor", actor).param("tenant", tenant).param("document", document).update();
    }

    // ---- permanent deletion (EPIC-11) ----------------------------------------------------------------------------

    record DeletableVersion(UUID versionId, String objectKey) {}

    boolean legalHoldActive(UUID tenant) {
        return jdbc.sql("SELECT governance.legal_hold_active(:tenant)").param("tenant", tenant).query(Boolean.class).single();
    }

    /** Removes the chunks (and, by cascade, the vectors) of every version of the document; returns the number of chunks. */
    int deleteDocumentChunks(UUID tenant, UUID document) {
        return jdbc.sql("DELETE FROM knowledge.document_chunks WHERE tenant_id = :tenant AND document_id = :document")
                .param("tenant", tenant).param("document", document).update();
    }

    int versionCount(UUID tenant, UUID document) {
        return jdbc.sql("SELECT count(*) FROM knowledge.document_versions WHERE tenant_id = :tenant AND document_id = :document")
                .param("tenant", tenant).param("document", document).query(Integer.class).single();
    }

    void markDeleted(UUID tenant, UUID document, UUID actor) {
        jdbc.sql("UPDATE knowledge.documents SET status = 'DELETED', deleted_by = :actor, deleted_at = now(), updated_by = :actor, "
                        + "version = version + 1 WHERE tenant_id = :tenant AND document_id = :document")
                .param("actor", actor).param("tenant", tenant).param("document", document).update();
    }

    /** Stored files of deleted documents that are still to be removed from storage. */
    List<DeletableVersion> pendingFiles(UUID tenant, UUID document) {
        return jdbc.sql("SELECT v.version_id, v.object_key FROM knowledge.document_versions v JOIN knowledge.documents d "
                        + "ON d.tenant_id = v.tenant_id AND d.document_id = v.document_id WHERE v.tenant_id = :tenant AND d.status = 'DELETED' "
                        + "AND v.object_deleted_at IS NULL AND (CAST(:document AS UUID) IS NULL OR v.document_id = CAST(:document AS UUID)) "
                        + "ORDER BY v.created_at LIMIT 500")
                .param("tenant", tenant).param("document", document)
                .query((rs, n) -> new DeletableVersion(rs.getObject(1, UUID.class), rs.getString(2))).list();
    }

    void markFileDeleted(UUID tenant, UUID version) {
        jdbc.sql("UPDATE knowledge.document_versions SET object_deleted_at = now() WHERE tenant_id = :tenant AND version_id = :version "
                        + "AND object_deleted_at IS NULL")
                .param("tenant", tenant).param("version", version).update();
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    Optional<DocRow> find(UUID tenant, UUID document) {
        return jdbc.sql(DOC_SELECT + "WHERE d.tenant_id = :tenant AND d.document_id = :document AND d.status <> 'DELETED'")
                .param("tenant", tenant).param("document", document).query(DOC).optional();
    }

    /** Like {@link #find}, but a document the user may not read is reported as absent (404, never 403). */
    Optional<DocRow> findReadable(UUID tenant, UUID document, UUID user, boolean manage) {
        return jdbc.sql(DOC_SELECT + "WHERE d.tenant_id = :tenant AND d.document_id = :document AND d.status <> 'DELETED' " + ACCESS_FILTER)
                .param("tenant", tenant).param("document", document).param("user", user).param("manage", manage)
                .query(DOC).optional();
    }

    Optional<DocRow> findForUpdate(UUID tenant, UUID document) {
        return jdbc.sql(DOC_SELECT + "WHERE d.tenant_id = :tenant AND d.document_id = :document AND d.status <> 'DELETED' FOR UPDATE OF d")
                .param("tenant", tenant).param("document", document).query(DOC).optional();
    }

    List<DocRow> list(UUID tenant, UUID kb, String status, String pattern, UUID user, boolean manage, int limit, int offset) {
        return jdbc.sql(DOC_SELECT + LIST_FILTER + " ORDER BY lower(d.file_name), d.document_id LIMIT :limit OFFSET :offset")
                .param("tenant", tenant).param("kb", kb).param("status", status).param("pattern", pattern)
                .param("user", user).param("manage", manage).param("limit", limit).param("offset", offset).query(DOC).list();
    }

    long count(UUID tenant, UUID kb, String status, String pattern, UUID user, boolean manage) {
        return jdbc.sql("SELECT count(*) FROM knowledge.documents d JOIN knowledge.kb_documents k ON k.tenant_id = d.tenant_id "
                        + "AND k.document_id = d.document_id " + LIST_FILTER)
                .param("tenant", tenant).param("kb", kb).param("status", status).param("pattern", pattern)
                .param("user", user).param("manage", manage).query(Long.class).single();
    }

    List<VersionRow> versions(UUID tenant, UUID document) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + " FROM knowledge.document_versions v WHERE v.tenant_id = :tenant "
                        + "AND v.document_id = :document ORDER BY v.version_number DESC")
                .param("tenant", tenant).param("document", document).query(VERSION).list();
    }

    List<JobRow> jobs(UUID tenant, UUID document) {
        return jdbc.sql("SELECT j.job_id, v.version_number, j.status, j.attempt_count, j.max_attempts, j.error_code, j.created_at, "
                        + "j.finished_at FROM knowledge.ingestion_jobs j JOIN knowledge.document_versions v "
                        + "ON v.tenant_id = j.tenant_id AND v.version_id = j.version_id "
                        + "WHERE j.tenant_id = :tenant AND j.document_id = :document ORDER BY j.created_at DESC, j.job_id LIMIT 50")
                .param("tenant", tenant).param("document", document)
                .query((rs, n) -> new JobRow(rs.getObject("job_id", UUID.class), rs.getInt("version_number"), rs.getString("status"),
                        rs.getInt("attempt_count"), rs.getInt("max_attempts"), rs.getString("error_code"),
                        instant(rs, "created_at"), instant(rs, "finished_at"))).list();
    }

    // ---- worker --------------------------------------------------------------------------------------------------

    Optional<Claim> claim(String worker, int leaseSeconds) {
        return jdbc.sql("SELECT out_job_id, out_tenant_id, out_document_id, out_version_id, out_attempt_number "
                        + "FROM knowledge.claim_ingestion_job(:worker, :lease)")
                .param("worker", worker).param("lease", leaseSeconds)
                .query((rs, n) -> new Claim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getInt(5))).optional();
    }

    Optional<Stored> stored(UUID tenant, UUID version) {
        return jdbc.sql("SELECT mime_type, object_key, size_bytes FROM knowledge.document_versions "
                        + "WHERE tenant_id = :tenant AND version_id = :version")
                .param("tenant", tenant).param("version", version)
                .query((rs, n) -> new Stored(rs.getString(1), rs.getString(2), rs.getLong(3))).optional();
    }

    /** True while this worker still owns the job (its lease may have expired and been taken over). */
    boolean ownsJob(UUID tenant, Claim claim, String worker) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM knowledge.ingestion_jobs WHERE tenant_id = :tenant AND job_id = :job "
                        + "AND status = 'RUNNING' AND locked_by = :worker AND attempt_count = :attempt)")
                .param("tenant", tenant).param("job", claim.jobId()).param("worker", worker).param("attempt", claim.attemptNumber())
                .query(Boolean.class).single();
    }

    void deleteChunks(UUID tenant, UUID version) {
        jdbc.sql("DELETE FROM knowledge.document_chunks WHERE tenant_id = :tenant AND version_id = :version")
                .param("tenant", tenant).param("version", version).update();
    }

    void insertChunks(UUID tenant, UUID document, UUID version, List<TextChunker.Chunk> chunks) {
        List<Object[]> rows = new java.util.ArrayList<>(chunks.size());
        int number = 0;
        for (TextChunker.Chunk c : chunks) {
            rows.add(new Object[] {tenant, document, version, number++, c.content(), c.page(), c.section()});
        }
        template.batchUpdate("INSERT INTO knowledge.document_chunks (tenant_id, document_id, version_id, chunk_number, content, "
                + "page_number, section_path) VALUES (?, ?, ?, ?, ?, ?, ?)", rows);
    }

    void versionReady(UUID tenant, UUID version, Integer pages, int chunks) {
        jdbc.sql("UPDATE knowledge.document_versions SET processing_status = 'READY', error_code = NULL, page_count = :pages, "
                        + "chunk_count = :chunks, indexed_at = NULL, index_attempts = 0, index_next_attempt_at = NULL, "
                        + "index_locked_by = NULL, index_lease_until = NULL WHERE tenant_id = :tenant AND version_id = :version")
                .param("pages", pages).param("chunks", chunks).param("tenant", tenant).param("version", version).update();
    }

    void versionFailed(UUID tenant, UUID version, String errorCode) {
        jdbc.sql("UPDATE knowledge.document_versions SET processing_status = 'FAILED', error_code = :code "
                        + "WHERE tenant_id = :tenant AND version_id = :version")
                .param("code", errorCode).param("tenant", tenant).param("version", version).update();
    }

    void jobSucceeded(UUID tenant, UUID job) {
        jdbc.sql("UPDATE knowledge.ingestion_jobs SET status = 'SUCCEEDED', locked_by = NULL, lease_until = NULL, error_code = NULL, "
                        + "finished_at = now() WHERE tenant_id = :tenant AND job_id = :job")
                .param("tenant", tenant).param("job", job).update();
    }

    void jobFailed(UUID tenant, UUID job, String errorCode) {
        jdbc.sql("UPDATE knowledge.ingestion_jobs SET status = 'FAILED', locked_by = NULL, lease_until = NULL, error_code = :code, "
                        + "finished_at = now() WHERE tenant_id = :tenant AND job_id = :job")
                .param("code", errorCode).param("tenant", tenant).param("job", job).update();
    }

    void jobRescheduled(UUID tenant, UUID job, int delaySeconds) {
        jdbc.sql("UPDATE knowledge.ingestion_jobs SET status = 'QUEUED', locked_by = NULL, lease_until = NULL, error_code = NULL, "
                        + "finished_at = NULL, next_attempt_at = now() + make_interval(secs => :delay) "
                        + "WHERE tenant_id = :tenant AND job_id = :job")
                .param("delay", delaySeconds).param("tenant", tenant).param("job", job).update();
    }

    void attemptFinished(UUID tenant, UUID job, int attempt, boolean succeeded, String errorCode) {
        jdbc.sql("UPDATE knowledge.ingestion_attempts SET outcome = :outcome, error_code = :code, finished_at = now() "
                        + "WHERE tenant_id = :tenant AND job_id = :job AND attempt_number = :attempt AND outcome = 'RUNNING'")
                .param("outcome", succeeded ? "SUCCEEDED" : "FAILED").param("code", errorCode).param("tenant", tenant)
                .param("job", job).param("attempt", attempt).update();
    }

    int maxAttempts(UUID tenant, UUID job) {
        return jdbc.sql("SELECT max_attempts FROM knowledge.ingestion_jobs WHERE tenant_id = :tenant AND job_id = :job")
                .param("tenant", tenant).param("job", job).query(Integer.class).single();
    }
}
