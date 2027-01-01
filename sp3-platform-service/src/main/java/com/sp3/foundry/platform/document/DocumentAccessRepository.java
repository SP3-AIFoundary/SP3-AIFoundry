package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.document.DocumentAccessDtos.PrincipalResponse;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the document access lists (EPIC-07). Every call must run inside a transaction on which RlsContext.apply was called;
 * the explicit tenant conditions are a second line of defence next to row-level security.
 */
@Repository
class DocumentAccessRepository {

    record Locked(String accessMode, long version) {}

    private final JdbcClient jdbc;

    DocumentAccessRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Locked> find(UUID tenant, UUID document, boolean forUpdate) {
        return jdbc.sql("SELECT access_mode, version FROM knowledge.documents WHERE tenant_id = :tenant AND document_id = :document AND status <> 'DELETED'"
                        + (forUpdate ? " FOR UPDATE" : ""))
                .param("tenant", tenant).param("document", document)
                .query((rs, n) -> new Locked(rs.getString(1), rs.getLong(2))).optional();
    }

    List<PrincipalResponse> principals(UUID tenant, UUID document) {
        return jdbc.sql("SELECT a.principal_type, COALESCE(a.user_id, a.department_id) AS principal_id, "
                        + "COALESCE(dep.name, u.display_name) AS name, u.email AS email "
                        + "FROM knowledge.document_acl a "
                        + "LEFT JOIN identity.users u ON u.user_id = a.user_id "
                        + "LEFT JOIN identity.departments dep ON dep.tenant_id = a.tenant_id AND dep.department_id = a.department_id "
                        + "WHERE a.tenant_id = :tenant AND a.document_id = :document "
                        + "ORDER BY a.principal_type, lower(COALESCE(dep.name, u.display_name)), 2")
                .param("tenant", tenant).param("document", document)
                .query((rs, n) -> new PrincipalResponse(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4)))
                .list();
    }

    /** How many of the users are members of the tenant that may still get access (ACTIVE or INVITED, not DEACTIVATED). */
    long countUsableMembers(UUID tenant, Collection<UUID> users) {
        if (users.isEmpty()) {
            return 0;
        }
        return jdbc.sql("SELECT count(*) FROM identity.tenant_users WHERE tenant_id = :tenant AND user_id IN (:users) "
                        + "AND status IN ('ACTIVE', 'INVITED')")
                .param("tenant", tenant).param("users", users).query(Long.class).single();
    }

    long countDepartments(UUID tenant, Collection<UUID> departments) {
        if (departments.isEmpty()) {
            return 0;
        }
        return jdbc.sql("SELECT count(*) FROM identity.departments WHERE tenant_id = :tenant AND department_id IN (:departments)")
                .param("tenant", tenant).param("departments", departments).query(Long.class).single();
    }

    /** Sets the mode and bumps the document version. Must come before the rules are inserted (a trigger checks it). */
    void setMode(UUID tenant, UUID document, String mode, UUID actor) {
        jdbc.sql("UPDATE knowledge.documents SET access_mode = :mode, updated_by = :actor, version = version + 1 "
                        + "WHERE tenant_id = :tenant AND document_id = :document")
                .param("mode", mode).param("actor", actor).param("tenant", tenant).param("document", document).update();
    }

    void deleteRules(UUID tenant, UUID document) {
        jdbc.sql("DELETE FROM knowledge.document_acl WHERE tenant_id = :tenant AND document_id = :document")
                .param("tenant", tenant).param("document", document).update();
    }

    void insertUserRule(UUID tenant, UUID document, UUID user, UUID actor) {
        jdbc.sql("INSERT INTO knowledge.document_acl (tenant_id, document_id, principal_type, user_id, created_by) "
                        + "VALUES (:tenant, :document, 'USER', :user, :actor)")
                .param("tenant", tenant).param("document", document).param("user", user).param("actor", actor).update();
    }

    void insertDepartmentRule(UUID tenant, UUID document, UUID department, UUID actor) {
        jdbc.sql("INSERT INTO knowledge.document_acl (tenant_id, document_id, principal_type, department_id, created_by) "
                        + "VALUES (:tenant, :document, 'DEPARTMENT', :department, :actor)")
                .param("tenant", tenant).param("document", document).param("department", department).param("actor", actor).update();
    }
}
