package com.sp3.foundry.platform.document;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Polls the job queue (decision E-04). Several instances may run side by side: the database hands every job to exactly one
 * of them. It stays idle when no storage is configured or {@code sp3.documents.worker-enabled=false}.
 */
@Component
class IngestionWorker {

    private static final int MAX_JOBS_PER_POLL = 20;
    private static final Logger log = LoggerFactory.getLogger(IngestionWorker.class);

    private final IngestionProcessor processor;
    private final DocumentStorage storage;
    private final DocumentProperties properties;

    IngestionWorker(IngestionProcessor processor, DocumentStorage storage, DocumentProperties properties) {
        this.processor = processor;
        this.storage = storage;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${sp3.documents.worker-poll-millis:5000}", initialDelayString = "${sp3.documents.worker-poll-millis:5000}")
    void poll() {
        if (!properties.workerEnabled() || !storage.available()) {
            return;
        }
        try {
            for (int i = 0; i < MAX_JOBS_PER_POLL && processor.runOnce(); i++) {
                // keep going while jobs are due
            }
        } catch (RuntimeException e) {
            log.error("Polling the ingestion queue failed", e);
        }
    }
}
