package com.sp3.foundry.platform.document;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Polls for READY versions that need embeddings (EPIC-06). Several instances may run side by side. Off with {@code sp3.indexing.enabled=false}. */
@Component
class IndexingWorker {

    private static final int MAX_PER_POLL = 20;
    private static final Logger log = LoggerFactory.getLogger(IndexingWorker.class);

    private final DocumentIndexer indexer;
    private final IndexingProperties properties;

    IndexingWorker(DocumentIndexer indexer, IndexingProperties properties) {
        this.indexer = indexer;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${sp3.indexing.poll-millis:5000}", initialDelayString = "${sp3.indexing.poll-millis:5000}")
    void poll() {
        if (!properties.enabled()) {
            return;
        }
        try {
            for (int i = 0; i < MAX_PER_POLL && indexer.runOnce(); i++) {
                // keep going while versions are due
            }
        } catch (RuntimeException e) {
            log.error("Polling for documents to index failed", e);
        }
    }
}
