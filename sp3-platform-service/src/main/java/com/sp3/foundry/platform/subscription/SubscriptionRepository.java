package com.sp3.foundry.platform.subscription;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for plans, subscriptions and the counters that quotas compare with (tables of V28). Runs inside the caller's transaction and context. */
@Repository
class SubscriptionRepository {

    record PlanRow(UUID id, String code, String name, String description, String limitsJson, String status, Instant createdAt,
                   Instant updatedAt, long version) {}

    record SubRow(UUID id, UUID tenantId, UUID planId, String planCode, String planName, String planLimitsJson, String status,
                  Instant startAt, Instant endAt, String overridesJson, long version) {}

    private static final String PLAN_COLUMNS = "plan_id, code, name, description, limits_json::text AS limits, status, created_at, updated_at, version";
    private static final String SUB_SELECT = "SELECT s.subscription_id, s.tenant_id, s.plan_id, p.code, p.name, p.limits_json::text AS plan_limits, "
            + "s.status, s.start_at, s.end_at, s.limit_overrides_json::text AS overrides, s.version "
            + "FROM platform.subscriptions s JOIN platform.subscription_plans p ON p.plan_id = s.plan_id ";

    private final JdbcClient jdbc;

    SubscriptionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static PlanRow plan(ResultSet rs, int n) throws SQLException {
        return new PlanRow(rs.getObject("plan_id", UUID.class), rs.getString("code"), rs.getString("name"), rs.getString("description"),
                rs.getString("limits"), rs.getString("status"), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getLong("version"));
    }

    private static SubRow sub(ResultSet rs, int n) throws SQLException {
        return new SubRow(rs.getObject("subscription_id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("plan_id", UUID.class),
                rs.getString("code"), rs.getString("name"), rs.getString("plan_limits"), rs.getString("status"), instant(rs, "start_at"),
                instant(rs, "end_at"), rs.getString("overrides"), rs.getLong("version"));
    }

    // ---- subscriptions -------------------------------------------------------------------------------------------

    /** The current (TRIAL, ACTIVE or SUSPENDED) subscription of a tenant, if any. */
    Optional<SubRow> currentSubscription(UUID tenant) {
        return jdbc.sql(SUB_SELECT + "WHERE s.tenant_id = :tenant AND s.status IN ('TRIAL', 'ACTIVE', 'SUSPENDED')")
                .param("tenant", tenant).query(SubscriptionRepository::sub).optional();
    }

    Optional<SubRow> currentSubscriptionLocked(UUID tenant) {
        return jdbc.sql(SUB_SELECT + "WHERE s.tenant_id = :tenant AND s.status IN ('TRIAL', 'ACTIVE', 'SUSPENDED') FOR UPDATE OF s")
                .param("tenant", tenant).query(SubscriptionRepository::sub).optional();
    }

    void insertSubscription(UUID tenant, UUID plan, String status, String overridesJson, UUID actor) {
        jdbc.sql("INSERT INTO platform.subscriptions (tenant_id, plan_id, status, limit_overrides_json, created_by, updated_by) "
                        + "VALUES (:tenant, :plan, :status, CAST(:overrides AS jsonb), :actor, :actor)")
                .param("tenant", tenant).param("plan", plan).param("status", status).param("overrides", overridesJson)
                .param("actor", actor).update();
    }

    boolean updateSubscription(UUID id, long version, UUID plan, String status, String overridesJson, UUID actor) {
        return jdbc.sql("UPDATE platform.subscriptions SET plan_id = :plan, status = :status, "
                        + "limit_overrides_json = CAST(:overrides AS jsonb), updated_by = :actor, version = version + 1 "
                        + "WHERE subscription_id = :id AND version = :version")
                .param("id", id).param("version", version).param("plan", plan).param("status", status)
                .param("overrides", overridesJson).param("actor", actor).update() == 1;
    }

    // ---- plans ---------------------------------------------------------------------------------------------------

    Optional<PlanRow> defaultPlan() {
        return jdbc.sql("SELECT " + PLAN_COLUMNS + " FROM platform.subscription_plans WHERE code = 'DEFAULT'")
                .query(SubscriptionRepository::plan).optional();
    }

    Optional<PlanRow> plan(UUID id) {
        return jdbc.sql("SELECT " + PLAN_COLUMNS + " FROM platform.subscription_plans WHERE plan_id = :id")
                .param("id", id).query(SubscriptionRepository::plan).optional();
    }

    Optional<PlanRow> planLocked(UUID id) {
        return jdbc.sql("SELECT " + PLAN_COLUMNS + " FROM platform.subscription_plans WHERE plan_id = :id FOR UPDATE")
                .param("id", id).query(SubscriptionRepository::plan).optional();
    }

    List<PlanRow> plans(String status) {
        return jdbc.sql("SELECT " + PLAN_COLUMNS + " FROM platform.subscription_plans "
                        + "WHERE (CAST(:status AS text) IS NULL OR status = CAST(:status AS text)) ORDER BY (code = 'DEFAULT') DESC, name, code")
                .param("status", status).query(SubscriptionRepository::plan).list();
    }

    long subscribers(UUID plan) {
        return jdbc.sql("SELECT count(*) FROM platform.subscriptions WHERE plan_id = :plan AND status IN ('TRIAL', 'ACTIVE', 'SUSPENDED')")
                .param("plan", plan).query(Long.class).single();
    }

    UUID insertPlan(String code, String name, String description, String limitsJson, UUID actor) {
        return jdbc.sql("INSERT INTO platform.subscription_plans (code, name, description, limits_json, created_by, updated_by) "
                        + "VALUES (:code, :name, :description, CAST(:limits AS jsonb), :actor, :actor) RETURNING plan_id")
                .param("code", code).param("name", name).param("description", description).param("limits", limitsJson)
                .param("actor", actor).query(UUID.class).single();
    }

    boolean updatePlan(UUID id, long version, String name, String description, String limitsJson, String status, UUID actor) {
        return jdbc.sql("UPDATE platform.subscription_plans SET name = :name, description = :description, "
                        + "limits_json = CAST(:limits AS jsonb), status = :status, updated_by = :actor, version = version + 1 "
                        + "WHERE plan_id = :id AND version = :version")
                .param("id", id).param("version", version).param("name", name).param("description", description)
                .param("limits", limitsJson).param("status", status).param("actor", actor).update() == 1;
    }

    // ---- what quotas compare with --------------------------------------------------------------------------------

    /** People who hold or are about to hold a seat: invited or active members (deactivated ones are free again). */
    long countUsers(UUID tenant) {
        return jdbc.sql("SELECT count(*) FROM identity.tenant_users WHERE tenant_id = :tenant AND status IN ('INVITED', 'ACTIVE')")
                .param("tenant", tenant).query(Long.class).single();
    }

    long countKnowledgeBases(UUID tenant) {
        return jdbc.sql("SELECT count(*) FROM knowledge.knowledge_bases WHERE tenant_id = :tenant AND status <> 'ARCHIVED'")
                .param("tenant", tenant).query(Long.class).single();
    }

    long countAssistants(UUID tenant) {
        return jdbc.sql("SELECT count(*) FROM assistant.assistants WHERE tenant_id = :tenant AND status <> 'ARCHIVED'")
                .param("tenant", tenant).query(Long.class).single();
    }

    long countDocuments(UUID tenant) {
        return jdbc.sql("SELECT count(*) FROM knowledge.documents WHERE tenant_id = :tenant AND status <> 'DELETED'").param("tenant", tenant).query(Long.class).single();
    }

    long storedBytes(UUID tenant) {
        return jdbc.sql("SELECT coalesce(sum(size_bytes), 0) FROM knowledge.document_versions WHERE tenant_id = :tenant AND object_deleted_at IS NULL")
                .param("tenant", tenant).query(Long.class).single();
    }
}
