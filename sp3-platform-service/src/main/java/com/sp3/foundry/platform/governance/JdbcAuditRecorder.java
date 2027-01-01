package com.sp3.foundry.platform.governance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sp3.foundry.platform.common.web.TraceContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Append-only writer for governance.audit_logs (V4). EPIC-11: details pass the {@link AuditDetailsGuard} first. */
@Component
public class JdbcAuditRecorder implements AuditRecorder {

    private static final String INSERT = """
            INSERT INTO governance.audit_logs
                (tenant_id, actor_user_id, action, resource_type, resource_id, outcome, details_json, trace_id)
            VALUES
                (:tenantId, :actorUserId, :action, :resourceType, :resourceId, :outcome, CAST(:details AS jsonb), :traceId)
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public JdbcAuditRecorder(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** MANDATORY: fails fast if someone calls it outside a business transaction. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEvent event) {
        insert(event);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordIndependently(AuditEvent event) {
        insert(event);
    }

    private void insert(AuditEvent e) {
        jdbc.sql(INSERT)
                .param("tenantId", e.tenantId())
                .param("actorUserId", e.actorUserId())
                .param("action", e.action())
                .param("resourceType", e.resourceType())
                .param("resourceId", e.resourceId())
                .param("outcome", e.outcome().name())
                .param("details", toJson(e))
                .param("traceId", TraceContext.current())
                .update();
    }

    private String toJson(AuditEvent e) {
        try {
            return mapper.writeValueAsString(AuditDetailsGuard.sanitize(e.action(), e.details()));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Audit details could not be serialised", ex);
        }
    }
}
