package com.sp3.foundry.platform.usage;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.PlatformGuard;
import com.sp3.foundry.platform.subscription.SubscriptionPermissions;
import com.sp3.foundry.platform.usage.UsageDtos.Breakdown;
import com.sp3.foundry.platform.usage.UsageDtos.MyUsage;
import com.sp3.foundry.platform.usage.UsageDtos.Money;
import com.sp3.foundry.platform.usage.UsageDtos.Row;
import com.sp3.foundry.platform.usage.UsageDtos.Summary;
import com.sp3.foundry.platform.usage.UsageDtos.Totals;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Usage reports (FR-USG-002) from the daily totals: by day, user, assistant, model, kind (tenant side) and by tenant, model, day, kind
 * (platform side). Only counts, tokens and estimated costs are ever returned, never content. A tenant's reports are limited to its own
 * rows by the tenant in the verified token and by row-level security; a person without TENANT_USAGE_READ can only ask for their own
 * totals ({@link #mine}). Periods are whole UTC days, both ends included, at most 366 days (default: this month so far).
 */
@Service
public class UsageService {

    static final String NOTE = "Costs are estimates from the model prices the platform administrator entered, not invoices. Requests whose provider reported no "
            + "tokens or whose model has no price are counted in unreportedRequests and unknownCostRequests and are not in the sums.";
    private static final long MAX_DAYS = 366;

    private enum Dimension {
        DAY("d.day::text", "NULL::text", ""),
        USER("d.user_id::text", "CASE WHEN d.user_id = '00000000-0000-0000-0000-000000000000' THEN 'Background work' ELSE u.display_name END",
                "LEFT JOIN identity.users u ON u.user_id = d.user_id"),
        ASSISTANT("d.assistant_id::text", "CASE WHEN d.assistant_id = '00000000-0000-0000-0000-000000000000' THEN 'No assistant' ELSE a.name END",
                "LEFT JOIN assistant.assistants a ON a.assistant_id = d.assistant_id AND a.tenant_id = d.tenant_id"),
        MODEL("CASE WHEN d.model_code = '' THEN '' ELSE d.provider_code || '/' || d.model_code END",
                "CASE WHEN d.model_code = '' THEN 'No model (refused)' ELSE d.provider_code || '/' || d.model_code END", ""),
        KIND("d.kind", "NULL::text", ""),
        TENANT("d.tenant_id::text", "t.name", "LEFT JOIN platform.tenants t ON t.tenant_id = d.tenant_id");

        final String key;
        final String label;
        final String join;

        Dimension(String key, String label, String join) {
            this.key = key;
            this.label = label;
            this.join = join;
        }
    }

    private final JdbcClient jdbc;
    private final PlatformGuard guard;
    private final RlsContext rls;
    private final Clock clock;
    private final TransactionTemplate tx;

    UsageService(JdbcClient jdbc, PlatformGuard guard, RlsContext rls, Clock clock, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.rls = rls;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ---- tenant side ---------------------------------------------------------------------------------------------

    public Summary summary(UUID caller, UUID tenant, LocalDate from, LocalDate to) {
        LocalDate[] range = period(from, to);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return new Summary(range[0], range[1], totals(tenant, null, range[0], range[1]), NOTE);
        });
    }

    public Breakdown breakdown(UUID caller, UUID tenant, String by, LocalDate from, LocalDate to) {
        Dimension dimension = dimension(by, Dimension.DAY, Dimension.USER, Dimension.ASSISTANT, Dimension.MODEL, Dimension.KIND);
        LocalDate[] range = period(from, to);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return new Breakdown(dimension.name().toLowerCase(Locale.ROOT), range[0], range[1], rows(dimension, tenant, null, range[0], range[1]), NOTE);
        });
    }

    /** The caller's own totals. Needs no permission: it never shows anyone else's activity (decision U-09). */
    public MyUsage mine(UUID caller, UUID tenant, LocalDate from, LocalDate to) {
        LocalDate[] range = period(from, to);
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            return new MyUsage(range[0], range[1], totals(tenant, caller, range[0], range[1]));
        });
    }

    // ---- platform side -------------------------------------------------------------------------------------------

    public Summary platformSummary(UUID caller, UUID tenantFilter, LocalDate from, LocalDate to) {
        LocalDate[] range = period(from, to);
        return tx.execute(s -> {
            platform(caller);
            return new Summary(range[0], range[1], totals(tenantFilter, null, range[0], range[1]), NOTE);
        });
    }

    public Breakdown platformBreakdown(UUID caller, UUID tenantFilter, String by, LocalDate from, LocalDate to) {
        Dimension dimension = dimension(by, Dimension.TENANT, Dimension.MODEL, Dimension.DAY, Dimension.KIND);
        LocalDate[] range = period(from, to);
        return tx.execute(s -> {
            platform(caller);
            return new Breakdown(dimension.name().toLowerCase(Locale.ROOT), range[0], range[1], rows(dimension, tenantFilter, null, range[0], range[1]), NOTE);
        });
    }

    private void platform(UUID caller) {
        guard.require(caller, SubscriptionPermissions.PLATFORM_USAGE_READ);
        rls.apply(null, caller, true);
    }

    // ---- queries -------------------------------------------------------------------------------------------------

    private static final String SUMS = "coalesce(sum(requests), 0) AS requests, coalesce(sum(failures), 0) AS failures, coalesce(sum(rejections), 0) AS rejections, "
            + "coalesce(sum(input_tokens), 0) AS in_tokens, coalesce(sum(output_tokens), 0) AS out_tokens, "
            + "coalesce(sum(unreported_requests), 0) AS unreported, coalesce(sum(unknown_cost_requests), 0) AS unknown, coalesce(sum(estimated_cost), 0) AS cost";

    private record Part(String key, String label, String currency, long requests, long failures, long rejections, long in, long out,
                        long unreported, long unknown, BigDecimal cost) {}

    private Totals totals(UUID tenant, UUID user, LocalDate from, LocalDate to) {
        List<Part> parts = jdbc.sql("SELECT cost_currency, " + SUMS + " FROM usage.usage_daily d WHERE (CAST(:tenant AS uuid) IS NULL OR d.tenant_id = CAST(:tenant AS uuid)) "
                        + "AND (CAST(:user AS uuid) IS NULL OR d.user_id = CAST(:user AS uuid)) AND d.day BETWEEN :from AND :to GROUP BY cost_currency")
                .param("tenant", tenant).param("user", user).param("from", from).param("to", to)
                .query((rs, n) -> new Part("", null, rs.getString("cost_currency"), rs.getLong("requests"), rs.getLong("failures"), rs.getLong("rejections"),
                        rs.getLong("in_tokens"), rs.getLong("out_tokens"), rs.getLong("unreported"), rs.getLong("unknown"), rs.getBigDecimal("cost")))
                .list();
        return fold(parts);
    }

    private List<Row> rows(Dimension dimension, UUID tenant, UUID user, LocalDate from, LocalDate to) {
        List<Part> parts = jdbc.sql("SELECT k, l, cost_currency, " + SUMS + " FROM (SELECT " + dimension.key + " AS k, " + dimension.label + " AS l, d.* "
                        + "FROM usage.usage_daily d " + dimension.join + " WHERE (CAST(:tenant AS uuid) IS NULL OR d.tenant_id = CAST(:tenant AS uuid)) "
                        + "AND (CAST(:user AS uuid) IS NULL OR d.user_id = CAST(:user AS uuid)) AND d.day BETWEEN :from AND :to) x "
                        + "GROUP BY k, l, cost_currency")
                .param("tenant", tenant).param("user", user).param("from", from).param("to", to)
                .query((rs, n) -> new Part(rs.getString("k"), rs.getString("l"), rs.getString("cost_currency"), rs.getLong("requests"), rs.getLong("failures"),
                        rs.getLong("rejections"), rs.getLong("in_tokens"), rs.getLong("out_tokens"), rs.getLong("unreported"), rs.getLong("unknown"),
                        rs.getBigDecimal("cost")))
                .list();
        Map<String, List<Part>> byKey = new LinkedHashMap<>();
        for (Part p : parts) {
            byKey.computeIfAbsent(p.key(), k -> new ArrayList<>()).add(p);
        }
        List<Row> rows = new ArrayList<>();
        byKey.forEach((key, list) -> rows.add(new Row(key, list.get(0).label(), fold(list))));
        Comparator<Row> order = dimension == Dimension.DAY ? Comparator.comparing(Row::key)
                : Comparator.<Row>comparingLong(r -> -r.totals().requests()).thenComparing(Row::key);
        rows.sort(order);
        return rows;
    }

    /** Adds the parts up. Each daily row has exactly one currency, so counts over the parts never count a request twice. */
    private static Totals fold(List<Part> parts) {
        long requests = 0, failures = 0, rejections = 0, in = 0, out = 0, unreported = 0, unknown = 0;
        Map<String, BigDecimal> money = new LinkedHashMap<>();
        for (Part p : parts) {
            requests += p.requests();
            failures += p.failures();
            rejections += p.rejections();
            in += p.in();
            out += p.out();
            unreported += p.unreported();
            unknown += p.unknown();
            if (p.currency() != null && !p.currency().isBlank()) {
                money.merge(p.currency(), p.cost(), BigDecimal::add);
            }
        }
        List<Money> costs = money.entrySet().stream().map(e -> new Money(e.getKey(), e.getValue().stripTrailingZeros().scale() < 2
                ? e.getValue().setScale(2) : e.getValue().stripTrailingZeros())).toList();
        return new Totals(requests, failures, rejections, in, out, unreported, unknown, costs);
    }

    // ---- inputs --------------------------------------------------------------------------------------------------

    private static Dimension dimension(String by, Dimension fallback, Dimension... allowed) {
        if (by == null || by.isBlank()) {
            return fallback;
        }
        List<Dimension> choices = new ArrayList<>();
        choices.add(fallback);
        for (Dimension d : allowed) {
            if (d != fallback) {
                choices.add(d);
            }
        }
        for (Dimension d : choices) {
            if (d.name().equalsIgnoreCase(by.strip())) {
                return d;
            }
        }
        List<String> names = new ArrayList<>();
        for (Dimension d : choices) {
            names.add(d.name().toLowerCase(Locale.ROOT));
        }
        throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.",
                List.of(new FieldIssue("by", "Choose one of: " + String.join(", ", names) + ".")));
    }

    private LocalDate[] period(LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        LocalDate end = to == null ? today : to;
        LocalDate start = from == null ? end.withDayOfMonth(1) : from;
        if (start.isAfter(end)) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", List.of(new FieldIssue("from", "From must not be after to.")));
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_DAYS) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.",
                    List.of(new FieldIssue("from", "A report can cover at most " + MAX_DAYS + " days.")));
        }
        return new LocalDate[] {start, end};
    }
}
