package com.sp3.foundry.platform.conversation;

import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.conversation.ConversationDtos.ConversationDetail;
import com.sp3.foundry.platform.conversation.ConversationDtos.ConversationSummary;
import com.sp3.foundry.platform.conversation.ConversationDtos.FeedbackRequest;
import com.sp3.foundry.platform.conversation.ConversationDtos.FeedbackResponse;
import com.sp3.foundry.platform.conversation.ConversationDtos.MessageResponse;
import com.sp3.foundry.platform.conversation.ConversationDtos.SourceResponse;
import com.sp3.foundry.platform.conversation.ConversationRepository.ConversationRow;
import com.sp3.foundry.platform.conversation.ConversationRepository.FeedbackRow;
import com.sp3.foundry.platform.conversation.ConversationRepository.MessageRow;
import com.sp3.foundry.platform.conversation.ConversationRepository.SourceRow;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reading and managing one's own conversations (EPIC-09, decisions I-02, I-07, I-08, I-11, I-12). Every method runs with the
 * caller's tenant and user in force, so the database shows only the caller's own rows: another user's conversation, even one
 * of the same tenant, simply does not exist for the caller (404). No role, not even tenant owner, sees other people's
 * conversations. Audit entries carry ids and counts only, never titles, questions, answers or comments.
 */
@Service
public class ConversationService {

    private static final int TITLE_MAX = 100;
    private static final int COMMENT_MAX = 1000;

    private final ConversationRepository repository;
    private final ConversationProperties properties;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    ConversationService(ConversationRepository repository, ConversationProperties properties, RlsContext rls, AuditRecorder audit,
                        PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.properties = properties;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---- reading -------------------------------------------------------------------------------------------------------

    public PageResponse<ConversationSummary> list(UUID user, UUID tenant, UUID assistantId, int page, int size) {
        if (page < 0) {
            throw ApiException.validation("page", "The page must be 0 or more.");
        }
        if (size < 1 || size > properties.maxPageSize()) {
            throw ApiException.validation("size", "The page size must be between 1 and " + properties.maxPageSize() + ".");
        }
        return readTx.execute(s -> {
            rls.apply(tenant, user, false);
            long total = repository.count(tenant, assistantId);
            List<ConversationSummary> items = repository.list(tenant, assistantId, size, page * size).stream()
                    .map(r -> new ConversationSummary(r.id(), r.assistantId(), r.assistantName(), r.title(), r.createdAt(), r.lastMessageAt(), r.version()))
                    .toList();
            return new PageResponse<>(items, page, size, total, (int) Math.ceil(total / (double) size));
        });
    }

    public ConversationDetail get(UUID user, UUID tenant, UUID id) {
        return readTx.execute(s -> {
            rls.apply(tenant, user, false);
            ConversationRow conversation = repository.findConversation(tenant, id).orElseThrow(ChatService::conversationNotFound);
            return detail(tenant, user, conversation);
        });
    }

    private ConversationDetail detail(UUID tenant, UUID user, ConversationRow conversation) {
        List<MessageRow> messages = repository.messages(tenant, conversation.id());
        List<UUID> answers = messages.stream().filter(m -> "ASSISTANT".equals(m.role())).map(MessageRow::id).toList();
        Map<UUID, List<SourceResponse>> sources = repository.sources(tenant, user, answers).stream().collect(Collectors.groupingBy(
                SourceRow::messageId, LinkedHashMap::new,
                Collectors.mapping(r -> new SourceResponse(r.rank(), r.documentId(), r.documentName(), r.accessible(), r.documentVersion(),
                        r.pageNumber(), r.section()), Collectors.toList())));
        Map<UUID, FeedbackRow> feedback = repository.feedback(tenant, answers).stream()
                .collect(Collectors.toMap(FeedbackRow::messageId, Function.identity()));
        List<MessageResponse> items = messages.stream().map(m -> {
            FeedbackRow f = feedback.get(m.id());
            return new MessageResponse(m.id(), m.role(), m.content(), m.status(), m.answerStatus(), m.errorCode(), m.assistantVersion(),
                    m.createdAt(), sources.getOrDefault(m.id(), List.of()),
                    f == null ? null : new FeedbackResponse(f.rating(), f.comment(), f.updatedAt()));
        }).toList();
        return new ConversationDetail(conversation.id(), conversation.assistantId(),
                repository.assistantName(tenant, conversation.assistantId()).orElse(null), conversation.title(),
                conversation.createdAt(), conversation.lastMessageAt(), conversation.version(), items);
    }

    // ---- changing ------------------------------------------------------------------------------------------------------

    public ConversationSummary rename(UUID user, UUID tenant, UUID id, long version, String rawTitle) {
        String title = rawTitle == null ? "" : rawTitle.strip();
        if (title.isEmpty() || title.length() > TITLE_MAX || title.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.validation("title", "The title must have 1 to " + TITLE_MAX + " characters and no control characters.");
        }
        return tx.execute(s -> {
            rls.apply(tenant, user, false);
            ConversationRow current = repository.lockConversation(tenant, id).orElseThrow(ChatService::conversationNotFound);
            if (current.version() != version || !repository.rename(tenant, id, title, version)) {
                throw ApiException.conflict("CONVERSATION_VERSION_CONFLICT", "The conversation was changed. Reload it and try again.");
            }
            audit.record(new AuditEvent(tenant, user, "CONVERSATION_RENAMED", "CONVERSATION", id.toString(), AuditOutcome.SUCCESS, Map.of()));
            ConversationRow row = repository.findConversation(tenant, id).orElseThrow();
            return new ConversationSummary(row.id(), row.assistantId(), repository.assistantName(tenant, row.assistantId()).orElse(null),
                    row.title(), row.createdAt(), row.lastMessageAt(), row.version());
        });
    }

    /** Deletes the conversation with its messages, sources and feedback for good (decision I-07). */
    public void delete(UUID user, UUID tenant, UUID id) {
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, user, false);
            repository.lockConversation(tenant, id).orElseThrow(ChatService::conversationNotFound);
            long messages = repository.countMessages(tenant, id);
            if (!repository.delete(tenant, id)) {
                throw ChatService.conversationNotFound();
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("messages", messages);
            audit.record(new AuditEvent(tenant, user, "CONVERSATION_DELETED", "CONVERSATION", id.toString(), AuditOutcome.SUCCESS, details));
        });
    }

    // ---- feedback ------------------------------------------------------------------------------------------------------

    public FeedbackResponse giveFeedback(UUID user, UUID tenant, UUID messageId, FeedbackRequest request) {
        if (request == null) {
            throw ApiException.validation("body", "A request body is required.");
        }
        String rating = request.rating() == null ? "" : request.rating().strip();
        if (!"UP".equals(rating) && !"DOWN".equals(rating)) {
            throw ApiException.validation("rating", "The rating must be UP or DOWN.");
        }
        String comment = request.comment() == null ? null : request.comment().strip();
        if (comment != null && comment.isEmpty()) {
            comment = null;
        }
        if (comment != null && (comment.length() > COMMENT_MAX || comment.indexOf('\0') >= 0)) {
            throw ApiException.validation("comment", "The comment can have at most " + COMMENT_MAX + " characters.");
        }
        String finalComment = comment;
        return tx.execute(s -> {
            rls.apply(tenant, user, false);
            MessageRow message = repository.findMessage(tenant, messageId)
                    .orElseThrow(() -> ApiException.notFound("MESSAGE_NOT_FOUND", "The message was not found."));
            if (!"ASSISTANT".equals(message.role()) || !"COMPLETED".equals(message.status())) {
                throw ApiException.conflict("FEEDBACK_NOT_ALLOWED", "Feedback can only be given on an answer that was completed.");
            }
            repository.upsertFeedback(tenant, user, messageId, rating, finalComment);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("conversationId", message.conversationId().toString());
            details.put("rating", rating);
            details.put("hasComment", finalComment != null);
            audit.record(new AuditEvent(tenant, user, "ANSWER_FEEDBACK_GIVEN", "MESSAGE", messageId.toString(), AuditOutcome.SUCCESS, details));
            FeedbackRow row = repository.feedback(tenant, List.of(messageId)).get(0);
            return new FeedbackResponse(row.rating(), row.comment(), row.updatedAt());
        });
    }

    public void removeFeedback(UUID user, UUID tenant, UUID messageId) {
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, user, false);
            repository.findMessage(tenant, messageId).orElseThrow(() -> ApiException.notFound("MESSAGE_NOT_FOUND", "The message was not found."));
            if (!repository.deleteFeedback(tenant, messageId)) {
                throw ApiException.notFound("FEEDBACK_NOT_FOUND", "There is no feedback on this answer.");
            }
            audit.record(new AuditEvent(tenant, user, "ANSWER_FEEDBACK_REMOVED", "MESSAGE", messageId.toString(), AuditOutcome.SUCCESS, Map.of()));
        });
    }
}
