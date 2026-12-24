package com.sp3.foundry.platform.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.sp3.foundry.platform.assistant.AssistantDtos.Issue;
import com.sp3.foundry.platform.assistant.AssistantRepository.KbLink;
import com.sp3.foundry.platform.assistant.AssistantRepository.VersionRow;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AssistantReadinessTest {

    private static final UUID MODEL = UUID.randomUUID();
    private static final UUID EMB = UUID.randomUUID();

    private static VersionRow version(String instructions, UUID modelConfig, boolean usable) {
        return new VersionRow(UUID.randomUUID(), UUID.randomUUID(), 1, "DRAFT", instructions, modelConfig, modelConfig, "m", "P",
                usable, null, null, 8, null, null, Instant.now(), Instant.now(), null);
    }

    private static KbLink kb(String status, UUID embedding, boolean usable) {
        return new KbLink(UUID.randomUUID(), UUID.randomUUID(), "KB", status, embedding, usable);
    }

    private static List<String> codes(VersionRow v, List<KbLink> kbs) {
        return AssistantReadiness.check(v, kbs).stream().map(Issue::code).toList();
    }

    @Test
    @DisplayName("a complete version has no issues")
    void ready() {
        assertThat(codes(version("Be helpful", MODEL, true), List.of(kb("ACTIVE", EMB, true)))).isEmpty();
    }

    @Test
    @DisplayName("an empty draft lists every missing part")
    void empty() {
        assertThat(codes(version("  ", null, false), List.of()))
                .containsExactly("INSTRUCTIONS_REQUIRED", "MODEL_REQUIRED", "KNOWLEDGE_BASES_REQUIRED");
    }

    @Test
    @DisplayName("chat model problems")
    void model() {
        assertThat(codes(version("x", MODEL, false), List.of(kb("ACTIVE", EMB, true)))).containsExactly("MODEL_UNAVAILABLE");
    }

    @Test
    @DisplayName("knowledge base problems")
    void knowledgeBases() {
        assertThat(codes(version("x", MODEL, true), List.of(kb("ARCHIVED", EMB, true)))).containsExactly("KB_ARCHIVED");
        assertThat(codes(version("x", MODEL, true), List.of(kb("ACTIVE", null, false)))).containsExactly("KB_NO_EMBEDDING_MODEL");
        assertThat(codes(version("x", MODEL, true), List.of(kb("ACTIVE", EMB, false)))).containsExactly("EMBEDDING_MODEL_UNAVAILABLE");
        assertThat(codes(version("x", MODEL, true), List.of(kb("ACTIVE", EMB, true), kb("ACTIVE", UUID.randomUUID(), true))))
                .containsExactly("KB_EMBEDDING_MODELS_DIFFER");
    }

    @Test
    @DisplayName("issues name the field and never carry user text")
    void fields() {
        List<Issue> issues = AssistantReadiness.check(version("", null, false), List.of());
        assertThat(issues).extracting(Issue::field).containsExactly("instructions", "modelId", "knowledgeBaseIds");
    }
}
