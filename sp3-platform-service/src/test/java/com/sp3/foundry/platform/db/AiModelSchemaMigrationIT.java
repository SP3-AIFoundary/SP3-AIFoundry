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
 * Verifies the EPIC-03 migrations (V11..V13) against a real PostgreSQL 16 instance: provider, catalogue, secret
 * reference and tenant access rules, immutability triggers, the permission seed, and the least-privilege grants and
 * row-level security of the real (non-owner, non-superuser) runtime role.
 */
class AiModelSchemaMigrationIT {

    private static final UUID PLATFORM_USER = UUID.fromString("00000000-0000-0000-0000-00000000aaa1");
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final String ACTOR = "'" + PLATFORM_USER + "', '" + PLATFORM_USER + "'";

    private static TestDatabase db;
    private static String providerId;
    private static String chatModelId;
    private static String embeddingModelId;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        flyway(db).migrate();
        try (Connection c = admin(db)) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('"
                    + PLATFORM_USER + "', 'pa@example.test', 'Name', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES "
                    + "('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "),"
                    + "('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + ")");
            exec(c, "INSERT INTO ai_model.model_providers (code, name, created_by, updated_by) VALUES ('FIXTURE', 'Fixture provider', " + ACTOR + ")");
            providerId = scalar(c, "SELECT provider_id FROM ai_model.model_providers WHERE code = 'FIXTURE'");
            exec(c, "INSERT INTO ai_model.model_catalog (provider_id, model_code, display_name, supports_chat, supports_streaming, created_by, updated_by) "
                    + "VALUES ('" + providerId + "', 'chat-fixture', 'Chat fixture', true, true, " + ACTOR + ")");
            exec(c, "INSERT INTO ai_model.model_catalog (provider_id, model_code, display_name, supports_embedding, embedding_dimensions, created_by, updated_by) "
                    + "VALUES ('" + providerId + "', 'embed-fixture', 'Embedding fixture', true, 1536, " + ACTOR + ")");
            chatModelId = scalar(c, "SELECT model_id FROM ai_model.model_catalog WHERE model_code = 'chat-fixture'");
            embeddingModelId = scalar(c, "SELECT model_id FROM ai_model.model_catalog WHERE model_code = 'embed-fixture'");
            exec(c, "INSERT INTO ai_model.tenant_model_configs (tenant_id, model_id, purpose, created_by, updated_by) VALUES ('"
                    + TENANT_A + "', '" + chatModelId + "', 'CHAT', " + ACTOR + ")");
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

    private static void setContext(Connection c, String tenant, String platformScope) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true), set_config('sp3.platform_scope', ?, true)")) {
            ps.setString(1, tenant);
            ps.setString(2, platformScope);
            ps.execute();
        }
    }

    /** Counts rows as the runtime role inside a transaction with the given context, then rolls back. */
    private static long countWithContext(String tenant, String platformScope, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setContext(c, tenant, platformScope);
            long n = count(c, sql);
            c.rollback();
            return n;
        }
    }

    private static String insertCatalog(String code, String columns, String values) {
        return "INSERT INTO ai_model.model_catalog (provider_id, model_code, display_name, " + columns + ", created_by, updated_by) VALUES ('"
                + providerId + "', '" + code + "', 'Name', " + values + ", " + ACTOR + ")";
    }

    private static String insertSecretRef(String provider, String reference) {
        return "INSERT INTO ai_model.provider_secret_refs (provider_id, secret_resource_name, created_by, updated_by) VALUES ('"
                + provider + "', '" + reference + "', " + ACTOR + ")";
    }

    @Test
    @DisplayName("providers: code format, approval before ACTIVE, resilience ranges, immutable code, real actors")
    void providerRules() throws SQLException {
        try (Connection c = admin(db)) {
            for (String code : new String[] {"openai", "O", "1OPENAI", "OPEN-AI"}) {
                assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.model_providers (code, name, created_by, updated_by) VALUES ('" + code + "', 'x', " + ACTOR + ")"))
                        .hasMessageContaining("ck_model_providers_code_format");
            }
            assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.model_providers (code, name, created_by, updated_by) VALUES ('FIXTURE', 'dup', " + ACTOR + ")"))
                    .hasMessageContaining("uq_model_providers_code");
            assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.model_providers (code, name, status, created_by, updated_by) VALUES ('NOAPPROVAL', 'x', 'ACTIVE', " + ACTOR + ")"))
                    .hasMessageContaining("ck_model_providers_active_is_approved");
            assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.model_providers (code, name, approved_by, created_by, updated_by) VALUES ('HALFAPPR', 'x', '" + PLATFORM_USER + "', " + ACTOR + ")"))
                    .hasMessageContaining("ck_model_providers_approval_pair");
            assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.model_providers (code, name, created_by, updated_by) VALUES ('NOUSER', 'x', '" + TENANT_A + "', '" + TENANT_A + "')"))
                    .hasMessageContaining("violates foreign key");
            exec(c, "INSERT INTO ai_model.model_providers (code, name, status, approved_by, approved_at, created_by, updated_by) VALUES "
                    + "('APPROVED', 'Approved', 'ACTIVE', '" + PLATFORM_USER + "', now(), " + ACTOR + ")");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.model_providers SET code = 'RENAMED' WHERE code = 'APPROVED'")).hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.model_providers SET max_retries = 6 WHERE code = 'APPROVED'")).hasMessageContaining("ck_model_providers_max_retries");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.model_providers SET connect_timeout_ms = 10 WHERE code = 'APPROVED'")).hasMessageContaining("ck_model_providers_connect_timeout");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.model_providers SET breaker_failure_rate_percent = 0 WHERE code = 'APPROVED'")).hasMessageContaining("ck_model_providers_breaker_rate");
            assertThat(scalar(c, "SELECT status || connect_timeout_ms || read_timeout_ms || max_retries FROM ai_model.model_providers WHERE code = 'FIXTURE'"))
                    .isEqualTo("DISABLED5000600002");
        }
    }

    @Test
    @DisplayName("catalogue: purpose, embedding size, capability and price rules; identity is immutable")
    void catalogueRules() throws SQLException {
        try (Connection c = admin(db)) {
            assertThatThrownBy(() -> exec(c, insertCatalog("dup-check", "supports_chat", "false")))
                    .hasMessageContaining("ck_model_catalog_has_purpose");
            assertThatThrownBy(() -> exec(c, insertCatalog("chat-fixture", "supports_chat", "true")))
                    .hasMessageContaining("uq_model_catalog_provider_model");
            // An embedding model without a size must be rejected (the NULL case is the dangerous one for a CHECK).
            assertThatThrownBy(() -> exec(c, insertCatalog("emb-no-size", "supports_embedding", "true")))
                    .hasMessageContaining("ck_model_catalog_embedding_dimensions");
            assertThatThrownBy(() -> exec(c, insertCatalog("chat-with-size", "supports_chat, embedding_dimensions", "true, 768")))
                    .hasMessageContaining("ck_model_catalog_embedding_dimensions");
            assertThatThrownBy(() -> exec(c, insertCatalog("emb-stream", "supports_embedding, embedding_dimensions, supports_streaming", "true, 8, true")))
                    .hasMessageContaining("ck_model_catalog_streaming_needs_chat");
            assertThatThrownBy(() -> exec(c, insertCatalog("bad code!", "supports_chat", "true")))
                    .hasMessageContaining("ck_model_catalog_model_code_format");
            assertThatThrownBy(() -> exec(c, insertCatalog("price-no-meta", "supports_chat, input_price_per_million", "true, 1.5")))
                    .hasMessageContaining("ck_model_catalog_price_metadata");
            assertThatThrownBy(() -> exec(c, insertCatalog("price-negative", "supports_chat, input_price_per_million, price_currency, price_as_of", "true, -1, 'USD', current_date")))
                    .hasMessageContaining("ck_model_catalog_prices_not_negative");
            exec(c, insertCatalog("price-ok", "supports_chat, input_price_per_million, output_price_per_million, price_currency, price_as_of",
                    "true, 1.5, 6, 'USD', current_date"));
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.model_catalog SET embedding_dimensions = 3072 WHERE model_code = 'embed-fixture'"))
                    .hasMessageContaining("immutable");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.model_catalog SET model_code = 'renamed' WHERE model_code = 'chat-fixture'"))
                    .hasMessageContaining("immutable");
            exec(c, "UPDATE ai_model.model_catalog SET status = 'ACTIVE', display_name = 'Renamed for display' WHERE model_code = 'price-ok'");
        }
    }

    @Test
    @DisplayName("secret references: only names are accepted, a pasted API key is rejected, one platform reference per provider")
    void secretReferences() throws SQLException {
        try (Connection c = admin(db)) {
            exec(c, "INSERT INTO ai_model.model_providers (code, name, created_by, updated_by) VALUES ('SECRETS', 'Secrets test', " + ACTOR + ")");
            String provider = scalar(c, "SELECT provider_id FROM ai_model.model_providers WHERE code = 'SECRETS'");
            for (String pasted : new String[] {"sk-proj-AbCdEf1234567890", "AIzaSyD-pasted-api-key", "env:lower", "projects/x/secrets/y", "https://example.com/secret", ""}) {
                assertThatThrownBy(() -> exec(c, insertSecretRef(provider, pasted))).as("reference '%s'", pasted)
                        .hasMessageContaining("ck_provider_secret_refs_reference_format");
            }
            exec(c, insertSecretRef(provider, "projects/my-project-123/secrets/openai-api-key/versions/latest"));
            assertThatThrownBy(() -> exec(c, insertSecretRef(provider, "env:SP3_OTHER_KEY"))).hasMessageContaining("uq_provider_secret_refs_platform");
            exec(c, "DELETE FROM ai_model.provider_secret_refs WHERE provider_id = '" + provider + "'");
            exec(c, insertSecretRef(provider, "env:SP3_OPENAI_API_KEY"));
            exec(c, "DELETE FROM ai_model.provider_secret_refs WHERE provider_id = '" + provider + "'");
            exec(c, insertSecretRef(provider, "projects/123456789012/secrets/k"));
            assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.provider_secret_refs (provider_id, tenant_id, secret_resource_name, created_by, updated_by) VALUES ('"
                    + provider + "', '" + TENANT_A + "', 'env:SP3_TENANT_KEY', " + ACTOR + ")"))
                    .hasMessageContaining("ck_provider_secret_refs_platform_wide_only");
        }
    }

    @Test
    @DisplayName("tenant access: only for supported purposes, unique, small non-secret JSON object")
    void tenantAccessRules() throws SQLException {
        try (Connection c = admin(db)) {
            String insert = "INSERT INTO ai_model.tenant_model_configs (tenant_id, model_id, purpose, created_by, updated_by) VALUES ('%s', '%s', '%s', " + ACTOR + ")";
            assertThatThrownBy(() -> exec(c, insert.formatted(TENANT_A, chatModelId, "CHAT"))).hasMessageContaining("uq_tenant_model_configs");
            assertThatThrownBy(() -> exec(c, insert.formatted(TENANT_B, chatModelId, "EMBEDDING"))).hasMessageContaining("does not support the purpose");
            assertThatThrownBy(() -> exec(c, insert.formatted(TENANT_B, embeddingModelId, "CHAT"))).hasMessageContaining("does not support the purpose");
            assertThatThrownBy(() -> exec(c, insert.formatted(TENANT_B, chatModelId, "SUMMARY"))).hasMessageContaining("does not support the purpose");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.tenant_model_configs SET model_id = '" + embeddingModelId + "' WHERE tenant_id = '" + TENANT_A + "'"))
                    .hasMessageContaining("does not support the purpose");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.tenant_model_configs SET config_json = '[]'::jsonb WHERE tenant_id = '" + TENANT_A + "'"))
                    .hasMessageContaining("ck_tenant_model_configs_json_object");
            assertThatThrownBy(() -> exec(c, "UPDATE ai_model.tenant_model_configs SET config_json = jsonb_build_object('k', repeat('x', 9000)) WHERE tenant_id = '" + TENANT_A + "'"))
                    .hasMessageContaining("ck_tenant_model_configs_json_size");
        }
    }

    @Test
    @DisplayName("seed: model permissions exist and are granted according to the proposed matrix")
    void permissionSeed() throws SQLException {
        try (Connection c = admin(db)) {
            assertThat(count(c, "SELECT count(*) FROM identity.permissions WHERE code IN "
                    + "('PLATFORM_MODEL_READ', 'PLATFORM_MODEL_MANAGE', 'PLATFORM_TENANT_MODEL_MANAGE', 'TENANT_MODEL_READ')")).isEqualTo(4);
            String has = "SELECT count(*) FROM identity.role_permissions rp JOIN identity.roles r USING (role_id) "
                    + "JOIN identity.permissions p ON p.permission_id = rp.permission_id WHERE r.code = '%s' AND p.code = '%s'";
            assertThat(count(c, has.formatted("PLATFORM_ADMIN", "PLATFORM_MODEL_READ"))).isEqualTo(1);
            assertThat(count(c, has.formatted("PLATFORM_ADMIN", "PLATFORM_MODEL_MANAGE"))).isEqualTo(1);
            assertThat(count(c, has.formatted("PLATFORM_ADMIN", "PLATFORM_TENANT_MODEL_MANAGE"))).isEqualTo(1);
            assertThat(count(c, has.formatted("TENANT_OWNER", "TENANT_MODEL_READ"))).isEqualTo(1);
            assertThat(count(c, has.formatted("TENANT_ADMIN", "TENANT_MODEL_READ"))).isEqualTo(1);
            assertThat(count(c, has.formatted("TENANT_MEMBER", "TENANT_MODEL_READ"))).isZero();
            assertThat(count(c, has.formatted("TENANT_REVIEWER", "TENANT_MODEL_READ"))).isZero();
        }
    }

    @Test
    @DisplayName("runtime role: no delete or truncate, reads without context, writes only in a platform-scoped transaction")
    void runtimeRolePrivilegesAndWrites() throws SQLException {
        try (Connection c = app()) {
            assertThatThrownBy(() -> exec(c, "DELETE FROM ai_model.model_providers")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "DELETE FROM ai_model.tenant_model_configs")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> exec(c, "TRUNCATE ai_model.model_catalog")).hasMessageContaining("permission denied");
            assertThat(count(c, "SELECT count(*) FROM ai_model.model_providers WHERE code = 'FIXTURE'")).isEqualTo(1);
            assertThat(count(c, "SELECT count(*) FROM ai_model.model_catalog WHERE provider_id = '" + providerId + "'")).isGreaterThanOrEqualTo(2);
            assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.model_providers (code, name, created_by, updated_by) VALUES ('RLSCHECK', 'x', " + ACTOR + ")"))
                    .hasMessageContaining("row-level security");
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setContext(c, "", "on");
            exec(c, "INSERT INTO ai_model.model_providers (code, name, created_by, updated_by) VALUES ('PLATFORMWRITE', 'x', " + ACTOR + ")");
            exec(c, "UPDATE ai_model.model_catalog SET notes = 'edited by platform scope' WHERE model_code = 'chat-fixture'");
            c.rollback();
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setContext(c, TENANT_A.toString(), "");
            // A tenant context can neither grant itself a model nor change the catalogue.
            assertThatThrownBy(() -> exec(c, "INSERT INTO ai_model.tenant_model_configs (tenant_id, model_id, purpose, created_by, updated_by) VALUES ('"
                    + TENANT_A + "', '" + embeddingModelId + "', 'EMBEDDING', " + ACTOR + ")")).hasMessageContaining("row-level security");
            c.rollback();
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setContext(c, TENANT_A.toString(), "");
            try (Statement s = c.createStatement()) {
                assertThat(s.executeUpdate("UPDATE ai_model.model_catalog SET notes = 'tenant edit' WHERE model_code = 'chat-fixture'")).isZero();
            }
            c.rollback();
        }
    }

    @Test
    @DisplayName("row-level security: a tenant sees only its own model access; no context shows nothing; platform scope sees all")
    void tenantModelConfigsAreIsolated() throws SQLException {
        String all = "SELECT count(*) FROM ai_model.tenant_model_configs WHERE tenant_id = '" + TENANT_A + "'";
        assertThat(countWithContext("", "", all)).isZero();
        assertThat(countWithContext(TENANT_B.toString(), "", all)).isZero();
        assertThat(countWithContext(TENANT_A.toString(), "", all)).isEqualTo(1);
        assertThat(countWithContext("", "on", all)).isEqualTo(1);
    }

    @Test
    @DisplayName("runtime role is neither superuser nor able to bypass row-level security")
    void runtimeRoleIsRestricted() throws SQLException {
        try (Connection c = admin(db)) {
            assertThat(count(c, "SELECT count(*) FROM pg_roles WHERE rolname = '" + db.appRole() + "' AND NOT rolsuper AND NOT rolbypassrls")).isEqualTo(1);
            assertThat(count(c, "SELECT count(*) FROM pg_tables WHERE schemaname = 'ai_model' AND tableowner = '" + db.appRole() + "'")).isZero();
        }
    }
}
