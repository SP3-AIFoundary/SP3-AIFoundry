package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.aimodel.EmbeddingModels;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Exact (not approximate) nearest-chunk search over the vectors (EPIC-06 F-06, EPIC-07). The filters are part of the query,
 * not applied afterwards (FR-RAG-004): the tenant, the listed knowledge bases (ACTIVE only), documents that are ACTIVE, only
 * the document's current version, and **the documents that the given user may read** (knowledge.readable_documents, V22).
 *
 * <p>There is deliberately no overload without a user: an unfiltered search must not be possible by mistake. A NULL user, or a
 * user who is not an ACTIVE member of the tenant, finds nothing.
 *
 * <p>Must run inside a transaction on which RlsContext.apply was called for the tenant.
 */
@Repository
public class ChunkSearchRepository {

    /** One hit. {@code cosineDistance}: 0 identical, 1 unrelated, 2 opposite. */
    public record ScoredChunk(UUID chunkId, UUID documentId, UUID versionId, UUID knowledgeBaseId, String fileName, int versionNumber,
                              int chunkNumber, Integer pageNumber, String sectionPath, String content, double cosineDistance) {

        /** Cosine similarity, 1 identical, 0 unrelated, -1 opposite. */
        public double similarity() {
            return 1.0 - cosineDistance;
        }
    }

    private final JdbcClient jdbc;

    ChunkSearchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param user        the user asking; only documents this user may read are searched
     * @param queryVector must have the platform's vector size (1024)
     * @param modelCode   when not null, only vectors made by this embedding model are compared (a re-index with another model
     *                    between embedding the question and searching therefore finds nothing instead of comparing unlike vectors)
     * @return up to {@code limit} chunks, nearest first
     */
    public List<ScoredChunk> nearest(UUID tenant, UUID user, Collection<UUID> knowledgeBaseIds, float[] queryVector, int limit,
                                     String modelCode) {
        if (tenant == null || user == null) {
            throw new IllegalArgumentException("A tenant and a user are required");
        }
        if (knowledgeBaseIds == null || knowledgeBaseIds.isEmpty() || limit < 1 || limit > 200) {
            throw new IllegalArgumentException("A knowledge base list and a limit of 1..200 are required");
        }
        if (queryVector == null || queryVector.length != EmbeddingModels.SUPPORTED_DIMENSIONS) {
            throw new IllegalArgumentException("The query vector must have " + EmbeddingModels.SUPPORTED_DIMENSIONS + " values");
        }
        return jdbc.sql("SELECT c.chunk_id, c.document_id, c.version_id, kd.kb_id, d.file_name, v.version_number, c.chunk_number, "
                        + "c.page_number, c.section_path, c.content, (e.embedding <=> CAST(:query AS public.vector)) AS distance "
                        + "FROM knowledge.chunk_embeddings e "
                        + "JOIN knowledge.document_chunks c ON c.tenant_id = e.tenant_id AND c.chunk_id = e.chunk_id "
                        + "JOIN knowledge.documents d ON d.tenant_id = e.tenant_id AND d.document_id = e.document_id "
                        + "AND d.current_version_id = e.version_id AND d.status = 'ACTIVE' "
                        + "JOIN knowledge.readable_documents(:tenant, :user) rd ON rd.document_id = d.document_id "
                        + "JOIN knowledge.document_versions v ON v.tenant_id = e.tenant_id AND v.version_id = e.version_id "
                        + "JOIN knowledge.kb_documents kd ON kd.tenant_id = e.tenant_id AND kd.document_id = e.document_id "
                        + "JOIN knowledge.knowledge_bases b ON b.tenant_id = kd.tenant_id AND b.kb_id = kd.kb_id AND b.status = 'ACTIVE' "
                        + "WHERE e.tenant_id = :tenant AND kd.kb_id IN (:kbs) "
                        + "AND (CAST(:model AS VARCHAR) IS NULL OR e.embedding_model_code = CAST(:model AS VARCHAR)) "
                        + "ORDER BY e.embedding <=> CAST(:query AS public.vector), c.chunk_id LIMIT :limit")
                .param("query", VectorText.of(queryVector)).param("tenant", tenant).param("user", user)
                .param("kbs", knowledgeBaseIds).param("model", modelCode).param("limit", limit)
                .query((rs, n) -> new ScoredChunk(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getString(5), rs.getInt(6), rs.getInt(7), rs.getObject(8, Integer.class),
                        rs.getString(9), rs.getString(10), rs.getDouble(11)))
                .list();
    }
}
