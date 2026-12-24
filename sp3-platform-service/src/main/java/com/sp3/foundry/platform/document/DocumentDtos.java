package com.sp3.foundry.platform.document;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API shapes of the document endpoints. They never contain the storage key, a path or any file content. */
public final class DocumentDtos {

    private DocumentDtos() {}

    public record VersionResponse(UUID versionId, int versionNumber, String originalFileName, String mimeType, long sizeBytes,
                                  String checksumSha256, String scanStatus, String processingStatus, String errorCode,
                                  Integer pageCount, Integer chunkCount, Instant createdAt) {}

    public record DocumentResponse(UUID documentId, UUID knowledgeBaseId, String fileName, String status, String accessMode,
                                   VersionResponse currentVersion, Instant createdAt, Instant updatedAt, Instant archivedAt,
                                   long version) {}

    public record JobResponse(UUID jobId, int versionNumber, String status, int attemptCount, int maxAttempts, String errorCode,
                              Instant createdAt, Instant finishedAt) {}

    public record DocumentDetailResponse(DocumentResponse document, List<VersionResponse> versions, List<JobResponse> ingestionHistory) {}
}
