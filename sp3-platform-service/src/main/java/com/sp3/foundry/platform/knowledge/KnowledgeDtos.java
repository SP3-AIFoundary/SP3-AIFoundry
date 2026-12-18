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
}
