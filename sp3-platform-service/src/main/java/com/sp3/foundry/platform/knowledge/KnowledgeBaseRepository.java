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
}
