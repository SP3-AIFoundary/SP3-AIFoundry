package com.sp3.foundry.platform.document;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Document upload and ingestion settings (EPIC-05, decisions E-01..E-06, E-11). Every value has a safe default, so no
 * property has to be set except {@code localStorageDir} on a developer machine.
 *
 * @param maxFileBytes          largest accepted upload (default 25 MB, E-02); enforced by the multipart layer and again while streaming
 * @param maxDocumentsPerTenant platform-wide document limit per tenant (default 1000, E-06; real quotas come with EPIC-10)
 * @param maxBytesPerTenant     platform-wide stored bytes per tenant (default 5 GB, E-06)
 * @param localStorageDir       folder of the local-disk storage adapter; only allowed with the 'local' profile (E-01). Empty means no storage is configured and uploads are refused with 503
 * @param workerEnabled         whether this instance processes ingestion jobs
 * @param workerPollMillis      pause between polls of the job queue
 * @param leaseSeconds          how long a worker owns a job before another may take it over
 * @param retryBackoffSeconds   delay before the second attempt; doubles for every further attempt
 * @param chunkSize             target size of a chunk in characters (E-11)
 * @param chunkOverlap          characters repeated at the start of the next chunk of the same page or section (E-11)
 * @param maxExtractedChars     upper bound for the text of one version (protects against decompression bombs)
 * @param maxPdfPages           upper bound for the pages of one PDF
 */
@ConfigurationProperties(prefix = "sp3.documents")
public record DocumentProperties(
        Long maxFileBytes,
        Integer maxDocumentsPerTenant,
        Long maxBytesPerTenant,
        String localStorageDir,
        Boolean workerEnabled,
        Long workerPollMillis,
        Integer leaseSeconds,
        Integer retryBackoffSeconds,
        Integer chunkSize,
        Integer chunkOverlap,
        Integer maxExtractedChars,
        Integer maxPdfPages) {

    public DocumentProperties {
        maxFileBytes = maxFileBytes == null ? 25L * 1024 * 1024 : maxFileBytes;
        maxDocumentsPerTenant = maxDocumentsPerTenant == null ? 1000 : maxDocumentsPerTenant;
        maxBytesPerTenant = maxBytesPerTenant == null ? 5L * 1024 * 1024 * 1024 : maxBytesPerTenant;
        localStorageDir = localStorageDir == null ? "" : localStorageDir.strip();
        workerEnabled = workerEnabled == null || workerEnabled;
        workerPollMillis = workerPollMillis == null ? 5000L : workerPollMillis;
        leaseSeconds = leaseSeconds == null ? 300 : leaseSeconds;
        retryBackoffSeconds = retryBackoffSeconds == null ? 30 : retryBackoffSeconds;
        chunkSize = chunkSize == null ? 1000 : chunkSize;
        chunkOverlap = chunkOverlap == null ? 150 : chunkOverlap;
        maxExtractedChars = maxExtractedChars == null ? 5_000_000 : maxExtractedChars;
        maxPdfPages = maxPdfPages == null ? 2000 : maxPdfPages;
        if (maxFileBytes < 1 || maxFileBytes > 100L * 1024 * 1024) {
            throw new IllegalArgumentException("sp3.documents.max-file-bytes must be between 1 and 104857600 (the database limit)");
        }
        if (chunkSize < 200 || chunkSize > 10_000) {
            throw new IllegalArgumentException("sp3.documents.chunk-size must be between 200 and 10000");
        }
        if (chunkOverlap < 0 || chunkOverlap > chunkSize / 2) {
            throw new IllegalArgumentException("sp3.documents.chunk-overlap must be between 0 and half the chunk size");
        }
        if (leaseSeconds < 10 || leaseSeconds > 3600) {
            throw new IllegalArgumentException("sp3.documents.lease-seconds must be between 10 and 3600");
        }
        if (maxDocumentsPerTenant < 1 || maxBytesPerTenant < 1 || maxExtractedChars < 1000 || maxPdfPages < 1
                || workerPollMillis < 100 || retryBackoffSeconds < 1) {
            throw new IllegalArgumentException("sp3.documents contains a value that is out of range");
        }
    }
}
