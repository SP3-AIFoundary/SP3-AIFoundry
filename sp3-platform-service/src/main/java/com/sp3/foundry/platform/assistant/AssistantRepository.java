package com.sp3.foundry.platform.assistant;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of assistants (EPIC-08). Every call must run inside a transaction on which RlsContext.apply was called; the explicit tenant
 * condition is a second line of defence next to the row-level-security policy. Instructions are read and written here and nowhere
 * logged.
 */
@Repository
class AssistantRepository {

    record AssistantRow(UUID id, String name, String description, String status, UUID currentVersionId, String accessMode,
                        Instant createdAt, Instant updatedAt, Instant archivedAt, String statusBeforeArchive, long version) {}

    /** A version with its chat model; {@code chatUsable} is false when the model, provider or key can no longer be used. */
    record VersionRow(UUID versionId, UUID assistantId, int number, String state, String instructions, UUID modelConfigId,
                      UUID modelId, String modelName, String providerCode, boolean chatUsable, Integer maxOutputTokens,
                      BigDecimal temperature, int retrievalLimit, BigDecimal minSimilarity, String abstainMessage, Instant createdAt,
                      Instant updatedAt, Instant publishedAt) {}

    /** A knowledge base of a version, with whether its embedding model can still be used. */
    record KbLink(UUID versionId, UUID kbId, String name, String status, UUID embeddingConfigId, boolean embeddingUsable) {}

    record Principal(String type, UUID id, String name) {}

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static final String ASSISTANT_COLUMNS = "assistant_id, name, description, status, current_version_id, access_mode, "
            + "created_at, updated_at, archived_at, status_before_archive, version";

    private static final RowMapper<AssistantRow> ASSISTANT = (rs, n) -> new AssistantRow(rs.getObject("assistant_id", UUID.class),
            rs.getString("name"), rs.getString("description"), rs.getString("status"), rs.getObject("current_version_id", UUID.class),
            rs.getString("access_mode"), instant(rs, "created_at"), instant(rs, "updated_at"), instant(rs, "archived_at"),
            rs.getString("status_before_archive"), rs.getLong("version"));

    private static final String VERSION_SELECT = "SELECT v.version_id, v.assistant_id, v.version_number, v.state, v.instructions, "
            + "v.model_config_id, m.model_id, m.display_name, p.code AS provider_code, "
            + "(c.config_id IS NOT NULL AND c.purpose = 'CHAT' AND c.enabled AND m.supports_chat AND m.status = 'ACTIVE' "
            + "AND p.status = 'ACTIVE' AND EXISTS (SELECT 1 FROM ai_model.provider_secret_refs s "
            + "WHERE s.provider_id = p.provider_id AND s.tenant_id IS NULL AND s.secret_resource_name IS NOT NULL)) AS chat_usable, "
            + "v.max_output_tokens, v.temperature, v.retrieval_limit, v.min_similarity, v.abstain_message, v.created_at, "
            + "v.updated_at, v.published_at "
            + "FROM assistant.assistant_versions v "
            + "LEFT JOIN ai_model.tenant_model_configs c ON c.tenant_id = v.tenant_id AND c.config_id = v.model_config_id "
            + "LEFT JOIN ai_model.model_catalog m ON m.model_id = c.model_id "
            + "LEFT JOIN ai_model.model_providers p ON p.provider_id = m.provider_id ";

    private static final RowMapper<VersionRow> VERSION = (rs, n) -> new VersionRow(rs.getObject("version_id", UUID.class),
            rs.getObject("assistant_id", UUID.class), rs.getInt("version_number"), rs.getString("state"), rs.getString("instructions"),
            rs.getObject("model_config_id", UUID.class), rs.getObject("model_id", UUID.class), rs.getString("display_name"),
            rs.getString("provider_code"), rs.getBoolean("chat_usable"), (Integer) rs.getObject("max_output_tokens"),
            rs.getBigDecimal("temperature"), rs.getInt("retrieval_limit"), rs.getBigDecimal("min_similarity"),
            rs.getString("abstain_message"), instant(rs, "created_at"), instant(rs, "updated_at"), instant(rs, "published_at"));

    private final JdbcClient jdbc;

    AssistantRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<String> tenantStatus(UUID tenant) {
        return jdbc.sql("SELECT status FROM platform.tenants WHERE tenant_id = :tenant")
                .param("tenant", tenant).query(String.class).optional();
    }

    // ---- assistants ----------------------------------------------------------------------------------------------

    long countOpen(UUID tenant) {
        return jdbc.sql("SELECT count(*) FROM assistant.assistants WHERE tenant_id = :tenant AND status <> 'ARCHIVED'")
                .param("tenant", tenant).query(Long.class).single();
    }

    UUID insert(UUID tenant, String name, String description, UUID actor) {
        return jdbc.sql("INSERT INTO assistant.assistants (tenant_id, name, description, created_by, updated_by) "
                        + "VALUES (:tenant, :name, :description, :actor, :actor) RETURNING assistant_id")
                .param("tenant", tenant).param("name", name).param("description", description).param("actor", actor)
                .query(UUID.class).single();
    }

    Optional<AssistantRow> find(UUID tenant, UUID id) {
        return jdbc.sql("SELECT " + ASSISTANT_COLUMNS + " FROM assistant.assistants WHERE tenant_id = :tenant AND assistant_id = :id")
                .param("tenant", tenant).param("id", id).query(ASSISTANT).optional();
    }

    Optional<AssistantRow> findForUpdate(UUID tenant, UUID id) {
        return jdbc.sql("SELECT " + ASSISTANT_COLUMNS + " FROM assistant.assistants WHERE tenant_id = :tenant AND assistant_id = :id FOR UPDATE")
                .param("tenant", tenant).param("id", id).query(ASSISTANT).optional();
    }

    private static final String FILTER = "WHERE tenant_id = :tenant "
            + "AND (CAST(:status AS VARCHAR) IS NULL OR status = CAST(:status AS VARCHAR) "
            + "OR (CAST(:status AS VARCHAR) = 'OPEN' AND status <> 'ARCHIVED')) "
            + "AND (CAST(:pattern AS VARCHAR) IS NULL OR lower(name) LIKE lower(CAST(:pattern AS VARCHAR)) ESCAPE '\\')";

    List<AssistantRow> list(UUID tenant, String status, String pattern, int limit, int offset) {
        return jdbc.sql("SELECT " + ASSISTANT_COLUMNS + " FROM assistant.assistants " + FILTER
                        + " ORDER BY lower(name), assistant_id LIMIT :limit OFFSET :offset")
                .param("tenant", tenant).param("status", status).param("pattern", pattern)
                .param("limit", limit).param("offset", offset).query(ASSISTANT).list();
    }

    long count(UUID tenant, String status, String pattern) {
        return jdbc.sql("SELECT count(*) FROM assistant.assistants " + FILTER)
                .param("tenant", tenant).param("status", status).param("pattern", pattern).query(Long.class).single();
    }

    /** Which of these assistants have a draft. */
    List<UUID> withDraft(UUID tenant, Collection<UUID> assistantIds) {
        if (assistantIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT assistant_id FROM assistant.assistant_versions WHERE tenant_id = :tenant AND state = 'DRAFT' "
                        + "AND assistant_id IN (:ids)")
                .param("tenant", tenant).param("ids", assistantIds).query(UUID.class).list();
    }

    /** The live version number of each assistant that has one. */
    List<VersionRow> currentVersions(UUID tenant, Collection<UUID> versionIds) {
        if (versionIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(VERSION_SELECT + "WHERE v.tenant_id = :tenant AND v.version_id IN (:ids)")
                .param("tenant", tenant).param("ids", versionIds).query(VERSION).list();
    }

    void updateDetails(UUID tenant, UUID id, String name, String description, UUID actor) {
        jdbc.sql("UPDATE assistant.assistants SET name = :name, description = :description, updated_by = :actor, "
                        + "version = version + 1 WHERE tenant_id = :tenant AND assistant_id = :id")
                .param("name", name).param("description", description).param("actor", actor)
                .param("tenant", tenant).param("id", id).update();
    }

    /** Bumps the version (the ETag) of an assistant whose draft changed. */
    void touch(UUID tenant, UUID id, UUID actor) {
        jdbc.sql("UPDATE assistant.assistants SET updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND assistant_id = :id")
                .param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    void setCurrentVersion(UUID tenant, UUID id, UUID versionId, UUID actor) {
        jdbc.sql("UPDATE assistant.assistants SET status = 'PUBLISHED', current_version_id = :version, updated_by = :actor, "
                        + "version = version + 1 WHERE tenant_id = :tenant AND assistant_id = :id")
                .param("version", versionId).param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    void archive(UUID tenant, UUID id, String previousStatus, UUID actor) {
        jdbc.sql("UPDATE assistant.assistants SET status = 'ARCHIVED', status_before_archive = :previous, archived_by = :actor, "
                        + "archived_at = now(), updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND assistant_id = :id")
                .param("previous", previousStatus).param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    void restore(UUID tenant, UUID id, String status, UUID actor) {
        jdbc.sql("UPDATE assistant.assistants SET status = :status, status_before_archive = NULL, archived_by = NULL, "
                        + "archived_at = NULL, updated_by = :actor, version = version + 1 WHERE tenant_id = :tenant AND assistant_id = :id")
                .param("status", status).param("actor", actor).param("tenant", tenant).param("id", id).update();
    }

    // ---- versions ------------------------------------------------------------------------------------------------

    int nextVersionNumber(UUID tenant, UUID assistantId) {
        return jdbc.sql("SELECT coalesce(max(version_number), 0) + 1 FROM assistant.assistant_versions "
                        + "WHERE tenant_id = :tenant AND assistant_id = :assistant")
                .param("tenant", tenant).param("assistant", assistantId).query(Integer.class).single();
    }

    UUID insertEmptyDraft(UUID tenant, UUID assistantId, int number, UUID actor) {
        return jdbc.sql("INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, created_by, updated_by) "
                        + "VALUES (:tenant, :assistant, :number, :actor, :actor) RETURNING version_id")
                .param("tenant", tenant).param("assistant", assistantId).param("number", number).param("actor", actor)
                .query(UUID.class).single();
    }

    /** A new draft with the configuration and the knowledge bases of another version of the same assistant. */
    UUID insertDraftCopy(UUID tenant, UUID assistantId, int number, UUID sourceVersionId, UUID actor) {
        UUID id = jdbc.sql("INSERT INTO assistant.assistant_versions (tenant_id, assistant_id, version_number, instructions, "
                        + "model_config_id, max_output_tokens, temperature, retrieval_limit, min_similarity, abstain_message, "
                        + "created_by, updated_by) "
                        + "SELECT tenant_id, assistant_id, :number, instructions, model_config_id, max_output_tokens, temperature, "
                        + "retrieval_limit, min_similarity, abstain_message, :actor, :actor "
                        + "FROM assistant.assistant_versions WHERE tenant_id = :tenant AND assistant_id = :assistant AND version_id = :source "
                        + "RETURNING version_id")
                .param("number", number).param("actor", actor).param("tenant", tenant).param("assistant", assistantId)
                .param("source", sourceVersionId).query(UUID.class).single();
        jdbc.sql("INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) "
                        + "SELECT tenant_id, :new, kb_id FROM assistant.assistant_version_knowledge_bases "
                        + "WHERE tenant_id = :tenant AND version_id = :source")
                .param("new", id).param("tenant", tenant).param("source", sourceVersionId).update();
        return id;
    }

    void deleteDraft(UUID tenant, UUID assistantId) {
        jdbc.sql("DELETE FROM assistant.assistant_versions WHERE tenant_id = :tenant AND assistant_id = :assistant AND state = 'DRAFT'")
                .param("tenant", tenant).param("assistant", assistantId).update();
    }

    Optional<VersionRow> draft(UUID tenant, UUID assistantId) {
        return jdbc.sql(VERSION_SELECT + "WHERE v.tenant_id = :tenant AND v.assistant_id = :assistant AND v.state = 'DRAFT'")
                .param("tenant", tenant).param("assistant", assistantId).query(VERSION).optional();
    }

    Optional<VersionRow> version(UUID tenant, UUID versionId) {
        return jdbc.sql(VERSION_SELECT + "WHERE v.tenant_id = :tenant AND v.version_id = :id")
                .param("tenant", tenant).param("id", versionId).query(VERSION).optional();
    }

    Optional<VersionRow> versionByNumber(UUID tenant, UUID assistantId, int number) {
        return jdbc.sql(VERSION_SELECT + "WHERE v.tenant_id = :tenant AND v.assistant_id = :assistant AND v.version_number = :number")
                .param("tenant", tenant).param("assistant", assistantId).param("number", number).query(VERSION).optional();
    }

    List<VersionRow> versions(UUID tenant, UUID assistantId) {
        return jdbc.sql(VERSION_SELECT + "WHERE v.tenant_id = :tenant AND v.assistant_id = :assistant ORDER BY v.version_number DESC")
                .param("tenant", tenant).param("assistant", assistantId).query(VERSION).list();
    }

    void updateDraft(UUID tenant, UUID versionId, String instructions, UUID modelConfigId, Integer maxOutputTokens,
                     BigDecimal temperature, int retrievalLimit, BigDecimal minSimilarity, String abstainMessage, UUID actor) {
        jdbc.sql("UPDATE assistant.assistant_versions SET instructions = :instructions, model_config_id = :model, "
                        + "max_output_tokens = :maxTokens, temperature = :temperature, retrieval_limit = :limit, "
                        + "min_similarity = :minSimilarity, abstain_message = :abstain, updated_by = :actor "
                        + "WHERE tenant_id = :tenant AND version_id = :id AND state = 'DRAFT'")
                .param("instructions", instructions).param("model", modelConfigId).param("maxTokens", maxOutputTokens)
                .param("temperature", temperature).param("limit", retrievalLimit).param("minSimilarity", minSimilarity)
                .param("abstain", abstainMessage).param("actor", actor).param("tenant", tenant).param("id", versionId).update();
    }

    void supersede(UUID tenant, UUID versionId) {
        jdbc.sql("UPDATE assistant.assistant_versions SET state = 'SUPERSEDED' WHERE tenant_id = :tenant AND version_id = :id AND state = 'PUBLISHED'")
                .param("tenant", tenant).param("id", versionId).update();
    }

    void publish(UUID tenant, UUID versionId, UUID actor) {
        jdbc.sql("UPDATE assistant.assistant_versions SET state = 'PUBLISHED', published_by = :actor, published_at = now(), "
                        + "updated_by = :actor WHERE tenant_id = :tenant AND version_id = :id AND state = 'DRAFT'")
                .param("actor", actor).param("tenant", tenant).param("id", versionId).update();
    }

    /** The configuration id of a chat model the tenant may use now, if there is one. */
    Optional<UUID> usableChatConfig(UUID tenant, UUID modelId) {
        return jdbc.sql("SELECT c.config_id FROM ai_model.tenant_model_configs c "
                        + "JOIN ai_model.model_catalog m ON m.model_id = c.model_id "
                        + "JOIN ai_model.model_providers p ON p.provider_id = m.provider_id "
                        + "WHERE c.tenant_id = :tenant AND c.model_id = :model AND c.purpose = 'CHAT' AND c.enabled "
                        + "AND m.supports_chat AND m.status = 'ACTIVE' AND p.status = 'ACTIVE' "
                        + "AND EXISTS (SELECT 1 FROM ai_model.provider_secret_refs s WHERE s.provider_id = p.provider_id "
                        + "AND s.tenant_id IS NULL AND s.secret_resource_name IS NOT NULL)")
                .param("tenant", tenant).param("model", modelId).query(UUID.class).optional();
    }

    // ---- knowledge bases of versions -----------------------------------------------------------------------------

    long countActiveKnowledgeBases(UUID tenant, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("SELECT count(*) FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND status = 'ACTIVE' AND kb_id IN (:ids)")
                .param("tenant", tenant).param("ids", ids).query(Long.class).single();
    }

    void replaceKnowledgeBases(UUID tenant, UUID versionId, List<UUID> kbIds) {
        jdbc.sql("DELETE FROM assistant.assistant_version_knowledge_bases WHERE tenant_id = :tenant AND version_id = :version")
                .param("tenant", tenant).param("version", versionId).update();
        for (UUID kb : kbIds) {
            jdbc.sql("INSERT INTO assistant.assistant_version_knowledge_bases (tenant_id, version_id, kb_id) VALUES (:tenant, :version, :kb)")
                    .param("tenant", tenant).param("version", versionId).param("kb", kb).update();
        }
    }

    List<KbLink> knowledgeBases(UUID tenant, Collection<UUID> versionIds) {
        if (versionIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT l.version_id, k.kb_id, k.name, k.status, k.embedding_config_id, "
                        + "(k.embedding_config_id IS NOT NULL AND EXISTS (SELECT 1 FROM ai_model.tenant_model_configs c "
                        + "JOIN ai_model.model_catalog m ON m.model_id = c.model_id "
                        + "JOIN ai_model.model_providers p ON p.provider_id = m.provider_id "
                        + "WHERE c.tenant_id = k.tenant_id AND c.config_id = k.embedding_config_id AND c.purpose = 'EMBEDDING' AND c.enabled "
                        + "AND m.supports_embedding AND m.status = 'ACTIVE' AND p.status = 'ACTIVE' AND m.embedding_dimensions = 1024 "
                        + "AND EXISTS (SELECT 1 FROM ai_model.provider_secret_refs s WHERE s.provider_id = p.provider_id "
                        + "AND s.tenant_id IS NULL AND s.secret_resource_name IS NOT NULL))) AS embedding_usable "
                        + "FROM assistant.assistant_version_knowledge_bases l "
                        + "JOIN knowledge.knowledge_bases k ON k.tenant_id = l.tenant_id AND k.kb_id = l.kb_id "
                        + "WHERE l.tenant_id = :tenant AND l.version_id IN (:ids) ORDER BY lower(k.name), k.kb_id")
                .param("tenant", tenant).param("ids", versionIds)
                .query((rs, n) -> new KbLink(rs.getObject("version_id", UUID.class), rs.getObject("kb_id", UUID.class),
                        rs.getString("name"), rs.getString("status"), rs.getObject("embedding_config_id", UUID.class),
                        rs.getBoolean("embedding_usable")))
                .list();
    }

    // ---- access --------------------------------------------------------------------------------------------------

    List<AssistantDtos.RoleOption> tenantRoles() {
        return jdbc.sql("SELECT role_id, code, name, description FROM identity.roles WHERE scope = 'TENANT' ORDER BY name")
                .query((rs, n) -> new AssistantDtos.RoleOption(rs.getObject("role_id", UUID.class), rs.getString("code"),
                        rs.getString("name"), rs.getString("description")))
                .list();
    }

    long countTenantRoles(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("SELECT count(*) FROM identity.roles WHERE scope = 'TENANT' AND role_id IN (:ids)")
                .param("ids", ids).query(Long.class).single();
    }

    long countDepartments(UUID tenant, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.sql("SELECT count(*) FROM identity.departments WHERE tenant_id = :tenant AND department_id IN (:ids)")
                .param("tenant", tenant).param("ids", ids).query(Long.class).single();
    }

    void deleteAccess(UUID tenant, UUID assistantId) {
        jdbc.sql("DELETE FROM assistant.assistant_access WHERE tenant_id = :tenant AND assistant_id = :assistant")
                .param("tenant", tenant).param("assistant", assistantId).update();
    }

    /** Sets the mode and bumps the version. The mode must be set before rows are added (a trigger enforces it). */
    void setAccessMode(UUID tenant, UUID assistantId, String mode, UUID actor) {
        jdbc.sql("UPDATE assistant.assistants SET access_mode = :mode, updated_by = :actor, version = version + 1 "
                        + "WHERE tenant_id = :tenant AND assistant_id = :assistant")
                .param("mode", mode).param("actor", actor).param("tenant", tenant).param("assistant", assistantId).update();
    }

    void insertRoleAccess(UUID tenant, UUID assistantId, UUID roleId, UUID actor) {
        jdbc.sql("INSERT INTO assistant.assistant_access (tenant_id, assistant_id, principal_type, role_id, created_by) "
                        + "VALUES (:tenant, :assistant, 'ROLE', :role, :actor)")
                .param("tenant", tenant).param("assistant", assistantId).param("role", roleId).param("actor", actor).update();
    }

    void insertDepartmentAccess(UUID tenant, UUID assistantId, UUID departmentId, UUID actor) {
        jdbc.sql("INSERT INTO assistant.assistant_access (tenant_id, assistant_id, principal_type, department_id, created_by) "
                        + "VALUES (:tenant, :assistant, 'DEPARTMENT', :department, :actor)")
                .param("tenant", tenant).param("assistant", assistantId).param("department", departmentId).param("actor", actor).update();
    }

    List<Principal> principals(UUID tenant, UUID assistantId) {
        return jdbc.sql("SELECT 'ROLE' AS type, r.role_id AS id, r.name AS name FROM assistant.assistant_access x "
                        + "JOIN identity.roles r ON r.role_id = x.role_id AND r.scope = x.role_scope "
                        + "WHERE x.tenant_id = :tenant AND x.assistant_id = :assistant AND x.principal_type = 'ROLE' "
                        + "UNION ALL "
                        + "SELECT 'DEPARTMENT', d.department_id, d.name FROM assistant.assistant_access x "
                        + "JOIN identity.departments d ON d.tenant_id = x.tenant_id AND d.department_id = x.department_id "
                        + "WHERE x.tenant_id = :tenant AND x.assistant_id = :assistant AND x.principal_type = 'DEPARTMENT' "
                        + "ORDER BY 1 DESC, 3, 2")
                .param("tenant", tenant).param("assistant", assistantId)
                .query((rs, n) -> new Principal(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3))).list();
    }

    // ---- use -----------------------------------------------------------------------------------------------------

    List<AssistantRow> usable(UUID tenant, UUID user) {
        return jdbc.sql("SELECT a." + ASSISTANT_COLUMNS.replace(", ", ", a.") + " FROM assistant.assistants a "
                        + "JOIN assistant.usable_assistants(:tenant, :user) u ON u.assistant_id = a.assistant_id "
                        + "WHERE a.tenant_id = :tenant ORDER BY lower(a.name), a.assistant_id")
                .param("tenant", tenant).param("user", user).query(ASSISTANT).list();
    }

    boolean canUse(UUID tenant, UUID assistantId, UUID user) {
        return jdbc.sql("SELECT assistant.can_use_assistant(:tenant, :assistant, :user)")
                .param("tenant", tenant).param("assistant", assistantId).param("user", user).query(Boolean.class).single();
    }

    /** The connection details of a chat configuration, or empty when its model, provider or key can no longer be used. */
    Optional<com.sp3.foundry.platform.aimodel.gateway.GatewayTarget> chatTarget(UUID tenant, UUID configId) {
        return jdbc.sql("SELECT p.code, p.connect_timeout_ms, p.read_timeout_ms, p.max_retries, p.breaker_failure_rate_percent, "
                        + "p.breaker_open_seconds, m.model_code, s.secret_resource_name "
                        + "FROM ai_model.tenant_model_configs c "
                        + "JOIN ai_model.model_catalog m ON m.model_id = c.model_id "
                        + "JOIN ai_model.model_providers p ON p.provider_id = m.provider_id "
                        + "LEFT JOIN ai_model.provider_secret_refs s ON s.provider_id = p.provider_id AND s.tenant_id IS NULL "
                        + "WHERE c.tenant_id = :tenant AND c.config_id = :config AND c.purpose = 'CHAT' AND c.enabled "
                        + "AND m.supports_chat AND m.status = 'ACTIVE' AND p.status = 'ACTIVE'")
                .param("tenant", tenant).param("config", configId)
                .query((rs, n) -> new com.sp3.foundry.platform.aimodel.gateway.GatewayTarget(
                        new com.sp3.foundry.platform.aimodel.gateway.ProviderSettings(rs.getString(1), rs.getInt(2), rs.getInt(3),
                                rs.getInt(4), rs.getInt(5), rs.getInt(6)),
                        rs.getString(7), rs.getString(8)))
                .optional()
                .filter(t -> t.secretReference() != null);
    }
}
