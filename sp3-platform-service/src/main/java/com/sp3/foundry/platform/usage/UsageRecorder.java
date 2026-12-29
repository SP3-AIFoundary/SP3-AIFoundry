package com.sp3.foundry.platform.usage;

import com.sp3.foundry.platform.identity.data.RlsContext;
import com.sp3.foundry.platform.usage.CostEstimator.Cost;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Writes what each model request used (FR-MOD-005, FR-USG-001): one record and the daily total, in one transaction, with the cost
 * estimated from the catalogue price of that moment (decision U-11).
 *
 * <p>{@link #record} is called after a model call, when no transaction is open. It never throws: a usage record that cannot be
 * written is logged without any content and the answer the person already waited for is not lost (risk 5). Only ids, counts and
 * codes are ever written.
 */
@Component
public class UsageRecorder {

    private static final Logger log = LoggerFactory.getLogger(UsageRecorder.class);

    private final UsageRepository repository;
    private final RlsContext rls;
    private final Clock clock;
    private final TransactionTemplate tx;

    UsageRecorder(UsageRepository repository, RlsContext rls, Clock clock, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.rls = rls;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** Records in its own transaction. Never throws. */
    public void record(UsageEvent event) {
        try {
            tx.executeWithoutResult(s -> {
                rls.apply(event.tenantId(), event.userId(), false);
                write(event);
            });
        } catch (RuntimeException e) {
            // no event fields beyond the kind: nothing here may carry content
            log.error("A usage record of kind {} could not be written: {}", event.kind(), e.getClass().getSimpleName());
        }
    }

    /** Records inside the caller's transaction (used by quota admission, which records its rejection together with its decision). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordInCurrentTransaction(UsageEvent event) {
        write(event);
    }

    private void write(UsageEvent event) {
        Instant now = clock.instant();
        Cost cost = CostEstimator.estimate(event, repository.prices(event.providerCode(), event.modelCode()).orElse(null)).orElse(null);
        repository.insertRecord(event, cost, now);
        repository.addToDaily(event, cost, LocalDate.ofInstant(now, ZoneOffset.UTC));
    }
}
