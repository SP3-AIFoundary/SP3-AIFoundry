package com.sp3.foundry.platform.conversation;

import com.sp3.foundry.platform.assistant.AssistantPermissions;
import com.sp3.foundry.platform.common.api.PageResponse;
import com.sp3.foundry.platform.conversation.ConversationDtos.ChatRequest;
import com.sp3.foundry.platform.conversation.ConversationDtos.ChatResponse;
import com.sp3.foundry.platform.conversation.ConversationDtos.ConversationDetail;
import com.sp3.foundry.platform.conversation.ConversationDtos.ConversationSummary;
import com.sp3.foundry.platform.conversation.ConversationDtos.FeedbackRequest;
import com.sp3.foundry.platform.conversation.ConversationDtos.FeedbackResponse;
import com.sp3.foundry.platform.conversation.ConversationDtos.RenameRequest;
import com.sp3.foundry.platform.identity.admin.CallerContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Chat with an assistant and the caller's own conversations (EPIC-09). There is no tenant or user parameter: both come from the
 * verified token. Everything needs TENANT_ASSISTANT_USE; who may use which assistant is decided by the assistant's access
 * policy (EPIC-08), and a conversation can only ever be seen by the person who started it.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Chat", description = "Ask an assistant a question and manage the signed-in user's own conversations (EPIC-09)")
@SecurityRequirement(name = "bearerAuth")
public class ConversationController {

    private final ChatService chat;
    private final ConversationService conversations;
    private final CallerContext caller;

    public ConversationController(ChatService chat, ConversationService conversations, CallerContext caller) {
        this.chat = chat;
        this.conversations = conversations;
        this.caller = caller;
    }

    @PostMapping("/assistants/{id}/chat")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "Ask an assistant a question",
            description = "Leave conversationId empty to start a new conversation. The answer is built only from documents the caller may read and "
                    + "always carries sources; without sufficient evidence the answer is the assistant's abstain message (INSUFFICIENT_EVIDENCE). "
                    + "A provider failure returns 200 with answerStatus ERROR and an errorCode: the question is kept and the answer can be retried. "
                    + "404 ASSISTANT_NOT_FOUND when the assistant does not exist or the caller may not use it, 409 ASSISTANT_NOT_READY, "
                    + "409 ANSWER_IN_PROGRESS, 409 CONVERSATION_FULL.")
    public ChatResponse ask(@PathVariable UUID id, @RequestBody(required = false) ChatRequest request) {
        ChatRequest body = request == null ? new ChatRequest(null, null) : request;
        return chat.ask(caller.userId(), caller.requireTenantId(), id, body.conversationId(), body.question());
    }

    @PostMapping("/conversations/{conversationId}/messages/{messageId}/retry")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "Try a failed answer again",
            description = "Only the last answer of a conversation, and only when it failed. The same answer row is used again, answered by the live "
                    + "version of the assistant. 409 ANSWER_NOT_RETRYABLE otherwise.")
    public ChatResponse retry(@PathVariable UUID conversationId, @PathVariable UUID messageId) {
        return chat.retry(caller.userId(), caller.requireTenantId(), conversationId, messageId);
    }

    @GetMapping("/conversations")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "List the caller's own conversations",
            description = "Most recent first. Optional filter: assistantId. Page size 1..50. Only the caller's own conversations are ever listed.")
    public PageResponse<ConversationSummary> list(@RequestParam(required = false) UUID assistantId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return conversations.list(caller.userId(), caller.requireTenantId(), assistantId, page, size);
    }

    @GetMapping("/conversations/{id}")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "Read one conversation with its messages, sources and the caller's feedback",
            description = "The ETag is the version to send as If-Match when renaming. A source name is shown only while the caller may still read the document.")
    public ResponseEntity<ConversationDetail> get(@PathVariable UUID id) {
        ConversationDetail body = conversations.get(caller.userId(), caller.requireTenantId(), id);
        return ResponseEntity.ok().eTag(ConversationIfMatch.etag(body.version())).body(body);
    }

    @PatchMapping("/conversations/{id}")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "Rename a conversation",
            description = "Requires the If-Match header with the ETag from the last read; 409 CONVERSATION_VERSION_CONFLICT if it is stale.")
    public ResponseEntity<ConversationSummary> rename(@PathVariable UUID id, @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody(required = false) RenameRequest request) {
        long version = ConversationIfMatch.parse(ifMatch);
        ConversationSummary body = conversations.rename(caller.userId(), caller.requireTenantId(), id, version,
                request == null ? null : request.title());
        return ResponseEntity.ok().eTag(ConversationIfMatch.etag(body.version())).body(body);
    }

    @DeleteMapping("/conversations/{id}")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "Delete a conversation for good",
            description = "Removes the messages, sources and feedback as well. The audit trail keeps ids only.")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        conversations.delete(caller.userId(), caller.requireTenantId(), id);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/messages/{messageId}/feedback")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "Rate an answer (UP or DOWN) with an optional comment of at most 1000 characters",
            description = "Replaces an earlier rating. Only completed answers of the caller's own conversations can be rated. Comments are visible only to their author.")
    public FeedbackResponse giveFeedback(@PathVariable UUID messageId, @RequestBody(required = false) FeedbackRequest request) {
        return conversations.giveFeedback(caller.userId(), caller.requireTenantId(), messageId, request);
    }

    @DeleteMapping("/messages/{messageId}/feedback")
    @PreAuthorize(AssistantPermissions.CAN_USE)
    @Operation(summary = "Take a rating back")
    public ResponseEntity<Void> removeFeedback(@PathVariable UUID messageId) {
        conversations.removeFeedback(caller.userId(), caller.requireTenantId(), messageId);
        return ResponseEntity.noContent().build();
    }
}
