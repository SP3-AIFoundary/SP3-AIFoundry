package com.sp3.foundry.platform.conversation;

import com.sp3.foundry.platform.aimodel.gateway.ChatMessage;
import com.sp3.foundry.platform.aimodel.gateway.ChatRequest;
import com.sp3.foundry.platform.aimodel.gateway.ChatResult;
import com.sp3.foundry.platform.aimodel.gateway.GatewayException;
import com.sp3.foundry.platform.aimodel.gateway.ModelGateway;
import com.sp3.foundry.platform.assistant.AssistantRuntime;
import com.sp3.foundry.platform.assistant.AssistantRuntime.LiveAssistant;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.common.web.TraceContext;
import com.sp3.foundry.platform.conversation.ChatPrompt.Decision;
import com.sp3.foundry.platform.conversation.ChatPrompt.Reply;
import com.sp3.foundry.platform.conversation.ConversationDtos.ChatResponse;
import com.sp3.foundry.platform.conversation.ConversationDtos.SourceResponse;
import com.sp3.foundry.platform.conversation.ConversationDtos.UsageResponse;
import com.sp3.foundry.platform.conversation.ConversationRepository.ConversationRow;
import com.sp3.foundry.platform.conversation.ConversationRepository.MessageRow;
import com.sp3.foundry.platform.conversation.ConversationRepository.Turn;
import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.EvidenceChunk;
import com.sp3.foundry.platform.retrieval.RetrievalDtos.SearchResponse;
import com.sp3.foundry.platform.retrieval.RetrievalProperties;
import com.sp3.foundry.platform.retrieval.RetrievalService;
import com.sp3.foundry.platform.subscription.QuotaService;
import com.sp3.foundry.platform.usage.UsageEvent;
import com.sp3.foundry.platform.usage.UsageKind;
import com.sp3.foundry.platform.usage.UsageRecorder;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Asking an assistant a question (EPIC-09). One question runs in three steps, and no database transaction is open while the
 * embedding provider or the chat model is called:
 *
 * <ol>
 *   <li><b>Prepare</b> (one transaction): the tenant must be open; the caller must be allowed to use the assistant and its live
 *       version must be ready (AssistantRuntime); the conversation is created or locked (only its owner can find it); the question
 *       is saved together with an answer row in state PENDING; the recent turns are read.</li>
 *   <li><b>Answer</b> (no transaction): permission-aware retrieval as the caller (EPIC-07), then, only when there is sufficient
 *       evidence, the chat model through the gateway.</li>
 *   <li><b>Finish</b> (one transaction): the answer row becomes COMPLETED (with its sources and an audit entry) or FAILED.</li>
 * </ol>
 *
 * <p>The server, not the model, decides what is shown (decision I-06): an answer without at least one valid citation is replaced by
 * the assistant's abstain message. A provider failure never loses the question: the answer row becomes FAILED and the caller gets
 * answerStatus ERROR with a safe error code, and can retry it. Question, passages, answer text and instructions are never logged
 * or audited (decision I-16).
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final ConversationRepository repository;
    private final AssistantRuntime assistants;
    private final RetrievalService retrieval;
    private final RetrievalProperties retrievalProperties;
    private final ModelGateway gateway;
    private final ConversationProperties properties;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final QuotaService quota;
    private final UsageRecorder usage;
    private final TransactionTemplate tx;

    ChatService(ConversationRepository repository, AssistantRuntime assistants, RetrievalService retrieval,
                RetrievalProperties retrievalProperties, ModelGateway gateway, ConversationProperties properties, RlsContext rls,
                AuditRecorder audit, QuotaService quota, UsageRecorder usage, PlatformTransactionManager transactionManager) {
        this.quota = quota;
        this.usage = usage;
        this.repository = repository;
        this.assistants = assistants;
        this.retrieval = retrieval;
        this.retrievalProperties = retrievalProperties;
        this.gateway = gateway;
        this.properties = properties;
        this.rls = rls;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** What one run needs. Holds the question and the live version, so it is never logged. */
    private record Plan(UUID conversationId, UUID answerId, String question, List<Turn> history, LiveAssistant live) {

        @Override
        public String toString() {
            return "Plan[" + conversationId + "]";
        }
    }

    // ---- ask -----------------------------------------------------------------------------------------------------------

    public ChatResponse ask(UUID user, UUID tenant, UUID assistantId, UUID conversationId, String rawQuestion) {
        String question = checkQuestion(rawQuestion);
        // the plan's limits (suspension, monthly tokens, requests a minute) before anything is saved or any model is called (EPIC-10)
        quota.admit(tenant, user, assistantId, UsageKind.CHAT);
        Plan plan = tx.execute(s -> {
            rls.apply(tenant, user, false);
            requireOpen(tenant);
            LiveAssistant live = assistants.resolve(tenant, user, assistantId);
            UUID id = conversationId;
            if (id == null) {
                id = repository.insertConversation(tenant, user, assistantId, title(question));
            } else {
                UUID wanted = id;
                ConversationRow conversation = repository.lockConversation(tenant, wanted)
                        .filter(c -> c.assistantId().equals(assistantId)).orElseThrow(ChatService::conversationNotFound);
                releaseStale(tenant, conversation.id());
                if (repository.countMessages(tenant, conversation.id()) + 2 > properties.maxMessages()) {
                    throw ApiException.conflict("CONVERSATION_FULL",
                            "This conversation has reached its limit of " + properties.maxMessages() + " messages. Start a new one.");
                }
            }
            List<Turn> history = repository.history(tenant, id, Long.MAX_VALUE, properties.historyMessages());
            UUID question1 = repository.insertQuestion(tenant, user, id, question);
            UUID answer = repository.insertPendingAnswer(tenant, user, id, question1, live.versionNumber());
            repository.touch(tenant, id);
            return new Plan(id, answer, question, history, live);
        });
        return run(user, tenant, plan);
    }

    // ---- retry ---------------------------------------------------------------------------------------------------------

    public ChatResponse retry(UUID user, UUID tenant, UUID conversationId, UUID messageId) {
        quota.admit(tenant, user, null, UsageKind.CHAT);
        Plan plan = tx.execute(s -> {
            rls.apply(tenant, user, false);
            requireOpen(tenant);
            ConversationRow conversation = repository.lockConversation(tenant, conversationId).orElseThrow(ChatService::conversationNotFound);
            MessageRow answer = repository.findMessage(tenant, messageId)
                    .filter(m -> m.conversationId().equals(conversationId) && "ASSISTANT".equals(m.role()))
                    .orElseThrow(() -> ApiException.notFound("MESSAGE_NOT_FOUND", "The message was not found."));
            releaseStale(tenant, conversationId);
            answer = repository.findMessage(tenant, messageId).orElseThrow();
            MessageRow last = repository.lastAnswer(tenant, conversationId).orElseThrow();
            if (!"FAILED".equals(answer.status()) || !last.id().equals(answer.id())) {
                throw ApiException.conflict("ANSWER_NOT_RETRYABLE", "Only the last answer of a conversation can be tried again, and only when it failed.");
            }
            MessageRow question = repository.findMessage(tenant, answer.inReplyTo()).orElseThrow();
            LiveAssistant live = assistants.resolve(tenant, user, conversation.assistantId());
            List<Turn> history = repository.history(tenant, conversationId, question.seq(), properties.historyMessages());
            if (!repository.reopen(tenant, answer.id(), live.versionNumber())) {
                throw ApiException.conflict("ANSWER_NOT_RETRYABLE", "This answer cannot be tried again.");
            }
            repository.touch(tenant, conversationId);
            return new Plan(conversationId, answer.id(), question.content(), history, live);
        });
        return run(user, tenant, plan);
    }

    // ---- the answer ----------------------------------------------------------------------------------------------------

    /** What the answer step produced, before it is saved. */
    private record Done(Decision decision, List<EvidenceChunk> evidence, ChatResult result) {}

    private ChatResponse run(UUID user, UUID tenant, Plan plan) {
        Done done;
        try {
            done = answer(user, tenant, plan);
        } catch (AnswerFailure e) {
            return failed(user, tenant, plan, e.code);
        } catch (GatewayException e) {
            log.warn("Chat: the chat model call failed: gateway error {}", e.code());
            usage.record(UsageEvent.failure(tenant, user, plan.live().assistantId(), UsageKind.CHAT, plan.live().chatTarget().settings().providerCode(),
                    plan.live().chatTarget().modelCode(), e.code().name(), null, TraceContext.current()));
            return failed(user, tenant, plan, switch (e.code()) {
                case AUTH_FAILED, SECRET_UNAVAILABLE, NO_ADAPTER -> "MODEL_NOT_CONFIGURED";
                default -> "MODEL_UNAVAILABLE";
            });
        } catch (ApiException e) {
            // retrieval problems (embedding model missing or down, knowledge base archived since, ...): a safe code, no text
            return failed(user, tenant, plan, e.code());
        } catch (RuntimeException e) {
            log.error("Chat: unexpected {} while answering", e.getClass().getSimpleName());
            return failed(user, tenant, plan, "ANSWER_FAILED");
        }
        return finish(user, tenant, plan, done.decision(), done.evidence(), done.result());
    }

    private Done answer(UUID user, UUID tenant, Plan plan) {
        LiveAssistant live = plan.live();
        int limit = Math.min(live.retrievalLimit(), retrievalProperties.maxLimit());
        SearchResponse found = retrieval.retrieve(user, tenant, live.knowledgeBaseIds(), plan.question(), limit, live.assistantId(), false);
        boolean enough = !found.results().isEmpty() && found.sufficient()
                && (live.minSimilarity() == null || (found.bestScore() != null && found.bestScore() >= live.minSimilarity()));
        if (!enough) {
            // nothing to ground an answer on: the model is not called at all
            return new Done(new Decision("INSUFFICIENT_EVIDENCE", abstain(live), List.of()), List.of(), null);
        }
        List<String> passages = found.results().stream().map(EvidenceChunk::text).toList();
        List<ChatMessage> messages = ChatPrompt.build(live.instructions(), passages, plan.history(), plan.question(),
                properties.passageChars(), properties.historyChars(), UUID.randomUUID().toString().replace("-", ""));
        ChatResult result = gateway.chat(live.chatTarget(),
                new ChatRequest(messages, live.maxOutputTokens() == null ? 1024 : live.maxOutputTokens(), live.temperature()));
        // what the call used is recorded at once, even if the reply turns out to be unusable: the tokens were spent (EPIC-10)
        usage.record(UsageEvent.success(tenant, user, live.assistantId(), UsageKind.CHAT, result.providerCode(), result.modelCode(),
                result.usage() == null ? null : result.usage().inputTokens(), result.usage() == null ? null : result.usage().outputTokens(),
                result.latencyMs(), TraceContext.current()));
        Reply reply = ChatPrompt.parse(result.content()).orElseThrow(() -> new AnswerFailure("MODEL_RESPONSE_INVALID"));
        return new Done(ChatPrompt.decide(reply, passages.size(), live.abstainMessage()), found.results(), result);
    }

    private ChatResponse finish(UUID user, UUID tenant, Plan plan, Decision decision, List<EvidenceChunk> evidence, ChatResult result) {
        String trace = TraceContext.current();
        Long in = result == null || result.usage() == null ? null : result.usage().inputTokens();
        Long out = result == null || result.usage() == null ? null : result.usage().outputTokens();
        List<SourceResponse> sources = new ArrayList<>();
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, user, false);
            boolean done = repository.complete(tenant, plan.answerId(), decision.text(), decision.answerStatus(),
                    result == null ? null : result.providerCode(), result == null ? null : result.modelCode(), in, out,
                    result == null ? null : result.latencyMs(), trace);
            if (!done) {
                // the conversation was deleted while the answer was being made, or the answer was given up on after the timeout
                throw ApiException.conflict("ANSWER_NOT_PENDING", "This answer is no longer waiting. Reload the conversation.");
            }
            int rank = 1;
            for (int index : decision.cited()) {
                EvidenceChunk chunk = evidence.get(index);
                var source = chunk.source();
                repository.insertSource(tenant, user, plan.answerId(), rank, source.chunkId(), source.documentId(), source.versionNumber(),
                        source.pageNumber(), source.sectionPath(), chunk.score());
                sources.add(new SourceResponse(rank, source.documentId(), source.fileName(), true, source.versionNumber(),
                        source.pageNumber(), source.sectionPath()));
                rank++;
            }
            repository.touch(tenant, plan.conversationId());
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("assistantId", plan.live().assistantId().toString());
            details.put("assistantVersion", plan.live().versionNumber());
            details.put("answerStatus", decision.answerStatus());
            details.put("sources", sources.size());
            details.put("inputTokens", in);
            details.put("outputTokens", out);
            audit.record(new AuditEvent(tenant, user, "CHAT_ANSWERED", "CONVERSATION", plan.conversationId().toString(),
                    AuditOutcome.SUCCESS, details));
        });
        return new ChatResponse(plan.conversationId(), plan.answerId(), decision.text(), decision.answerStatus(), null, sources,
                new UsageResponse(in, out), trace);
    }

    private ChatResponse failed(UUID user, UUID tenant, Plan plan, String code) {
        String trace = TraceContext.current();
        tx.executeWithoutResult(s -> {
            rls.apply(tenant, user, false);
            repository.fail(tenant, plan.answerId(), code);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("assistantId", plan.live().assistantId().toString());
            details.put("assistantVersion", plan.live().versionNumber());
            details.put("errorCode", code);
            audit.record(new AuditEvent(tenant, user, "CHAT_ANSWER_FAILED", "CONVERSATION", plan.conversationId().toString(),
                    AuditOutcome.FAILURE, details));
        });
        return new ChatResponse(plan.conversationId(), plan.answerId(), null, "ERROR", code, List.of(), null, trace);
    }

    /** Raised inside {@link #run} for a failure that has its own code. */
    private static final class AnswerFailure extends RuntimeException {
        final String code;

        AnswerFailure(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    // ---- helpers -------------------------------------------------------------------------------------------------------

    private String checkQuestion(String raw) {
        String question = raw == null ? "" : raw.strip();
        int max = Math.min(properties.maxQuestionChars(), retrievalProperties.maxQueryChars());
        if (question.isEmpty()) {
            throw ApiException.validation("question", "A question is required.");
        }
        if (question.indexOf('\0') >= 0) {
            throw ApiException.validation("question", "The question contains characters that are not allowed.");
        }
        if (question.length() > max) {
            throw ApiException.validation("question", "The question can have at most " + max + " characters.");
        }
        return question;
    }

    /** The first question, on one line, cut to 80 characters (decision I-12). No model is involved. */
    static String title(String question) {
        String line = question.replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
        String cut = ChatPrompt.cut(line, 80).strip();
        return cut.isEmpty() ? "New conversation" : cut;
    }

    /** An answer that has been in progress for too long (a crash, a restart) is given up on, so it cannot block the conversation. */
    private void releaseStale(UUID tenant, UUID conversation) {
        repository.pendingAnswer(tenant, conversation).ifPresent(pending -> {
            if (Duration.between(pending.updatedAt(), Instant.now()).getSeconds() >= properties.answerTimeoutSeconds()) {
                repository.fail(tenant, pending.id(), "ANSWER_TIMED_OUT");
            } else {
                throw ApiException.conflict("ANSWER_IN_PROGRESS", "The previous question of this conversation is still being answered.");
            }
        });
    }

    private void requireOpen(UUID tenant) {
        String status = repository.tenantStatus(tenant)
                .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "You do not have permission to perform this action."));
        if ("CLOSED".equals(status)) {
            throw ApiException.forbidden("TENANT_CLOSED", "This tenant is closed.");
        }
    }

    private static String abstain(LiveAssistant live) {
        return live.abstainMessage() == null || live.abstainMessage().isBlank() ? ChatPrompt.FALLBACK_ABSTAIN : live.abstainMessage();
    }

    static ApiException conversationNotFound() {
        return ApiException.notFound("CONVERSATION_NOT_FOUND", "The conversation was not found.");
    }
}
