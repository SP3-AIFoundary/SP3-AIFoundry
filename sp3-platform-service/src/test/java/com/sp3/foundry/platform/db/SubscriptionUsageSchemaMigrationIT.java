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
 * Verifies the EPIC-10 migrations (V28, V29) against a real PostgreSQL: the DEFAULT plan and the move of existing tenants onto it,
 * the shape of limit objects, plan and subscription rules, that a tenant can never change its own plan or limits, append-only usage
 * records without content columns, daily totals, rate counters, and the new permissions, checked as the real runtime role.
 */
class SubscriptionUsageSchemaMigrationIT {

    private static UUID id(String suffix) {
        return UUID.fromString("00000000-0000-0000-0000-00000000" + suffix);
    }

    private static final UUID PA = id("aaa1");
    private static final UUID TENANT_A = id("00a1");
    private static final UUID TENANT_B = id("00b1");
    private static final UUID U1 = id("0c01");
    private static final UUID UB = id("0c05");
    private static final UUID NIL = new UUID(0, 0);
    private static final String ACTOR = "'" + PA + "', '" + PA + "'";

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        // migrate up to V27, seed tenants like an existing installation, then V28 and V29: this checks the backfill (U-16)
        flyway("27").migrate();
        try (Connection c = admin()) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + PA + "', 'pa@example.test', 'PA', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            for (Object[] u : new Object[][] {{U1, "u1"}, {UB, "ub"}}) {
                exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + u[0] + "', '" + u[1] + "@example.test', '" + u[1] + "', 'TENANT', 'ACTIVE', 'not-a-real-hash')");
            }
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES ('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "), ('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE'");
            exec(c, "UPDATE platform.tenants SET status = 'CLOSED' WHERE tenant_id = '" + TENANT_B + "'");
        }
        flyway(null).migrate();
    }

    private static Flyway flyway(String target) {
        var config = Flyway.configure().dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole())).locations("classpath:db/migration");
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private interface Work {
        void run(Connection c) throws SQLException;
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

    private static void context(Connection c, UUID tenant, UUID user, boolean platform) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true), set_config('sp3.user_id', ?, true), set_config('sp3.platform_scope', ?, true)")) {
            ps.setString(1, tenant == null ? "" : tenant.toString());
            ps.setString(2, user == null ? "" : user.toString());
            ps.setString(3, platform ? "on" : "off");
            ps.execute();
        }
    }

    private static void inTx(UUID tenant, UUID user, boolean platform, Work work) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user, platform);
            work.run(c);
            c.commit();
        }
    }

    private static String peek(UUID tenant, UUID user, boolean platform, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user, platform);
            String result = scalar(c, sql);
            c.rollback();
            return result;
        }
    }

    private static void rejected(UUID tenant, UUID user, boolean platform, String sql, String fragment) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user, platform);
            assertThatThrownBy(() -> exec(c, sql)).isInstanceOf(SQLException.class).hasMessageContaining(fragment);
            c.rollback();
        }
    }

    private static void adminRejected(String sql, String fragment) throws SQLException {
        try (Connection c = admin()) {
            assertThatThrownBy(() -> exec(c, sql)).isInstanceOf(SQLException.class).hasMessageContaining(fragment);
        }
    }

    @Test
    @DisplayName("the DEFAULT plan holds today's platform limits and no token cap; existing tenants move onto it, a closed tenant's subscription is ended")
    void backfill() throws SQLException {
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT count(*) FROM platform.subscription_plans WHERE code = 'DEFAULT'")).isEqualTo("1");
            assertThat(scalar(c, "SELECT (limits_json->>'max_documents') || '/' || (limits_json->>'max_storage_bytes') || '/' || (limits_json->>'max_assistants') FROM platform.subscription_plans WHERE code = 'DEFAULT'")).isEqualTo("1000/5368709120/50");
            assertThat(scalar(c, "SELECT count(*) FROM platform.subscription_plans WHERE code = 'DEFAULT' AND limits_json ?| array['monthly_input_tokens', 'monthly_output_tokens', 'monthly_embedding_tokens']")).isEqualTo("0");
            assertThat(scalar(c, "SELECT status FROM platform.subscriptions WHERE tenant_id = '" + TENANT_A + "'")).isEqualTo("ACTIVE");
            assertThat(scalar(c, "SELECT status || '/' || (end_at > start_at) FROM platform.subscriptions WHERE tenant_id = '" + TENANT_B + "'")).isEqualTo("ENDED/true");
        }
    }

    @Test
    @DisplayName("limit objects: whole non-negative numbers under lower_snake_case keys, overage_policy BLOCK or ALLOW, nothing else")
    void limitShape() throws SQLException {
        String insert = "INSERT INTO platform.subscription_plans (code, name, limits_json) VALUES ('X1', 'x', '";
        for (String bad : new String[] {"{\"max_users\": -1}", "{\"max_users\": 1.5}", "{\"max_users\": \"ten\"}", "{\"max_users\": null}",
                "{\"Max Users\": 1}", "{\"overage_policy\": \"MAYBE\"}", "{\"overage_policy\": 5}", "[1, 2]", "{\"max_users\": 1234567890123456}"}) {
            adminRejected(insert + bad + "')", "ck_subscription_plans_limits");
        }
        try (Connection c = admin()) {
            exec(c, insert + "{\"max_users\": 10, \"overage_policy\": \"ALLOW\"}')");
            adminRejectedOn(c, "UPDATE platform.subscription_plans SET code = 'X2' WHERE code = 'X1'", "cannot be changed");
            exec(c, "UPDATE platform.subscription_plans SET status = 'RETIRED' WHERE code = 'X1'");
            adminRejectedOn(c, "UPDATE platform.subscription_plans SET status = 'RETIRED' WHERE code = 'DEFAULT'", "cannot be retired");
        }
    }

    private static void adminRejectedOn(Connection c, String sql, String fragment) {
        assertThatThrownBy(() -> exec(c, sql)).isInstanceOf(SQLException.class).hasMessageContaining(fragment);
    }

    @Test
    @DisplayName("a tenant reads its own subscription and plan, never changes them; only platform scope writes; one current subscription per tenant")
    void subscriptions() throws SQLException {
        assertThat(peek(TENANT_A, U1, false, "SELECT count(*) FROM platform.subscriptions")).isEqualTo("1");
        assertThat(peek(TENANT_A, U1, false, "SELECT count(*) FROM platform.subscriptions WHERE tenant_id = '" + TENANT_B + "'")).isEqualTo("0");
        assertThat(peek(null, null, false, "SELECT count(*) FROM platform.subscriptions")).isEqualTo("0");
        assertThat(peek(null, null, true, "SELECT count(*) FROM platform.subscriptions")).isEqualTo("2");
        assertThat(peek(TENANT_A, U1, false, "SELECT string_agg(code, ',') FROM platform.subscription_plans")).isEqualTo("DEFAULT");
        assertThat(peek(TENANT_A, U1, false, "WITH u AS (UPDATE platform.subscriptions SET limit_overrides_json = '{\"max_documents\": 99999999}' RETURNING 1) SELECT count(*) FROM u")).isEqualTo("0");
        assertThat(peek(TENANT_A, U1, false, "WITH u AS (UPDATE platform.subscription_plans SET limits_json = '{}' RETURNING 1) SELECT count(*) FROM u")).isEqualTo("0");
        rejected(TENANT_A, U1, false, "INSERT INTO platform.subscription_plans (code, name) VALUES ('EVIL', 'x')", "row-level security");
        rejected(TENANT_A, U1, false, "INSERT INTO platform.subscriptions (tenant_id, plan_id, status) SELECT '" + TENANT_A + "', plan_id, 'ENDED' FROM platform.subscription_plans", "row-level security");
        rejected(null, null, true, "INSERT INTO platform.subscriptions (tenant_id, plan_id) SELECT '" + TENANT_A + "', plan_id FROM platform.subscription_plans WHERE code = 'DEFAULT'", "uq_subscriptions_current");
        rejected(null, null, true, "UPDATE platform.subscriptions SET limit_overrides_json = '{\"max_users\": -5}' WHERE tenant_id = '" + TENANT_A + "'", "ck_subscriptions_overrides");
        rejected(null, null, true, "UPDATE platform.subscriptions SET status = 'ENDED' WHERE tenant_id = '" + TENANT_A + "'", "ck_subscriptions_ended");
        rejected(null, null, true, "UPDATE platform.subscriptions SET status = 'ACTIVE' WHERE tenant_id = '" + TENANT_B + "'", "history");
        rejected(null, null, true, "DELETE FROM platform.subscriptions", "permission denied");
        rejected(null, null, true, "DELETE FROM platform.subscription_plans", "permission denied");
        // a plan assigned by the platform is visible to its tenant only
        inTx(null, null, true, c -> {
            exec(c, "INSERT INTO platform.subscription_plans (code, name, limits_json) VALUES ('NEGOTIATED', 'Negotiated', '{\"max_users\": 7}')");
            exec(c, "UPDATE platform.subscriptions SET plan_id = (SELECT plan_id FROM platform.subscription_plans WHERE code = 'NEGOTIATED'), status = 'SUSPENDED' WHERE tenant_id = '" + TENANT_A + "'");
        });
        assertThat(peek(TENANT_A, U1, false, "SELECT count(*) FROM platform.subscription_plans WHERE code = 'NEGOTIATED'")).isEqualTo("1");
        assertThat(peek(TENANT_B, UB, false, "SELECT count(*) FROM platform.subscription_plans WHERE code = 'NEGOTIATED'")).isEqualTo("0");
        inTx(null, null, true, c -> exec(c, "UPDATE platform.subscriptions SET plan_id = (SELECT plan_id FROM platform.subscription_plans WHERE code = 'DEFAULT'), status = 'ACTIVE' WHERE tenant_id = '" + TENANT_A + "'"));
    }

    @Test
    @DisplayName("usage records: tenant-only, append-only even for the owner, no content columns, consistent tokens, status and cost")
    void usageRecords() throws SQLException {
        String insert = "INSERT INTO usage.usage_records (tenant_id, user_id, kind, provider_code, model_code, input_tokens, output_tokens, tokens_reported, status, error_code, estimated_cost, cost_currency, cost_known) VALUES ('" + TENANT_A + "', '" + U1 + "', ";
        inTx(TENANT_A, U1, false, c -> {
            exec(c, insert + "'CHAT', 'P', 'm', 350, 120, true, 'SUCCESS', NULL, 0.00123, 'USD', true)");
            exec(c, insert + "'EMBEDDING_QUERY', 'P', 'e', 20, 0, true, 'SUCCESS', NULL, NULL, NULL, false)");
            exec(c, insert + "'CHAT', NULL, NULL, 0, 0, false, 'REJECTED', 'QUOTA_EXCEEDED', NULL, NULL, false)");
        });
        assertThat(peek(TENANT_A, U1, false, "SELECT count(*) FROM usage.usage_records")).isEqualTo("3");
        assertThat(peek(TENANT_B, UB, false, "SELECT count(*) FROM usage.usage_records")).isEqualTo("0");
        assertThat(peek(null, null, true, "SELECT count(*) FROM usage.usage_records")).as("platform sees no per-request rows").isEqualTo("0");
        rejected(TENANT_B, UB, false, insert + "'CHAT', 'P', 'm', 1, 1, true, 'SUCCESS', NULL, NULL, NULL, false)", "row-level security");
        rejected(TENANT_A, U1, false, insert + "'IMAGE', 'P', 'm', 1, 1, true, 'SUCCESS', NULL, NULL, NULL, false)", "ck_usage_records_kind");
        rejected(TENANT_A, U1, false, insert + "'CHAT', 'P', 'm', 5, 0, false, 'SUCCESS', NULL, NULL, NULL, false)", "ck_usage_records_unreported");
        rejected(TENANT_A, U1, false, insert + "'CHAT', 'P', 'm', 5, 0, true, 'REJECTED', 'QUOTA_EXCEEDED', NULL, NULL, false)", "ck_usage_records_rejected");
        rejected(TENANT_A, U1, false, insert + "'CHAT', 'P', 'm', 1, 1, true, 'FAILED', NULL, NULL, NULL, false)", "ck_usage_records_error_status");
        rejected(TENANT_A, U1, false, insert + "'CHAT', 'P', 'm', 1, 1, true, 'SUCCESS', NULL, 0.5, NULL, true)", "ck_usage_records_cost");
        rejected(TENANT_A, U1, false, insert + "'CHAT', 'P', 'm', 1, 1, true, 'SUCCESS', NULL, 0.5, 'USD', false)", "ck_usage_records_cost");
        rejected(TENANT_A, U1, false, insert + "'CHAT', 'P', 'm', 1, 1, true, 'SUCCESS', NULL, NULL, NULL, true)", "ck_usage_records_cost");
        rejected(TENANT_A, U1, false, "UPDATE usage.usage_records SET input_tokens = 0", "permission denied");
        // EPIC-11: DELETE is granted for the retention job, but no policy lets a normal request delete anything
        assertThat(peek(TENANT_A, U1, false, "WITH d AS (DELETE FROM usage.usage_records RETURNING 1) SELECT count(*) FROM d")).isEqualTo("0");
        adminRejected("UPDATE usage.usage_records SET input_tokens = 0", "append-only");
        adminRejected("DELETE FROM usage.usage_records", "append-only");
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'usage' AND column_name ~ 'text|content|question|answer|prompt|passage|comment|vector|secret|password'")).isEqualTo("0");
        }
    }

    @Test
    @DisplayName("daily totals add up by upsert, are visible to the platform as totals, and cannot be forged across tenants or deleted")
    void dailyTotals() throws SQLException {
        String upsert = "INSERT INTO usage.usage_daily (tenant_id, day, kind, user_id, assistant_id, provider_code, model_code, cost_currency, requests, input_tokens, output_tokens, estimated_cost) VALUES ('"
                + TENANT_A + "', '2026-12-01', 'CHAT', '" + U1 + "', '" + NIL + "', 'P', 'm', 'USD', 1, 350, 120, 0.001) "
                + "ON CONFLICT (tenant_id, day, kind, user_id, assistant_id, provider_code, model_code, cost_currency) DO UPDATE SET requests = usage.usage_daily.requests + 1, "
                + "input_tokens = usage.usage_daily.input_tokens + EXCLUDED.input_tokens, output_tokens = usage.usage_daily.output_tokens + EXCLUDED.output_tokens";
        inTx(TENANT_A, U1, false, c -> exec(c, upsert));
        inTx(TENANT_A, U1, false, c -> exec(c, upsert));
        assertThat(peek(TENANT_A, U1, false, "SELECT requests || '/' || input_tokens || '/' || output_tokens FROM usage.usage_daily")).isEqualTo("2/700/240");
        assertThat(peek(TENANT_B, UB, false, "SELECT count(*) FROM usage.usage_daily")).isEqualTo("0");
        assertThat(peek(null, null, true, "SELECT count(*) FROM usage.usage_daily")).isEqualTo("1");
        assertThat(peek(TENANT_B, UB, false, "WITH u AS (UPDATE usage.usage_daily SET requests = 0 RETURNING 1) SELECT count(*) FROM u")).isEqualTo("0");
        rejected(null, null, true, upsert, "row-level security");
        rejected(TENANT_B, UB, false, upsert, "row-level security");
        rejected(TENANT_A, U1, false, "DELETE FROM usage.usage_daily", "permission denied");
        rejected(TENANT_A, U1, false, "INSERT INTO usage.usage_daily (tenant_id, day, kind, requests, failures) VALUES ('" + TENANT_A + "', '2026-12-02', 'CHAT', 1, 2)", "ck_usage_daily_numbers");
        rejected(TENANT_A, U1, false, "INSERT INTO usage.usage_daily (tenant_id, day, kind, estimated_cost) VALUES ('" + TENANT_A + "', '2026-12-02', 'CHAT', 0.5)", "ck_usage_daily_cost_currency");
        rejected(TENANT_A, U1, false, "INSERT INTO usage.usage_daily (tenant_id, day, kind, cost_currency) VALUES ('" + TENANT_A + "', '2026-12-02', 'CHAT', 'usd')", "ck_usage_daily_currency");
    }

    @Test
    @DisplayName("rate counters: tenant-only, minute windows, and the purge removes expired windows only")
    void rateCounters() throws SQLException {
        String insert = "INSERT INTO usage.rate_counters (tenant_id, user_id, window_start, request_count) VALUES ('" + TENANT_A + "', '" + U1 + "', ";
        inTx(TENANT_A, U1, false, c -> {
            exec(c, insert + "date_trunc('minute', now()), 1)");
            exec(c, insert + "date_trunc('minute', now()) - interval '3 hours', 5)");
        });
        rejected(TENANT_A, U1, false, insert + "now() + interval '17 seconds', 1)", "ck_rate_counters_window");
        rejected(TENANT_B, UB, false, insert + "date_trunc('minute', now()) - interval '1 minute', 1)", "row-level security");
        assertThat(peek(TENANT_B, UB, false, "SELECT count(*) FROM usage.rate_counters")).isEqualTo("0");
        assertThat(peek(null, null, true, "SELECT count(*) FROM usage.rate_counters")).isEqualTo("0");
        assertThat(peek(TENANT_A, U1, false, "WITH d AS (DELETE FROM usage.rate_counters RETURNING 1) SELECT count(*) FROM d")).as("only the expired window").isEqualTo("1");
    }

    @Test
    @DisplayName("permissions and grants: four new permissions to the right roles, row-level security on, no delete or truncate where history must stay")
    void permissionsAndGrants() throws SQLException {
        try (Connection c = admin()) {
            String held = "SELECT string_agg(r.code, ',' ORDER BY r.code) FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) JOIN identity.permissions p USING (permission_id) WHERE p.code = '";
            assertThat(scalar(c, held + "PLATFORM_PLAN_MANAGE'")).isEqualTo("PLATFORM_ADMIN");
            assertThat(scalar(c, held + "PLATFORM_USAGE_READ'")).isEqualTo("PLATFORM_ADMIN");
            assertThat(scalar(c, held + "TENANT_SUBSCRIPTION_READ'")).isEqualTo("TENANT_ADMIN,TENANT_OWNER");
            assertThat(scalar(c, held + "TENANT_USAGE_READ'")).isEqualTo("TENANT_ADMIN,TENANT_OWNER");
            assertThat(scalar(c, "SELECT count(*) FROM pg_tables WHERE rowsecurity AND (schemaname = 'usage' OR (schemaname = 'platform' AND tablename IN ('subscription_plans', 'subscriptions')))")).isEqualTo("5");
            String grants = "SELECT count(*) FROM information_schema.role_table_grants WHERE grantee = '" + db.appRole() + "' AND ";
            assertThat(scalar(c, grants + "table_schema = 'usage' AND table_name = 'usage_records' AND privilege_type IN ('UPDATE', 'TRUNCATE')")).isEqualTo("0");
            assertThat(scalar(c, grants + "privilege_type IN ('DELETE', 'TRUNCATE') AND table_name IN ('subscription_plans', 'subscriptions', 'usage_daily')")).isEqualTo("0");
            assertThat(scalar(c, grants + "privilege_type IN ('TRUNCATE', 'REFERENCES', 'TRIGGER') AND (table_schema = 'usage' OR table_name IN ('subscription_plans', 'subscriptions'))")).isEqualTo("0");
        }
    }
}
