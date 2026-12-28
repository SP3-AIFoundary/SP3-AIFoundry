package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.aimodel.gateway.GatewayTarget;
import com.sp3.foundry.platform.assistant.AssistantDtos.Issue;
import com.sp3.foundry.platform.assistant.AssistantRepository.AssistantRow;
import com.sp3.foundry.platform.assistant.AssistantRepository.KbLink;
import com.sp3.foundry.platform.assistant.AssistantRepository.VersionRow;
import com.sp3.foundry.platform.common.error.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * What chat (EPIC-09) may know about an assistant, and nothing more. It answers one question: "may this user talk to this
 * assistant right now, and with which live version?" The rule for who may use an assistant stays the one database function of
 * EPIC-08 ({@code assistant.can_use_assistant}); the readiness rules stay those of {@link AssistantReadiness}. Nothing is repaired
 * silently: an assistant that cannot work is refused with the list of problems.
 *
 * <p>Must run inside a transaction on which RlsContext.apply was called. The result holds the version's instructions and the
 * name of the chat model's secret reference, so it must never be logged or returned by an API.
 */
@Component
public class AssistantRuntime {

    /** The live version of an assistant, ready to answer. Server-side only. */
    public record LiveAssistant(UUID assistantId, String name, int versionNumber, String instructions, Integer maxOutputTokens,
                                Double temperature, int retrievalLimit, Double minSimilarity, String abstainMessage,
                                List<UUID> knowledgeBaseIds, GatewayTarget chatTarget) {

        @Override
        public String toString() {
            return "LiveAssistant[" + assistantId + ", version " + versionNumber + "]";
        }
    }

    private final AssistantRepository repository;

    AssistantRuntime(AssistantRepository repository) {
        this.repository = repository;
    }

    public LiveAssistant resolve(UUID tenant, UUID user, UUID assistantId) {
        AssistantRow assistant = repository.find(tenant, assistantId).orElseThrow(AssistantService::notFound);
        // not allowed looks exactly like not found
        if (!repository.canUse(tenant, assistantId, user) || assistant.currentVersionId() == null || "ARCHIVED".equals(assistant.status())) {
            throw AssistantService.notFound();
        }
        VersionRow version = repository.version(tenant, assistant.currentVersionId()).orElseThrow(AssistantService::notFound);
        List<KbLink> kbs = repository.knowledgeBases(tenant, List.of(version.versionId()));
        List<Issue> issues = AssistantReadiness.check(version, kbs);
        GatewayTarget target = issues.isEmpty() ? repository.chatTarget(tenant, version.modelConfigId()).orElse(null) : null;
        if (!issues.isEmpty() || target == null) {
            // the problems are for the people who manage the assistant (they see them on the assistant); users get no details
            throw ApiException.conflict("ASSISTANT_NOT_READY",
                    "This assistant cannot answer right now. Ask the person who manages it to check its settings.");
        }
        return new LiveAssistant(assistant.id(), assistant.name(), version.number(), version.instructions(), version.maxOutputTokens(),
                version.temperature() == null ? null : version.temperature().doubleValue(), version.retrievalLimit(),
                version.minSimilarity() == null ? null : version.minSimilarity().doubleValue(), version.abstainMessage(),
                kbs.stream().map(KbLink::kbId).toList(), target);
    }
}
