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
 * Verifies the EPIC-08 migrations (V24, V25) against a real PostgreSQL: assistants and their versions (published versions are
 * history), knowledge bases of a version, the access policy, the rule assistant.usable_assistants / can_use_assistant (who may use
 * which assistant), the seeded permissions, and the grants and row-level security of the real runtime role.
 */
class AssistantSchemaMigrationIT {

    private static UUID id(String suffix) {
        return UUID.fromString("00000000-0000-0000-0000-00000000" + suffix);
    }

    private static final UUID PA = id("aaa1");
    private static final UUID TENANT_A = id("00a1");
    private static final UUID TENANT_B = id("00b1");
    private static final UUID OWNER = id("0c00");
    private static final UUID U1 = id("0c01");
    private static final UUID U2 = id("0c02");
    private static final UUID REVIEWER = id("0c03");
    private static final UUID U_DEACTIVATED = id("0c04");
    private static final UUID U_OTHER_TENANT = id("0c05");
    private static final UUID U_INVITED = id("0c06");
    private static final UUID U_NO_ROLE = id("0c07");
    private static final UUID DEPT_A = id("0d01");
    private static final UUID DEPT_B = id("0d03");
    private static final UUID KB_A1 = id("0e01");
    private static final UUID KB_A2 = id("0e02");
    private static final UUID KB_B = id("0e03");
    private static final UUID PROVIDER = id("0b01");
    private static final UUID MODEL_A = id("0b02");
    private static final UUID MODEL_B = id("0b03");
    private static final UUID CONFIG_A = id("0b11");
    private static final UUID CONFIG_B = id("0b13");
    private static final UUID OPEN = id("0a01");
    private static final UUID FOR_REVIEWERS = id("0a02");
    private static final UUID FOR_DEPT = id("0a03");
    private static final UUID DRAFT_ONLY = id("0a04");
    private static final UUID ARCHIVED = id("0a05");
    private static final UUID NOBODY = id("0a06");
    private static final UUID OPEN_B = id("0a0b");
    private static final UUID V_DRAFT = id("0004");
    private static final UUID V_OPEN = id("0001");
    private static final UUID V_OPEN_B = id("00b1");
    private static final String ACTOR = "'" + PA + "', '" + PA + "'";

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        Flyway.configure().dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole())).locations("classpath:db/migration").load().migrate();
        try (Connection c = admin()) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + PA + "', 'pa@example.test', 'PA', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            for (Object[] u : new Object[][] {{OWNER, "uo"}, {U1, "u1"}, {U2, "u2"}, {REVIEWER, "u3"}, {U_DEACTIVATED, "u4"}, {U_OTHER_TENANT, "ub"}, {U_NO_ROLE, "un"}}) {
                exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + u[0] + "', '" + u[1] + "@example.test', '" + u[1] + "', 'TENANT', 'ACTIVE', 'not-a-real-hash')");
            }
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status) VALUES ('" + U_INVITED + "', 'ui@example.test', 'ui', 'TENANT', 'INVITED')");
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES ('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "), ('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE'");
            exec(c, "INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES "
                    + "('" + TENANT_A + "', '" + OWNER + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U1 + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U2 + "', 'ACTIVE'), "
                    + "('" + TENANT_A + "', '" + REVIEWER + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U_DEACTIVATED + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U_NO_ROLE + "', 'ACTIVE'), "
                    + "('" + TENANT_A + "', '" + U_INVITED + "', 'INVITED'), ('" + TENANT_B + "', '" + U_OTHER_TENANT + "', 'ACTIVE')");
            exec(c, "UPDATE identity.tenant_users SET status = 'DEACTIVATED' WHERE user_id = '" + U_DEACTIVATED + "'");
            exec(c, "INSERT INTO identity.user_roles (tenant_id, user_id, role_id) VALUES "
                    + "('" + TENANT_A + "', '" + OWNER + "', " + role("TENANT_OWNER") + "), ('" + TENANT_A + "', '" + U1 + "', " + role("TENANT_MEMBER") + "), "
                    + "('" + TENANT_A + "', '" + U2 + "', " + role("TENANT_MEMBER") + "), ('" + TENANT_A + "', '" + REVIEWER + "', " + role("TENANT_REVIEWER") + "), "
                    + "('" + TENANT_A + "', '" + U_DEACTIVATED + "', " + role("TENANT_MEMBER") + "), ('" + TENANT_A + "', '" + U_INVITED + "', " + role("TENANT_MEMBER") + "), "
                    + "('" + TENANT_B + "', '" + U_OTHER_TENANT + "', " + role("TENANT_MEMBER") + ")");
            exec(c, "INSERT INTO identity.departments (department_id, tenant_id, name, created_by, updated_by) VALUES ('" + DEPT_A + "', '" + TENANT_A + "', 'Maintenance', " + ACTOR + "), ('" + DEPT_B + "', '" + TENANT_B + "', 'Maintenance', " + ACTOR + ")");
            exec(c, "INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES ('" + TENANT_A + "', '" + U2 + "', '" + DEPT_A + "', '" + PA + "')");
            exec(c, "INSERT INTO knowledge.knowledge_bases (kb_id, tenant_id, name, created_by, updated_by) VALUES ('" + KB_A1 + "', '" + TENANT_A + "', 'KB one', " + ACTOR + "), ('" + KB_A2 + "', '" + TENANT_A + "', 'KB two', " + ACTOR + "), ('" + KB_B + "', '" + TENANT_B + "', 'KB b', " + ACTOR + ")");
            exec(c, "INSERT INTO ai_model.model_providers (provider_id, code, name, status, approved_by, approved_at, created_by, updated_by) VALUES ('" + PROVIDER + "', 'TESTP', 'Test', 'ACTIVE', '" + PA + "', now(), " + ACTOR + ")");
            exec(c, "INSERT INTO ai_model.model_catalog (model_id, provider_id, model_code, display_name, status, supports_chat, created_by, updated_by) VALUES "
                    + "('" + MODEL_A + "', '" + PROVIDER + "', 'chat-a', 'Chat A', 'ACTIVE', true, " + ACTOR + "), ('" + MODEL_B + "', '" + PROVIDER + "', 'chat-b', 'Chat B', 'ACTIVE', true, " + ACTOR + ")");
            exec(c, "INSERT INTO ai_model.tenant_model_configs (config_id, tenant_id, model_id, purpose, created_by, updated_by) VALUES "
                    + "('" + CONFIG_A + "', '" + TENANT_A + "', '" + MODEL_A + "', 'CHAT', " + ACTOR + "), ('" + CONFIG_B + "', '" + TENANT_B + "', '" + MODEL_B + "', 'CHAT', " + ACTOR + ")");

            published(c, "Open", OPEN, V_OPEN, TENANT_A, CONFIG_A, "ALL");
            published(c, "Reviewers only", FOR_REVIEWERS, id("0002"), TENANT_A, CONFIG_A, "RESTRICTED");
            published(c, "Maintenance only", FOR_DEPT, id("0003"), TENANT_A, CONFIG_A, "RESTRICTED");
            exec(c, "INSERT INTO assistant.assistants (assistant_id, tenant_id, name, created_by, updated_by) VALUES ('" + DRAFT_ONLY + "', '" + TENANT_A + "', 'Draft one', " + ACTOR + ")");
            exec(c, "INSERT INTO assistant.assistant_versions (version_id, tenant_id, assistant_id, version_number, created_by, updated_by) VALUES ('" + V_DRAFT + "', '" + TENANT_A + "', '" + DRAFT_ONLY + "', 1, " + ACTOR + ")");
            published(c, "Archived one", ARCHIVED, id("0005"), TENANT_A, CONFIG_A, "ALL");
            exec(c, "UPDATE assistant.assistants SET status = 'ARCHIVED', status_before_archive = 'PUBLISHED', archived_by = '" + PA + "', archived_at = now() WHERE assistant_id = '" + ARCHIVED + "'");
            published(c, "Nobody listed", NOBODY, id("0006"), TENANT_A, CONFIG_A, "RESTRICTED");
            published(c, "Open B", OPEN_B, V_OPEN_B, TENANT_B, CONFIG_B, "ALL");
            exec(c, "INSERT INTO assistant.assistant_access (tenant_id, assistant_id, principal_type, role_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_REVIEWERS + "', 'ROLE', " + role("TENANT_REVIEWER") + ", '" + PA + "')");
            exec(c, "INSERT INTO assistant.assistant_access (tenant_id, assistant_id, principal_type, department_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_DEPT + "', 'DEPARTMENT', '" + DEPT_A + "', '" + PA + "')");
            exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES ('" + TENANT_A + "', '" + V_DRAFT + "', '" + KB_A1 + "')");
            // history needs a base on a published version to prove that it cannot be removed; the guard is switched off only for this seed row
            exec(c, "ALTER TABLE assistant.assistant_version_knowledge_bases DISABLE TRIGGER trg_assistant_version_kbs_guard");
            exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES ('" + TENANT_A + "', '" + id("0003") + "', '" + KB_A2 + "')");
            exec(c, "ALTER TABLE assistant.assistant_version_knowledge_bases ENABLE TRIGGER trg_assistant_version_kbs_guard");
        }
    }

    /** A published assistant, created the way the application does it: assistant, published version, then the pointer. */
    private static void published(Connection c, String name, UUID assistant, UUID version, UUID tenant, UUID config, String mode) throws SQLException {
        exec(c, "INSERT INTO assistant.assistants (assistant_id, tenant_id, name, access_mode, created_by, updated_by) VALUES ('" + assistant + "', '" + tenant + "', '" + name + "', '" + mode + "', " + ACTOR + ")");
        exec(c, "INSERT INTO assistant.assistant_versions (version_id, tenant_id, assistant_id, version_number, state, instructions, model_config_id, created_by, updated_by, published_by, published_at) VALUES ('"
                + version + "', '" + tenant + "', '" + assistant + "', 1, 'PUBLISHED', 'Answer from sources', '" + config + "', " + ACTOR + ", '" + PA + "', now())");
        exec(c, "UPDATE assistant.assistants SET status = 'PUBLISHED', current_version_id = '" + version + "' WHERE assistant_id = '" + assistant + "'");
    }

    private static String role(String code) {
        return "(SELECT role_id FROM identity.roles WHERE code = '" + code + "')";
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

    private static boolean canUse(UUID tenantInForce, UUID askTenant, UUID assistant, UUID user) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            if (tenantInForce != null) {
                setTenant(c, tenantInForce);
            }
            String u = user == null ? "NULL::uuid" : "'" + user + "'";
            String a = assistant == null ? "NULL::uuid" : "'" + assistant + "'";
            // PostgreSQL gives a boolean as "t" or "f" through getString
            boolean result = "t".equals(scalar(c, "SELECT assistant.can_use_assistant('" + askTenant + "', " + a + ", " + u + ")"));
            c.rollback();
            return result;
        }
    }

    private static String usable(UUID tenantInForce, UUID askTenant, UUID user) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            if (tenantInForce != null) {
                setTenant(c, tenantInForce);
            }
            String u = user == null ? "NULL::uuid" : "'" + user + "'";
            String result = scalar(c, "SELECT coalesce(string_agg(r.assistant_id::text, ',' ORDER BY r.assistant_id), 'none') FROM assistant.usable_assistants('" + askTenant + "', " + u + ") r");
            c.rollback();
            return result;
        }
    }

    private static String joined(UUID... ids) {
        return java.util.Arrays.stream(ids).map(UUID::toString).sorted().collect(java.util.stream.Collectors.joining(","));
    }

    @Test
    @DisplayName("permissions: manage for owner and admin, use for all four tenant roles, nothing for platform roles")
    void permissionsSeeded() throws SQLException {
        try (Connection c = admin()) {
            String holders = "SELECT string_agg(r.code, ',' ORDER BY r.code) FROM identity.role_permissions rp JOIN identity.roles r ON r.role_id = rp.role_id "
                    + "JOIN identity.permissions p ON p.permission_id = rp.permission_id WHERE p.code = '";
            assertThat(scalar(c, holders + "TENANT_ASSISTANT_MANAGE'")).isEqualTo("TENANT_ADMIN,TENANT_OWNER");
            assertThat(scalar(c, holders + "TENANT_ASSISTANT_USE'")).isEqualTo("TENANT_ADMIN,TENANT_MEMBER,TENANT_OWNER,TENANT_REVIEWER");
        }
    }

    @Test
    @DisplayName("assistants: plain unique names, states, access mode, archive columns, pointer to a published version")
    void assistantConstraints() throws SQLException {
        try (Connection c = admin()) {
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistants (tenant_id, name, created_by, updated_by) VALUES ('" + TENANT_A + "', 'open', " + ACTOR + ")")).hasMessageContaining("uq_assistants_tenant_name");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistants (tenant_id, name, created_by, updated_by) VALUES ('" + TENANT_A + "', ' x', " + ACTOR + ")")).hasMessageContaining("ck_assistants_name");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistants (tenant_id, name, created_by, updated_by) VALUES ('" + TENANT_A + "', '', " + ACTOR + ")")).hasMessageContaining("ck_assistants_name");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistants (tenant_id, name, access_mode, created_by, updated_by) VALUES ('" + TENANT_A + "', 'am', 'SOME', " + ACTOR + ")")).hasMessageContaining("ck_assistants_access_mode");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistants (tenant_id, name, status, created_by, updated_by) VALUES ('" + TENANT_A + "', 'st', 'PUBLISHED', " + ACTOR + ")")).hasMessageContaining("ck_assistants_state");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistants SET status = 'DRAFT' WHERE assistant_id = '" + OPEN + "'")).hasMessageContaining("ck_assistants_state");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistants SET current_version_id = '" + V_DRAFT + "' WHERE assistant_id = '" + DRAFT_ONLY + "'")).hasMessageContaining("must be PUBLISHED");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistants SET current_version_id = '" + id("0002") + "' WHERE assistant_id = '" + OPEN + "'")).satisfiesAnyOf(
                    e -> assertThat(e).hasMessageContaining("fk_assistants_current_version"), e -> assertThat(e).hasMessageContaining("must be PUBLISHED"));
            exec(c, "INSERT INTO assistant.assistants (tenant_id, name, created_by, updated_by) VALUES ('" + TENANT_B + "', 'Open', " + ACTOR + ")");
        }
    }

    @Test
    @DisplayName("versions: limits, completeness once published, one draft and one published, tenant keys")
    void versionConstraints() throws SQLException {
        try (Connection c = admin()) {
            String draft = "UPDATE assistant.assistant_versions SET %s WHERE version_id = '" + V_DRAFT + "'";
            assertThatThrownBy(() -> exec(c, draft.formatted("instructions = repeat('x', 4001)"))).hasMessageContaining("ck_assistant_versions_instructions");
            assertThatThrownBy(() -> exec(c, draft.formatted("temperature = 1.5"))).hasMessageContaining("ck_assistant_versions_temperature");
            assertThatThrownBy(() -> exec(c, draft.formatted("retrieval_limit = 0"))).hasMessageContaining("ck_assistant_versions_limit");
            assertThatThrownBy(() -> exec(c, draft.formatted("retrieval_limit = 21"))).hasMessageContaining("ck_assistant_versions_limit");
            assertThatThrownBy(() -> exec(c, draft.formatted("min_similarity = 1.2"))).hasMessageContaining("ck_assistant_versions_similarity");
            assertThatThrownBy(() -> exec(c, draft.formatted("max_output_tokens = 0"))).hasMessageContaining("ck_assistant_versions_max_output");
            assertThatThrownBy(() -> exec(c, draft.formatted("abstain_message = ''"))).hasMessageContaining("ck_assistant_versions_abstain");
            assertThatThrownBy(() -> exec(c, draft.formatted("model_config_id = '" + CONFIG_B + "'"))).hasMessageContaining("fk_assistant_versions_model");
            assertThatThrownBy(() -> exec(c, draft.formatted("state = 'PUBLISHED'"))).hasMessageContaining("ck_assistant_versions_complete");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, state, instructions, created_by, updated_by, published_by, published_at) VALUES ('"
                    + TENANT_A + "', '" + DRAFT_ONLY + "', 2, 'PUBLISHED', 'x', " + ACTOR + ", '" + PA + "', now())")).hasMessageContaining("ck_assistant_versions_complete");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, created_by, updated_by, published_by, published_at) VALUES ('"
                    + TENANT_A + "', '" + OPEN + "', 2, " + ACTOR + ", '" + PA + "', now())")).hasMessageContaining("ck_assistant_versions_draft_unpublished");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, created_by, updated_by) VALUES ('" + TENANT_A + "', '" + DRAFT_ONLY + "', 2, " + ACTOR + ")")).hasMessageContaining("uq_assistant_versions_one_draft");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, created_by, updated_by) VALUES ('" + TENANT_A + "', '" + DRAFT_ONLY + "', 1, " + ACTOR + ")")).hasMessageContaining("uq_assistant_versions_number");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, state, instructions, model_config_id, created_by, updated_by, published_by, published_at) VALUES ('"
                    + TENANT_A + "', '" + OPEN + "', 2, 'PUBLISHED', 'x', '" + CONFIG_A + "', " + ACTOR + ", '" + PA + "', now())")).hasMessageContaining("uq_assistant_versions_one_published");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, created_by, updated_by) VALUES ('" + TENANT_B + "', '" + OPEN + "', 9, " + ACTOR + ")")).hasMessageContaining("fk_assistant_versions_assistant");
        }
    }

    @Test
    @DisplayName("history: published versions cannot be changed or deleted; publish moves on, the old one is superseded")
    void publishedVersionsAreHistory() throws SQLException {
        try (Connection c = admin()) {
            UUID v2 = id("0011");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistant_versions SET instructions = 'changed' WHERE version_id = '" + V_OPEN + "'")).hasMessageContaining("cannot be changed");
            assertThatThrownBy(() -> exec(c, "DELETE FROM assistant.assistant_versions WHERE version_id = '" + V_OPEN + "'")).hasMessageContaining("cannot be deleted");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistant_versions SET state = 'DRAFT', published_at = NULL, published_by = NULL WHERE version_id = '" + V_OPEN + "'")).hasMessageContaining("cannot be changed");

            c.setAutoCommit(false);
            exec(c, "INSERT INTO assistant.assistant_versions (version_id, tenant_id, assistant_id, version_number, instructions, model_config_id, created_by, updated_by) VALUES ('"
                    + v2 + "', '" + TENANT_A + "', '" + OPEN + "', 2, 'New text', '" + CONFIG_A + "', " + ACTOR + ")");
            exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES ('" + TENANT_A + "', '" + v2 + "', '" + KB_A1 + "')");
            exec(c, "UPDATE assistant.assistant_versions SET state = 'SUPERSEDED' WHERE version_id = '" + V_OPEN + "'");
            exec(c, "UPDATE assistant.assistant_versions SET state = 'PUBLISHED', published_by = '" + PA + "', published_at = now() WHERE version_id = '" + v2 + "'");
            exec(c, "UPDATE assistant.assistants SET current_version_id = '" + v2 + "' WHERE assistant_id = '" + OPEN + "'");
            c.commit();
            c.setAutoCommit(true);

            assertThat(scalar(c, "SELECT string_agg(version_number || ':' || state, ',' ORDER BY version_number) FROM assistant.assistant_versions WHERE assistant_id = '" + OPEN + "'")).isEqualTo("1:SUPERSEDED,2:PUBLISHED");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistant_versions SET state = 'PUBLISHED' WHERE version_id = '" + V_OPEN + "'")).hasMessageContaining("cannot be changed");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistant_versions SET instructions = 'x' WHERE version_id = '" + V_OPEN + "'")).hasMessageContaining("cannot be changed");
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistants SET current_version_id = '" + V_OPEN + "' WHERE assistant_id = '" + OPEN + "'")).hasMessageContaining("must be PUBLISHED");
            // a draft can be edited and discarded
            exec(c, "UPDATE assistant.assistant_versions SET instructions = 'Edited' WHERE version_id = '" + V_DRAFT + "'");
        }
    }

    @Test
    @DisplayName("knowledge bases of a version: same tenant, no duplicates, at most 10, only a draft changes, a base in use cannot be deleted")
    void versionKnowledgeBases() throws SQLException {
        try (Connection c = admin()) {
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES ('" + TENANT_A + "', '" + V_DRAFT + "', '" + KB_B + "')")).hasMessageContaining("fk_assistant_version_kbs_kb");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES ('" + TENANT_A + "', '" + V_DRAFT + "', '" + KB_A1 + "')")).hasMessageContaining("pk_assistant_version_kbs");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES ('" + TENANT_A + "', '" + id("0002") + "', '" + KB_A2 + "')")).hasMessageContaining("cannot be changed");
            assertThatThrownBy(() -> exec(c, "DELETE FROM assistant.assistant_version_knowledge_bases WHERE version_id = '" + id("0003") + "'")).hasMessageContaining("cannot be changed");
            assertThatThrownBy(() -> exec(c, "DELETE FROM knowledge.knowledge_bases WHERE kb_id = '" + KB_A1 + "'")).hasMessageContaining("fk_assistant_version_kbs_kb");

            exec(c, "INSERT INTO knowledge.knowledge_bases (kb_id, tenant_id, name, created_by, updated_by) SELECT ('00000000-0000-0000-0000-0000000f00' || lpad(g::text, 2, '0'))::uuid, '" + TENANT_A
                    + "', 'Many ' || g, '" + PA + "', '" + PA + "' FROM generate_series(1, 11) g");
            exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) SELECT '" + TENANT_A + "', '" + V_DRAFT
                    + "', ('00000000-0000-0000-0000-0000000f00' || lpad(g::text, 2, '0'))::uuid FROM generate_series(1, 9) g");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES ('" + TENANT_A + "', '" + V_DRAFT + "', '00000000-0000-0000-0000-0000000f0010')")).hasMessageContaining("at most 10");
            exec(c, "DELETE FROM assistant.assistant_version_knowledge_bases WHERE version_id = '" + V_DRAFT + "' AND kb_id <> '" + KB_A1 + "'");
        }
    }

    @Test
    @DisplayName("access rows: only on RESTRICTED assistants, principal shape, tenant keys, duplicates, a used department cannot be deleted")
    void accessRows() throws SQLException {
        try (Connection c = admin()) {
            String head = "INSERT INTO assistant.assistant_access (tenant_id, assistant_id, principal_type, ";
            assertThatThrownBy(() -> exec(c, head + "role_id, created_by) VALUES ('" + TENANT_A + "', '" + DRAFT_ONLY + "', 'ROLE', " + role("TENANT_MEMBER") + ", '" + PA + "')")).hasMessageContaining("must be RESTRICTED");
            assertThatThrownBy(() -> exec(c, head + "role_id, department_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_REVIEWERS + "', 'ROLE', " + role("TENANT_MEMBER") + ", '" + DEPT_A + "', '" + PA + "')")).hasMessageContaining("ck_assistant_access_principal");
            assertThatThrownBy(() -> exec(c, head + "created_by) VALUES ('" + TENANT_A + "', '" + FOR_REVIEWERS + "', 'ROLE', '" + PA + "')")).hasMessageContaining("ck_assistant_access_principal");
            assertThatThrownBy(() -> exec(c, head + "role_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_REVIEWERS + "', 'DEPARTMENT', " + role("TENANT_MEMBER") + ", '" + PA + "')")).hasMessageContaining("ck_assistant_access_principal");
            assertThatThrownBy(() -> exec(c, head + "role_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_REVIEWERS + "', 'ROLE', " + role("TENANT_REVIEWER") + ", '" + PA + "')")).hasMessageContaining("uq_assistant_access_role");
            assertThatThrownBy(() -> exec(c, head + "department_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_DEPT + "', 'DEPARTMENT', '" + DEPT_A + "', '" + PA + "')")).hasMessageContaining("uq_assistant_access_department");
            assertThatThrownBy(() -> exec(c, head + "department_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_DEPT + "', 'DEPARTMENT', '" + DEPT_B + "', '" + PA + "')")).hasMessageContaining("fk_assistant_access_department");
            assertThatThrownBy(() -> exec(c, head + "role_id, created_by) VALUES ('" + TENANT_A + "', '" + FOR_DEPT + "', 'ROLE', (SELECT role_id FROM identity.roles WHERE scope = 'PLATFORM' LIMIT 1), '" + PA + "')")).hasMessageContaining("fk_assistant_access_role");
            assertThatThrownBy(() -> exec(c, "DELETE FROM identity.departments WHERE department_id = '" + DEPT_A + "'")).hasMessageContaining("fk_assistant_access_department");
        }
    }

    @Test
    @DisplayName("rule: who may use which assistant (open, by role, by department, empty RESTRICTED, draft, archived, deactivated, invited, no role, other tenant, NULL)")
    void usageRule() throws SQLException {
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, U1)).isTrue();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, OWNER)).isTrue();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, REVIEWER)).isTrue();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, U_DEACTIVATED)).as("deactivated").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, U_INVITED)).as("invited").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, U_NO_ROLE)).as("no role, so no TENANT_ASSISTANT_USE").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, U_OTHER_TENANT)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, PA)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN, null)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, null, U1)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, UUID.randomUUID(), U1)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, FOR_REVIEWERS, REVIEWER)).as("listed role").isTrue();
        assertThat(canUse(TENANT_A, TENANT_A, FOR_REVIEWERS, U1)).as("other role").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, FOR_REVIEWERS, OWNER)).as("owner has no automatic use").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, FOR_DEPT, U2)).as("member of the listed department").isTrue();
        assertThat(canUse(TENANT_A, TENANT_A, FOR_DEPT, U1)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, FOR_DEPT, OWNER)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, NOBODY, U1)).as("RESTRICTED without rows").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, NOBODY, OWNER)).isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, DRAFT_ONLY, U1)).as("draft assistant").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, ARCHIVED, U1)).as("archived assistant").isFalse();
        assertThat(canUse(TENANT_A, TENANT_A, OPEN_B, U1)).isFalse();
        assertThat(canUse(TENANT_B, TENANT_A, OPEN, U1)).as("tenant B in force, asking for tenant A").isFalse();
        assertThat(canUse(TENANT_B, TENANT_B, OPEN_B, U_OTHER_TENANT)).isTrue();
        assertThat(canUse(TENANT_B, TENANT_B, OPEN_B, U1)).isFalse();
        assertThat(canUse(null, TENANT_A, OPEN, U1)).as("no tenant in force").isFalse();

        assertThat(usable(TENANT_A, TENANT_A, U1)).isEqualTo(OPEN.toString());
        assertThat(usable(TENANT_A, TENANT_A, U2)).isEqualTo(joined(OPEN, FOR_DEPT));
        assertThat(usable(TENANT_A, TENANT_A, REVIEWER)).isEqualTo(joined(OPEN, FOR_REVIEWERS));
        assertThat(usable(TENANT_A, TENANT_A, OWNER)).isEqualTo(OPEN.toString());
        assertThat(usable(TENANT_A, TENANT_A, U_DEACTIVATED)).isEqualTo("none");
        assertThat(usable(TENANT_A, TENANT_A, null)).isEqualTo("none");
        assertThat(usable(TENANT_A, TENANT_B, U_OTHER_TENANT)).as("tenant A in force, asking for tenant B").isEqualTo("none");
    }

    @Test
    @DisplayName("rule: department, role, mode and permission changes take effect at once, nothing is cached")
    void changesTakeEffectAtOnce() throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            setTenant(c, TENANT_A);
            String ask = "SELECT assistant.can_use_assistant('" + TENANT_A + "', '" + FOR_DEPT + "', '" + U1 + "')";
            assertThat(scalar(c, ask)).isEqualTo("f");
            exec(c, "INSERT INTO identity.user_departments (tenant_id, user_id, department_id, added_by) VALUES ('" + TENANT_A + "', '" + U1 + "', '" + DEPT_A + "', '" + PA + "')");
            assertThat(scalar(c, ask)).isEqualTo("t");
            exec(c, "DELETE FROM identity.user_departments WHERE user_id = '" + U1 + "' AND department_id = '" + DEPT_A + "'");
            assertThat(scalar(c, ask)).isEqualTo("f");
            exec(c, "UPDATE assistant.assistants SET access_mode = 'ALL' WHERE assistant_id = '" + FOR_REVIEWERS + "'");
            assertThat(scalar(c, "SELECT assistant.can_use_assistant('" + TENANT_A + "', '" + FOR_REVIEWERS + "', '" + U1 + "')")).isEqualTo("t");
            c.rollback();
        }
        try (Connection c = admin()) {
            c.setAutoCommit(false);
            exec(c, "DELETE FROM identity.role_permissions rp USING identity.permissions p, identity.roles r WHERE rp.permission_id = p.permission_id AND rp.role_id = r.role_id "
                    + "AND p.code = 'TENANT_ASSISTANT_USE' AND r.code = 'TENANT_MEMBER'");
            assertThat(scalar(c, "SELECT assistant.can_use_assistant('" + TENANT_A + "', '" + OPEN + "', '" + U1 + "')")).as("permission removed from the role").isEqualTo("f");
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
            try (ResultSet rs = s.executeQuery("EXPLAIN (VERBOSE, COSTS OFF) SELECT a.assistant_id FROM assistant.assistants a "
                    + "JOIN assistant.usable_assistants('" + TENANT_A + "', '" + U1 + "') r ON r.assistant_id = a.assistant_id")) {
                while (rs.next()) {
                    plan.append(rs.getString(1)).append('\n');
                }
            }
            c.rollback();
            assertThat(plan.toString()).doesNotContain("usable_assistants");
        }
    }

    @Test
    @DisplayName("grants and row-level security of the runtime role")
    void grantsAndRowLevelSecurity() throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            assertThat(scalar(c, "SELECT count(*) FROM assistant.assistants")).as("no tenant in force").isEqualTo("0");
            setTenant(c, TENANT_A);
            assertThat(scalar(c, "SELECT count(*) FROM assistant.assistants")).isEqualTo("6");
            assertThat(scalar(c, "SELECT count(*) FROM assistant.assistant_versions WHERE tenant_id = '" + TENANT_B + "'")).isEqualTo("0");
            assertThat(scalar(c, "SELECT count(*) FROM assistant.assistant_access")).isEqualTo("2");
            c.rollback();

            setTenant(c, TENANT_B);
            assertThat(scalar(c, "SELECT count(*) FROM assistant.assistant_access")).isEqualTo("0");
            assertThat(scalar(c, "SELECT count(*) FROM assistant.assistant_version_knowledge_bases")).isEqualTo("0");
            assertThatThrownBy(() -> exec(c, "INSERT INTO assistant.assistants (tenant_id, name, created_by, updated_by) VALUES ('" + TENANT_A + "', 'Intruder', " + ACTOR + ")")).hasMessageContaining("row-level security");
            c.rollback();

            setTenant(c, TENANT_A);
            assertThatThrownBy(() -> exec(c, "DELETE FROM assistant.assistants WHERE assistant_id = '" + DRAFT_ONLY + "'")).hasMessageContaining("permission denied");
            c.rollback();
            setTenant(c, TENANT_A);
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistant_access SET role_scope = 'TENANT'")).hasMessageContaining("permission denied");
            c.rollback();
            setTenant(c, TENANT_A);
            assertThatThrownBy(() -> exec(c, "UPDATE assistant.assistant_version_knowledge_bases SET added_at = now()")).hasMessageContaining("permission denied");
            c.rollback();
            setTenant(c, TENANT_A);
            assertThatThrownBy(() -> exec(c, "DELETE FROM assistant.assistant_versions WHERE version_id = '" + V_OPEN + "'")).hasMessageContaining("cannot be deleted");
            c.rollback();

            setTenant(c, TENANT_A);
            exec(c, "UPDATE assistant.assistants SET description = 'x' WHERE assistant_id = '" + DRAFT_ONLY + "'");
            exec(c, "UPDATE assistant.assistant_versions SET instructions = 'Edited draft' WHERE version_id = '" + V_DRAFT + "'");
            exec(c, "UPDATE assistant.assistants SET access_mode = 'RESTRICTED' WHERE assistant_id = '" + OPEN + "'");
            exec(c, "INSERT INTO assistant.assistant_access (tenant_id, assistant_id, principal_type, role_id, created_by) VALUES ('" + TENANT_A + "', '" + OPEN + "', 'ROLE', " + role("TENANT_OWNER") + ", '" + PA + "')");
            exec(c, "DELETE FROM assistant.assistant_access WHERE assistant_id = '" + OPEN + "'");
            assertThatThrownBy(() -> exec(c, "DELETE FROM identity.departments WHERE department_id = '" + DEPT_A + "'")).hasMessageContaining("fk_assistant_access_department");
            c.rollback();

            setTenant(c, TENANT_A);
            exec(c, "DELETE FROM assistant.assistant_versions WHERE version_id = '" + V_DRAFT + "'");
            assertThat(scalar(c, "SELECT count(*) FROM assistant.assistant_version_knowledge_bases WHERE version_id = '" + V_DRAFT + "'")).as("a discarded draft takes its bases with it").isEqualTo("0");
            c.rollback();
        }
    }
}
