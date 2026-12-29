package com.sp3.foundry.platform.usage;

import com.sp3.foundry.platform.usage.CostEstimator.Cost;
import com.sp3.foundry.platform.usage.CostEstimator.Prices;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for usage records, daily totals and per-minute counters (tables of V28). Must run inside a transaction with the tenant context applied. */
@Repository
public class UsageRepository {

    static final UUID NONE = new UUID(0, 0);

    private final JdbcClient jdbc;

    UsageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- write ---------------------------------------------------------------------------------------------------

    Optional<Prices> prices(String providerCode, String modelCode) {
        if (providerCode == null || modelCode == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT c.input_price_per_million, c.output_price_per_million, c.price_currency "
                        + "FROM ai_model.model_catalog c JOIN ai_model.model_providers p ON p.provider_id = c.provider_id "
                        + "WHERE p.code = :provider AND c.model_code = :model")
                .param("provider", providerCode).param("model", modelCode)
                .query((rs, n) -> new Prices(rs.getBigDecimal("input_price_per_million"), rs.getBigDecimal("output_price_per_million"),
                        rs.getString("price_currency") == null ? null : rs.getString("price_currency").trim()))
                .optional();
    }

    void insertRecord(UsageEvent e, Cost cost, Instant now) {
        jdbc.sql("INSERT INTO usage.usage_records (tenant_id, user_id, assistant_id, kind, provider_code, model_code, input_tokens, "
                        + "output_tokens, tokens_reported, status, error_code, latency_ms, estimated_cost, cost_currency, cost_known, "
                        + "trace_id, occurred_at) VALUES (:tenant, :user, :assistant, :kind, :provider, :model, :in, :out, :reported, "
                        + ":status, :error, :latency, :cost, :currency, :known, :trace, :at)")
                .param("tenant", e.tenantId()).param("user", e.userId()).param("assistant", e.assistantId())
                .param("kind", e.kind().name()).param("provider", e.providerCode()).param("model", e.modelCode())
                .param("in", e.inputTokens()).param("out", e.outputTokens()).param("reported", e.tokensReported())
                .param("status", e.status().name()).param("error", e.errorCode()).param("latency", e.latencyMs())
                .param("cost", cost == null ? null : cost.amount()).param("currency", cost == null ? null : cost.currency())
                .param("known", cost != null).param("trace", e.traceId()).param("at", java.sql.Timestamp.from(now))
                .update();
    }

    /**
     * Adds one request to the daily total. A rejected request only counts as a rejection. A failed request counts as a request and a
     * failure. Only a successful request without an estimate counts as "cost unknown".
     */
    void addToDaily(UsageEvent e, Cost cost, LocalDate day) {
        boolean rejected = e.status() == UsageEvent.Status.REJECTED;
        boolean failed = e.status() == UsageEvent.Status.FAILED;
        boolean unknownCost = e.status() == UsageEvent.Status.SUCCESS && cost == null;
        BigDecimal amount = cost == null ? BigDecimal.ZERO : cost.amount();
        jdbc.sql("INSERT INTO usage.usage_daily (tenant_id, day, kind, user_id, assistant_id, provider_code, model_code, cost_currency, "
                        + "requests, failures, rejections, input_tokens, output_tokens, unreported_requests, estimated_cost, "
                        + "unknown_cost_requests, latency_ms_total) "
                        + "VALUES (:tenant, :day, :kind, :user, :assistant, :provider, :model, :currency, :requests, :failures, :rejections, "
                        + ":in, :out, :unreported, :cost, :unknown, :latency) "
                        + "ON CONFLICT (tenant_id, day, kind, user_id, assistant_id, provider_code, model_code, cost_currency) DO UPDATE SET "
                        + "requests = usage.usage_daily.requests + EXCLUDED.requests, failures = usage.usage_daily.failures + EXCLUDED.failures, "
                        + "rejections = usage.usage_daily.rejections + EXCLUDED.rejections, "
                        + "input_tokens = usage.usage_daily.input_tokens + EXCLUDED.input_tokens, "
                        + "output_tokens = usage.usage_daily.output_tokens + EXCLUDED.output_tokens, "
                        + "unreported_requests = usage.usage_daily.unreported_requests + EXCLUDED.unreported_requests, "
                        + "estimated_cost = usage.usage_daily.estimated_cost + EXCLUDED.estimated_cost, "
                        + "unknown_cost_requests = usage.usage_daily.unknown_cost_requests + EXCLUDED.unknown_cost_requests, "
                        + "latency_ms_total = usage.usage_daily.latency_ms_total + EXCLUDED.latency_ms_total")
                .param("tenant", e.tenantId()).param("day", day).param("kind", e.kind().name())
                .param("user", e.userId() == null ? NONE : e.userId()).param("assistant", e.assistantId() == null ? NONE : e.assistantId())
                .param("provider", e.providerCode() == null ? "" : e.providerCode()).param("model", e.modelCode() == null ? "" : e.modelCode())
                .param("currency", cost == null ? "" : cost.currency())
                .param("requests", rejected ? 0 : 1).param("failures", failed ? 1 : 0).param("rejections", rejected ? 1 : 0)
                .param("in", e.inputTokens()).param("out", e.outputTokens())
                .param("unreported", !rejected && !e.tokensReported() && !failed ? 1 : 0)
                .param("cost", amount).param("unknown", unknownCost ? 1 : 0)
                .param("latency", e.latencyMs() == null ? 0 : e.latencyMs())
                .update();
    }

    /** Counts this request in the user's current minute and returns how many requests that minute now holds. */
    public int bumpRate(UUID tenant, UUID user, Instant windowStart) {
        int count = jdbc.sql("INSERT INTO usage.rate_counters (tenant_id, user_id, window_start, request_count) "
                        + "VALUES (:tenant, :user, :window, 1) ON CONFLICT (tenant_id, user_id, window_start) "
                        + "DO UPDATE SET request_count = usage.rate_counters.request_count + 1 RETURNING request_count")
                .param("tenant", tenant).param("user", user).param("window", java.sql.Timestamp.from(windowStart))
                .query(Integer.class).single();
        if (count == 1) {
            // the first request of a window: tidy up this tenant's old windows (the policy only lets expired ones go)
            jdbc.sql("DELETE FROM usage.rate_counters WHERE tenant_id = :tenant AND window_start < now() - interval '1 hour'")
                    .param("tenant", tenant).update();
        }
        return count;
    }

    // ---- read for quotas -----------------------------------------------------------------------------------------

    /** Tokens used in the period [from, to) by the given kinds, from the daily totals (reported counts only). */
    public long tokens(UUID tenant, LocalDate from, LocalDate to, boolean embeddings, boolean output) {
        String column = output ? "output_tokens" : "input_tokens";
        String kinds = embeddings ? "('EMBEDDING_INDEX', 'EMBEDDING_QUERY')" : "('CHAT')";
        return jdbc.sql("SELECT coalesce(sum(" + column + "), 0) FROM usage.usage_daily WHERE tenant_id = :tenant AND day >= :from "
                        + "AND day < :to AND kind IN " + kinds)
                .param("tenant", tenant).param("from", from).param("to", to).query(Long.class).single();
    }

    /** Serialises quota decisions of one tenant until the end of the transaction (so two requests cannot both pass a "check then act"). */
    public void lockTenantQuota(UUID tenant) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))").param("key", "sp3.quota:" + tenant)
                .query().listOfRows();
    }

}
