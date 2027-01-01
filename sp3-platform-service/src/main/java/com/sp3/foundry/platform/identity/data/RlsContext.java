package com.sp3.foundry.platform.identity.data;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sets the transaction-local PostgreSQL settings that the row-level-security policies of V10 read
 * (sp3.tenant_id, sp3.user_id, sp3.platform_scope). The values come only from verified authentication or
 * server-side lookups, never from request data. MANDATORY: the settings must live in the caller's transaction,
 * otherwise they would not apply to the statements that follow.
 */
@Component
public class RlsContext {

    private final JdbcClient jdbc;

    public RlsContext(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void apply(UUID tenantId, UUID userId, boolean platformScope) {
        jdbc.sql("SELECT set_config('sp3.tenant_id', :tenant, true), set_config('sp3.user_id', :user, true), "
                        + "set_config('sp3.platform_scope', :platform, true)")
                .param("tenant", tenantId == null ? "" : tenantId.toString())
                .param("user", userId == null ? "" : userId.toString())
                .param("platform", platformScope ? "on" : "")
                .query().listOfRows();
    }

    /**
     * For the retention job only (EPIC-11): works on one tenant (or none, to list the tenants that have a retention period) and sets
     * sp3.retention_job, which the delete policies of V31 require. The database still deletes only rows older than the tenant's own
     * period and never while a legal hold is active.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void applyRetentionJob(UUID tenantId) {
        jdbc.sql("SELECT set_config('sp3.tenant_id', :tenant, true), set_config('sp3.user_id', '', true), "
                        + "set_config('sp3.platform_scope', '', true), set_config('sp3.retention_job', 'on', true)")
                .param("tenant", tenantId == null ? "" : tenantId.toString())
                .query().listOfRows();
    }
}
