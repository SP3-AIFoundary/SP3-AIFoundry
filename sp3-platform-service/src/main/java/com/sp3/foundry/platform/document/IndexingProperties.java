package com.sp3.foundry.platform.document;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the embedding and indexing worker (EPIC-06). All optional.
 *
 * @param enabled       whether this instance indexes documents
 * @param pollMillis    pause between polls
 * @param batchSize     chunks sent to the provider in one call (default 32, F-07)
 * @param maxAttempts   tries per version before it is closed as failed
 * @param leaseSeconds  how long a worker owns a version; extended after every batch
 * @param backoffSeconds delay before the second attempt; doubles for every further attempt
 */
@ConfigurationProperties(prefix = "sp3.indexing")
public record IndexingProperties(Boolean enabled, Long pollMillis, Integer batchSize, Integer maxAttempts, Integer leaseSeconds,
                                 Integer backoffSeconds) {

    public IndexingProperties {
        enabled = enabled == null || enabled;
        pollMillis = pollMillis == null ? 5000L : pollMillis;
        batchSize = batchSize == null ? 32 : batchSize;
        maxAttempts = maxAttempts == null ? 3 : maxAttempts;
        leaseSeconds = leaseSeconds == null ? 300 : leaseSeconds;
        backoffSeconds = backoffSeconds == null ? 30 : backoffSeconds;
        if (batchSize < 1 || batchSize > 256) {
            throw new IllegalArgumentException("sp3.indexing.batch-size must be between 1 and 256");
        }
        if (maxAttempts < 1 || maxAttempts > 20) {
            throw new IllegalArgumentException("sp3.indexing.max-attempts must be between 1 and 20");
        }
        if (leaseSeconds < 10 || leaseSeconds > 3600) {
            throw new IllegalArgumentException("sp3.indexing.lease-seconds must be between 10 and 3600");
        }
        if (backoffSeconds < 1 || backoffSeconds > 3600) {
            throw new IllegalArgumentException("sp3.indexing.backoff-seconds must be between 1 and 3600");
        }
        if (pollMillis < 100) {
            throw new IllegalArgumentException("sp3.indexing.poll-millis must be at least 100");
        }
    }
}
