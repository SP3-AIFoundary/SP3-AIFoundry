package com.sp3.foundry.platform.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import com.sp3.foundry.platform.testsupport.TestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies the EPIC-01 Flyway migrations (V1..V5) against a real PostgreSQL 16 instance:
 * constraints, lifecycle guard, append-only audit and least-privilege runtime grants.
 * The database and runtime role are throwaway objects created by {@link TestDatabase}
 * (Testcontainers, or an external local server when SP3_TEST_PG_URL is set).
 */
class TenantSchemaMigrationIT {

    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    private static TestDatabase db;

    @BeforeAll
    static void migrate() {
        db = TestDatabase.create();
        Flyway.configure()
                .dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole()))
                .locations("classpath:db/migration")
                .load()
                .migrate();
        // EPIC-02 added foreign keys from the actor columns to identity.users: the actor must be a real user.
        try (Connection c = admin()) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('"
                    + ACTOR + "', 'actor@example.test', 'Test actor', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Connection admin() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.adminUser(), db.adminPassword());
    }

    private static Connection app() throws SQLException {
        return DriverManager.getConnection(db.jdbcUrl(), db.appRole(), db.appPassword());
    }

    private static UUID insertTenant(Connection c, String slug) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO platform.tenants (name, slug, owner_contact_email, created_by, updated_by) "
                        + "VALUES (?, ?, ?, ?, ?) RETURNING tenant_id")) {
            ps.setString(1, "Tenant " + slug);
            ps.setString(2, slug);
            ps.setString(3, "owner@example.test");
            ps.setObject(4, ACTOR);
            ps.setObject(5, ACTOR);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return (UUID) rs.getObject(1);
            }
        }
    }

    private static void setStatus(Connection c, UUID id, String status) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE platform.tenants SET status = ? WHERE tenant_id = ?")) {
            ps.setString(1, status);
            ps.setObject(2, id);
            ps.executeUpdate();
        }
    }

    private static String status(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT status FROM platform.tenants WHERE tenant_id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    @Test
    @DisplayName("new tenant gets a generated id and PENDING status")
    void defaults() throws SQLException {
        try (Connection c = app()) {
            UUID id = insertTenant(c, "acme-defaults");
            assertThat(id).isNotNull();
            assertThat(status(c, id)).isEqualTo("PENDING");
        }
    }

    @Test
    @DisplayName("duplicate slug is rejected")
    void duplicateSlug() throws SQLException {
        try (Connection c = app()) {
            insertTenant(c, "acme-duplicate");
            assertThatThrownBy(() -> insertTenant(c, "acme-duplicate"))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("uq_tenants_slug");
        }
    }

    @Test
    @DisplayName("invalid slug formats are rejected")
    void invalidSlugs() throws SQLException {
        try (Connection c = app()) {
            for (String bad : new String[] {"AB-Upper", "ab", "-leading", "trailing-", "double--dash", "has space"}) {
                assertThatThrownBy(() -> insertTenant(c, bad))
                        .as("slug '%s'", bad)
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("ck_tenants_slug_format");
            }
            // 64 characters exceeds the VARCHAR(63) column itself, so it is rejected by the type before the CHECK runs.
            assertThatThrownBy(() -> insertTenant(c, "a".repeat(64)))
                    .isInstanceOf(SQLException.class)
                    .hasMessageContaining("value too long");
        }
    }

    @Test
    @DisplayName("blank name, unknown status and non-normalised owner email are rejected")
    void invalidData() throws SQLException {
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c,
                    "INSERT INTO platform.tenants (name, slug, owner_contact_email, created_by, updated_by) VALUES "
                            + "('   ', 'blank-name', 'o@example.test', gen_random_uuid(), gen_random_uuid())"))
                    .hasMessageContaining("ck_tenants_name_not_blank");
            assertThatThrownBy(() -> exec(c,
                    "INSERT INTO platform.tenants (name, slug, status, owner_contact_email, created_by, updated_by) VALUES "
                            + "('X', 'bad-status', 'DELETED', 'o@example.test', gen_random_uuid(), gen_random_uuid())"))
                    .hasMessageContaining("ck_tenants_status");
            assertThatThrownBy(() -> exec(c,
                    "INSERT INTO platform.tenants (name, slug, owner_contact_email, created_by, updated_by) VALUES "
                            + "('X', 'bad-email', 'Owner@Example.test', gen_random_uuid(), gen_random_uuid())"))
                    .hasMessageContaining("ck_tenants_owner_email_normalised");
        }
    }

    @Test
    @DisplayName("every approved lifecycle transition succeeds")
    void allowedTransitions() throws SQLException {
        try (Connection c = app()) {
            UUID a = insertTenant(c, "life-pending-active");
            setStatus(c, a, "ACTIVE");
            setStatus(c, a, "SUSPENDED");
            setStatus(c, a, "ACTIVE");
            setStatus(c, a, "CLOSED");
            assertThat(status(c, a)).isEqualTo("CLOSED");

            UUID b = insertTenant(c, "life-pending-closed");
            setStatus(c, b, "CLOSED");
            assertThat(status(c, b)).isEqualTo("CLOSED");

            UUID d = insertTenant(c, "life-suspended-closed");
            setStatus(c, d, "ACTIVE");
            setStatus(c, d, "SUSPENDED");
            setStatus(c, d, "CLOSED");
            assertThat(status(c, d)).isEqualTo("CLOSED");
        }
    }

    @Test
    @DisplayName("CLOSED tenants can never be reactivated or moved")
    void closedIsTerminal() throws SQLException {
        try (Connection c = app()) {
            UUID id = insertTenant(c, "closed-terminal");
            setStatus(c, id, "CLOSED");
            for (String target : new String[] {"ACTIVE", "SUSPENDED", "PENDING"}) {
                assertThatThrownBy(() -> setStatus(c, id, target))
                        .as("CLOSED -> %s", target)
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("Invalid tenant status transition");
            }
            assertThat(status(c, id)).isEqualTo("CLOSED");
        }
    }

    @Test
    @DisplayName("other invalid jumps are rejected (PENDING->SUSPENDED, ACTIVE->PENDING)")
    void invalidJumps() throws SQLException {
        try (Connection c = app()) {
            UUID id = insertTenant(c, "invalid-jumps");
            assertThatThrownBy(() -> setStatus(c, id, "SUSPENDED")).hasMessageContaining("Invalid tenant status transition");
            setStatus(c, id, "ACTIVE");
            assertThatThrownBy(() -> setStatus(c, id, "PENDING")).hasMessageContaining("Invalid tenant status transition");
        }
    }

    @Test
    @DisplayName("updated_at advances on update")
    void updatedAtTrigger() throws SQLException {
        try (Connection c = app()) {
            UUID id = insertTenant(c, "updated-at");
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT updated_at FROM platform.tenants WHERE tenant_id = ?")) {
                ps.setObject(1, id);
                java.sql.Timestamp before;
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    before = rs.getTimestamp(1);
                }
                exec(c, "SELECT pg_sleep(0.05)");
                try (PreparedStatement up = c.prepareStatement("UPDATE platform.tenants SET name = 'Renamed' WHERE tenant_id = ?")) {
                    up.setObject(1, id);
                    up.executeUpdate();
                }
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    assertThat(rs.getTimestamp(1)).isAfter(before);
                }
            }
        }
    }

    @Test
    @DisplayName("tenant_settings: unique per tenant+key, tenant FK enforced")
    void tenantSettings() throws SQLException {
        try (Connection c = app()) {
            UUID t1 = insertTenant(c, "settings-one");
            UUID t2 = insertTenant(c, "settings-two");
            exec(c, "INSERT INTO platform.tenant_settings (tenant_id, setting_key, setting_value) VALUES ('" + t1 + "', 'ui.locale', 'en-IN')");
            // same key for a different tenant is fine (isolation per tenant)
            exec(c, "INSERT INTO platform.tenant_settings (tenant_id, setting_key, setting_value) VALUES ('" + t2 + "', 'ui.locale', 'en-GB')");
            assertThatThrownBy(() -> exec(c,
                    "INSERT INTO platform.tenant_settings (tenant_id, setting_key, setting_value) VALUES ('" + t1 + "', 'ui.locale', 'x')"))
                    .hasMessageContaining("uq_tenant_settings_tenant_key");
            assertThatThrownBy(() -> exec(c,
                    "INSERT INTO platform.tenant_settings (tenant_id, setting_key, setting_value) VALUES (gen_random_uuid(), 'ui.locale', 'x')"))
                    .hasMessageContaining("violates foreign key constraint");
        }
    }

    @Test
    @DisplayName("audit_logs accepts inserts but rejects update, delete and truncate for the runtime role")
    void auditAppendOnlyForRuntimeRole() throws SQLException {
        try (Connection c = app()) {
            UUID id = insertTenant(c, "audit-runtime");
            exec(c, "INSERT INTO governance.audit_logs (tenant_id, actor_user_id, action, resource_type, resource_id, outcome, details_json) "
                    + "VALUES ('" + id + "', '" + ACTOR + "', 'TENANT_STATUS_CHANGED', 'TENANT', '" + id + "', 'SUCCESS', "
                    + "'{\"from\":\"PENDING\",\"to\":\"ACTIVE\"}')");
            assertThatThrownBy(() -> exec(c, "UPDATE governance.audit_logs SET outcome = 'FAILURE'"))
                    .hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "DELETE FROM governance.audit_logs"))
                    .hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "TRUNCATE governance.audit_logs"))
                    .hasMessageContaining("permission denied");
        }
    }

    @Test
    @DisplayName("audit_logs is append-only even for the table owner (trigger guard)")
    void auditAppendOnlyForOwner() throws SQLException {
        try (Connection c = admin()) {
            exec(c, "INSERT INTO governance.audit_logs (action, resource_type, outcome) VALUES ('X', 'TENANT', 'SUCCESS')");
            assertThatThrownBy(() -> exec(c, "UPDATE governance.audit_logs SET outcome = 'FAILURE'"))
                    .hasMessageContaining("append-only");
            assertThatThrownBy(() -> exec(c, "DELETE FROM governance.audit_logs"))
                    .hasMessageContaining("append-only");
            assertThatThrownBy(() -> exec(c, "TRUNCATE governance.audit_logs"))
                    .hasMessageContaining("append-only");
        }
    }

    @Test
    @DisplayName("audit_logs rejects unknown outcome values")
    void auditOutcomeConstraint() throws SQLException {
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c,
                    "INSERT INTO governance.audit_logs (action, resource_type, outcome) VALUES ('X', 'TENANT', 'MAYBE')"))
                    .hasMessageContaining("ck_audit_logs_outcome");
        }
    }

    @Test
    @DisplayName("runtime role cannot delete tenants or alter schema")
    void runtimeRoleLeastPrivilege() throws SQLException {
        try (Connection c = app()) {
            insertTenant(c, "least-privilege");
            assertThatThrownBy(() -> exec(c, "DELETE FROM platform.tenants")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "ALTER TABLE platform.tenants ADD COLUMN hack text")).hasMessageContaining("must be owner");
            assertThatThrownBy(() -> exec(c, "DROP TABLE platform.tenants")).hasMessageContaining("must be owner");
            assertThatThrownBy(() -> exec(c, "SELECT * FROM public.flyway_schema_history")).isInstanceOf(SQLException.class);
        }
    }
}
