package com.sp3.foundry.platform.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies the EPIC-07 migrations (V22, V23) against a real PostgreSQL: departments, the document access list, the rule
 * knowledge.readable_documents / can_read_document (who may read which document), and the grants and row-level security of the
 * real runtime role. The database user in SP3_TEST_PG_USER must be allowed to create the pgvector extension (V20).
 */
class DocumentAccessSchemaMigrationIT {

    private static final UUID PLATFORM_USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa1");
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID U1 = UUID.fromString("00000000-0000-0000-0000-000000000c01");
    private static final UUID U2 = UUID.fromString("00000000-0000-0000-0000-000000000c02");
    private static final UUID U3 = UUID.fromString("00000000-0000-0000-0000-000000000c03");
    private static final UUID U_DEACTIVATED = UUID.fromString("00000000-0000-0000-0000-000000000c04");
    private static final UUID U_OTHER_TENANT = UUID.fromString("00000000-0000-0000-0000-000000000c05");
    private static final UUID U_INVITED = UUID.fromString("00000000-0000-0000-0000-000000000c06");
    private static final UUID DEPT_A = UUID.fromString("00000000-0000-0000-0000-000000000d01");
    private static final UUID DEPT_UNUSED = UUID.fromString("00000000-0000-0000-0000-000000000d02");
    private static final UUID DEPT_B = UUID.fromString("00000000-0000-0000-0000-000000000d03");
    private static final UUID DOC_OPEN = UUID.fromString("00000000-0000-0000-0000-000000000f01");
    private static final UUID DOC_USER = UUID.fromString("00000000-0000-0000-0000-000000000f02");
    private static final UUID DOC_DEPT = UUID.fromString("00000000-0000-0000-0000-000000000f03");
    private static final UUID DOC_EMPTY = UUID.fromString("00000000-0000-0000-0000-000000000f04");
    private static final UUID DOC_B = UUID.fromString("00000000-0000-0000-0000-000000000f05");
    private static final String ACTOR = "'" + PLATFORM_USER + "', '" + PLATFORM_USER + "'";

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        Flyway.configure().dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole())).locations("classpath:db/migration").load().migrate();
        try (Connection c = admin()) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES "
                    + "('" + PLATFORM_USER + "', 'pa@example.test', 'PA', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            for (Object[] u : new Object[][] {{U1, "u1"}, {U2, "u2"}, {U3, "u3"}, {U_DEACTIVATED, "u4"}, {U_OTHER_TENANT, "ub"}}) {
                exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES "
                        + "('" + u[0] + "', '" + u[1] + "@example.test', '" + u[1] + "', 'TENANT', 'ACTIVE', 'not-a-real-hash')");
            }
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status) VALUES "
                    + "('" + U_INVITED + "', 'ui@example.test', 'ui', 'TENANT', 'INVITED')");
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES "
                    + "('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE'");
            exec(c, "INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES "
                    + "('" + TENANT_A + "', '" + U1 + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U2 + "', 'ACTIVE'), "
                    + "('" + TENANT_A + "', '" + U3 + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U_DEACTIVATED + "', 'ACTIVE'), "
                    + "('" + TENANT_A + "', '" + U_INVITED + "', 'INVITED'), ('" + TENANT_B + "', '" + U_OTHER_TENANT + "', 'ACTIVE')");
            exec(c, "UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE user_id = '" + U_DEACTIVATED + "'");
            exec(c, department(DEPT_A, TENANT_A, "Finance"));
            exec(c, department(DEPT_UNUSED, TENANT_A, "Legal"));
            exec(c, department(DEPT_B, TENANT_B, "Finance"));
            exec(c, "INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES "
                    + "('" + TENANT_A + "', '" + U2 + "', '" + DEPT_A + "', '" + PLATFORM_USER + "'), "
                    + "('" + TENANT_A + "', '" + U_DEACTIVATED + "', '" + DEPT_A + "', '" + PLATFORM_USER + "')");
            exec(c, document(DOC_OPEN, TENANT_A, "open.pdf"));
            exec(c, document(DOC_USER, TENANT_A, "user.pdf"));
            exec(c, document(DOC_DEPT, TENANT_A, "dept.pdf"));
            exec(c, document(DOC_EMPTY, TENANT_A, "empty.pdf"));
            exec(c, document(DOC_B, TENANT_B, "b.pdf"));
            exec(c, "UPDATE knowledge.documents SET access_mode = 'RESTRICTED' WHERE document_id IN ('" + DOC_USER + "', '" + DOC_DEPT + "', '" + DOC_EMPTY + "')");
            exec(c, userRule(TENANT_A, DOC_USER, U1));
            exec(c, departmentRule(TENANT_A, DOC_DEPT, DEPT_A));
        }
    }

    private static Connection admin() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.adminUser(), db.adminPassword());
    }

    private static Connection app() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.appRole(), db.appPassword());
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static String scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static void setTenant(Connection c, UUID tenant) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true)")) {
            ps.setString(1, tenant.toString());
            ps.execute();
        }
    }

    private static String department(UUID id, UUID tenant, String name) {
        return "INSERT INTO identity.departments (department_id, tenant_id, name, created_by, updated_by) VALUES ('" + id + "', '" + tenant + "', '" + name + "', " + ACTOR + ")";
    }

    private static String document(UUID id, UUID tenant, String name) {
        return "INSERT INTO knowledge.documents (document_id, tenant_id, file_name, created_by, updated_by) VALUES ('" + id + "', '" + tenant + "', '" + name + "', " + ACTOR + ")";
    }

    private static String userRule(UUID tenant, UUID doc, UUID user) {
        return "INSERT INTO knowledge.document_acl (tenant_id, document_id, principal_type, user_id, created_by) VALUES ('" + tenant + "', '" + doc + "', 'USER', '" + user + "', '" + PLATFORM_USER + "')";
    }

    private static String departmentRule(UUID tenant, UUID doc, UUID department) {
        return "INSERT INTO knowledge.document_acl (tenant_id, document_id, principal_type, department_id, created_by) VALUES ('" + tenant + "', '" + doc + "', 'DEPARTMENT', '" + department + "', '" + PLATFORM_USER + "')";
    }

    /** Runs the rule as the runtime role with the given tenant in force and returns the readable document ids, comma separated and sorted. */
    private static String readable(UUID tenantInForce, UUID askTenant, UUID user) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            if (tenantInForce != null) {
                setTenant(c, tenantInForce);
            }
            String u = user == null ? "NULL::uuid" : "'" + user + "'";
            String result = scalar(c, "SELECT coalesce(string_agg(r.document_id::text, ',' ORDER BY r.document_id), 'none') FROM knowledge.readable_documents('" + askTenant + "', " + u + ") r");
            c.rollback();
            return result;
        }
    }

    private static boolean canRead(UUID tenantInForce, UUID askTenant, UUID doc, UUID user) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            if (tenantInForce != null) {
                setTenant(c, tenantInForce);
            }
            String u = user == null ? "NULL::uuid" : "'" + user + "'";
            String d = doc == null ? "NULL::uuid" : "'" + doc + "'";
            // PostgreSQL gives a boolean as "t" or "f" through getString
            boolean result = "t".equals(scalar(c, "SELECT knowledge.can_read_document('" + askTenant + "', " + d + ", " + u + ")"));
            c.rollback();
            return result;
        }
    }

    @Test
    @DisplayName("documents default to TENANT; rows need a RESTRICTED document; principal shape, permission, duplicates")
    void accessListRules() throws SQLException {
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT access_mode FROM knowledge.documents WHERE document_id = '" + DOC_OPEN + "'")).isEqualTo("TENANT");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.documents SET access_mode = 'SECRET' WHERE document_id = '" + DOC_OPEN + "'")).hasMessageContaining("ck_documents_access_mode");
            assertThatThrownBy(() -> exec(c, userRule(TENANT_A, DOC_OPEN, U1))).hasMessageContaining("must be RESTRICTED");
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.document_acl (tenant_id, document_id, principal_type, user_id, department_id, created_by) VALUES ('"
                    + TENANT_A + "', '" + DOC_USER + "', 'USER', '" + U2 + "', '" + DEPT_A + "', '" + PLATFORM_USER + "')")).hasMessageContaining("ck_document_acl_principal");
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.document_acl (tenant_id, document_id, principal_type, user_id, created_by) VALUES ('"
                    + TENANT_A + "', '" + DOC_USER + "', 'DEPARTMENT', '" + U2 + "', '" + PLATFORM_USER + "')")).hasMessageContaining("ck_document_acl_principal");
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.document_acl (tenant_id, document_id, principal_type, user_id, permission, created_by) VALUES ('"
                    + TENANT_A + "', '" + DOC_USER + "', 'USER', '" + U2 + "', 'WRITE', '" + PLATFORM_USER + "')")).hasMessageContaining("ck_document_acl_permission");
            assertThatThrownBy(() -> exec(c, userRule(TENANT_A, DOC_USER, U1))).hasMessageContaining("uq_document_acl_user");
            assertThatThrownBy(() -> exec(c, departmentRule(TENANT_A, DOC_DEPT, DEPT_A))).hasMessageContaining("uq_document_acl_department");
        }
    }

    @Test
    @DisplayName("tenant keys: a user, department or document of another tenant cannot be linked")
    void tenantKeys() throws SQLException {
        try (Connection c = admin()) {
            assertThatThrownBy(() -> exec(c, userRule(TENANT_A, DOC_USER, U_OTHER_TENANT))).hasMessageContaining("fk_document_acl_user");
            assertThatThrownBy(() -> exec(c, departmentRule(TENANT_A, DOC_USER, DEPT_B))).hasMessageContaining("fk_document_acl_department");
            assertThatThrownBy(() -> exec(c, userRule(TENANT_B, DOC_USER, U_OTHER_TENANT))).satisfiesAnyOf(
                    e -> assertThat(e).hasMessageContaining("fk_document_acl_document"), e -> assertThat(e).hasMessageContaining("must be RESTRICTED"));
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES ('"
                    + TENANT_A + "', '" + U_OTHER_TENANT + "', '" + DEPT_A + "', '" + PLATFORM_USER + "')")).hasMessageContaining("fk_user_departments_member");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES ('"
                    + TENANT_A + "', '" + U1 + "', '" + DEPT_B + "', '" + PLATFORM_USER + "')")).hasMessageContaining("fk_user_departments_department");
        }
    }

    @Test
    @DisplayName("departments: name unique per tenant ignoring case, plain names; one that protects a document cannot be deleted")
    void departments() throws SQLException {
        try (Connection c = admin()) {
            assertThatThrownBy(() -> exec(c, department(UUID.randomUUID(), TENANT_A, "FINANCE"))).hasMessageContaining("uq_departments_tenant_name");
            assertThatThrownBy(() -> exec(c, department(UUID.randomUUID(), TENANT_A, " Ops"))).hasMessageContaining("ck_departments_name");
            assertThatThrownBy(() -> exec(c, department(UUID.randomUUID(), TENANT_A, ""))).hasMessageContaining("ck_departments_name");
            assertThatThrownBy(() -> exec(c, "DELETE FROM identity.departments WHERE department_id = '" + DEPT_A + "'")).hasMessageContaining("fk_document_acl_department");
            UUID temp = UUID.randomUUID();
            exec(c, department(temp, TENANT_A, "Temporary"));
            exec(c, "INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES ('" + TENANT_A + "', '" + U3 + "', '" + temp + "', '" + PLATFORM_USER + "')");
            exec(c, "DELETE FROM identity.departments WHERE department_id = '" + temp + "'");
            assertThat(scalar(c, "SELECT count(*) FROM identity.user_departments WHERE department_id = '" + temp + "'")).isEqualTo("0");
        }
    }

    @Test
    @DisplayName("rule: who may read which document (TENANT, user, department, empty RESTRICTED, deactivated, invited, other tenant, NULL)")
    void readRule() throws SQLException {
        assertThat(readable(TENANT_A, TENANT_A, U1)).isEqualTo(sorted(DOC_OPEN, DOC_USER));
        assertThat(readable(TENANT_A, TENANT_A, U2)).isEqualTo(sorted(DOC_OPEN, DOC_DEPT));
        assertThat(readable(TENANT_A, TENANT_A, U3)).isEqualTo(DOC_OPEN.toString());
        assertThat(readable(TENANT_A, TENANT_A, U_DEACTIVATED)).isEqualTo("none");
        assertThat(readable(TENANT_A, TENANT_A, U_INVITED)).isEqualTo("none");
        assertThat(readable(TENANT_A, TENANT_A, U_OTHER_TENANT)).isEqualTo("none");
        assertThat(readable(TENANT_A, TENANT_A, PLATFORM_USER)).isEqualTo("none");
        assertThat(readable(TENANT_A, TENANT_A, null)).isEqualTo("none");
        assertThat(readable(TENANT_B, TENANT_B, U_OTHER_TENANT)).isEqualTo(DOC_B.toString());
        assertThat(readable(TENANT_B, TENANT_B, U1)).isEqualTo("none");

        assertThat(canRead(TENANT_A, TENANT_A, DOC_OPEN, U3)).isTrue();
        assertThat(canRead(TENANT_A, TENANT_A, DOC_USER, U2)).isFalse();
        assertThat(canRead(TENANT_A, TENANT_A, DOC_DEPT, U1)).isFalse();
        assertThat(canRead(TENANT_A, TENANT_A, DOC_EMPTY, U1)).as("RESTRICTED without rows is readable by nobody").isFalse();
        assertThat(canRead(TENANT_A, TENANT_A, DOC_B, U1)).isFalse();
        assertThat(canRead(TENANT_A, TENANT_A, null, U1)).isFalse();
        assertThat(canRead(TENANT_A, TENANT_A, UUID.randomUUID(), U1)).isFalse();
    }

    @Test
    @DisplayName("rule: asking about another tenant, or with no tenant in force, gives nothing")
    void tenantInForceDecides() throws SQLException {
        assertThat(readable(TENANT_B, TENANT_A, U1)).as("tenant B in force, asking for tenant A").isEqualTo("none");
        assertThat(readable(TENANT_A, TENANT_B, U_OTHER_TENANT)).as("tenant A in force, asking for tenant B").isEqualTo("none");
        assertThat(readable(null, TENANT_A, U1)).as("no tenant in force").isEqualTo("none");
    }

    @Test
    @DisplayName("rule: membership and list changes take effect at once, nothing is cached")
    void changesTakeEffectAtOnce() throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A);
            String ask = "SELECT knowledge.can_read_document('" + TENANT_A + "', '" + DOC_DEPT + "', '" + U3 + "')";
            assertThat(scalar(c, ask)).isEqualTo("f");
            exec(c, "INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES ('" + TENANT_A + "', '" + U3 + "', '" + DEPT_A + "', '" + PLATFORM_USER + "')");
            assertThat(scalar(c, ask)).isEqualTo("t");
            exec(c, "DELETE FROM identity.user_departments WHERE user_id = '" + U3 + "' AND department_id = '" + DEPT_A + "'");
            assertThat(scalar(c, ask)).isEqualTo("f");
            exec(c, userRule(TENANT_A, DOC_DEPT, U3));
            assertThat(scalar(c, ask)).isEqualTo("t");
            exec(c, "DELETE FROM knowledge.document_acl WHERE document_id = '" + DOC_DEPT + "' AND user_id = '" + U3 + "'");
            assertThat(scalar(c, ask)).isEqualTo("f");
            c.rollback();
        }
    }

    @Test
    @DisplayName("plan: the rule is folded into the query (no per-row function call)")
    void ruleIsInlined() throws SQLException {
        try (Connection c = app(); Statement s = c.createStatement()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A);
            StringBuilder plan = new StringBuilder();
            try (ResultSet rs = s.executeQuery("EXPLAIN (VERBOSE, COSTS OFF) SELECT d.document_id FROM knowledge.documents d "
                    + "JOIN knowledge.readable_documents('" + TENANT_A + "', '" + U1 + "') r ON r.document_id = d.document_id")) {
                while (rs.next()) {
                    plan.append(rs.getString(1)).append('\n');
                }
            }
            c.rollback();
            assertThat(plan.toString()).doesNotContain("readable_documents");
        }
    }

    @Test
    @DisplayName("grants and row-level security of the runtime role")
    void grantsAndRowLevelSecurity() throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            assertThat(scalar(c, "SELECT count(*) FROM identity.departments")).as("no tenant in force").isEqualTo("0");
            setTenant(c, TENANT_A);
            assertThat(scalar(c, "SELECT count(*) FROM identity.departments")).isEqualTo("2");
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.document_acl")).isEqualTo("2");
            assertThat(scalar(c, "SELECT count(*) FROM identity.user_departments")).isEqualTo("2");
            c.rollback();

            setTenant(c, TENANT_B);
            assertThat(scalar(c, "SELECT count(*) FROM identity.departments")).isEqualTo("1");
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.document_acl")).isEqualTo("0");
            assertThat(scalar(c, "SELECT count(*) FROM identity.user_departments")).isEqualTo("0");
            assertThatThrownBy(() -> exec(c, department(UUID.randomUUID(), TENANT_A, "Intruders"))).hasMessageContaining("row-level security");
            c.rollback();

            setTenant(c, TENANT_A);
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.document_acl SET permission = 'READ'")).hasMessageContaining("permission denied");
            c.rollback();
            setTenant(c, TENANT_A);
            assertThatThrownBy(() -> exec(c, "UPDATE identity.user_departments SET added_by = '" + PLATFORM_USER + "'")).hasMessageContaining("permission denied");
            c.rollback();

            setTenant(c, TENANT_A);
            exec(c, "UPDATE identity.departments SET description = 'x' WHERE department_id = '" + DEPT_A + "'");
            exec(c, "UPDATE knowledge.documents SET access_mode = 'RESTRICTED' WHERE document_id = '" + DOC_OPEN + "'");
            exec(c, userRule(TENANT_A, DOC_OPEN, U3));
            exec(c, "DELETE FROM knowledge.document_acl WHERE document_id = '" + DOC_OPEN + "'");
            exec(c, "UPDATE knowledge.documents SET access_mode = 'TENANT' WHERE document_id = '" + DOC_OPEN + "'");
            assertThatThrownBy(() -> exec(c, "DELETE FROM identity.departments WHERE department_id = '" + DEPT_A + "'")).hasMessageContaining("fk_document_acl_department");
            c.rollback();
        }
    }

    private static String sorted(UUID a, UUID b) {
        return a.toString().compareTo(b.toString()) < 0 ? a + "," + b : b + "," + a;
    }
}
