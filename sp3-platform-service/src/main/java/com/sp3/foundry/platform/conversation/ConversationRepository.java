package com.sp3.foundry.platform.conversation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of chat (EPIC-09). Every method must run in a transaction on which RlsContext.apply(tenant, user, false) was called: the
 * policies then show only the rows of that user. The queries also name the tenant, as everywhere else in the platform.
 */
@Repository
class ConversationRepository {

    record ConversationRow(UUID id, UUID assistantId, String title, Instant createdAt, Instant lastMessageAt, long version) {}

    record ConversationListRow(UUID id, UUID assistantId, String assistantName, String title, Instant createdAt, Instant lastMessageAt,
                               long version) {}

    record MessageRow(UUID id, long seq, UUID conversationId, String role, String content, String status, String answerStatus,
                      String errorCode, UUID inReplyTo, Integer assistantVersion, Instant createdAt, Instant updatedAt) {}

    record SourceRow(UUID messageId, int rank, UUID chunkId, UUID documentId, int documentVersion, Integer pageNumber, String section,
                     double score, String documentName, boolean accessible) {}

    record FeedbackRow(UUID messageId, String rating, String comment, Instant updatedAt) {}

    record Turn(String role, String content) {}

    private final JdbcClient jdbc;

    ConversationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static MessageRow message(ResultSet rs, int n) throws SQLException {
        return new MessageRow(rs.getObject("message_id", UUID.class), rs.getLong("seq"), rs.getObject("conversation_id", UUID.class),
                rs.getString("role"), rs.getString("content"), rs.getString("status"), rs.getString("answer_status"),
                rs.getString("error_code"), rs.getObject("in_reply_to", UUID.class), (Integer) rs.getObject("assistant_version_number"),
                instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private static final String MESSAGE_COLUMNS = "message_id, seq, conversation_id, role, content, status, answer_status, error_code, "
            + "in_reply_to, assistant_version_number, created_at, updated_at";

    // ---- tenant ------------------------------------------------------------------------------------------------------

    Optional<String> tenantStatus(UUID tenant) {
        return jdbc.sql("SELECT status FROM platform.tenants WHERE tenant_id = :tenant")
                .param("tenant", tenant).query(String.class).optional();
    }

    // ---- conversations -----------------------------------------------------------------------------------------------

    UUID insertConversation(UUID tenant, UUID user, UUID assistant, String title) {
        return jdbc.sql("INSERT INTO conversation.conversations (tenant_id, user_id, assistant_id, title) "
                        + "VALUES (:tenant, :user, :assistant, :title) RETURNING conversation_id")
                .param("tenant", tenant).param("user", user).param("assistant", assistant).param("title", title)
                .query(UUID.class).single();
    }

    private static ConversationRow conversation(ResultSet rs, int n) throws SQLException {
        return new ConversationRow(rs.getObject("conversation_id", UUID.class), rs.getObject("assistant_id", UUID.class),
                rs.getString("title"), instant(rs, "created_at"), instant(rs, "last_message_at"), rs.getLong("version"));
    }

    private static final String CONVERSATION_COLUMNS = "conversation_id, assistant_id, title, created_at, last_message_at, version";

    Optional<ConversationRow> findConversation(UUID tenant, UUID id) {
        return jdbc.sql("SELECT " + CONVERSATION_COLUMNS + " FROM conversation.conversations WHERE tenant_id = :tenant AND conversation_id = :id")
                .param("tenant", tenant).param("id", id).query(ConversationRepository::conversation).optional();
    }

    /** Locks the conversation so that two questions of the same conversation cannot be prepared at the same time. */
    Optional<ConversationRow> lockConversation(UUID tenant, UUID id) {
        return jdbc.sql("SELECT " + CONVERSATION_COLUMNS + " FROM conversation.conversations WHERE tenant_id = :tenant AND conversation_id = :id FOR UPDATE")
                .param("tenant", tenant).param("id", id).query(ConversationRepository::conversation).optional();
    }

    void touch(UUID tenant, UUID id) {
        jdbc.sql("UPDATE conversation.conversations SET last_message_at = now() WHERE tenant_id = :tenant AND conversation_id = :id")
                .param("tenant", tenant).param("id", id).update();
    }

    List<ConversationListRow> list(UUID tenant, UUID assistantId, int limit, int offset) {
        return jdbc.sql("SELECT c.conversation_id, c.assistant_id, a.name, c.title, c.created_at, c.last_message_at, c.version "
                        + "FROM conversation.conversations c JOIN assistant.assistants a ON a.tenant_id = c.tenant_id AND a.assistant_id = c.assistant_id "
                        + "WHERE c.tenant_id = :tenant AND (CAST(:assistant AS UUID) IS NULL OR c.assistant_id = CAST(:assistant AS UUID)) "
                        + "ORDER BY c.last_message_at DESC, c.conversation_id LIMIT :limit OFFSET :offset")
                .param("tenant", tenant).param("assistant", assistantId).param("limit", limit).param("offset", offset)
                .query((rs, n) -> new ConversationListRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), instant(rs, "created_at"), instant(rs, "last_message_at"), rs.getLong(7)))
                .list();
    }

    long count(UUID tenant, UUID assistantId) {
        return jdbc.sql("SELECT count(*) FROM conversation.conversations WHERE tenant_id = :tenant "
                        + "AND (CAST(:assistant AS UUID) IS NULL OR assistant_id = CAST(:assistant AS UUID))")
                .param("tenant", tenant).param("assistant", assistantId).query(Long.class).single();
    }

    Optional<String> assistantName(UUID tenant, UUID assistantId) {
        return jdbc.sql("SELECT name FROM assistant.assistants WHERE tenant_id = :tenant AND assistant_id = :id")
                .param("tenant", tenant).param("id", assistantId).query(String.class).optional();
    }

    /** @return true when the title was changed (the version matched) */
    boolean rename(UUID tenant, UUID id, String title, long version) {
        return jdbc.sql("UPDATE conversation.conversations SET title = :title, version = version + 1 "
                        + "WHERE tenant_id = :tenant AND conversation_id = :id AND version = :version")
                .param("title", title).param("tenant", tenant).param("id", id).param("version", version).update() == 1;
    }

    boolean delete(UUID tenant, UUID id) {
        return jdbc.sql("DELETE FROM conversation.conversations WHERE tenant_id = :tenant AND conversation_id = :id")
                .param("tenant", tenant).param("id", id).update() == 1;
    }

    // ---- messages ----------------------------------------------------------------------------------------------------

    long countMessages(UUID tenant, UUID conversation) {
        return jdbc.sql("SELECT count(*) FROM conversation.messages WHERE tenant_id = :tenant AND conversation_id = :c")
                .param("tenant", tenant).param("c", conversation).query(Long.class).single();
    }

    Optional<MessageRow> findMessage(UUID tenant, UUID id) {
        return jdbc.sql("SELECT " + MESSAGE_COLUMNS + " FROM conversation.messages WHERE tenant_id = :tenant AND message_id = :id")
                .param("tenant", tenant).param("id", id).query(ConversationRepository::message).optional();
    }

    List<MessageRow> messages(UUID tenant, UUID conversation) {
        return jdbc.sql("SELECT " + MESSAGE_COLUMNS + " FROM conversation.messages WHERE tenant_id = :tenant AND conversation_id = :c ORDER BY seq")
                .param("tenant", tenant).param("c", conversation).query(ConversationRepository::message).list();
    }

    Optional<MessageRow> pendingAnswer(UUID tenant, UUID conversation) {
        return jdbc.sql("SELECT " + MESSAGE_COLUMNS + " FROM conversation.messages WHERE tenant_id = :tenant AND conversation_id = :c "
                        + "AND role = 'ASSISTANT' AND status = 'PENDING'")
                .param("tenant", tenant).param("c", conversation).query(ConversationRepository::message).optional();
    }

    Optional<MessageRow> lastAnswer(UUID tenant, UUID conversation) {
        return jdbc.sql("SELECT " + MESSAGE_COLUMNS + " FROM conversation.messages WHERE tenant_id = :tenant AND conversation_id = :c "
                        + "AND role = 'ASSISTANT' ORDER BY seq DESC LIMIT 1")
                .param("tenant", tenant).param("c", conversation).query(ConversationRepository::message).optional();
    }

    /**
     * The turns the model sees (decision I-04): the last {@code limit} completed messages before {@code beforeSeq}. A question
     * whose answer did not complete is left out, so the model never sees a question without its answer.
     */
    List<Turn> history(UUID tenant, UUID conversation, long beforeSeq, int limit) {
        if (limit < 1) {
            return List.of();
        }
        List<Turn> newestFirst = jdbc.sql("SELECT m.role, m.content FROM conversation.messages m "
                        + "WHERE m.tenant_id = :tenant AND m.conversation_id = :c AND m.seq < :before AND m.status = 'COMPLETED' "
                        + "AND (m.role = 'ASSISTANT' OR EXISTS (SELECT 1 FROM conversation.messages r WHERE r.tenant_id = m.tenant_id "
                        + "AND r.in_reply_to = m.message_id AND r.status = 'COMPLETED')) "
                        + "ORDER BY m.seq DESC LIMIT :limit")
                .param("tenant", tenant).param("c", conversation).param("before", beforeSeq).param("limit", limit)
                .query((rs, n) -> new Turn(rs.getString(1), rs.getString(2))).list();
        return newestFirst.reversed();
    }

    UUID insertQuestion(UUID tenant, UUID user, UUID conversation, String content) {
        return jdbc.sql("INSERT INTO conversation.messages (tenant_id, conversation_id, user_id, role, content, status) "
                        + "VALUES (:tenant, :c, :user, 'USER', :content, 'COMPLETED') RETURNING message_id")
                .param("tenant", tenant).param("c", conversation).param("user", user).param("content", content)
                .query(UUID.class).single();
    }

    UUID insertPendingAnswer(UUID tenant, UUID user, UUID conversation, UUID question, int assistantVersion) {
        return jdbc.sql("INSERT INTO conversation.messages (tenant_id, conversation_id, user_id, role, content, status, in_reply_to, "
                        + "assistant_version_number) VALUES (:tenant, :c, :user, 'ASSISTANT', '', 'PENDING', :q, :v) RETURNING message_id")
                .param("tenant", tenant).param("c", conversation).param("user", user).param("q", question).param("v", assistantVersion)
                .query(UUID.class).single();
    }

    /** FAILED to PENDING again (retry), now answered by the given live version. */
    boolean reopen(UUID tenant, UUID answer, int assistantVersion) {
        return jdbc.sql("UPDATE conversation.messages SET status = 'PENDING', answer_status = NULL, error_code = NULL, "
                        + "assistant_version_number = :v WHERE tenant_id = :tenant AND message_id = :id AND status = 'FAILED'")
                .param("v", assistantVersion).param("tenant", tenant).param("id", answer).update() == 1;
    }

    boolean fail(UUID tenant, UUID answer, String errorCode) {
        return jdbc.sql("UPDATE conversation.messages SET status = 'FAILED', answer_status = 'ERROR', error_code = :code "
                        + "WHERE tenant_id = :tenant AND message_id = :id AND status = 'PENDING'")
                .param("code", errorCode).param("tenant", tenant).param("id", answer).update() == 1;
    }

    boolean complete(UUID tenant, UUID answer, String content, String answerStatus, String providerCode, String modelCode,
                     Long inputTokens, Long outputTokens, Long latencyMs, String traceId) {
        return jdbc.sql("UPDATE conversation.messages SET status = 'COMPLETED', answer_status = :status, content = :content, "
                        + "provider_code = :provider, model_code = :model, input_tokens = :in, output_tokens = :out, latency_ms = :latency, "
                        + "trace_id = :trace WHERE tenant_id = :tenant AND message_id = :id AND status = 'PENDING'")
                .param("status", answerStatus).param("content", content).param("provider", providerCode).param("model", modelCode)
                .param("in", inputTokens).param("out", outputTokens).param("latency", latencyMs).param("trace", traceId)
                .param("tenant", tenant).param("id", answer).update() == 1;
    }

    void insertSource(UUID tenant, UUID user, UUID answer, int rank, UUID chunkId, UUID documentId, int documentVersion,
                      Integer page, String section, double score) {
        jdbc.sql("INSERT INTO conversation.message_sources (tenant_id, message_id, user_id, rank, chunk_id, document_id, document_version, "
                        + "page_number, section_path, score) VALUES (:tenant, :m, :user, :rank, :chunk, :doc, :ver, :page, :section, :score)")
                .param("tenant", tenant).param("m", answer).param("user", user).param("rank", rank).param("chunk", chunkId)
                .param("doc", documentId).param("ver", documentVersion).param("page", page).param("section", section)
                .param("score", Math.max(-1.0, Math.min(1.0, score))).update();
    }

    /** Sources of the given answers. The name is returned only for documents the user may still read (decision I-08). */
    List<SourceRow> sources(UUID tenant, UUID user, Collection<UUID> answers) {
        if (answers.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT s.message_id, s.rank, s.chunk_id, s.document_id, s.document_version, s.page_number, s.section_path, s.score, "
                        + "CASE WHEN rd.document_id IS NULL THEN NULL ELSE d.file_name END, rd.document_id IS NOT NULL "
                        + "FROM conversation.message_sources s "
                        + "LEFT JOIN knowledge.readable_documents(:tenant, :user) rd ON rd.document_id = s.document_id "
                        + "LEFT JOIN knowledge.documents d ON d.tenant_id = s.tenant_id AND d.document_id = s.document_id "
                        + "WHERE s.tenant_id = :tenant AND s.message_id IN (:answers) ORDER BY s.message_id, s.rank")
                .param("tenant", tenant).param("user", user).param("answers", answers)
                .query((rs, n) -> new SourceRow(rs.getObject(1, UUID.class), rs.getInt(2), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getInt(5), (Integer) rs.getObject(6), rs.getString(7), rs.getDouble(8),
                        rs.getString(9), rs.getBoolean(10)))
                .list();
    }

    // ---- feedback ----------------------------------------------------------------------------------------------------

    List<FeedbackRow> feedback(UUID tenant, Collection<UUID> answers) {
        if (answers.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT message_id, rating, comment, updated_at FROM conversation.message_feedback "
                        + "WHERE tenant_id = :tenant AND message_id IN (:answers)")
                .param("tenant", tenant).param("answers", answers)
                .query((rs, n) -> new FeedbackRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), instant(rs, "updated_at")))
                .list();
    }

    void upsertFeedback(UUID tenant, UUID user, UUID answer, String rating, String comment) {
        jdbc.sql("INSERT INTO conversation.message_feedback (message_id, tenant_id, user_id, rating, comment) "
                        + "VALUES (:m, :tenant, :user, :rating, :comment) "
                        + "ON CONFLICT (message_id) DO UPDATE SET rating = EXCLUDED.rating, comment = EXCLUDED.comment")
                .param("m", answer).param("tenant", tenant).param("user", user).param("rating", rating).param("comment", comment).update();
    }

    boolean deleteFeedback(UUID tenant, UUID answer) {
        return jdbc.sql("DELETE FROM conversation.message_feedback WHERE tenant_id = :tenant AND message_id = :m")
                .param("tenant", tenant).param("m", answer).update() == 1;
    }
}
