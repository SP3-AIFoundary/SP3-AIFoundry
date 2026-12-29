package com.sp3.foundry.platform.usage;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CostEstimatorTest {

    private static final UUID T = UUID.randomUUID();
    private static final CostEstimator.Prices BOTH = new CostEstimator.Prices(new BigDecimal("3"), new BigDecimal("15"), "USD");

    private static UsageEvent chat(Long in, Long out) {
        return UsageEvent.success(T, T, null, UsageKind.CHAT, "p", "m", in, out, 5, "t");
    }

    @Test
    @DisplayName("chat cost is input and output tokens at their own prices per million")
    void chatCost() {
        var cost = CostEstimator.estimate(chat(1_000_000L, 1_000_000L), BOTH).orElseThrow();
        assertThat(cost.amount()).isEqualByComparingTo("18");
        assertThat(cost.currency()).isEqualTo("USD");
        assertThat(CostEstimator.estimate(chat(120L, 30L), BOTH).orElseThrow().amount()).isEqualByComparingTo("0.00081");
    }

    @Test
    @DisplayName("embedding cost uses the input price only, and needs no output price")
    void embeddingCost() {
        UsageEvent e = UsageEvent.success(T, T, null, UsageKind.EMBEDDING_INDEX, "p", "m", 500_000L, null, 5, "t");
        var cost = CostEstimator.estimate(e, new CostEstimator.Prices(new BigDecimal("0.10"), null, "EUR")).orElseThrow();
        assertThat(cost.amount()).isEqualByComparingTo("0.05");
        assertThat(cost.currency()).isEqualTo("EUR");
    }

    @Test
    @DisplayName("amounts have eight decimals")
    void scale() {
        var cost = CostEstimator.estimate(chat(1L, 0L), BOTH).orElseThrow();
        assertThat(cost.amount().scale()).isEqualTo(8);
    }

    @Test
    @DisplayName("unknown when tokens are not reported, there is no price, or the currency is missing")
    void unknown() {
        assertThat(CostEstimator.estimate(chat(null, null), BOTH)).isEmpty();
        assertThat(CostEstimator.estimate(chat(10L, 10L), null)).isEmpty();
        assertThat(CostEstimator.estimate(chat(10L, 10L), new CostEstimator.Prices(new BigDecimal("3"), new BigDecimal("15"), null))).isEmpty();
        assertThat(CostEstimator.estimate(chat(10L, 10L), new CostEstimator.Prices(new BigDecimal("3"), null, "USD"))).isEmpty();
        assertThat(CostEstimator.estimate(chat(10L, 10L), new CostEstimator.Prices(null, new BigDecimal("15"), "USD"))).isEmpty();
    }

    @Test
    @DisplayName("failed and rejected requests have no cost")
    void noCostWithoutSuccess() {
        assertThat(CostEstimator.estimate(UsageEvent.failure(T, T, null, UsageKind.CHAT, "p", "m", "X", 1L, "t"), BOTH)).isEmpty();
        assertThat(CostEstimator.estimate(UsageEvent.rejection(T, T, null, UsageKind.CHAT, "QUOTA_EXCEEDED", "t"), BOTH)).isEmpty();
    }

    @Test
    @DisplayName("one reported count is enough to count as reported, the other counts as zero")
    void partlyReported() {
        UsageEvent e = chat(100L, null);
        assertThat(e.tokensReported()).isTrue();
        assertThat(e.outputTokens()).isZero();
        assertThat(chat(-5L, 3L).inputTokens()).isZero();
    }
}
