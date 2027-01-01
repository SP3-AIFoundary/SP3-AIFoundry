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
 * Verifies the EPIC-11 migrations (V30, V31) against a real PostgreSQL, as the real runtime role: row-level security on the audit
 * log (tenant, platform scope, writers without any context), append-only, retention periods and bounds, the legal hold and what it
 * blocks, the tombstone rules of permanent document deletion, the retention-job delete policies, the invitation purge guard and
 * the new permissions.
 */
class AuditGovernanceSchemaMigrationIT {

    private static UUID id(String suffix) {
        return UUID.fromString("00000000-0000-0000-0000-00000000" + suffix);
    }

    private static final UUID PA = id("aaa1");
    private static final UUID TENANT_A = id("00a1");
    private static final UUID TENANT_B = id("00b1");
    private static final UUID U1 = id("0c01");
    private static final UUID U2 = id("0c02");
    private static final UUID UB = id("0c05");
    private static final UUID DOC = id("d001");
    private static final UUID VERSION = id("e001");
    private static final String ACTOR = "'" + PA + "', '" + PA + "'";

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        Flyway.configure().dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole())).locations("classpath:db/migration").load().migrate();
        try (Connection c = admin()) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + PA + "', 'pa@example.test', 'PA', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            for (Object[] u : new Object[][] {{U1, "u1"}, {U2, "u2"}, {UB, "ub"}}) {
                exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + u[0] + "', '" + u[1] + "@example.test', '" + u[1] + "', 'TENANT', 'ACTIVE', 'not-a-real-hash')");
            }
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES ('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "), ('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE'");
            exec(c, "INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES ('" + TENANT_A + "', '" + U1 + "', 'ACTIVE'), ('" + TENANT_B + "', '" + UB + "', 'ACTIVE')");
            exec(c, "INSERT INTO knowledge.documents (document_id, tenant_id, file_name, created_by, updated_by) VALUES ('" + DOC + "', '" + TENANT_A + "', 'a.pdf', '" + U1 + "', '" + U1 + "')");
            exec(c, "INSERT INTO knowledge.document_versions (version_id, tenant_id, document_id, version_number, original_file_name, mime_type, size_bytes, checksum_sha256, object_key, created_by) VALUES ('"
                    + VERSION + "', '" + TENANT_A + "', '" + DOC + "', 1, 'a.pdf', 'application/pdf', 1, repeat('a', 64), 'tenants/" + TENANT_A + "/a1', '" + U1 + "')");
            exec(c, "INSERT INTO identity.invitations (user_id, tenant_id, token_hash, expires_at) VALUES ('" + U2 + "', '" + TENANT_A + "', repeat('b', 64), now() + interval '1 day')");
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

    private static void context(Connection c, UUID tenant, UUID user, boolean platform, boolean job) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true), set_config('sp3.user_id', ?, true), set_config('sp3.platform_scope', ?, true), set_config('sp3.retention_job', ?, true)")) {
            ps.setString(1, tenant == null ? "" : tenant.toString());
            ps.setString(2, user == null ? "" : user.toString());
            ps.setString(3, platform ? "on" : "off");
            ps.setString(4, job ? "on" : "off");
            ps.execute();
        }
    }

    /** Runs the statement as the runtime role inside a transaction with the given context and returns its single value. */
    private static String peek(UUID tenant, UUID user, boolean platform, boolean job, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user, platform, job);
            String v = scalar(c, sql);
            c.rollback();
            return v;
        }
    }

    private static void commit(UUID tenant, UUID user, boolean platform, boolean job, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user, platform, job);
            exec(c, sql);
            c.commit();
        }
    }

    private static void rejected(UUID tenant, UUID user, boolean platform, String sql, String fragment) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user, platform, false);
            assertThatThrownBy(() -> exec(c, sql)).isInstanceOf(SQLException.class).hasMessageContaining(fragment);
            c.rollback();
        }
    }

    private static void adminRejected(String sql, String fragment) throws SQLException {
        try (Connection c = admin()) {
            assertThatThrownBy(() -> exec(c, sql)).isInstanceOf(SQLException.class).hasMessageContaining(fragment);
        }
    }

    private static final String AUDIT = "INSERT INTO governance.audit_logs (tenant_id, actor_user_id, action, resource_type, outcome) VALUES ";

    @Test
    @DisplayName("new permissions: who holds them, and the totals")
    void permissions() throws SQLException {
        try (Connection c = admin()) {
            String held = "SELECT string_agg(r.code, ',' ORDER BY r.code) FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) JOIN identity.permissions p USING (permission_id) WHERE p.code = '";
            assertThat(scalar(c, held + "PLATFORM_AUDIT_READ'")).isEqualTo("PLATFORM_ADMIN");
            assertThat(scalar(c, held + "PLATFORM_GOVERNANCE_MANAGE'")).isEqualTo("PLATFORM_ADMIN");
            assertThat(scalar(c, held + "TENANT_AUDIT_READ'")).isEqualTo("TENANT_ADMIN,TENANT_OWNER");
            assertThat(scalar(c, held + "TENANT_GOVERNANCE_READ'")).isEqualTo("TENANT_ADMIN,TENANT_OWNER");
            assertThat(scalar(c, held + "TENANT_GOVERNANCE_MANAGE'")).isEqualTo("TENANT_OWNER");
            assertThat(scalar(c, "SELECT count(*) FROM identity.permissions")).isEqualTo("27");
        }
    }

    @Test
    @DisplayName("audit log: every writer can append, readers see their own tenant only, platform scope also sees events without a tenant, nobody changes it")
    void auditLogRowLevelSecurity() throws SQLException {
        commit(null, null, false, false, AUDIT + "(NULL, NULL, 'LOGIN_FAILED', 'user', 'FAILURE')");
        commit(TENANT_B, UB, false, false, AUDIT + "('" + TENANT_A + "', NULL, 'TENANT_X', 'tenant', 'SUCCESS')");
        commit(TENANT_A, U1, false, false, AUDIT + "('" + TENANT_A + "', '" + U1 + "', 'TENANT_Y', 'tenant', 'SUCCESS')");
        commit(TENANT_B, UB, false, false, AUDIT + "('" + TENANT_B + "', '" + UB + "', 'TENANT_Z', 'tenant', 'SUCCESS')");
        commit(null, PA, true, false, AUDIT + "(NULL, '" + PA + "', 'PLATFORM_X', 'platform', 'DENIED')");
        assertThat(peek(TENANT_A, U1, false, false, "SELECT count(*) FROM governance.audit_logs WHERE action LIKE 'TENANT_%'")).isEqualTo("2");
        assertThat(peek(TENANT_B, UB, false, false, "SELECT count(*) FROM governance.audit_logs WHERE action LIKE 'TENANT_%'")).isEqualTo("1");
        assertThat(peek(TENANT_A, U1, false, false, "SELECT count(*) FROM governance.audit_logs WHERE tenant_id IS NULL")).isEqualTo("0");
        assertThat(peek(null, null, false, false, "SELECT count(*) FROM governance.audit_logs")).isEqualTo("0");
        assertThat(peek(null, null, true, false, "SELECT count(*) FROM governance.audit_logs WHERE tenant_id IS NULL")).isEqualTo("2");
        rejected(TENANT_A, U1, false, "UPDATE governance.audit_logs SET outcome = 'FAILURE'", "permission denied");
        rejected(TENANT_A, U1, false, "DELETE FROM governance.audit_logs", "permission denied");
        adminRejected("DELETE FROM governance.audit_logs", "");
        adminRejected("UPDATE governance.audit_logs SET outcome = 'FAILURE'", "");
    }

    @Test
    @DisplayName("retention periods: empty by default, bounds only by platform scope, a tenant writes only its own policy")
    void retention() throws SQLException {
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT count(*) || '/' || count(min_days) || '/' || count(max_days) FROM governance.retention_bounds")).isEqualTo("2/0/0");
        }
        assertThat(peek(TENANT_A, U1, false, false, "WITH u AS (UPDATE governance.retention_bounds SET min_days = 1 RETURNING 1) SELECT count(*) FROM u")).isEqualTo("0");
        assertThat(peek(null, null, true, false, "WITH u AS (UPDATE governance.retention_bounds SET min_days = 30, max_days = 3650, updated_by = '" + PA + "' RETURNING 1) SELECT count(*) FROM u")).isEqualTo("2");
        rejected(null, null, true, "UPDATE governance.retention_bounds SET min_days = 5000, max_days = 10", "ck_retention_bounds_order");
        String policy = "INSERT INTO governance.retention_policies (tenant_id, conversation_days, usage_record_days, updated_by) VALUES ";
        rejected(TENANT_A, U1, false, policy + "('" + TENANT_B + "', 30, 30, '" + U1 + "')", "row-level security");
        rejected(TENANT_A, U1, false, policy + "('" + TENANT_A + "', 0, 30, '" + U1 + "')", "ck_retention_policies_conversation");
        rejected(TENANT_A, U1, false, policy + "('" + TENANT_A + "', 30, 99999, '" + U1 + "')", "ck_retention_policies_usage");
        rejected(TENANT_A, U1, false, "DELETE FROM governance.retention_policies", "permission denied");
    }

    @Test
    @DisplayName("legal hold blocks permanent document deletion and the person's own conversation delete; lifting it frees both; the function answers whatever the caller can see")
    void legalHoldAndDocumentTombstone() throws SQLException {
        try (Connection c = admin()) {
            adminRejected("UPDATE knowledge.documents SET status = 'DELETED', archived_by = '" + U1 + "', archived_at = now(), deleted_by = '" + U1 + "', deleted_at = now() WHERE document_id = '" + DOC + "'", "Only an archived document");
            exec(c, "UPDATE knowledge.documents SET status = 'ARCHIVED', archived_by = '" + U1 + "', archived_at = now() WHERE document_id = '" + DOC + "'");
            adminRejected("UPDATE knowledge.document_versions SET object_deleted_at = now() WHERE version_id = '" + VERSION + "'", "only be marked deleted for a deleted document");
            assertThat(scalar(c, "SELECT governance.legal_hold_active('" + TENANT_A + "')")).isEqualTo("f");
            assertThat(scalar(c, "SELECT governance.legal_hold_active(NULL)")).isEqualTo("f");
        }
        String hold = "INSERT INTO governance.legal_holds (tenant_id, active, reason, placed_by) VALUES ";
        rejected(TENANT_A, U1, false, hold + "('" + TENANT_B + "', true, 'x', '" + U1 + "')", "row-level security");
        rejected(TENANT_A, U1, false, hold + "('" + TENANT_A + "', true, ' padded ', '" + U1 + "')", "ck_legal_holds_reason");
        commit(TENANT_A, U1, false, false, hold + "('" + TENANT_A + "', true, 'Case 1', '" + U1 + "')");
        assertThat(peek(TENANT_B, UB, false, false, "SELECT governance.legal_hold_active('" + TENANT_A + "')::text")).isEqualTo("true");
        adminRejected("UPDATE knowledge.documents SET status = 'DELETED', deleted_by = '" + U1 + "', deleted_at = now() WHERE document_id = '" + DOC + "'", "legal hold");
        commit(TENANT_A, U1, false, false, "UPDATE governance.legal_holds SET active = false, lifted_by = '" + U1 + "', lifted_at = now() WHERE tenant_id = '" + TENANT_A + "'");
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT governance.legal_hold_active('" + TENANT_A + "')")).isEqualTo("f");
            exec(c, "UPDATE knowledge.documents SET status = 'DELETED', deleted_by = '" + U1 + "', deleted_at = now() WHERE document_id = '" + DOC + "'");
            adminRejected("UPDATE knowledge.documents SET status = 'ARCHIVED', deleted_by = NULL, deleted_at = NULL WHERE document_id = '" + DOC + "'", "cannot come back");
            exec(c, "UPDATE knowledge.document_versions SET object_deleted_at = now() WHERE version_id = '" + VERSION + "'");
            adminRejected("UPDATE knowledge.document_versions SET object_deleted_at = NULL WHERE version_id = '" + VERSION + "'", "cannot be undone");
            assertThat(scalar(c, "SELECT count(*) FROM knowledge.readable_documents('" + TENANT_A + "', '" + U1 + "')")).isEqualTo("0");
        }
    }

    @Test
    @DisplayName("usage records: no normal request deletes one; the retention job deletes only rows older than an explicit period, never under a hold")
    void usageRetention() throws SQLException {
        String insert = "INSERT INTO usage.usage_records (tenant_id, user_id, kind, provider_code, model_code, status, occurred_at) VALUES ";
        try (Connection c = admin()) {
            exec(c, insert + "('" + TENANT_B + "', '" + UB + "', 'CHAT', 'P', 'm', 'SUCCESS', now() - interval '400 days'), ('" + TENANT_B + "', '" + UB + "', 'CHAT', 'P', 'm', 'SUCCESS', now())");
            adminRejected("DELETE FROM usage.usage_records", "append-only");
        }
        String purge = "WITH d AS (DELETE FROM usage.usage_records RETURNING 1) SELECT count(*) FROM d";
        assertThat(peek(TENANT_B, UB, false, false, purge)).isEqualTo("0");
        assertThat(peek(TENANT_B, null, false, true, purge)).as("no period set: nothing may go").isEqualTo("0");
        commit(TENANT_B, UB, false, false, "INSERT INTO governance.retention_policies (tenant_id, usage_record_days, updated_by) VALUES ('" + TENANT_B + "', 100, '" + UB + "')");
        commit(TENANT_B, UB, false, false, "INSERT INTO governance.legal_holds (tenant_id, active, reason, placed_by) VALUES ('" + TENANT_B + "', true, 'Hold', '" + UB + "')");
        assertThat(peek(TENANT_B, null, false, true, purge)).as("legal hold").isEqualTo("0");
        commit(TENANT_B, UB, false, false, "UPDATE governance.legal_holds SET active = false, lifted_by = '" + UB + "', lifted_at = now() WHERE tenant_id = '" + TENANT_B + "'");
        assertThat(peek(TENANT_A, null, false, true, purge)).as("another tenant's context").isEqualTo("0");
        assertThat(peek(TENANT_B, null, false, true, purge)).as("one old row, the recent one stays").isEqualTo("1");
    }

    @Test
    @DisplayName("invitations can be purged only 30 days after they expired")
    void invitationPurge() throws SQLException {
        rejected(null, null, false, "DELETE FROM identity.invitations", "30 days after it expired");
        try (Connection c = admin()) {
            exec(c, "UPDATE identity.invitations SET expires_at = now() - interval '10 days', created_at = now() - interval '20 days'");
        }
        rejected(null, null, false, "DELETE FROM identity.invitations", "30 days after it expired");
        try (Connection c = admin()) {
            exec(c, "UPDATE identity.invitations SET expires_at = now() - interval '31 days', created_at = now() - interval '40 days'");
        }
        assertThat(peek(null, null, false, false, "WITH d AS (DELETE FROM identity.invitations RETURNING 1) SELECT count(*) FROM d")).isEqualTo("1");
    }
}
