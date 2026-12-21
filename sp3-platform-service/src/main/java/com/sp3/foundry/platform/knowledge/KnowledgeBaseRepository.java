package com.sp3.foundry.platform.knowledge;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the knowledge bases. Every call must run inside a transaction on which RlsContext.apply was called; the
 * explicit tenant condition is a second line of defence next to the row-level-security policy.
 */
@Repository
class KnowledgeBaseRepository {

    record Row(UUID id, String name, String description, String status, Instant createdAt, Instant updatedAt,
               Instant archivedAt, long version) {}

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static final String COLUMNS = "kb_id, name, description, status, created_at, updated_at, archived_at, version";

    private static final RowMapper<Row> ROW = (rs, n) -> new Row(rs.getObject("kb_id", UUID.class), rs.getString("name"),
            rs.getString("description"), rs.getString("status"), instant(rs, "created_at"), instant(rs, "updated_at"),
            instant(rs, "archived_at"), rs.getLong("version"));

    private static final String FILTER = "WHERE tenant_id = :tenant "
            + "AND (CAST(:status AS VARCHAR) IS NULL OR status = CAST(:status AS VARCHAR)) "
            + "AND (CAST(:pattern AS VARCHAR) IS NULL OR lower(name) LIKE lower(CAST(:pattern AS VARCHAR)) ESCAPE '\\')";

    private final JdbcClient jdbc;

    KnowledgeBaseRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<String> tenantStatus(UUID tenant) {
        return jdbc.sql("SELECT status FROM platform.tenants WHERE tenant_id = :tenant")
                .param("tenant", tenant).query(String.class).optional();
    }

    UUID insert(UUID tenant, String name, String description, UUID actor) {
        return jdbc.sql("INSERT INTO knowledge.knowledge_bases (tenant_id, name, description, created_by, updated_by) "
                        + "VALUES (:tenant, :name, :description, :actor, :actor) RETURNING kb_id")
                .param("tenant", tenant).param("name", name).param("description", description).param("actor", actor)
                .query(UUID.class).single();
    }

    Optional<Row> find(UUID tenant, UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND kb_id = :id")
                .param("tenant", tenant).param("id", id).query(ROW).optional();
    }

    Optional<Row> findForUpdate(UUID tenant, UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND kb_id = :id FOR UPDATE")
                .param("tenant", tenant).param("id", id).query(ROW).optional();
    }

    List<Row> list(UUID tenant, String status, String pattern, int limit, int offset) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM knowledge.knowledge_bases " + FILTER
                        + " ORDER BY lower(name), kb_id LIMIT :limit OFFSET :offset")
                .param("tenant", tenant).param("status", status).param("pattern", pattern)
                .param("limit", limit).param("offset", offset).query(ROW).list();
    }

    long count(UUID tenant, String status, String pattern) {
        return jdbc.sql("SELECT count(*) FROM knowledge.knowledge_bases " + FILTER)
                .param("tenant", tenant).param("status", status).param("pattern", pattern).query(Long.class).single();
    }

    void update(UUID tenant, UUID id, String name, String description, UUID actor) {
        jdbc.sql("UPDATE knowledge.knowledge_bases SET name = :name, description = :description, updated_by = :actor, "
                        + "version = version + 1 WHERE tenant_id = :tenant AND kb_id = :id")
                .param("name", name).param("description", description).param("actor", actor)
                .param("tenant", tenant).param("id", id).update();
    }

    void archive(UUID tenant, UUID id, UUID actor) {
        jdbc.sql("UPDATE knowledge.knowledge_bases SET status = 'ARCHIVED', archived_by = :actor, archived_at = now(), "
                        + "updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND kb_id = :id")
                .param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    void restore(UUID tenant, UUID id, UUID actor) {
        jdbc.sql("UPDATE knowledge.knowledge_bases SET status = 'ACTIVE', archived_by = NULL, archived_at = NULL, "
                        + "updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND kb_id = :id")
                .param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    // ---- embedding model and indexing (EPIC-06) ------------------------------------------------------------------

    record IndexingCounts(long indexed, long waiting, long processing, long failed) {}

    Optional<UUID> embeddingConfig(UUID tenant, UUID id) {
        return jdbc.sql("SELECT embedding_config_id FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND kb_id = :id")
                .param("tenant", tenant).param("id", id).query((rs, n) -> rs.getObject(1, UUID.class)).list().stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    void setEmbeddingConfig(UUID tenant, UUID id, UUID configId, UUID actor) {
        jdbc.sql("UPDATE knowledge.knowledge_bases SET embedding_config_id = :config, updated_by = :actor, version = version + 1 "
                        + "WHERE tenant_id = :tenant AND kb_id = :id")
                .param("config", configId).param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    /** Bumps the version without changing anything else (a re-index with the same model). */
    void touch(UUID tenant, UUID id, UUID actor) {
        jdbc.sql("UPDATE knowledge.knowledge_bases SET updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND kb_id = :id")
                .param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    boolean hasVectors(UUID tenant, UUID id) {
        Boolean found = jdbc.sql("SELECT EXISTS (SELECT 1 FROM knowledge.chunk_embeddings e JOIN knowledge.kb_documents kd "
                        + "ON kd.tenant_id = e.tenant_id AND kd.document_id = e.document_id WHERE kd.tenant_id = :tenant AND kd.kb_id = :id)")
                .param("tenant", tenant).param("id", id).query(Boolean.class).single();
        return Boolean.TRUE.equals(found);
    }

    /** Deletes every vector of the knowledge base; returns how many documents had some. */
    int clearVectors(UUID tenant, UUID id) {
        return jdbc.sql("DELETE FROM knowledge.chunk_embeddings WHERE tenant_id = :tenant AND document_id IN "
                        + "(SELECT document_id FROM knowledge.kb_documents WHERE tenant_id = :tenant AND kb_id = :id)")
                .param("tenant", tenant).param("id", id).update();
    }

    /** INDEXED versions go back to READY so that the indexing worker picks them up again. Returns how many. */
    int resetIndexed(UUID tenant, UUID id) {
        return jdbc.sql("UPDATE knowledge.document_versions v SET processing_status = 'READY', indexed_at = NULL, index_attempts = 0, "
                        + "index_next_attempt_at = NULL, index_locked_by = NULL, index_lease_until = NULL "
                        + "WHERE v.tenant_id = :tenant AND v.processing_status = 'INDEXED' AND v.document_id IN "
                        + "(SELECT document_id FROM knowledge.kb_documents WHERE tenant_id = :tenant AND kb_id = :id)")
                .param("tenant", tenant).param("id", id).update();
    }

    IndexingCounts indexingCounts(UUID tenant, UUID id) {
        return jdbc.sql("SELECT count(*) FILTER (WHERE v.processing_status = 'INDEXED'), "
                        + "count(*) FILTER (WHERE v.processing_status = 'READY'), "
                        + "count(*) FILTER (WHERE v.processing_status IN ('UPLOADED', 'QUEUED', 'PROCESSING')), "
                        + "count(*) FILTER (WHERE v.processing_status = 'FAILED') "
                        + "FROM knowledge.kb_documents kd "
                        + "JOIN knowledge.documents d ON d.tenant_id = kd.tenant_id AND d.document_id = kd.document_id AND d.status = 'ACTIVE' "
                        + "JOIN knowledge.document_versions v ON v.tenant_id = d.tenant_id AND v.version_id = d.current_version_id "
                        + "WHERE kd.tenant_id = :tenant AND kd.kb_id = :id")
                .param("tenant", tenant).param("id", id)
                .query((rs, n) -> new IndexingCounts(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))).single();
    }
}
