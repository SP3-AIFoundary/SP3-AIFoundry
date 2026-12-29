package com.sp3.foundry.platform.subscription;

import com.sp3.foundry.platform.assistant.AssistantProperties;
import com.sp3.foundry.platform.document.DocumentProperties;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.LimitMeter;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.Period;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.PlanInfo;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.SubscriptionView;
import com.sp3.foundry.platform.subscription.SubscriptionRepository.PlanRow;
import com.sp3.foundry.platform.subscription.SubscriptionRepository.SubRow;
import com.sp3.foundry.platform.usage.UsageRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Which limits apply to a tenant and how much of them it uses (FR-SUB-002). The limits are the plan's with the tenant's overrides on
 * top; a tenant with no current subscription is treated as being on the DEFAULT plan (U-03). Three limits also have a platform-wide
 * ceiling in the configuration ({@code sp3.documents.*}, {@code sp3.assistants.max-per-tenant}), an operator safety net that a plan
 * can only lower: the smaller of the two applies.
 */
@Service
public class SubscriptionService {

    private final SubscriptionRepository repository;
    private final UsageRepository usage;
    private final DocumentProperties documents;
    private final AssistantProperties assistants;
    private final RlsContext rls;
    private final Clock clock;
    private final TransactionTemplate tx;

    SubscriptionService(SubscriptionRepository repository, UsageRepository usage, DocumentProperties documents,
                        AssistantProperties assistants, RlsContext rls, Clock clock, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.usage = usage;
        this.documents = documents;
        this.assistants = assistants;
        this.rls = rls;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** The limits in force for the tenant. Call inside a transaction in which the tenant context is applied. */
    @Transactional(propagation = Propagation.MANDATORY)
    public EffectiveLimits effective(UUID tenant) {
        Optional<SubRow> sub = repository.currentSubscription(tenant);
        if (sub.isPresent()) {
            SubRow s = sub.get();
            return build(s.planCode(), s.planName(), s.status(), false, LimitRules.parse(s.planLimitsJson()), LimitRules.parse(s.overridesJson()),
                    s, s.version());
        }
        Optional<PlanRow> fallback = repository.defaultPlan();
        Map<String, Object> plan = fallback.map(p -> LimitRules.parse(p.limitsJson())).orElseGet(LinkedHashMap::new);
        return build("DEFAULT", fallback.map(PlanRow::name).orElse("Default"), "ACTIVE", true, plan, Map.of(), null, null);
    }

    private static EffectiveLimits build(String code, String name, String status, boolean fallback, Map<String, Object> plan,
                                         Map<String, Object> overrides, SubRow sub, Long version) {
        Map<String, Object> all = LimitRules.combine(plan, overrides);
        Map<String, Boolean> overridden = new LinkedHashMap<>();
        for (String key : overrides.keySet()) {
            overridden.put(key, true);
        }
        return new EffectiveLimits(code, name, status, fallback, LimitRules.numbers(all), overridden, LimitRules.overageAllowed(all),
                sub == null ? null : sub.startAt(), sub == null ? null : sub.endAt(), version);
    }

    /** The number that applies to the tenant for this key (the smaller of the plan's and the platform ceiling), or null for no limit. */
    public Long limit(EffectiveLimits limits, LimitKey key) {
        Long planned = limits.limit(key).isPresent() ? limits.limit(key).getAsLong() : null;
        Long ceiling = switch (key) {
            case MAX_DOCUMENTS -> Long.valueOf(documents.maxDocumentsPerTenant());
            case MAX_STORAGE_BYTES -> documents.maxBytesPerTenant();
            case MAX_ASSISTANTS -> Long.valueOf(assistants.maxPerTenant());
            default -> null;
        };
        if (planned == null) {
            return ceiling;
        }
        return ceiling == null ? planned : Math.min(planned, ceiling);
    }

    /** First day of the current month (UTC) and of the next one (decision U-04). */
    public Period currentPeriod() {
        LocalDate first = LocalDate.now(clock.withZone(ZoneOffset.UTC)).withDayOfMonth(1);
        return new Period(first, first.plusMonths(1));
    }

    // ---- the tenant's own view -----------------------------------------------------------------------------------

    public SubscriptionView view(UUID caller, UUID tenant) {
        return tx.execute(s -> {
            rls.apply(tenant, caller, false);
            EffectiveLimits limits = effective(tenant);
            Period period = currentPeriod();
            List<LimitMeter> meters = new ArrayList<>();
            for (LimitKey key : LimitKey.values()) {
                Long limit = limit(limits, key);
                Long used = used(tenant, key, period);
                meters.add(new LimitMeter(key.json(), label(key), limit, limits.isOverridden(key), used,
                        used == null ? null : LimitRules.percent(used, limit), used == null || limit == null ? "NONE" : LimitRules.level(used, limit)));
            }
            String note = "Token counts are the ones the model providers reported; requests whose provider reported none are not included.";
            return new SubscriptionView(new PlanInfo(limits.planCode(), limits.planName()), limits.status(), limits.fallback(), limits.startAt(),
                    limits.endAt(), limits.overageAllowed() ? "ALLOW" : "BLOCK", period, meters, note);
        });
    }

    /** Current use of one limit; null for a rate limit, which has no running total. Needs the tenant context. */
    Long used(UUID tenant, LimitKey key, Period period) {
        return switch (key) {
            case MAX_USERS -> repository.countUsers(tenant);
            case MAX_KNOWLEDGE_BASES -> repository.countKnowledgeBases(tenant);
            case MAX_ASSISTANTS -> repository.countAssistants(tenant);
            case MAX_DOCUMENTS -> repository.countDocuments(tenant);
            case MAX_STORAGE_BYTES -> repository.storedBytes(tenant);
            case MONTHLY_INPUT_TOKENS -> usage.tokens(tenant, period.from(), period.toExclusive(), false, false);
            case MONTHLY_OUTPUT_TOKENS -> usage.tokens(tenant, period.from(), period.toExclusive(), false, true);
            case MONTHLY_EMBEDDING_TOKENS -> usage.tokens(tenant, period.from(), period.toExclusive(), true, false);
            case REQUESTS_PER_MINUTE_PER_USER -> null;
        };
    }

    static String label(LimitKey key) {
        return switch (key) {
            case MAX_USERS -> "Users";
            case MAX_KNOWLEDGE_BASES -> "Knowledge bases";
            case MAX_ASSISTANTS -> "Assistants";
            case MAX_DOCUMENTS -> "Documents";
            case MAX_STORAGE_BYTES -> "Stored files (bytes)";
            case MONTHLY_INPUT_TOKENS -> "Input tokens this month";
            case MONTHLY_OUTPUT_TOKENS -> "Output tokens this month";
            case MONTHLY_EMBEDDING_TOKENS -> "Embedding tokens this month";
            case REQUESTS_PER_MINUTE_PER_USER -> "Requests a minute for each user";
        };
    }

    // ---- counters for quota checks (inside the caller's transaction) ---------------------------------------------

    @Transactional(propagation = Propagation.MANDATORY)
    public long countUsers(UUID tenant) {
        return repository.countUsers(tenant);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long countKnowledgeBases(UUID tenant) {
        return repository.countKnowledgeBases(tenant);
    }
}
