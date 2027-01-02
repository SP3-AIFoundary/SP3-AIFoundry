package com.sp3.foundry.platform.governance;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the retention purge and housekeeping once a day. OFF unless {@code sp3.governance.retention-job.enabled=true}: even then it
 * deletes nothing for a tenant that has not set a retention period (all periods start empty).
 */
@Component
@ConditionalOnProperty(name = "sp3.governance.retention-job.enabled", havingValue = "true")
class RetentionJob {

    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);

    /** Key of the advisory lock that keeps two instances from purging at the same time. */
    static final long LOCK_KEY = 0x5350335F52455400L;

    private final RetentionService service;
    private final AdvisoryLock lock;

    RetentionJob(RetentionService service, AdvisoryLock lock) {
        this.service = service;
        this.lock = lock;
    }

    @Scheduled(cron = "${sp3.governance.retention-job.cron:0 30 2 * * *}")
    void run() {
        try {
            boolean ran = lock.tryRun(LOCK_KEY, () -> {
                RetentionService.Run run = service.runOnce();
                log.info("Retention run finished: tenants={} conversations={} usageRecords={} invitations={} refreshTokens={} files={}", run.tenants(),
                        run.conversations(), run.usageRecords(), run.invitations(), run.refreshTokens(), run.files());
            });
            if (!ran) {
                log.info("Retention run skipped: another instance is running it");
            }
        } catch (RuntimeException e) {
            log.error("Retention run failed: {}", e.getClass().getSimpleName());
        }
    }
}
