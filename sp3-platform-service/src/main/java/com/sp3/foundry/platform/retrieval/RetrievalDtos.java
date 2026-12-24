package com.sp3.foundry.platform.retrieval;

import java.util.List;
import java.util.UUID;

/** API shapes of retrieval (EPIC-07). Responses never contain vectors, storage keys or provider details. */
public final class RetrievalDtos {

    private RetrievalDtos() {}

    /**
     * @param knowledgeBaseIds the knowledge bases to search (1..10 by default); all must use the same embedding model
     * @param query            the question, up to 2000 characters by default
     * @param limit            how many chunks to return (default 8, at most 20)
     */
    public record SearchRequest(List<UUID> knowledgeBaseIds, String query, Integer limit) {}

    /** Where a chunk came from (FR-RAG-007). {@code pageNumber} and {@code sectionPath} are empty when the file has none. */
    public record Source(UUID documentId, String fileName, int versionNumber, Integer pageNumber, String sectionPath, UUID chunkId,
                         UUID knowledgeBaseId) {}

    /** {@code score} is the cosine similarity (1 identical, 0 unrelated). {@code text} is untrusted document content. */
    public record EvidenceChunk(int rank, double score, String text, Source source) {}

    /**
     * @param sufficient false when no chunk that the caller may read was found, or when the best score is below the configured
     *                   minimum: the caller should say that it has no evidence instead of answering
     */
    public record SearchResponse(List<EvidenceChunk> results, Double bestScore, boolean sufficient) {}
}
