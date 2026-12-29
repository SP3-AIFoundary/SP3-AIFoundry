package com.sp3.foundry.platform.usage;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Response bodies of the usage reports (FR-USG-002). Counts and tokens only; costs are estimates. */
public final class UsageDtos {

    private UsageDtos() {}

    /** An estimated amount in one currency. Totals are per currency and never converted (decision U-14). */
    public record Money(String currency, BigDecimal amount) {}

    /**
     * Totals for a period. {@code requests} reached a model; {@code rejections} did not (a limit refused them).
     * {@code unreportedRequests} are successes whose provider reported no tokens (the token totals are then a lower bound).
     * {@code unknownCostRequests} are successes with no price to estimate from; {@code estimatedCost} adds up only the known ones.
     */
    public record Totals(long requests, long failures, long rejections, long inputTokens, long outputTokens, long unreportedRequests,
                         long unknownCostRequests, List<Money> estimatedCost) {}

    public record Summary(LocalDate from, LocalDate to, Totals totals, String note) {}

    /** One row of a breakdown. {@code key} is the day, user, assistant, model, kind or tenant id; {@code label} is a name where there is one. */
    public record Row(String key, String label, Totals totals) {}

    public record Breakdown(String by, LocalDate from, LocalDate to, List<Row> rows, String note) {}

    /** A tenant's own usage, for the person themselves. */
    public record MyUsage(LocalDate from, LocalDate to, Totals totals) {}

    public static UUID noneId() {
        return new UUID(0, 0);
    }
}
