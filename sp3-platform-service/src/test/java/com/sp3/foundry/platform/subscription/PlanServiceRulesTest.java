package com.sp3.foundry.platform.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PlanServiceRulesTest {

    @Test
    @DisplayName("limit changes list names with old and new numbers only")
    void diff() {
        Map<String, String> d = PlanService.limitDiff(
                Map.of("max_users", 5L, "max_documents", 10L), Map.of("max_users", 7L, "monthly_input_tokens", 100L));
        assertThat(d).containsEntry("max_users", "5 -> 7")
                .containsEntry("max_documents", "10 -> none")
                .containsEntry("monthly_input_tokens", "none -> 100")
                .hasSize(3);
    }

    @Test
    @DisplayName("unchanged limits are not listed")
    void unchanged() {
        assertThat(PlanService.limitDiff(Map.of("max_users", 5L), Map.of("max_users", 5L))).isEmpty();
    }
}
