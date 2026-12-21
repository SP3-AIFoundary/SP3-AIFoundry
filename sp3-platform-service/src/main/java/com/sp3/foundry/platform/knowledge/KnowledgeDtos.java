package com.sp3.foundry.platform.knowledge;

import java.time.Instant;
import java.util.UUID;

/** Request and response bodies of the knowledge-base API. */
public final class KnowledgeDtos {

    private KnowledgeDtos() {}

    /** @param description optional; empty or blank means none */
    public record CreateKnowledgeBaseRequest(String name, String description) {}

    /** Omitted (null) fields stay unchanged. An empty description clears it. */
    public record UpdateKnowledgeBaseRequest(String name, String description) {}

    /** {@code version} is also sent as the ETag and must come back as If-Match on every change. */
    public record KnowledgeBaseResponse(UUID knowledgeBaseId, String name, String description, String status,
                                        Instant createdAt, Instant updatedAt, Instant archivedAt, long version) {}

    /** Body of PUT /knowledge-bases/{id}/embedding-model: a model from GET /api/v1/models?purpose=EMBEDDING. */
    public record SetEmbeddingModelRequest(UUID modelId) {}

    /** Body of POST /knowledge-bases/{id}/reindex. {@code modelId} is optional: omitted keeps the current model. */
    public record ReindexRequest(UUID modelId) {}

    public record EmbeddingModelInfo(UUID modelId, String displayName, String providerCode, int dimensions) {}

    /**
     * The embedding model of a knowledge base and how far indexing is (current versions of active documents only).
     * {@code modelUnavailable} is true when the chosen model or its provider was disabled since: indexing then fails with
     * EMBEDDING_NOT_CONFIGURED until it is enabled again. {@code version} is the knowledge base version (also the ETag).
     */
    public record EmbeddingStatusResponse(EmbeddingModelInfo embeddingModel, boolean modelChosen, boolean modelUnavailable,
                                          long documentsIndexed, long documentsWaiting, long documentsProcessing,
                                          long documentsFailed, long version) {}
}
