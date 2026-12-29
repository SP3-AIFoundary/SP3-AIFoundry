package com.sp3.foundry.platform.usage;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * Estimates the cost of one request from the catalogue prices of that moment (decisions U-11, U-14). The estimate is a number
 * the platform administrator's prices produce, not an invoice. When anything needed is missing (tokens not reported, no price,
 * no currency) there is no estimate at all: the cost is unknown, never zero.
 */
public final class CostEstimator {

    private static final BigDecimal MILLION = new BigDecimal(1_000_000);

    private CostEstimator() {}

    public record Prices(BigDecimal inputPerMillion, BigDecimal outputPerMillion, String currency) {}

    public record Cost(BigDecimal amount, String currency) {}

    public static Optional<Cost> estimate(UsageEvent event, Prices prices) {
        if (prices == null || prices.currency() == null || !event.tokensReported() || event.status() != UsageEvent.Status.SUCCESS) {
            return Optional.empty();
        }
        BigDecimal total;
        if (event.kind().isEmbedding()) {
            if (prices.inputPerMillion() == null) {
                return Optional.empty();
            }
            total = BigDecimal.valueOf(event.inputTokens()).multiply(prices.inputPerMillion());
        } else {
            if (prices.inputPerMillion() == null || prices.outputPerMillion() == null) {
                return Optional.empty();
            }
            total = BigDecimal.valueOf(event.inputTokens()).multiply(prices.inputPerMillion())
                    .add(BigDecimal.valueOf(event.outputTokens()).multiply(prices.outputPerMillion()));
        }
        return Optional.of(new Cost(total.divide(MILLION, 8, RoundingMode.HALF_UP), prices.currency()));
    }
}
