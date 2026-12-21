package com.sp3.foundry.platform.document;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Exact (not approximate) nearest-chunk search over the vectors (EPIC-06, F-06, F-10). INTERNAL: no endpoint uses it yet;
 * EPIC-07 builds permission-aware retrieval on top. The filters are part of the query, not applied afterwards (FR-RAG-004):
 * the tenant, the listed knowledge bases (ACTIVE only), documents that are ACTIVE, and only the document's current version.
 * Document-level user permissions (document_acl) arrive with EPIC-07.
 *
 * <p>Must run inside a transaction on which RlsContext.apply was called for the tenant.
 */
@Repository
public class ChunkSearchRepository {

    public record ScoredChunk(UUID chunkId, UUID documentId, UUID versionId, UUID knowledgeBaseId, int chunkNumber,
                              Integer pageNumber, String sectionPath, String content, double cosineDistance) {}

    private final JdbcClient jdbc;

    ChunkSearchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param queryVector must have the platform's vector size (1024)
     * @return up to {@code limit} chunks, nearest first (cosine distance: 0 identical, 2 opposite)
     */
    public List<ScoredChunk> nearest(UUID tenant, Collection<UUID> knowledgeBaseIds, float[] queryVector, int limit) {
        if (knowledgeBaseIds == null || knowledgeBaseIds.isEmpty() || limit < 1 || limit > 200) {
            throw new IllegalArgumentException("A knowledge base list and a limit of 1..200 are required");
        }
        if (queryVector == null || queryVector.length != com.sp3.foundry.platform.aimodel.EmbeddingModels.SUPPORTED_DIMENSIONS) {
            throw new IllegalArgumentException("The query vector must have " + com.sp3.foundry.platform.aimodel.EmbeddingModels.SUPPORTED_DIMENSIONS + " values");
        }
        return jdbc.sql("SELECT c.chunk_id, c.document_id, c.version_id, kd.kb_id, c.chunk_number, c.page_number, c.section_path, c.content, "
                        + "(e.embedding <=> CAST(:query AS public.vector)) AS distance "
                        + "FROM knowledge.chunk_embeddings e "
                        + "JOIN knowledge.document_chunks c ON c.tenant_id = e.tenant_id AND c.chunk_id = e.chunk_id "
                        + "JOIN knowledge.documents d ON d.tenant_id = e.tenant_id AND d.document_id = e.document_id "
                        + "AND d.current_version_id = e.version_id AND d.status = 'ACTIVE' "
                        + "JOIN knowledge.kb_documents kd ON kd.tenant_id = e.tenant_id AND kd.document_id = e.document_id "
                        + "JOIN knowledge.knowledge_bases b ON b.tenant_id = kd.tenant_id AND b.kb_id = kd.kb_id AND b.status = 'ACTIVE' "
                        + "WHERE e.tenant_id = :tenant AND kd.kb_id IN (:kbs) "
                        + "ORDER BY e.embedding <=> CAST(:query AS public.vector), c.chunk_id LIMIT :limit")
                .param("query", VectorText.of(queryVector)).param("tenant", tenant).param("kbs", knowledgeBaseIds).param("limit", limit)
                .query((rs, n) -> new ScoredChunk(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getInt(5), rs.getObject(6, Integer.class), rs.getString(7), rs.getString(8),
                        rs.getDouble(9)))
                .list();
    }
}
