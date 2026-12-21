package com.sp3.foundry.platform.aimodel;

import com.sp3.foundry.platform.aimodel.gateway.GatewayTarget;
import com.sp3.foundry.platform.aimodel.gateway.ProviderSettings;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Looks up the embedding models of a tenant for the knowledge-base and indexing code (EPIC-06). Every call must run inside
 * a transaction on which RlsContext.apply was called for the tenant. Only names and numbers are returned, never a secret:
 * the secret reference inside {@link EmbeddingTarget} is a name that the gateway resolves server-side.
 */
@Component
public class EmbeddingModels {

    /** The only vector size the platform stores (decision F-02, migration V20). */
    public static final int SUPPORTED_DIMENSIONS = 1024;

    /** An embedding model a tenant may use, as shown to the tenant. */
    public record Option(UUID configId, UUID modelId, String displayName, String providerCode, int dimensions) {}

    /** What the indexer needs to call a model. */
    public record EmbeddingTarget(GatewayTarget gatewayTarget, String modelCode, int dimensions) {}

    private static final String ACTIVE_CONFIG = "FROM ai_model.tenant_model_configs c "
            + "JOIN ai_model.model_catalog m ON m.model_id = c.model_id "
            + "JOIN ai_model.model_providers p ON p.provider_id = m.provider_id "
            + "LEFT JOIN ai_model.provider_secret_refs s ON s.provider_id = p.provider_id AND s.tenant_id IS NULL "
            + "WHERE c.tenant_id = :tenant AND c.purpose = 'EMBEDDING' AND c.enabled AND m.supports_embedding "
            + "AND m.status = 'ACTIVE' AND p.status = 'ACTIVE'";

    private final JdbcClient jdbc;

    EmbeddingModels(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The tenant's enabled embedding configuration for a catalogue model, if there is one. */
    public Optional<Option> forModel(UUID tenant, UUID modelId) {
        return jdbc.sql("SELECT c.config_id, m.model_id, m.display_name, p.code, m.embedding_dimensions " + ACTIVE_CONFIG
                        + " AND m.model_id = :model")
                .param("tenant", tenant).param("model", modelId)
                .query((rs, n) -> new Option(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getInt(5)))
                .optional();
    }

    /** Describes a configuration a knowledge base points at. Empty when it was disabled since. */
    public Optional<Option> describe(UUID tenant, UUID configId) {
        return jdbc.sql("SELECT c.config_id, m.model_id, m.display_name, p.code, m.embedding_dimensions " + ACTIVE_CONFIG
                        + " AND c.config_id = :config")
                .param("tenant", tenant).param("config", configId)
                .query((rs, n) -> new Option(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getInt(5)))
                .optional();
    }

    /** The gateway target for a configuration, or empty when the configuration, model or provider is not usable. */
    public Optional<EmbeddingTarget> target(UUID tenant, UUID configId) {
        return jdbc.sql("SELECT p.code, p.connect_timeout_ms, p.read_timeout_ms, p.max_retries, p.breaker_failure_rate_percent, "
                        + "p.breaker_open_seconds, m.model_code, m.embedding_dimensions, s.secret_resource_name " + ACTIVE_CONFIG
                        + " AND c.config_id = :config")
                .param("tenant", tenant).param("config", configId)
                .query((rs, n) -> {
                    String secret = rs.getString(9);
                    ProviderSettings settings = new ProviderSettings(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                            rs.getInt(5), rs.getInt(6));
                    return new EmbeddingTarget(new GatewayTarget(settings, rs.getString(7), secret), rs.getString(7), rs.getInt(8));
                })
                .optional()
                .filter(t -> t.gatewayTarget().secretReference() != null);
    }
}
