-- EPIC-01 / V4: governance.audit_logs (decision D-07: minimal table owned here, extended by EPIC-11).
-- Columns follow DATABASE.md; 'details_json' is a proposed addition to carry from/to status and reason.
-- 'outcome' values are a proposal (SUCCESS, FAILURE, DENIED); EPIC-11 may extend the list through a migration.
-- tenant_id is nullable so platform-level events that belong to no tenant can be recorded later.
-- actor_user_id is nullable for system actors. No FK to identity.users until EPIC-02 exists.

CREATE TABLE governance.audit_logs (
    audit_id      UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     UUID          REFERENCES platform.tenants (tenant_id) ON DELETE RESTRICT,
    actor_user_id UUID,
    action        VARCHAR(100)  NOT NULL,
    resource_type VARCHAR(100)  NOT NULL,
    resource_id   VARCHAR(100),
    outcome       VARCHAR(30)   NOT NULL,
    details_json  JSONB         NOT NULL DEFAULT '{}'::jsonb,
    trace_id      VARCHAR(100),
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT ck_audit_logs_outcome CHECK (outcome IN ('SUCCESS', 'FAILURE', 'DENIED'))
);

CREATE INDEX idx_audit_logs_tenant_created_at ON governance.audit_logs (tenant_id, created_at DESC);
CREATE INDEX idx_audit_logs_resource ON governance.audit_logs (resource_type, resource_id, created_at DESC);

-- Append-only: no UPDATE, DELETE or TRUNCATE for anyone, including the table owner (SECURITY_AND_GOVERNANCE.md §7).
-- Retention/archival will be handled by a controlled, separately approved process in EPIC-11.
CREATE FUNCTION governance.reject_audit_mutation() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'governance.audit_logs is append-only (% rejected)', TG_OP
        USING ERRCODE = 'insufficient_privilege';
END;
$$;

CREATE TRIGGER trg_audit_logs_no_update_delete
    BEFORE UPDATE OR DELETE ON governance.audit_logs
    FOR EACH ROW EXECUTE FUNCTION governance.reject_audit_mutation();

CREATE TRIGGER trg_audit_logs_no_truncate
    BEFORE TRUNCATE ON governance.audit_logs
    FOR EACH STATEMENT EXECUTE FUNCTION governance.reject_audit_mutation();
