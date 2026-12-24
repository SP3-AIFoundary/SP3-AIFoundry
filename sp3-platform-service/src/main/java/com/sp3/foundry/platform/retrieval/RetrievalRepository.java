package com.sp3.foundry.platform.retrieval;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL that retrieval needs besides the vector search itself. Must run inside a transaction with RlsContext.apply done. */
@Repository
class RetrievalRepository {

    record KnowledgeBaseInfo(UUID id, String status, UUID embeddingConfigId) {}

    private final JdbcClient jdbc;

    RetrievalRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<String> tenantStatus(UUID tenant) {
        return jdbc.sql("SELECT status FROM platform.tenants WHERE tenant_id = :tenant")
                .param("tenant", tenant).query(String.class).optional();
    }

    List<KnowledgeBaseInfo> knowledgeBases(UUID tenant, Collection<UUID> ids) {
        return jdbc.sql("SELECT kb_id, status, embedding_config_id FROM knowledge.knowledge_bases "
                        + "WHERE tenant_id = :tenant AND kb_id IN (:ids)")
                .param("tenant", tenant).param("ids", ids)
                .query((rs, n) -> new KnowledgeBaseInfo(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)))
                .list();
    }
}
