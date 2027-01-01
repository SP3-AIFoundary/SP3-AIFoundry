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
 * Verifies the EPIC-02 migrations (V6..V10; the permission counts include the EPIC-03 additions of V12) against a real PostgreSQL 16 instance: identity constraints, scope
 * guards, the seeded roles and permissions, actor foreign keys, least-privilege grants and row-level security
 * under the real (non-owner, non-superuser) runtime role.
 */
class IdentitySchemaMigrationIT {

    private static final UUID PLATFORM_USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa1");
    private static final UUID TENANT_USER_1 = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID TENANT_USER_2 = UUID.fromString("00000000-0000-0000-0000-000000000022");
    private static final UUID TENANT_USER_3 = UUID.fromString("00000000-0000-0000-0000-000000000033");
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        flyway(db).migrate();
        try (Connection c = admin(db)) {
            user(c, PLATFORM_USER, "pa@example.test", "PLATFORM");
            user(c, TENANT_USER_1, "u1@example.test", "TENANT");
            user(c, TENANT_USER_2, "u2@example.test", "TENANT");
            user(c, TENANT_USER_3, "u3@example.test", "TENANT");
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES "
                    + "('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', '" + PLATFORM_USER + "', '" + PLATFORM_USER + "'),"
                    + "('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', '" + PLATFORM_USER + "', '" + PLATFORM_USER + "')");
            exec(c, "INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES "
                    + "('" + TENANT_A + "', '" + TENANT_USER_1 + "', 'ACTIVE'), ('" + TENANT_A + "', '" + TENANT_USER_2 + "', 'ACTIVE'),"
                    + "('" + TENANT_B + "', '" + TENANT_USER_3 + "', 'ACTIVE'), ('" + TENANT_B + "', '" + TENANT_USER_1 + "', 'ACTIVE')");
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

    private static void user(Connection c, UUID id, String email, String type) throws SQLException {
        exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('"
                + id + "', '" + email + "', 'Name', '" + type + "', 'ACTIVE', 'not-a-real-hash')");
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

    private static String roleId(String code) {
        return "(SELECT role_id FROM identity.roles WHERE code = '" + code + "')";
    }

    /** Runs one query inside a transaction as the runtime role with the given RLS context, then rolls back. */
    private static long countWithContext(String tenant, String user, String platformScope, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true), set_config('sp3.user_id', ?, true), "
                    + "set_config('sp3.platform_scope', ?, true)")) {
                ps.setString(1, tenant);
                ps.setString(2, user);
                ps.setString(3, platformScope);
                ps.execute();
            }
            long n = count(c, sql);
            c.rollback();
            return n;
        }
    }

    @Test
    @DisplayName("users: e-mail format, uniqueness, status, credentials and type rules")
    void userConstraints() throws SQLException {
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.users (email, display_name, user_type) VALUES ('Upper@Example.test', 'x', 'TENANT')"))
                    .hasMessageContaining("ck_users_email_normalised");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.users (email, display_name, user_type) VALUES ('u1@example.test', 'x', 'TENANT')"))
                    .hasMessageContaining("uq_users_email");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.users (email, display_name, user_type) VALUES ('b1@example.test', '  ', 'TENANT')"))
                    .hasMessageContaining("ck_users_display_name_not_blank");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.users (email, display_name, user_type) VALUES ('b2@example.test', 'x', 'ROBOT')"))
                    .hasMessageContaining("ck_users_user_type");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.users (email, display_name, user_type, status) VALUES ('b3@example.test', 'x', 'TENANT', 'ACTIVE')"))
                    .hasMessageContaining("ck_users_active_has_password");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.users (email, display_name, user_type, status, password_hash) VALUES ('b4@example.test', 'x', 'TENANT', 'INVITED', 'h')"))
                    .hasMessageContaining("ck_users_invited_no_password");
            exec(c, "INSERT INTO identity.users (email, display_name, user_type) VALUES ('invited@example.test', 'Invited', 'TENANT')");
        }
    }

    @Test
    @DisplayName("users: type is immutable and the runtime role cannot delete users")
    void userTypeImmutableAndNoDelete() throws SQLException {
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c, "UPDATE identity.users SET user_type = 'PLATFORM' WHERE user_id = '" + TENANT_USER_1 + "'"))
                    .hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "DELETE FROM identity.users WHERE user_id = '" + TENANT_USER_1 + "'"))
                    .hasMessageContaining("permission denied");
        }
    }

    @Test
    @DisplayName("seed: five system roles and the agreed permission matrix (including the assistant permissions of EPIC-08 and the subscription and usage permissions of EPIC-10)")
    void seededRolesAndPermissions() throws SQLException {
        try (Connection c = admin(db)) {
            assertThat(count(c, "SELECT count(*) FROM identity.roles")).isEqualTo(5);
            assertThat(count(c, "SELECT count(*) FROM identity.permissions")).isEqualTo(27);
            String perms = "SELECT count(*) FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) WHERE r.code = '%s'";
            assertThat(count(c, perms.formatted("PLATFORM_ADMIN"))).isEqualTo(12);
            assertThat(count(c, perms.formatted("TENANT_OWNER"))).isEqualTo(15);
            assertThat(count(c, perms.formatted("TENANT_ADMIN"))).isEqualTo(14);
            assertThat(count(c, perms.formatted("TENANT_MEMBER"))).isEqualTo(3);
            assertThat(count(c, perms.formatted("TENANT_REVIEWER"))).isEqualTo(3);
            assertThat(count(c, "SELECT count(*) FROM identity.permissions p WHERE p.scope = 'TENANT' AND NOT EXISTS ("
                    + "SELECT 1 FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) "
                    + "WHERE r.code = 'TENANT_OWNER' AND rp.permission_id = p.permission_id)")).isZero();
        }
    }

    @Test
    @DisplayName("scope guards: platform and tenant roles, permissions and users cannot be mixed")
    void scopeGuards() throws SQLException {
        try (Connection c = admin(db)) {
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.tenant_users (tenant_id, user_id) VALUES ('" + TENANT_A + "', '" + PLATFORM_USER + "')"))
                    .hasMessageContaining("Only TENANT users");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.platform_user_roles (user_id, role_id) VALUES ('" + TENANT_USER_1 + "', " + roleId("PLATFORM_ADMIN") + ")"))
                    .hasMessageContaining("Only PLATFORM users");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.user_roles (tenant_id, user_id, role_id) VALUES ('" + TENANT_A + "', '" + TENANT_USER_2 + "', " + roleId("PLATFORM_ADMIN") + ")"))
                    .hasMessageContaining("foreign key");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.platform_user_roles (user_id, role_id) VALUES ('" + PLATFORM_USER + "', " + roleId("TENANT_OWNER") + ")"))
                    .hasMessageContaining("foreign key");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.role_permissions (role_id, permission_id, scope) SELECT " + roleId("TENANT_OWNER")
                    + ", permission_id, 'PLATFORM' FROM identity.permissions WHERE code = 'PLATFORM_TENANT_READ'"))
                    .hasMessageContaining("foreign key");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.roles (scope, code, name, description) VALUES ('TENANT', 'TENANT_OWNER', 'x', 'x')"))
                    .hasMessageContaining("uq_roles_system_code");
        }
    }

    @Test
    @DisplayName("role assignment requires membership of that tenant")
    void roleAssignmentRequiresMembership() throws SQLException {
        try (Connection c = admin(db)) {
            exec(c, "INSERT INTO identity.user_roles (tenant_id, user_id, role_id) VALUES ('" + TENANT_A + "', '" + TENANT_USER_1 + "', " + roleId("TENANT_OWNER") + ")");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.user_roles (tenant_id, user_id, role_id) VALUES ('" + TENANT_A + "', '" + TENANT_USER_3 + "', " + roleId("TENANT_OWNER") + ")"))
                    .hasMessageContaining("foreign key");
            exec(c, "INSERT INTO identity.platform_user_roles (user_id, role_id) VALUES ('" + PLATFORM_USER + "', " + roleId("PLATFORM_ADMIN") + ")");
        }
    }

    @Test
    @DisplayName("runtime role cannot change the role catalogue")
    void catalogueIsReadOnlyForRuntimeRole() throws SQLException {
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.roles (scope, code, name, description) VALUES ('TENANT', 'HACK', 'x', 'x')"))
                    .hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "UPDATE identity.roles SET name = 'x'")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.permissions (code, scope, description) VALUES ('X', 'TENANT', 'x')"))
                    .hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "DELETE FROM identity.role_permissions")).hasMessageContaining("permission denied");
        }
    }

    @Test
    @DisplayName("invitations: hashed token, one open invitation, valid expiry, consistent state")
    void invitations() throws SQLException {
        String h1 = "a".repeat(64);
        String h2 = "b".repeat(64);
        String insert = "INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at, created_by) VALUES ('"
                + TENANT_USER_2 + "', '" + TENANT_A + "', '%s', now() + interval '7 days', '" + PLATFORM_USER + "')";
        try (Connection c = app()) {
            exec(c, insert.formatted(h1));
            assertThatThrownBy(() -> exec(c, insert.formatted(h1))).hasMessageContaining("uq_invitations_token_hash");
            assertThatThrownBy(() -> exec(c, insert.formatted(h2))).hasMessageContaining("uq_invitations_one_pending");
            assertThatThrownBy(() -> exec(c, insert.formatted("NOTHEX"))).hasMessageContaining("ck_invitations_token_hash");
            assertThatThrownBy(() -> exec(c, "UPDATE identity.invitations SET status = 'ACCEPTED' WHERE token_hash = '" + h1 + "'"))
                    .hasMessageContaining("ck_invitations_state_timestamps");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at) VALUES ('"
                    + TENANT_USER_3 + "', '" + TENANT_B + "', '" + "c".repeat(64) + "', now() - interval '1 day')"))
                    .hasMessageContaining("ck_invitations_expiry");
            exec(c, "UPDATE identity.invitations SET status = 'REVOKED', revoked_at = now() WHERE token_hash = '" + h1 + "'");
            exec(c, insert.formatted(h2));
            assertThatThrownBy(() -> exec(c, "DELETE FROM identity.invitations")).hasMessageContaining("30 days after it expired");
        }
    }

    @Test
    @DisplayName("refresh tokens: hashed, ordered expiry, revocation reason, purge allowed")
    void refreshTokens() throws SQLException {
        String insert = "INSERT INTO identity.refresh_tokens (user_id, tenant_id, family_id, token_hash, expires_at, absolute_expires_at) "
                + "VALUES ('" + TENANT_USER_1 + "', '" + TENANT_A + "', gen_random_uuid(), '%s', %s, %s)";
        try (Connection c = app()) {
            exec(c, insert.formatted("d".repeat(64), "now() + interval '8 hours'", "now() + interval '7 days'"));
            assertThatThrownBy(() -> exec(c, insert.formatted("d".repeat(64), "now() + interval '8 hours'", "now() + interval '7 days'")))
                    .hasMessageContaining("uq_refresh_tokens_token_hash");
            assertThatThrownBy(() -> exec(c, insert.formatted("e".repeat(64), "now() + interval '8 days'", "now() + interval '7 days'")))
                    .hasMessageContaining("ck_refresh_tokens_expiry");
            assertThatThrownBy(() -> exec(c, "UPDATE identity.refresh_tokens SET revoked_reason = 'x'"))
                    .hasMessageContaining("ck_refresh_tokens_revoked_reason");
            exec(c, "UPDATE identity.refresh_tokens SET revoked_at = now(), revoked_reason = 'LOGOUT'");
            exec(c, "DELETE FROM identity.refresh_tokens WHERE revoked_at IS NOT NULL");
        }
    }

    @Test
    @DisplayName("actor foreign keys: tenants and audit entries must reference real users; failed logins may have no actor")
    void actorForeignKeys() throws SQLException {
        String ghost = "00000000-0000-0000-0000-00000000dead";
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c, "INSERT INTO platform.tenants (name, slug, owner_contact_email, created_by, updated_by) "
                    + "VALUES ('X', 'fk-test', 'o@example.test', '" + ghost + "', '" + ghost + "')"))
                    .hasMessageContaining("fk_tenants_created_by");
            assertThatThrownBy(() -> exec(c, "INSERT INTO governance.audit_logs (actor_user_id, action, resource_type, outcome) "
                    + "VALUES ('" + ghost + "', 'X', 'tenant', 'SUCCESS')"))
                    .hasMessageContaining("fk_audit_logs_actor");
            exec(c, "INSERT INTO governance.audit_logs (actor_user_id, action, resource_type, outcome) VALUES (NULL, 'LOGIN_FAILED', 'user', 'FAILURE')");
            exec(c, "INSERT INTO governance.audit_logs (actor_user_id, action, resource_type, outcome) VALUES ('" + PLATFORM_USER + "', 'X', 'tenant', 'SUCCESS')");
        }
    }

    @Test
    @DisplayName("row-level security: no context shows nothing; tenant, user and platform contexts are separated")
    void rowLevelSecurityVisibility() throws SQLException {
        assertThat(countWithContext("", "", "", "SELECT count(*) FROM identity.tenant_users")).isZero();
        assertThat(countWithContext("", "", "", "SELECT count(*) FROM identity.user_roles")).isZero();
        assertThat(countWithContext(TENANT_A.toString(), "", "", "SELECT count(*) FROM identity.tenant_users")).isEqualTo(2);
        assertThat(countWithContext(TENANT_A.toString(), "", "", "SELECT count(*) FROM identity.tenant_users WHERE tenant_id = '" + TENANT_B + "'")).isZero();
        assertThat(countWithContext("", TENANT_USER_1.toString(), "", "SELECT count(*) FROM identity.tenant_users")).isEqualTo(2);
        assertThat(countWithContext("", TENANT_USER_2.toString(), "", "SELECT count(*) FROM identity.tenant_users WHERE tenant_id = '" + TENANT_B + "'")).isZero();
        assertThat(countWithContext("", "", "on", "SELECT count(*) FROM identity.tenant_users")).isEqualTo(4);
    }

    @Test
    @DisplayName("row-level security: writes into another tenant are rejected or change nothing")
    void rowLevelSecurityWrites() throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            exec(c, "SELECT set_config('sp3.tenant_id', '" + TENANT_A + "', true)");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.tenant_users (tenant_id, user_id) VALUES ('" + TENANT_B + "', '" + TENANT_USER_2 + "')"))
                    .hasMessageContaining("row-level security");
            c.rollback();
            exec(c, "SELECT set_config('sp3.tenant_id', '" + TENANT_A + "', true)");
            assertThatThrownBy(() -> exec(c, "INSERT INTO identity.user_roles (tenant_id, user_id, role_id) VALUES ('" + TENANT_B + "', '" + TENANT_USER_3 + "', " + roleId("TENANT_MEMBER") + ")"))
                    .hasMessageContaining("row-level security");
            c.rollback();
            exec(c, "SELECT set_config('sp3.tenant_id', '" + TENANT_A + "', true)");
            assertThat(count(c, "WITH u AS (UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE tenant_id = '" + TENANT_B + "' RETURNING 1) SELECT count(*) FROM u")).isZero();
            assertThat(count(c, "WITH d AS (DELETE FROM identity.user_roles WHERE tenant_id = '" + TENANT_B + "' RETURNING 1) SELECT count(*) FROM d")).isZero();
            c.rollback();
        }
        try (Connection c = admin(db)) {
            assertThat(count(c, "SELECT count(*) FROM identity.tenant_users WHERE status = 'DEACTIVATED'")).isZero();
        }
    }

    @Test
    @DisplayName("runtime role is neither superuser nor able to bypass row-level security")
    void runtimeRoleCannotBypassRls() throws SQLException {
        try (Connection c = admin(db)) {
            assertThat(count(c, "SELECT count(*) FROM pg_roles WHERE rolname = '" + db.appRole() + "' AND NOT rolsuper AND NOT rolbypassrls")).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("V8 stops with a clear message when pre-authentication tenant rows exist")
    void actorForeignKeyMigrationRefusesOrphans() throws SQLException {
        TestDatabase old = TestDatabase.create();
        Flyway.configure().dataSource(old.jdbcUrl(), old.adminUser(), old.adminPassword())
                .placeholders(Map.of("app_role", old.appRole())).locations("classpath:db/migration").target("7").load().migrate();
        try (Connection c = admin(old)) {
            exec(c, "INSERT INTO platform.tenants (name, slug, owner_contact_email, created_by, updated_by) VALUES "
                    + "('Old', 'old-one', 'o@example.test', gen_random_uuid(), gen_random_uuid())");
        }
        assertThatThrownBy(() -> Flyway.configure().dataSource(old.jdbcUrl(), old.adminUser(), old.adminPassword())
                .placeholders(Map.of("app_role", old.appRole())).locations("classpath:db/migration").load().migrate())
                .hasMessageContaining("V8 cannot add actor foreign keys");
    }
}
