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
 * Verifies the EPIC-09 migrations (V26, V27) against a real PostgreSQL: conversations, questions and answers, sources (ids and
 * positions only, no text), feedback, the rules on message states, and that only the owner of a conversation can see or change it,
 * checked as the real runtime role.
 */
class ConversationSchemaMigrationIT {

    private static UUID id(String suffix) {
        return UUID.fromString("00000000-0000-0000-0000-00000000" + suffix);
    }

    private static final UUID PA = id("aaa1");
    private static final UUID TENANT_A = id("00a1");
    private static final UUID TENANT_B = id("00b1");
    private static final UUID OWNER = id("0c00");
    private static final UUID U1 = id("0c01");
    private static final UUID U2 = id("0c02");
    private static final UUID UB = id("0c05");
    private static final UUID ASSISTANT_A = id("0a01");
    private static final UUID ASSISTANT_B = id("0a0b");
    private static final UUID DOC_A = id("0f01");
    private static final UUID DOC_B = id("0f0b");
    private static final UUID C1 = id("0b01");
    private static final UUID C2 = id("0b02");
    private static final UUID C_B = id("0b0b");
    private static final UUID Q1 = id("01a1");
    private static final UUID R1 = id("01a2");
    private static final UUID Q2 = id("01a3");
    private static final UUID R2 = id("01a4");
    private static final String ACTOR = "'" + PA + "', '" + PA + "'";

    private static TestDatabase db;

    @BeforeAll
    static void migrateAndSeed() throws SQLException {
        db = TestDatabase.create();
        Flyway.configure().dataSource(db.jdbcUrl(), db.adminUser(), db.adminPassword())
                .placeholders(Map.of("app_role", db.appRole())).locations("classpath:db/migration").load().migrate();
        try (Connection c = admin()) {
            exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + PA + "', 'pa@example.test', 'PA', 'PLATFORM', 'ACTIVE', 'not-a-real-hash')");
            for (Object[] u : new Object[][] {{OWNER, "uo"}, {U1, "u1"}, {U2, "u2"}, {UB, "ub"}}) {
                exec(c, "INSERT INTO identity.users (user_id, email, display_name, user_type, status, password_hash) VALUES ('" + u[0] + "', '" + u[1] + "@example.test', '" + u[1] + "', 'TENANT', 'ACTIVE', 'not-a-real-hash')");
            }
            exec(c, "INSERT INTO platform.tenants (tenant_id, name, slug, owner_contact_email, created_by, updated_by) VALUES ('" + TENANT_A + "', 'A', 'tenant-a', 'o@example.test', " + ACTOR + "), ('" + TENANT_B + "', 'B', 'tenant-b', 'o@example.test', " + ACTOR + ")");
            exec(c, "UPDATE platform.tenants SET status = 'ACTIVE'");
            exec(c, "INSERT INTO identity.tenant_users (tenant_id, user_id, status) VALUES ('" + TENANT_A + "', '" + OWNER + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U1 + "', 'ACTIVE'), ('" + TENANT_A + "', '" + U2 + "', 'ACTIVE'), ('" + TENANT_B + "', '" + UB + "', 'ACTIVE')");
            exec(c, "INSERT INTO assistant.assistants (assistant_id, tenant_id, name, created_by, updated_by) VALUES ('" + ASSISTANT_A + "', '" + TENANT_A + "', 'Helper', " + ACTOR + "), ('" + ASSISTANT_B + "', '" + TENANT_B + "', 'Helper B', " + ACTOR + ")");
            exec(c, "INSERT INTO knowledge.documents (document_id, tenant_id, file_name, created_by, updated_by) VALUES ('" + DOC_A + "', '" + TENANT_A + "', 'manual.pdf', " + ACTOR + "), ('" + DOC_B + "', '" + TENANT_B + "', 'manual-b.pdf', " + ACTOR + ")");
        }
        inTx(TENANT_A, U1, c -> {
            exec(c, "INSERT INTO conversation.conversations (conversation_id, tenant_id, user_id, assistant_id, title) VALUES ('" + C1 + "', '" + TENANT_A + "', '" + U1 + "', '" + ASSISTANT_A + "', 'What is E-105?'), ('" + C2 + "', '" + TENANT_A + "', '" + U1 + "', '" + ASSISTANT_A + "', 'Second')");
            exec(c, "INSERT INTO conversation.messages (message_id, tenant_id, conversation_id, user_id, role, content, status) VALUES ('" + Q1 + "', '" + TENANT_A + "', '" + C1 + "', '" + U1 + "', 'USER', 'What is E-105?', 'COMPLETED')");
            exec(c, "INSERT INTO conversation.messages (message_id, tenant_id, conversation_id, user_id, role, content, status, in_reply_to, assistant_version_number) VALUES ('" + R1 + "', '" + TENANT_A + "', '" + C1 + "', '" + U1 + "', 'ASSISTANT', '', 'PENDING', '" + Q1 + "', 1)");
            exec(c, completeAnswer(R1));
            exec(c, "INSERT INTO conversation.message_sources (tenant_id, message_id, user_id, rank, chunk_id, document_id, document_version, page_number, section_path, score) VALUES ('" + TENANT_A + "', '" + R1 + "', '" + U1 + "', 1, gen_random_uuid(), '" + DOC_A + "', 1, 42, 'Error E-105', 0.83)");
            exec(c, "INSERT INTO conversation.message_feedback (message_id, tenant_id, user_id, rating) VALUES ('" + R1 + "', '" + TENANT_A + "', '" + U1 + "', 'UP')");
        });
        inTx(TENANT_B, UB, c -> exec(c, "INSERT INTO conversation.conversations (conversation_id, tenant_id, user_id, assistant_id, title) VALUES ('" + C_B + "', '" + TENANT_B + "', '" + UB + "', '" + ASSISTANT_B + "', 'B question')"));
    }

    private static String completeAnswer(UUID answer) {
        return "UPDATE conversation.messages SET status = 'COMPLETED', answer_status = 'GROUNDED', content = 'Check the sensor connection.', provider_code = 'TESTP', model_code = 'm', input_tokens = 350, output_tokens = 120, latency_ms = 900, trace_id = 't' WHERE message_id = '" + answer + "'";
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

    private static void context(Connection c, UUID tenant, UUID user) throws SQLException {
        try (var ps = c.prepareStatement("SELECT set_config('sp3.tenant_id', ?, true), set_config('sp3.user_id', ?, true)")) {
            ps.setString(1, tenant == null ? "" : tenant.toString());
            ps.setString(2, user == null ? "" : user.toString());
            ps.execute();
        }
    }

    /** Runs the work as the runtime role with the given tenant and user in force, and commits. */
    private static void inTx(UUID tenant, UUID user, Work work) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user);
            work.run(c);
            c.commit();
        }
    }

    /** Runs the work as the runtime role and always rolls back; returns whatever the work asked for. */
    private static String peek(UUID tenant, UUID user, String sql) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user);
            String result = scalar(c, sql);
            c.rollback();
            return result;
        }
    }

    private static void rejected(UUID tenant, UUID user, String sql, String fragment) throws SQLException {
        try (Connection c = app()) {
            c.setAutoCommit(false);
            context(c, tenant, user);
            assertThatThrownBy(() -> exec(c, sql)).isInstanceOf(SQLException.class).hasMessageContaining(fragment);
            c.rollback();
        }
    }

    private static String message(UUID conversation, UUID user, String role, String content, String status) {
        return "INSERT INTO conversation.messages (tenant_id, conversation_id, user_id, role, content, status) VALUES ('" + TENANT_A + "', '" + conversation + "', '" + user + "', '" + role + "', '" + content + "', '" + status + "')";
    }

    @Test
    @DisplayName("only the owner of a conversation sees it: not another user, not an owner or admin, not another tenant, not without context")
    void ownerOnly() throws SQLException {
        for (String table : new String[] {"conversations", "messages", "message_sources", "message_feedback"}) {
            String count = "SELECT count(*) FROM conversation." + table;
            assertThat(peek(TENANT_A, U1, count)).as(table + " owner").isNotEqualTo("0");
            assertThat(peek(TENANT_A, U2, count)).as(table + " other user").isEqualTo("0");
            assertThat(peek(TENANT_A, OWNER, count)).as(table + " tenant owner").isEqualTo("0");
            assertThat(peek(TENANT_A, UB, count)).as(table + " other tenant's user").isEqualTo("0");
            assertThat(peek(TENANT_B, U1, count)).as(table + " wrong tenant").isEqualTo("0");
            assertThat(peek(TENANT_A, null, count)).as(table + " no user").isEqualTo("0");
            assertThat(peek(null, null, count)).as(table + " no context").isEqualTo("0");
        }
        try (Connection c = app()) {
            c.setAutoCommit(false);
            scalar(c, "SELECT set_config('sp3.platform_scope', 'on', true)");
            assertThat(scalar(c, "SELECT count(*) FROM conversation.messages")).as("platform scope").isEqualTo("0");
            c.rollback();
        }
    }

    @Test
    @DisplayName("another user cannot create, rename or delete someone else's conversation or write into it")
    void othersCannotWrite() throws SQLException {
        rejected(TENANT_A, U2, "INSERT INTO conversation.conversations (tenant_id, user_id, assistant_id, title) VALUES ('" + TENANT_A + "', '" + U1 + "', '" + ASSISTANT_A + "', 'x')", "row-level security");
        rejected(TENANT_A, U2, message(C1, U2, "USER", "hi", "COMPLETED"), "");
        rejected(TENANT_A, U1, message(C1, U2, "USER", "hi", "COMPLETED"), "");
        assertThat(peek(TENANT_A, U2, "WITH u AS (UPDATE conversation.conversations SET title = 'hacked' RETURNING 1) SELECT count(*) FROM u")).isEqualTo("0");
        assertThat(peek(TENANT_A, U2, "WITH d AS (DELETE FROM conversation.conversations RETURNING 1) SELECT count(*) FROM d")).isEqualTo("0");
        rejected(TENANT_A, U1, "INSERT INTO conversation.conversations (tenant_id, user_id, assistant_id, title) VALUES ('" + TENANT_A + "', '" + U1 + "', '" + ASSISTANT_B + "', 'x')", "foreign key");
    }

    @Test
    @DisplayName("titles are plain, trimmed and not empty")
    void titles() throws SQLException {
        for (String bad : new String[] {"  padded ", "", "a' || chr(10) || 'b"}) {
            rejected(TENANT_A, U1, "INSERT INTO conversation.conversations (tenant_id, user_id, assistant_id, title) VALUES ('" + TENANT_A + "', '" + U1 + "', '" + ASSISTANT_A + "', '" + bad + "')", "ck_conversations_title");
        }
    }

    @Test
    @DisplayName("questions and answers: shapes, one answer per question, one answer in flight, answers reply to questions")
    void messageRules() throws SQLException {
        rejected(TENANT_A, U1, message(C1, U1, "USER", "   ", "COMPLETED"), "ck_messages_user_shape");
        rejected(TENANT_A, U1, message(C1, U1, "USER", "q", "PENDING"), "ck_messages_user_shape");
        rejected(TENANT_A, U1, message(C1, U1, "SYSTEM", "q", "COMPLETED"), "ck_messages_role");
        String pending = "INSERT INTO conversation.messages (tenant_id, conversation_id, user_id, role, content, status, in_reply_to, assistant_version_number) VALUES ('" + TENANT_A + "', '" + C1 + "', '" + U1 + "', 'ASSISTANT', '', 'PENDING', '";
        rejected(TENANT_A, U1, pending + Q1 + "', 1)", "uq_messages_one_answer");
        rejected(TENANT_A, U1, pending + R1 + "', 1)", "reply to a question");
        rejected(TENANT_A, U1, "INSERT INTO conversation.messages (tenant_id, conversation_id, user_id, role, content, status, in_reply_to) VALUES ('" + TENANT_A + "', '" + C1 + "', '" + U1 + "', 'ASSISTANT', 'a', 'COMPLETED', '" + Q1 + "')", "ck_messages_assistant_shape");
        rejected(TENANT_A, U1, "UPDATE conversation.messages SET content = 'x' WHERE message_id = '" + Q1 + "'", "cannot be changed");
        rejected(TENANT_A, U1, "UPDATE conversation.messages SET content = 'changed' WHERE message_id = '" + R1 + "'", "cannot be changed");
        rejected(TENANT_A, U1, "DELETE FROM conversation.messages WHERE message_id = '" + R1 + "'", "permission denied");
        // one answer in flight per conversation
        rejected(TENANT_A, U1, message(C1, U1, "USER", "Second", "COMPLETED") + "; " + pending + Q1 + "', 1)", "uq_messages_one_answer");
    }

    @Test
    @DisplayName("a failed answer can be retried on the same row: FAILED, PENDING, COMPLETED; FAILED straight to COMPLETED is refused")
    void retry() throws SQLException {
        inTx(TENANT_A, U1, c -> {
            exec(c, "INSERT INTO conversation.messages (message_id, tenant_id, conversation_id, user_id, role, content, status) VALUES ('" + Q2 + "', '" + TENANT_A + "', '" + C2 + "', '" + U1 + "', 'USER', 'Second question', 'COMPLETED')");
            exec(c, "INSERT INTO conversation.messages (message_id, tenant_id, conversation_id, user_id, role, content, status, in_reply_to, assistant_version_number) VALUES ('" + R2 + "', '" + TENANT_A + "', '" + C2 + "', '" + U1 + "', 'ASSISTANT', '', 'PENDING', '" + Q2 + "', 1)");
            exec(c, "UPDATE conversation.messages SET status = 'FAILED', answer_status = 'ERROR', error_code = 'MODEL_UNAVAILABLE' WHERE message_id = '" + R2 + "'");
        });
        rejected(TENANT_A, U1, "UPDATE conversation.messages SET status = 'COMPLETED', answer_status = 'GROUNDED', content = 'x' WHERE message_id = '" + R2 + "'", "must be retried");
        rejected(TENANT_A, U1, "UPDATE conversation.messages SET status = 'FAILED', answer_status = 'ERROR', error_code = 'bad code' WHERE message_id = '" + R2 + "'", "ck_messages");
        inTx(TENANT_A, U1, c -> {
            exec(c, "UPDATE conversation.messages SET status = 'PENDING', answer_status = NULL, error_code = NULL WHERE message_id = '" + R2 + "'");
            exec(c, "UPDATE conversation.messages SET status = 'COMPLETED', answer_status = 'INSUFFICIENT_EVIDENCE', content = 'I cannot find a reliable answer.' WHERE message_id = '" + R2 + "'");
        });
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT status || '/' || answer_status FROM conversation.messages WHERE message_id = '" + R2 + "'")).isEqualTo("COMPLETED/INSUFFICIENT_EVIDENCE");
        }
    }

    @Test
    @DisplayName("sources keep only ids and positions; only a completed answer has them; other tenants' documents are refused; they are never edited")
    void sources() throws SQLException {
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'conversation' AND table_name = 'message_sources' AND column_name ~ 'text|content|name'")).isEqualTo("0");
        }
        String insert = "INSERT INTO conversation.message_sources (tenant_id, message_id, user_id, rank, chunk_id, document_id, document_version, score) VALUES ('" + TENANT_A + "', '";
        rejected(TENANT_A, U1, insert + R1 + "', '" + U1 + "', 3, gen_random_uuid(), '" + DOC_B + "', 1, 0.5)", "foreign key");
        rejected(TENANT_A, U1, insert + Q1 + "', '" + U1 + "', 1, gen_random_uuid(), '" + DOC_A + "', 1, 0.5)", "completed answer");
        rejected(TENANT_A, U1, insert + R1 + "', '" + U1 + "', 1, gen_random_uuid(), '" + DOC_A + "', 1, 0.5)", "message_sources_pkey");
        rejected(TENANT_A, U1, insert + R1 + "', '" + U1 + "', 3, gen_random_uuid(), '" + DOC_A + "', 1, 7)", "ck_message_sources_score");
        rejected(TENANT_A, U1, "UPDATE conversation.message_sources SET score = 0.1", "permission denied");
        rejected(TENANT_A, U1, "DELETE FROM conversation.message_sources", "permission denied");
    }

    @Test
    @DisplayName("feedback: one per completed answer, changeable and removable, by the owner only, comment limits")
    void feedback() throws SQLException {
        rejected(TENANT_A, U1, "INSERT INTO conversation.message_feedback (message_id, tenant_id, user_id, rating) VALUES ('" + Q1 + "', '" + TENANT_A + "', '" + U1 + "', 'UP')", "completed answer");
        rejected(TENANT_A, U1, "INSERT INTO conversation.message_feedback (message_id, tenant_id, user_id, rating) VALUES ('" + R1 + "', '" + TENANT_A + "', '" + U1 + "', 'DOWN')", "message_feedback_pkey");
        rejected(TENANT_A, U2, "INSERT INTO conversation.message_feedback (message_id, tenant_id, user_id, rating) VALUES ('" + R1 + "', '" + TENANT_A + "', '" + U2 + "', 'UP')", "");
        rejected(TENANT_A, U1, "UPDATE conversation.message_feedback SET rating = 'MAYBE'", "ck_message_feedback_rating");
        rejected(TENANT_A, U1, "UPDATE conversation.message_feedback SET comment = repeat('x', 1001)", "ck_message_feedback_comment");
        rejected(TENANT_A, U1, "UPDATE conversation.message_feedback SET comment = '  padded'", "ck_message_feedback_comment");
        assertThat(peek(TENANT_A, U1, "WITH u AS (UPDATE conversation.message_feedback SET rating = 'DOWN', comment = 'Wrong page' RETURNING 1) SELECT count(*) FROM u")).isEqualTo("1");
        assertThat(peek(TENANT_A, U1, "WITH d AS (DELETE FROM conversation.message_feedback RETURNING 1) SELECT count(*) FROM d")).isEqualTo("1");
    }

    @Test
    @DisplayName("deleting a conversation removes its messages, sources and feedback; an assistant that has conversations cannot be removed")
    void deletion() throws SQLException {
        UUID doomed = id("0b0d");
        UUID question = id("01d1");
        UUID answer = id("01d2");
        inTx(TENANT_A, U1, c -> {
            exec(c, "INSERT INTO conversation.conversations (conversation_id, tenant_id, user_id, assistant_id, title) VALUES ('" + doomed + "', '" + TENANT_A + "', '" + U1 + "', '" + ASSISTANT_A + "', 'Doomed')");
            exec(c, "INSERT INTO conversation.messages (message_id, tenant_id, conversation_id, user_id, role, content, status) VALUES ('" + question + "', '" + TENANT_A + "', '" + doomed + "', '" + U1 + "', 'USER', 'q', 'COMPLETED')");
            exec(c, "INSERT INTO conversation.messages (message_id, tenant_id, conversation_id, user_id, role, content, status, in_reply_to, assistant_version_number) VALUES ('" + answer + "', '" + TENANT_A + "', '" + doomed + "', '" + U1 + "', 'ASSISTANT', '', 'PENDING', '" + question + "', 1)");
            exec(c, completeAnswer(answer));
            exec(c, "INSERT INTO conversation.message_sources (tenant_id, message_id, user_id, rank, chunk_id, document_id, document_version, score) VALUES ('" + TENANT_A + "', '" + answer + "', '" + U1 + "', 1, gen_random_uuid(), '" + DOC_A + "', 1, 0.5)");
            exec(c, "INSERT INTO conversation.message_feedback (message_id, tenant_id, user_id, rating) VALUES ('" + answer + "', '" + TENANT_A + "', '" + U1 + "', 'UP')");
        });
        inTx(TENANT_A, U1, c -> exec(c, "DELETE FROM conversation.conversations WHERE conversation_id = '" + doomed + "'"));
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT (SELECT count(*) FROM conversation.messages WHERE conversation_id = '" + doomed + "') || '/' || (SELECT count(*) FROM conversation.message_sources WHERE message_id = '" + answer + "') || '/' || (SELECT count(*) FROM conversation.message_feedback WHERE message_id = '" + answer + "')")).isEqualTo("0/0/0");
            assertThat(scalar(c, "SELECT count(*) FROM conversation.conversations WHERE conversation_id = '" + C1 + "'")).isEqualTo("1");
            assertThatThrownBy(() -> exec(c, "DELETE FROM assistant.assistants WHERE assistant_id = '" + ASSISTANT_A + "'")).isInstanceOf(SQLException.class);
        }
    }

    @Test
    @DisplayName("grants and policies: row-level security on, every policy checks the user, messages and sources cannot be deleted one by one, no new permission")
    void grantsAndPolicies() throws SQLException {
        try (Connection c = admin()) {
            assertThat(scalar(c, "SELECT count(*) FROM pg_tables WHERE schemaname = 'conversation' AND rowsecurity")).isEqualTo("4");
            assertThat(scalar(c, "SELECT count(*) FROM pg_policies WHERE schemaname = 'conversation' AND cmd <> 'INSERT' AND policyname NOT LIKE '%\\_retention\\_%' AND (qual IS NULL OR qual NOT LIKE '%sp3.user_id%')")).isEqualTo("0");
            // EPIC-11: the two retention-job policies work per tenant, not per person, and only when the job flag is set
            assertThat(scalar(c, "SELECT count(*) FROM pg_policies WHERE schemaname = 'conversation' AND policyname LIKE '%\\_retention\\_%' AND qual LIKE '%sp3.retention_job%'")).isEqualTo("2");
            assertThat(scalar(c, "SELECT count(*) FROM pg_policies WHERE schemaname = 'conversation' AND cmd = 'INSERT' AND with_check NOT LIKE '%sp3.user_id%'")).isEqualTo("0");
            String grants = "SELECT count(*) FROM information_schema.role_table_grants WHERE grantee = '" + db.appRole() + "' AND table_schema = 'conversation' AND ";
            assertThat(scalar(c, grants + "table_name = 'messages' AND privilege_type = 'DELETE'")).isEqualTo("0");
            assertThat(scalar(c, grants + "table_name = 'message_sources' AND privilege_type IN ('UPDATE', 'DELETE')")).isEqualTo("0");
            assertThat(scalar(c, grants + "privilege_type IN ('TRUNCATE', 'REFERENCES', 'TRIGGER')")).isEqualTo("0");
            assertThat(scalar(c, "SELECT count(*) FROM identity.permissions WHERE code ~ 'CONVERSATION|CHAT'")).isEqualTo("0");
        }
    }
}
