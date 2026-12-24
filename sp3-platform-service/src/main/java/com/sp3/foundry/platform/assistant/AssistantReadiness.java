package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.assistant.AssistantDtos.Issue;
import com.sp3.foundry.platform.assistant.AssistantRepository.KbLink;
import com.sp3.foundry.platform.assistant.AssistantRepository.VersionRow;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What stops a version from working (EPIC-08, decision H-07). The same check answers two questions: may this draft be published,
 * and does this live version still work. Nothing is repaired silently: a problem is reported and chat refuses to run (EPIC-09).
 *
 * <p>Codes: INSTRUCTIONS_REQUIRED, MODEL_REQUIRED, MODEL_UNAVAILABLE, KNOWLEDGE_BASES_REQUIRED, KB_ARCHIVED, KB_NO_EMBEDDING_MODEL,
 * EMBEDDING_MODEL_UNAVAILABLE, KB_EMBEDDING_MODELS_DIFFER.
 */
final class AssistantReadiness {

    private AssistantReadiness() {}

    static List<Issue> check(VersionRow version, List<KbLink> knowledgeBases) {
        List<Issue> issues = new ArrayList<>();
        if (version.instructions() == null || version.instructions().isBlank()) {
            issues.add(new Issue("INSTRUCTIONS_REQUIRED", "instructions", "Write the instructions that tell the assistant how to behave."));
        }
        if (version.modelConfigId() == null) {
            issues.add(new Issue("MODEL_REQUIRED", "modelId", "Choose the chat model of the assistant."));
        } else if (!version.chatUsable()) {
            issues.add(new Issue("MODEL_UNAVAILABLE", "modelId",
                    "The chat model is no longer enabled for your tenant, or its provider is not active. Choose another model."));
        }
        if (knowledgeBases.isEmpty()) {
            issues.add(new Issue("KNOWLEDGE_BASES_REQUIRED", "knowledgeBaseIds", "Choose at least one knowledge base."));
            return issues;
        }
        Set<UUID> models = new LinkedHashSet<>();
        for (KbLink kb : knowledgeBases) {
            if (!"ACTIVE".equals(kb.status())) {
                issues.add(new Issue("KB_ARCHIVED", "knowledgeBaseIds",
                        "The knowledge base \"" + kb.name() + "\" is archived. Restore it or remove it from the assistant."));
            } else if (kb.embeddingConfigId() == null) {
                issues.add(new Issue("KB_NO_EMBEDDING_MODEL", "knowledgeBaseIds",
                        "The knowledge base \"" + kb.name() + "\" has no embedding model yet."));
            } else if (!kb.embeddingUsable()) {
                issues.add(new Issue("EMBEDDING_MODEL_UNAVAILABLE", "knowledgeBaseIds",
                        "The embedding model of the knowledge base \"" + kb.name() + "\" is not available any more."));
            }
            if (kb.embeddingConfigId() != null) {
                models.add(kb.embeddingConfigId());
            }
        }
        if (models.size() > 1) {
            issues.add(new Issue("KB_EMBEDDING_MODELS_DIFFER", "knowledgeBaseIds",
                    "The knowledge bases use different embedding models and cannot be searched together."));
        }
        return issues;
    }
}
