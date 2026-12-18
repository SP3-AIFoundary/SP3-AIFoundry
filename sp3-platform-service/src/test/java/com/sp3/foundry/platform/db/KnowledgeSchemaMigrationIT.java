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
 * Verifies the EPIC-04 migrations (V14..V16) against a real PostgreSQL 16 instance: name and status rules, archive
 * columns, the immutability and archived-read-only triggers, the active-tenant rule, the permission seed, and the
 * least-privilege grants and row-level security of the real (non-owner, non-superuser) runtime role.
 */
class KnowledgeSchemaMigrationIT {

    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa1");
    private static final UUID OTHER_USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa2");
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID TENANT_PENDING = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID TENANT_SUSPENDED = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    private static final String ACTOR = "'" + USER + "', '" + USER + "'";

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        flyway(db).migrate();
        try (Connection c = admin(db)) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES "
                    + "('" + USER + "', 'a@example.test', 'A', 'PLATFORM', 'ACTIVE', 'not-a-real-hash'),"
                    + "('" + OTHER_USER + "', 'b@example.test', 'B', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES "
                    + "('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_PENDING + "', 'P', 'tenant-p', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_SUSPENDED + "', 'S', 'tenant-s', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id IN ('" + TENANT_A + "', '" + TENANT_B + "', '" + TENANT_SUSPENDED + "')");
            exec(c, "UPDATE platform.tenants SET status = 'SUSPENDED' WHERE tenant_id = '" + TENANT_SUSPENDED + "'");
            exec(c, kb(TENANT_A, "Fixture A1"));
            exec(c, kb(TENANT_A, "Fixture A2"));
            exec(c, kb(TENANT_B, "Fixture B1"));
        }
    }

    private static Flyway flyway(TestDatabase d) {
        return Flyway.configure()
                .dataSource(d.jdbcUrl(), d.adminUser(), d.adminPassword())
                .placeholders(Map.of("app_role", d.appRole()))
                .locations("classpath:db/migration")
                .load();
    }

    private static Connection admin(TestDatabase d) throws SQLException {
        return DriverManager.getConnection(d.jdbcUrl(), d.adminUser(), d.adminPassword());
    }

    private static Connection app() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.appRole(), db.appPassword());
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static String kb(UUID tenant, String name) {
        return "INSERT INTO knowledge.knowledge_bases (tenant_id, name, created_by, updated_by) VALUES ('" + tenant + "', '" + name + "', " + ACTOR + ")";
    }

    private static void setTenant(Connection c, String tenant) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true)")) {
            ps.setString(1, tenant);
            ps.execute();
        }
    }

    /** Counts rows as the runtime role inside a transaction with the given tenant context, then rolls back. */
    private static long countAs(String tenant, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, tenant);
            long n = count(c, sql);
            c.rollback();
            return n;
        }
    }

    @Test
    @DisplayName("names: trimmed, 1 to 200 characters, no control characters, unique per tenant ignoring case (archived names stay reserved)")
    void nameRules() throws SQLException {
        try (Connection c = admin(db)) {
            assertThatThrownBy(() -> exec(c, kb(TENANT_A, "fixture a1"))).hasMessageContaining("uq_knowledge_bases_tenant_name");
            assertThatThrownBy(() -> exec(c, kb(TENANT_A, " padded"))).hasMessageContaining("ck_knowledge_bases_name_trimmed");
            assertThatThrownBy(() -> exec(c, kb(TENANT_A, ""))).hasMessageContaining("ck_knowledge_bases_name_trimmed");
            // the column type VARCHAR(200) rejects the 201st character before the CHECK constraint is reached
            assertThatThrownBy(() -> exec(c, kb(TENANT_A, "x".repeat(201)))).hasMessageContaining("value too long for type character varying(200)");
            exec(c, kb(TENANT_A, "y".repeat(200)));
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.knowledge_bases (tenant_id, name, created_by, updated_by) VALUES ('"
                    + TENANT_A + "', E'bad\\x01name', " + ACTOR + ")")).hasMessageContaining("ck_knowledge_bases_name_plain");
            exec(c, kb(TENANT_B, "Fixture A1"));
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.knowledge_bases (tenant_id, name, description, created_by, updated_by) VALUES ('"
                    + TENANT_A + "', 'Long description', '" + "d".repeat(2001) + "', " + ACTOR + ")"))
                    .hasMessageContaining("ck_knowledge_bases_description_length");
            exec(c, "INSERT INTO knowledge.knowledge_bases (tenant_id, name, description, created_by, updated_by) VALUES ('"
                    + TENANT_A + "', 'Max description', '" + "d".repeat(2000) + "', " + ACTOR + ")");
            assertThatThrownBy(() -> exec(c, "INSERT INTO knowledge.knowledge_bases (tenant_id, name, created_by, updated_by) VALUES ('"
                    + TENANT_A + "', 'No such user', '" + TENANT_A + "', '" + TENANT_A + "')")).hasMessageContaining("violates foreign key");
        }
    }

    @Test
    @DisplayName("status and archive columns go together; an archived knowledge base is read-only until restored, and its name stays reserved")
    void lifecycle() throws SQLException {
        try (Connection c = admin(db)) {
            exec(c, kb(TENANT_A, "Lifecycle"));
            String where = " WHERE tenant_id = '" + TENANT_A + "' AND name = 'Lifecycle'";
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET status = 'DELETED'" + where)).hasMessageContaining("ck_knowledge_bases_");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET status = 'ARCHIVED'" + where)).hasMessageContaining("ck_knowledge_bases_archive_columns");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET archived_at = now(), archived_by = '" + USER + "'" + where))
                    .hasMessageContaining("ck_knowledge_bases_archive_columns");
            exec(c, "UPDATE knowledge.knowledge_bases SET status = 'ARCHIVED', archived_by = '" + USER + "', archived_at = now()" + where);
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET name = 'Renamed'" + where)).hasMessageContaining("archived knowledge base cannot be edited");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET description = 'x'" + where)).hasMessageContaining("archived knowledge base cannot be edited");
            assertThatThrownBy(() -> exec(c, kb(TENANT_A, "LIFECYCLE"))).hasMessageContaining("uq_knowledge_bases_tenant_name");
            exec(c, "UPDATE knowledge.knowledge_bases SET status = 'ACTIVE', archived_by = NULL, archived_at = NULL" + where);
            exec(c, "UPDATE knowledge.knowledge_bases SET description = 'edited again', version = version + 1, updated_by = '" + OTHER_USER + "'" + where);
            assertThat(scalar(c, "SELECT (updated_at > created_at)::text FROM knowledge.knowledge_bases" + where)).isEqualTo("true");
        }
    }

    @Test
    @DisplayName("identity is immutable: tenant, id and creation details cannot change")
    void immutability() throws SQLException {
        try (Connection c = admin(db)) {
            String where = " WHERE tenant_id = '" + TENANT_A + "' AND name = 'Fixture A2'";
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET tenant_id = '" + TENANT_B + "'" + where)).hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET kb_id = gen_random_uuid()" + where)).hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET created_by = '" + OTHER_USER + "'" + where)).hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET created_at = now() - interval '1 day'" + where)).hasMessageContaining("immutable");
        }
    }

    @Test
    @DisplayName("writes need an ACTIVE tenant: PENDING and SUSPENDED tenants cannot create or change knowledge bases")
    void activeTenantRule() throws SQLException {
        try (Connection c = admin(db)) {
            assertThatThrownBy(() -> exec(c, kb(TENANT_PENDING, "Pending"))).hasMessageContaining("only be changed while the tenant is ACTIVE");
            assertThatThrownBy(() -> exec(c, kb(TENANT_SUSPENDED, "Suspended"))).hasMessageContaining("only be changed while the tenant is ACTIVE");
            exec(c, "UPDATE platform.tenants SET status = 'SUSPENDED' WHERE tenant_id = '" + TENANT_B + "'");
            try {
                assertThatThrownBy(() -> exec(c, "UPDATE knowledge.knowledge_bases SET description = 'late' WHERE tenant_id = '" + TENANT_B + "'"))
                        .hasMessageContaining("only be changed while the tenant is ACTIVE");
            } finally {
                exec(c, "UPDATE platform.tenants SET status = 'ACTIVE' WHERE tenant_id = '" + TENANT_B + "'");
            }
        }
    }

    @Test
    @DisplayName("seed: tenant roles may read knowledge bases; only owner and admin manage them; platform administrators get nothing")
    void permissionSeed() throws SQLException {
        try (Connection c = admin(db)) {
            String roles = "SELECT string_agg(r.code, ',' ORDER BY r.code) FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) "
                    + "JOIN identity.permissions p USING (permission_id) WHERE p.code = '%s'";
            assertThat(scalar(c, roles.formatted("TENANT_KB_READ"))).isEqualTo("TENANT_ADMIN,TENANT_MEMBER,TENANT_OWNER,TENANT_REVIEWER");
            assertThat(scalar(c, roles.formatted("TENANT_KB_MANAGE"))).isEqualTo("TENANT_ADMIN,TENANT_OWNER");
            assertThat(count(c, "SELECT count(*) FROM identity.permissions WHERE code IN ('TENANT_KB_READ', 'TENANT_KB_MANAGE') AND scope = 'TENANT'")).isEqualTo(2);
            assertThat(count(c, "SELECT count(*) FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) "
                    + "JOIN identity.permissions p USING (permission_id) WHERE r.code = 'PLATFORM_ADMIN' AND p.code LIKE '%KB%'")).isZero();
        }
    }

    @Test
    @DisplayName("runtime role: sees and writes only its own tenant's rows, no context sees nothing, no DELETE or TRUNCATE")
    void grantsAndRowLevelSecurity() throws SQLException {
        String all = "SELECT count(*) FROM knowledge.knowledge_bases";
        assertThat(countAs("", all)).isZero();
        assertThat(countAs(UUID.randomUUID().toString(), all)).isZero();
        assertThat(countAs(TENANT_A.toString(), all)).isGreaterThanOrEqualTo(2);
        assertThat(countAs(TENANT_A.toString(), all + " WHERE tenant_id <> '" + TENANT_A + "'")).isZero();
        assertThat(countAs(TENANT_B.toString(), all + " WHERE tenant_id <> '" + TENANT_B + "'")).isZero();

        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A.toString());
            exec(c, kb(TENANT_A, "Runtime insert"));
            assertThatThrownBy(() -> exec(c, kb(TENANT_B, "Cross tenant"))).hasMessageContaining("row-level security");
            c.rollback();
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            assertThatThrownBy(() -> exec(c, kb(TENANT_A, "No context"))).hasMessageContaining("row-level security");
            c.rollback();
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A.toString());
            try (Statement s = c.createStatement()) {
                assertThat(s.executeUpdate("UPDATE knowledge.knowledge_bases SET description = 'x' WHERE tenant_id = '" + TENANT_B + "'")).isZero();
            }
            c.rollback();
        }
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c, "DELETE FROM knowledge.knowledge_bases")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "TRUNCATE knowledge.knowledge_bases")).hasMessageContaining("permission denied");
        }
        try (Connection c = admin(db)) {
            assertThat(count(c, "SELECT count(*) FROM pg_roles WHERE rolname = '" + db.appRole() + "' AND NOT rolsuper AND NOT rolbypassrls")).isEqualTo(1);
        }
    }
}
