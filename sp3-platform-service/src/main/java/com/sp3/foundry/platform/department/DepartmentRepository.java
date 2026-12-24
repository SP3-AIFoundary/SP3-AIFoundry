package com.sp3.foundry.platform.department;

import com.sp3.foundry.platform.department.DepartmentDtos.MemberResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of departments and their members (EPIC-07). Every call must run inside a transaction on which RlsContext.apply was
 * called; the explicit tenant conditions are a second line of defence next to row-level security.
 */
@Repository
class DepartmentRepository {

    record Row(UUID id, String name, String description, long memberCount, Instant createdAt, Instant updatedAt, long version) {}

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static final String SELECT = "SELECT d.department_id, d.name, d.description, d.created_at, d.updated_at, d.version, "
            + "(SELECT count(*) FROM identity.user_departments m WHERE m.tenant_id = d.tenant_id AND m.department_id = d.department_id) AS members "
            + "FROM identity.departments d ";

    private static final RowMapper<Row> ROW = (rs, n) -> new Row(rs.getObject("department_id", UUID.class), rs.getString("name"),
            rs.getString("description"), rs.getLong("members"), instant(rs, "created_at"), instant(rs, "updated_at"),
            rs.getLong("version"));

    private final JdbcClient jdbc;

    DepartmentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<String> tenantStatus(UUID tenant) {
        return jdbc.sql("SELECT status FROM platform.tenants WHERE tenant_id = :tenant")
                .param("tenant", tenant).query(String.class).optional();
    }

    UUID insert(UUID tenant, String name, String description, UUID actor) {
        return jdbc.sql("INSERT INTO identity.departments (tenant_id, name, description, created_by, updated_by) "
                        + "VALUES (:tenant, :name, :description, :actor, :actor) RETURNING department_id")
                .param("tenant", tenant).param("name", name).param("description", description).param("actor", actor)
                .query(UUID.class).single();
    }

    Optional<Row> find(UUID tenant, UUID id) {
        return jdbc.sql(SELECT + "WHERE d.tenant_id = :tenant AND d.department_id = :id")
                .param("tenant", tenant).param("id", id).query(ROW).optional();
    }

    Optional<Row> findForUpdate(UUID tenant, UUID id) {
        return jdbc.sql(SELECT + "WHERE d.tenant_id = :tenant AND d.department_id = :id FOR UPDATE OF d")
                .param("tenant", tenant).param("id", id).query(ROW).optional();
    }

    List<Row> list(UUID tenant, String pattern, int limit, int offset) {
        return jdbc.sql(SELECT + "WHERE d.tenant_id = :tenant AND (CAST(:pattern AS VARCHAR) IS NULL "
                        + "OR lower(d.name) LIKE lower(CAST(:pattern AS VARCHAR)) ESCAPE '\\') "
                        + "ORDER BY lower(d.name), d.department_id LIMIT :limit OFFSET :offset")
                .param("tenant", tenant).param("pattern", pattern).param("limit", limit).param("offset", offset).query(ROW).list();
    }

    long count(UUID tenant, String pattern) {
        return jdbc.sql("SELECT count(*) FROM identity.departments d WHERE d.tenant_id = :tenant AND (CAST(:pattern AS VARCHAR) IS NULL "
                        + "OR lower(d.name) LIKE lower(CAST(:pattern AS VARCHAR)) ESCAPE '\\')")
                .param("tenant", tenant).param("pattern", pattern).query(Long.class).single();
    }

    void update(UUID tenant, UUID id, String name, String description, UUID actor) {
        jdbc.sql("UPDATE identity.departments SET name = :name, description = :description, updated_by = :actor, version = version + 1 "
                        + "WHERE tenant_id = :tenant AND department_id = :id")
                .param("name", name).param("description", description).param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    /** Bumps the version after a membership change, so that the ETag of the department covers its members. */
    void touch(UUID tenant, UUID id, UUID actor) {
        jdbc.sql("UPDATE identity.departments SET updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND department_id = :id")
                .param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    /** Documents whose access list still names this department. */
    long documentsProtected(UUID tenant, UUID id) {
        return jdbc.sql("SELECT count(DISTINCT document_id) FROM knowledge.document_acl WHERE tenant_id = :tenant AND department_id = :id")
                .param("tenant", tenant).param("id", id).query(Long.class).single();
    }

    /** Assistants whose access list names the department (EPIC-08). */
    long assistantsProtected(UUID tenant, UUID id) {
        return jdbc.sql("SELECT count(DISTINCT assistant_id) FROM assistant.assistant_access WHERE tenant_id = :tenant AND department_id = :id")
                .param("tenant", tenant).param("id", id).query(Long.class).single();
    }

    void delete(UUID tenant, UUID id) {
        jdbc.sql("DELETE FROM identity.departments WHERE tenant_id = :tenant AND department_id = :id")
                .param("tenant", tenant).param("id", id).update();
    }

    List<MemberResponse> members(UUID tenant, UUID id) {
        return jdbc.sql("SELECT u.user_id, u.email, u.display_name, tu.status FROM identity.user_departments m "
                        + "JOIN identity.tenant_users tu ON tu.tenant_id = m.tenant_id AND tu.user_id = m.user_id "
                        + "JOIN identity.users u ON u.user_id = m.user_id "
                        + "WHERE m.tenant_id = :tenant AND m.department_id = :id ORDER BY lower(u.display_name), u.user_id")
                .param("tenant", tenant).param("id", id)
                .query((rs, n) -> new MemberResponse(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4))).list();
    }

    Set<UUID> memberIds(UUID tenant, UUID id) {
        return jdbc.sql("SELECT user_id FROM identity.user_departments WHERE tenant_id = :tenant AND department_id = :id")
                .param("tenant", tenant).param("id", id).query(UUID.class).list().stream().collect(Collectors.toSet());
    }

    /** How many of the users are members of the tenant that may be put into a department (ACTIVE or INVITED). */
    long countUsableMembers(UUID tenant, Collection<UUID> users) {
        if (users.isEmpty()) {
            return 0;
        }
        return jdbc.sql("SELECT count(*) FROM identity.tenant_users WHERE tenant_id = :tenant AND user_id IN (:users) "
                        + "AND status IN ('ACTIVE', 'INVITED')")
                .param("tenant", tenant).param("users", users).query(Long.class).single();
    }

    void addMember(UUID tenant, UUID id, UUID user, UUID actor) {
        jdbc.sql("INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES (:tenant, :user, :id, :actor)")
                .param("tenant", tenant).param("user", user).param("id", id).param("actor", actor).update();
    }

    void removeMembers(UUID tenant, UUID id, Collection<UUID> users) {
        if (users.isEmpty()) {
            return;
        }
        jdbc.sql("DELETE FROM identity.user_departments WHERE tenant_id = :tenant AND department_id = :id AND user_id IN (:users)")
                .param("tenant", tenant).param("id", id).param("users", users).update();
    }
}
