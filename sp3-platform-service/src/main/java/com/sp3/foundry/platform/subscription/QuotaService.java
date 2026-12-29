package com.sp3.foundry.platform.subscription;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.common.web.TraceContext;
import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.subscription.SubscriptionDtos.Period;
import com.sp3.foundry.platform.usage.UsageEvent;
import com.sp3.foundry.platform.usage.UsageKind;
import com.sp3.foundry.platform.usage.UsageRecorder;
import com.sp3.foundry.platform.usage.UsageRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Enforces what the plan allows (FR-USG-003, FR-DOC-002). Two kinds of check:
 *
 * <ul>
 *   <li><b>Resource limits</b> (users, knowledge bases, assistants, documents, stored bytes): {@link #requireWithin} runs inside the
 *       transaction that makes the change, after taking a per-tenant lock, so two simultaneous requests cannot both pass a
 *       "check then act". They are hard blocks (decision U-05).</li>
 *   <li><b>Model requests</b>: {@link #admit} is called before a question or an embedding request. It refuses when the subscription is
 *       suspended (U-10), when the monthly token allowance is used up and the plan's overage_policy is not ALLOW (U-05, U-07), or
 *       when the user's requests in this minute exceed the plan's rate limit (U-08). A refusal is recorded as a REJECTED usage
 *       record, in the same transaction as the decision, and then reported to the caller.</li>
 * </ul>
 *
 * <p>The tenant always comes from the verified token or from a server-side lookup, never from request data. Messages name the limit
 * and its number, never anything about other tenants.
 */
@Service
public class QuotaService {

    private final SubscriptionService subscriptions;
    private final UsageRepository usage;
    private final UsageRecorder recorder;
    private final RlsContext rls;
    private final Clock clock;
    private final TransactionTemplate tx;

    QuotaService(SubscriptionService subscriptions, UsageRepository usage, UsageRecorder recorder, RlsContext rls, Clock clock,
                 PlatformTransactionManager transactionManager) {
        this.subscriptions = subscriptions;
        this.usage = usage;
        this.recorder = recorder;
        this.rls = rls;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // ---- resource limits -----------------------------------------------------------------------------------------

    /**
     * Refuses (409 with the given code) when {@code current + adding} would pass the tenant's limit for {@code key}. Call inside the
     * transaction of the change, after the tenant context is applied. No limit means no check. A null message gives a standard one.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireWithin(UUID tenant, LimitKey key, long current, long adding, String code, String message) {
        usage.lockTenantQuota(tenant);
        Long limit = subscriptions.limit(subscriptions.effective(tenant), key);
        if (limit != null && current + adding > limit) {
            String text = message != null ? message
                    : "The limit of " + limit + " " + key.what() + " for this tenant is reached. Ask for a larger plan or remove some first.";
            throw ApiException.conflict(code, text, List.of(new FieldIssue("limit", key.json())));
        }
    }

    /** A new user (invited or active) needs a free seat. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireUserSeat(UUID tenant) {
        usage.lockTenantQuota(tenant);
        Long limit = subscriptions.limit(subscriptions.effective(tenant), LimitKey.MAX_USERS);
        if (limit != null && subscriptions.countUsers(tenant) + 1 > limit) {
            throw ApiException.conflict("USER_LIMIT_REACHED",
                    "Your plan allows " + limit + " users and they are all taken. Deactivate a user or ask for a larger plan.",
                    List.of(new FieldIssue("limit", LimitKey.MAX_USERS.json())));
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void requireKnowledgeBaseSlot(UUID tenant) {
        usage.lockTenantQuota(tenant);
        Long limit = subscriptions.limit(subscriptions.effective(tenant), LimitKey.MAX_KNOWLEDGE_BASES);
        if (limit != null && subscriptions.countKnowledgeBases(tenant) + 1 > limit) {
            throw ApiException.conflict("KB_LIMIT_REACHED",
                    "Your plan allows " + limit + " knowledge bases and they are all in use. Archive one or ask for a larger plan.",
                    List.of(new FieldIssue("limit", LimitKey.MAX_KNOWLEDGE_BASES.json())));
        }
    }

    /** A suspended subscription pauses uploads and model use; reading and deleting stay allowed (decision U-10). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireNotSuspended(UUID tenant) {
        if (subscriptions.effective(tenant).suspended()) {
            throw suspended();
        }
    }

    // ---- model requests ------------------------------------------------------------------------------------------

    private record Rejection(String code, ApiException exception) {}

    /** Before a question or an embedding request made by a signed-in person. Throws ApiException when the request is not admitted. */
    public void admit(UUID tenant, UUID user, UUID assistantId, UsageKind kind) {
        Rejection rejection = tx.execute(s -> {
            rls.apply(tenant, user, false);
            return decide(tenant, user, assistantId, kind);
        });
        if (rejection != null) {
            throw rejection.exception();
        }
    }

    /** Before background embedding work (no person involved). Returns the refusal code, or empty when the work may go on. */
    public Optional<String> admitBackground(UUID tenant, UsageKind kind) {
        Rejection rejection = tx.execute(s -> {
            rls.apply(tenant, null, false);
            return decide(tenant, null, null, kind);
        });
        return rejection == null ? Optional.empty() : Optional.of(rejection.code());
    }

    private Rejection decide(UUID tenant, UUID user, UUID assistantId, UsageKind kind) {
        usage.lockTenantQuota(tenant);
        EffectiveLimits limits = subscriptions.effective(tenant);
        Rejection rejection = check(tenant, user, kind, limits);
        if (rejection != null) {
            recorder.recordInCurrentTransaction(UsageEvent.rejection(tenant, user, assistantId, kind, rejection.code(), TraceContext.current()));
        }
        return rejection;
    }

    private Rejection check(UUID tenant, UUID user, UsageKind kind, EffectiveLimits limits) {
        if (limits.suspended()) {
            return new Rejection("SUBSCRIPTION_SUSPENDED", suspended());
        }
        if (!limits.overageAllowed()) {
            Period period = subscriptions.currentPeriod();
            if (kind == UsageKind.CHAT) {
                Rejection r = tokenCheck(tenant, limits, LimitKey.MONTHLY_INPUT_TOKENS, period, false, false);
                if (r == null) {
                    r = tokenCheck(tenant, limits, LimitKey.MONTHLY_OUTPUT_TOKENS, period, false, true);
                }
                if (r == null) {
                    // a question is embedded before it is answered, so the embedding allowance applies to it too
                    r = tokenCheck(tenant, limits, LimitKey.MONTHLY_EMBEDDING_TOKENS, period, true, false);
                }
                if (r != null) {
                    return r;
                }
            } else if (kind.isEmbedding()) {
                Rejection r = tokenCheck(tenant, limits, LimitKey.MONTHLY_EMBEDDING_TOKENS, period, true, false);
                if (r != null) {
                    return r;
                }
            }
        }
        if (user != null && (kind == UsageKind.CHAT || kind == UsageKind.EMBEDDING_QUERY)) {
            Long rpm = subscriptions.limit(limits, LimitKey.REQUESTS_PER_MINUTE_PER_USER);
            if (rpm != null) {
                Instant now = clock.instant();
                Instant window = now.truncatedTo(ChronoUnit.MINUTES);
                if (usage.bumpRate(tenant, user, window) > rpm) {
                    int wait = (int) Math.max(1, window.plusSeconds(60).getEpochSecond() - now.getEpochSecond());
                    return new Rejection("RATE_LIMIT_EXCEEDED", ApiException.tooManyRequests("RATE_LIMIT_EXCEEDED",
                            "You have made too many requests this minute (the limit is " + rpm + "). Try again shortly.", wait));
                }
            }
        }
        return null;
    }

    private Rejection tokenCheck(UUID tenant, EffectiveLimits limits, LimitKey key, Period period, boolean embeddings, boolean output) {
        Long limit = subscriptions.limit(limits, key);
        if (limit == null) {
            return null;
        }
        long used = usage.tokens(tenant, period.from(), period.toExclusive(), embeddings, output);
        if (used >= limit) {
            return new Rejection("QUOTA_EXCEEDED", ApiException.conflict("QUOTA_EXCEEDED",
                    "The monthly allowance of " + limit + " " + key.what() + " is used up. It starts again next month, or ask for a larger plan.",
                    List.of(new FieldIssue("limit", key.json()))));
        }
        return null;
    }

    private static ApiException suspended() {
        return ApiException.forbidden("SUBSCRIPTION_SUSPENDED",
                "Your subscription is suspended: uploads and questions are paused. Contact your administrator.");
    }
}
