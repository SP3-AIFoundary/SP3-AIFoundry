package com.sp3.foundry.platform.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sp3.foundry.platform.common.error.ApiException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RetrievalRulesTest {

    private static RetrievalService service(RetrievalProperties p) {
        return new RetrievalService(null, null, null, null, p, null, null, null, null, null);
    }

    private static RetrievalProperties defaults() {
        return new RetrievalProperties(null, null, null, null, null);
    }

    @Test
    @DisplayName("defaults")
    void defaultSettings() {
        RetrievalProperties p = defaults();
        assertThat(p.defaultLimit()).isEqualTo(8);
        assertThat(p.maxLimit()).isEqualTo(20);
        assertThat(p.maxQueryChars()).isEqualTo(2000);
        assertThat(p.maxKnowledgeBases()).isEqualTo(10);
        assertThat(p.minSimilarity()).as("threshold is off until measured (G-09)").isNull();
    }

    @Test
    @DisplayName("settings outside their range stop the application from starting")
    void settingRanges() {
        assertThatThrownBy(() -> new RetrievalProperties(null, 0, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalProperties(30, 20, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalProperties(null, 101, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalProperties(null, null, 5, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalProperties(null, null, null, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalProperties(null, null, null, null, 1.5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetrievalProperties(null, null, null, null, -0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new RetrievalProperties(null, null, null, null, 0.0).minSimilarity()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("sufficient evidence: nothing found is never sufficient; the minimum applies only when set")
    void sufficiency() {
        assertThat(RetrievalService.sufficient(null, null)).isFalse();
        assertThat(RetrievalService.sufficient(null, 0.0)).isFalse();
        assertThat(RetrievalService.sufficient(0.01, null)).isTrue();
        assertThat(RetrievalService.sufficient(0.5, 0.5)).isTrue();
        assertThat(RetrievalService.sufficient(0.49, 0.5)).isFalse();
        assertThat(RetrievalService.sufficient(-0.2, null)).as("a hit is a hit when no minimum is set").isTrue();
    }

    @Test
    @DisplayName("request checks: trimmed question, default and maximum limit, distinct knowledge bases")
    void requestChecks() {
        RetrievalService s = service(defaults());
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        var ok = s.check(List.of(a, b), "  what is the policy?  ", null);
        assertThat(ok.query()).isEqualTo("what is the policy?");
        assertThat(ok.limit()).isEqualTo(8);
        assertThat(ok.knowledgeBases()).containsExactly(a, b);
        assertThat(s.check(List.of(a), "q", 20).limit()).isEqualTo(20);

        assertThatThrownBy(() -> s.check(List.of(a), "q", 21)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(a), "q", 0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(a), "   ", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(a), null, null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(a), "x".repeat(2001), null)).isInstanceOf(ApiException.class);
        assertThat(s.check(List.of(a), "x".repeat(2000), null).query()).hasSize(2000);
        assertThatThrownBy(() -> s.check(null, "q", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(), "q", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(a, a), "q", null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(Arrays.asList(a, null), "q", null)).isInstanceOf(ApiException.class);
        List<UUID> many = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            many.add(UUID.randomUUID());
        }
        assertThatThrownBy(() -> s.check(many, "q", null)).isInstanceOf(ApiException.class);
        assertThat(s.check(many.subList(0, 10), "q", null).knowledgeBases()).hasSize(10);
    }

    @Test
    @DisplayName("limits follow the settings")
    void customSettings() {
        RetrievalService s = service(new RetrievalProperties(3, 5, 50, 2, 0.4));
        UUID a = UUID.randomUUID();
        assertThat(s.check(List.of(a), "q", null).limit()).isEqualTo(3);
        assertThatThrownBy(() -> s.check(List.of(a), "q", 6)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(a), "x".repeat(51), null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> s.check(List.of(a, UUID.randomUUID(), UUID.randomUUID()), "q", null)).isInstanceOf(ApiException.class);
    }
}
