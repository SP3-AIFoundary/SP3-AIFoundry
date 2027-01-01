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

    private final RetentionService service;

    RetentionJob(RetentionService service) {
        this.service = service;
    }

    @Scheduled(cron = "${sp3.governance.retention-job.cron:0 30 2 * * *}")
    void run() {
        try {
            RetentionService.Run run = service.runOnce();
            log.info("Retention run finished: tenants={} conversations={} usageRecords={} invitations={} refreshTokens={} files={}", run.tenants(),
                    run.conversations(), run.usageRecords(), run.invitations(), run.refreshTokens(), run.files());
        } catch (RuntimeException e) {
            log.error("Retention run failed: {}", e.getClass().getSimpleName());
        }
    }
}
