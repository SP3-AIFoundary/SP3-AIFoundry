package com.sp3.foundry.platform.aimodel;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the model registry. Every write must run in a platform-scoped transaction (sp3.platform_scope = 'on', see
 * RlsContext); the database refuses writes otherwise (V13).
 */
@Repository
class ModelRegistryRepository {

    record ProviderRow(UUID id, String code, String name, String status, int connectTimeoutMs, int readTimeoutMs,
                       int maxRetries, int breakerFailureRatePercent, int breakerOpenSeconds, UUID approvedBy,
                       Instant approvedAt, String approvalNote, String secretReference, Instant createdAt,
                       Instant updatedAt, long version) {}

    record ModelRow(UUID id, UUID providerId, String providerCode, String providerStatus, String modelCode,
                    String displayName, String status, boolean supportsChat, boolean supportsEmbedding,
                    boolean supportsStreaming, boolean supportsStructuredOutput, Integer contextWindowTokens,
                    Integer maxOutputTokens, Integer embeddingDimensions, BigDecimal inputPrice, BigDecimal outputPrice,
                    String priceCurrency, LocalDate priceAsOf, String notes, Instant createdAt, Instant updatedAt,
                    long version) {}

    record AccessRow(UUID configId, UUID modelId, String providerCode, String modelCode, String displayName,
                     String purpose, boolean enabled, Instant updatedAt, long version) {}

    record TenantModelRow(UUID modelId, String providerCode, String displayName, String purpose,
                          boolean supportsStreaming, boolean supportsStructuredOutput, Integer contextWindowTokens,
                          Integer maxOutputTokens, Integer embeddingDimensions) {}

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static final String PROVIDER_SELECT = "SELECT p.provider_id, p.code, p.name, p.status, p.connect_timeout_ms, "
            + "p.read_timeout_ms, p.max_retries, p.breaker_failure_rate_percent, p.breaker_open_seconds, p.approved_by, "
            + "p.approved_at, p.approval_note, p.created_at, p.updated_at, p.version, s.secret_resource_name "
            + "FROM ai_model.model_providers p LEFT JOIN ai_model.provider_secret_refs s "
            + "ON s.provider_id = p.provider_id AND s.tenant_id IS NULL";

    private static final RowMapper<ProviderRow> PROVIDER = (rs, n) -> new ProviderRow(
            rs.getObject("provider_id", UUID.class), rs.getString("code"), rs.getString("name"), rs.getString("status"),
            rs.getInt("connect_timeout_ms"), rs.getInt("read_timeout_ms"), rs.getInt("max_retries"),
            rs.getInt("breaker_failure_rate_percent"), rs.getInt("breaker_open_seconds"),
            rs.getObject("approved_by", UUID.class), instant(rs, "approved_at"), rs.getString("approval_note"),
            rs.getString("secret_resource_name"), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getLong("version"));

    private static final String MODEL_SELECT = "SELECT m.model_id, m.provider_id, p.code AS provider_code, "
            + "p.status AS provider_status, m.model_code, m.display_name, m.status, m.supports_chat, m.supports_embedding, "
            + "m.supports_streaming, m.supports_structured_output, m.context_window_tokens, m.max_output_tokens, "
            + "m.embedding_dimensions, m.input_price_per_million, m.output_price_per_million, m.price_currency, "
            + "m.price_as_of, m.notes, m.created_at, m.updated_at, m.version "
            + "FROM ai_model.model_catalog m JOIN ai_model.model_providers p ON p.provider_id = m.provider_id";

    private static final RowMapper<ModelRow> MODEL = (rs, n) -> new ModelRow(
            rs.getObject("model_id", UUID.class), rs.getObject("provider_id", UUID.class), rs.getString("provider_code"),
            rs.getString("provider_status"), rs.getString("model_code"), rs.getString("display_name"), rs.getString("status"),
            rs.getBoolean("supports_chat"), rs.getBoolean("supports_embedding"), rs.getBoolean("supports_streaming"),
            rs.getBoolean("supports_structured_output"), rs.getObject("context_window_tokens", Integer.class),
            rs.getObject("max_output_tokens", Integer.class), rs.getObject("embedding_dimensions", Integer.class),
            rs.getBigDecimal("input_price_per_million"), rs.getBigDecimal("output_price_per_million"),
            rs.getString("price_currency") == null ? null : rs.getString("price_currency").trim(),
            rs.getObject("price_as_of", LocalDate.class), rs.getString("notes"), instant(rs, "created_at"),
            instant(rs, "updated_at"), rs.getLong("version"));

    private static final String MODEL_FILTER = " WHERE (CAST(:provider AS uuid) IS NULL OR m.provider_id = CAST(:provider AS uuid)) "
            + "AND (CAST(:status AS varchar) IS NULL OR m.status = CAST(:status AS varchar)) "
            + "AND (CAST(:purpose AS varchar) IS NULL OR (CAST(:purpose AS varchar) = 'CHAT' AND m.supports_chat) "
            + "OR (CAST(:purpose AS varchar) = 'EMBEDDING' AND m.supports_embedding)) "
            + "AND (CAST(:q AS varchar) IS NULL OR lower(m.display_name) LIKE lower(CAST(:q AS varchar)) ESCAPE '\\' "
            + "OR lower(m.model_code) LIKE lower(CAST(:q AS varchar)) ESCAPE '\\')";

    private final JdbcClient jdbc;

    ModelRegistryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- providers -----------------------------------------------------------------------------------------------

    List<ProviderRow> listProviders() {
        return jdbc.sql(PROVIDER_SELECT + " ORDER BY p.code").query(PROVIDER).list();
    }

    Optional<ProviderRow> findProvider(UUID id) {
        return jdbc.sql(PROVIDER_SELECT + " WHERE p.provider_id = :id").param("id", id).query(PROVIDER).optional();
    }

    Optional<ProviderRow> findProviderForUpdate(UUID id) {
        return jdbc.sql(PROVIDER_SELECT + " WHERE p.provider_id = :id FOR UPDATE OF p").param("id", id).query(PROVIDER).optional();
    }

    UUID insertProvider(String code, String name, int connectMs, int readMs, int retries, int breakerRate, int breakerOpen, UUID actor) {
        return jdbc.sql("INSERT INTO ai_model.model_providers (code, name, connect_timeout_ms, read_timeout_ms, max_retries, "
                        + "breaker_failure_rate_percent, breaker_open_seconds, created_by, updated_by) "
                        + "VALUES (:code, :name, :connect, :read, :retries, :rate, :open, :actor, :actor) RETURNING provider_id")
                .param("code", code).param("name", name).param("connect", connectMs).param("read", readMs)
                .param("retries", retries).param("rate", breakerRate).param("open", breakerOpen).param("actor", actor)
                .query(UUID.class).single();
    }

    void updateProviderSettings(UUID id, String name, int connectMs, int readMs, int retries, int breakerRate, int breakerOpen, UUID actor) {
        jdbc.sql("UPDATE ai_model.model_providers SET name = :name, connect_timeout_ms = :connect, read_timeout_ms = :read, "
                        + "max_retries = :retries, breaker_failure_rate_percent = :rate, breaker_open_seconds = :open, "
                        + "updated_by = :actor, version = version + 1 WHERE provider_id = :id")
                .param("name", name).param("connect", connectMs).param("read", readMs).param("retries", retries)
                .param("rate", breakerRate).param("open", breakerOpen).param("actor", actor).param("id", id).update();
    }

    void recordApproval(UUID id, String note, UUID actor) {
        jdbc.sql("UPDATE ai_model.model_providers SET approved_by = :actor, approved_at = now(), approval_note = :note, "
                        + "updated_by = :actor, version = version + 1 WHERE provider_id = :id")
                .param("actor", actor).param("note", note).param("id", id).update();
    }

    void setProviderStatus(UUID id, String status, UUID actor) {
        jdbc.sql("UPDATE ai_model.model_providers SET status = :status, updated_by = :actor, version = version + 1 "
                        + "WHERE provider_id = :id")
                .param("status", status).param("actor", actor).param("id", id).update();
    }

    /** Sets or replaces the platform-wide reference and bumps the provider version, so its ETag reflects the change. */
    void upsertSecretReference(UUID providerId, String reference, UUID actor) {
        jdbc.sql("INSERT INTO ai_model.provider_secret_refs (provider_id, secret_resource_name, created_by, updated_by) "
                        + "VALUES (:provider, :ref, :actor, :actor) "
                        + "ON CONFLICT (provider_id) WHERE tenant_id IS NULL DO UPDATE SET "
                        + "secret_resource_name = EXCLUDED.secret_resource_name, updated_by = EXCLUDED.updated_by, "
                        + "version = ai_model.provider_secret_refs.version + 1")
                .param("provider", providerId).param("ref", reference).param("actor", actor).update();
        jdbc.sql("UPDATE ai_model.model_providers SET updated_by = :actor, version = version + 1 WHERE provider_id = :id")
                .param("actor", actor).param("id", providerId).update();
    }

    // ---- catalogue -----------------------------------------------------------------------------------------------

    List<ModelRow> listModels(UUID provider, String status, String purpose, String pattern, int limit, int offset) {
        return jdbc.sql(MODEL_SELECT + MODEL_FILTER + " ORDER BY p.code, lower(m.display_name), m.model_code LIMIT :limit OFFSET :offset")
                .param("provider", provider == null ? null : provider.toString()).param("status", status)
                .param("purpose", purpose).param("q", pattern).param("limit", limit).param("offset", offset)
                .query(MODEL).list();
    }

    long countModels(UUID provider, String status, String purpose, String pattern) {
        return jdbc.sql("SELECT count(*) FROM ai_model.model_catalog m JOIN ai_model.model_providers p ON p.provider_id = m.provider_id" + MODEL_FILTER)
                .param("provider", provider == null ? null : provider.toString()).param("status", status)
                .param("purpose", purpose).param("q", pattern).query(Long.class).single();
    }

    Optional<ModelRow> findModel(UUID id) {
        return jdbc.sql(MODEL_SELECT + " WHERE m.model_id = :id").param("id", id).query(MODEL).optional();
    }

    Optional<ModelRow> findModelForUpdate(UUID id) {
        return jdbc.sql(MODEL_SELECT + " WHERE m.model_id = :id FOR UPDATE OF m").param("id", id).query(MODEL).optional();
    }

    UUID insertModel(UUID provider, String modelCode, String displayName, boolean chat, boolean embedding, boolean streaming,
                     boolean structured, Integer context, Integer maxOutput, Integer dimensions, String notes, UUID actor) {
        return jdbc.sql("INSERT INTO ai_model.model_catalog (provider_id, model_code, display_name, supports_chat, "
                        + "supports_embedding, supports_streaming, supports_structured_output, context_window_tokens, "
                        + "max_output_tokens, embedding_dimensions, notes, created_by, updated_by) "
                        + "VALUES (:provider, :code, :name, :chat, :embedding, :streaming, :structured, :context, :maxout, "
                        + ":dimensions, :notes, :actor, :actor) RETURNING model_id")
                .param("provider", provider).param("code", modelCode).param("name", displayName).param("chat", chat)
                .param("embedding", embedding).param("streaming", streaming).param("structured", structured)
                .param("context", context).param("maxout", maxOutput).param("dimensions", dimensions)
                .param("notes", notes).param("actor", actor).query(UUID.class).single();
    }

    void updateModel(UUID id, String displayName, boolean streaming, boolean structured, Integer context, Integer maxOutput,
                     String notes, UUID actor) {
        jdbc.sql("UPDATE ai_model.model_catalog SET display_name = :name, supports_streaming = :streaming, "
                        + "supports_structured_output = :structured, context_window_tokens = :context, "
                        + "max_output_tokens = :maxout, notes = :notes, updated_by = :actor, version = version + 1 "
                        + "WHERE model_id = :id")
                .param("name", displayName).param("streaming", streaming).param("structured", structured)
                .param("context", context).param("maxout", maxOutput).param("notes", notes).param("actor", actor)
                .param("id", id).update();
    }

    void setModelPrice(UUID id, BigDecimal input, BigDecimal output, String currency, LocalDate asOf, UUID actor) {
        jdbc.sql("UPDATE ai_model.model_catalog SET input_price_per_million = :input, output_price_per_million = :output, "
                        + "price_currency = :currency, price_as_of = :asOf, updated_by = :actor, version = version + 1 "
                        + "WHERE model_id = :id")
                .param("input", input).param("output", output).param("currency", currency).param("asOf", asOf)
                .param("actor", actor).param("id", id).update();
    }

    void setModelStatus(UUID id, String status, UUID actor) {
        jdbc.sql("UPDATE ai_model.model_catalog SET status = :status, updated_by = :actor, version = version + 1 WHERE model_id = :id")
                .param("status", status).param("actor", actor).param("id", id).update();
    }

    // ---- tenant access -------------------------------------------------------------------------------------------

    private static final RowMapper<AccessRow> ACCESS = (rs, n) -> new AccessRow(
            rs.getObject("config_id", UUID.class), rs.getObject("model_id", UUID.class), rs.getString("provider_code"),
            rs.getString("model_code"), rs.getString("display_name"), rs.getString("purpose"), rs.getBoolean("enabled"),
            instant(rs, "updated_at"), rs.getLong("version"));

    private static final String ACCESS_SELECT = "SELECT c.config_id, c.model_id, p.code AS provider_code, m.model_code, "
            + "m.display_name, c.purpose, c.enabled, c.updated_at, c.version FROM ai_model.tenant_model_configs c "
            + "JOIN ai_model.model_catalog m ON m.model_id = c.model_id JOIN ai_model.model_providers p ON p.provider_id = m.provider_id";

    List<AccessRow> listAccess(UUID tenantId) {
        return jdbc.sql(ACCESS_SELECT + " WHERE c.tenant_id = :tenant ORDER BY p.code, lower(m.display_name), c.purpose")
                .param("tenant", tenantId).query(ACCESS).list();
    }

    /** Sets whether a tenant may use a model for a purpose, creating the row if needed. Returns the row's id. */
    UUID upsertAccess(UUID tenantId, UUID modelId, String purpose, boolean enabled, UUID actor) {
        return jdbc.sql("INSERT INTO ai_model.tenant_model_configs (tenant_id, model_id, purpose, enabled, created_by, updated_by) "
                        + "VALUES (:tenant, :model, :purpose, :enabled, :actor, :actor) "
                        + "ON CONFLICT (tenant_id, model_id, purpose) DO UPDATE SET enabled = EXCLUDED.enabled, "
                        + "updated_by = EXCLUDED.updated_by, version = ai_model.tenant_model_configs.version + 1 "
                        + "RETURNING config_id")
                .param("tenant", tenantId).param("model", modelId).param("purpose", purpose).param("enabled", enabled)
                .param("actor", actor).query(UUID.class).single();
    }

    Optional<AccessRow> findAccess(UUID configId) {
        return jdbc.sql(ACCESS_SELECT + " WHERE c.config_id = :id").param("id", configId).query(ACCESS).optional();
    }

    /** Models the tenant may use right now: enabled for the tenant, and the model and its provider are both ACTIVE. */
    List<TenantModelRow> listEnabledForTenant(UUID tenantId, String purpose) {
        return jdbc.sql("SELECT m.model_id, p.code AS provider_code, m.display_name, c.purpose, m.supports_streaming, "
                        + "m.supports_structured_output, m.context_window_tokens, m.max_output_tokens, m.embedding_dimensions "
                        + "FROM ai_model.tenant_model_configs c JOIN ai_model.model_catalog m ON m.model_id = c.model_id "
                        + "JOIN ai_model.model_providers p ON p.provider_id = m.provider_id "
                        + "WHERE c.tenant_id = :tenant AND c.enabled AND m.status = 'ACTIVE' AND p.status = 'ACTIVE' "
                        + "AND (CAST(:purpose AS varchar) IS NULL OR c.purpose = CAST(:purpose AS varchar)) "
                        + "ORDER BY p.code, lower(m.display_name), c.purpose")
                .param("tenant", tenantId).param("purpose", purpose)
                .query((rs, n) -> new TenantModelRow(rs.getObject("model_id", UUID.class), rs.getString("provider_code"),
                        rs.getString("display_name"), rs.getString("purpose"), rs.getBoolean("supports_streaming"),
                        rs.getBoolean("supports_structured_output"), rs.getObject("context_window_tokens", Integer.class),
                        rs.getObject("max_output_tokens", Integer.class), rs.getObject("embedding_dimensions", Integer.class)))
                .list();
    }
}
