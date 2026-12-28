package com.sp3.foundry.platform.conversation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API shapes of chat (EPIC-09). Responses never contain passage text, vectors, instructions, provider names or secrets. */
public final class ConversationDtos {

    private ConversationDtos() {}

    /** @param conversationId empty to start a new conversation with this assistant */
    public record ChatRequest(UUID conversationId, String question) {}

    /**
     * A source of an answer. {@code documentName} is empty and {@code accessible} false when the reader may no longer read the
     * document (decision I-08): the screen then says "A source you can no longer access".
     */
    public record SourceResponse(int rank, UUID documentId, String documentName, boolean accessible, int documentVersion,
                                 Integer pageNumber, String section) {}

    public record UsageResponse(Long inputTokens, Long outputTokens) {}

    /**
     * The result of one question.
     *
     * @param answerStatus GROUNDED, PARTIAL, INSUFFICIENT_EVIDENCE or ERROR. With ERROR the question is kept, {@code errorCode}
     *                     says why and the answer can be retried with POST /conversations/{id}/messages/{messageId}/retry
     */
    public record ChatResponse(UUID conversationId, UUID messageId, String answer, String answerStatus, String errorCode,
                               List<SourceResponse> sources, UsageResponse usage, String traceId) {}

    public record ConversationSummary(UUID conversationId, UUID assistantId, String assistantName, String title, Instant createdAt,
                                      Instant lastMessageAt, long version) {}

    public record FeedbackResponse(String rating, String comment, Instant updatedAt) {}

    /** A question (role USER) or an answer (role ASSISTANT). */
    public record MessageResponse(UUID messageId, String role, String content, String status, String answerStatus, String errorCode,
                                  Integer assistantVersion, Instant createdAt, List<SourceResponse> sources, FeedbackResponse feedback) {}

    public record ConversationDetail(UUID conversationId, UUID assistantId, String assistantName, String title, Instant createdAt,
                                     Instant lastMessageAt, long version, List<MessageResponse> messages) {}

    public record RenameRequest(String title) {}

    /** @param rating UP or DOWN */
    public record FeedbackRequest(String rating, String comment) {}
}
