-- EPIC-11 / V31: permissions, least-privilege grants and row-level security for audit and governance.
--   PLATFORM_AUDIT_READ         platform administrator: read the platform audit trail and the audit trail of any tenant (every such read is audited).
--   PLATFORM_GOVERNANCE_MANAGE  platform administrator: set the retention bounds, place and lift a legal hold on any tenant.
--   TENANT_AUDIT_READ           tenant owner, admin: read and export the audit trail of the own tenant.
--   TENANT_GOVERNANCE_READ      tenant owner, admin: view retention periods and legal hold of the own tenant.
--   TENANT_GOVERNANCE_MANAGE    tenant owner: set retention periods, place and lift a legal hold, permanently delete archived documents.
-- Row-level security is defence in depth; the service layer still authorises every request.

INSERT INTO identity.permissions (code, scope, description) VALUES
    ('PLATFORM_AUDIT_READ',        'PLATFORM', 'Read the platform audit trail and the audit trail of any tenant'),
    ('PLATFORM_GOVERNANCE_MANAGE', 'PLATFORM', 'Set the platform retention bounds and place or lift a legal hold on any tenant'),
    ('TENANT_AUDIT_READ',          'TENANT',   'Read and export the audit trail of the own tenant'),
    ('TENANT_GOVERNANCE_READ',     'TENANT',   'View the retention periods and the legal hold of the own tenant'),
    ('TENANT_GOVERNANCE_MANAGE',   'TENANT',   'Set retention periods, place or lift a legal hold and permanently delete archived documents of the own tenant');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'PLATFORM'
FROM identity.roles r JOIN identity.permissions p ON p.code IN ('PLATFORM_AUDIT_READ', 'PLATFORM_GOVERNANCE_MANAGE')
WHERE r.code = 'PLATFORM_ADMIN';

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code IN ('TENANT_AUDIT_READ', 'TENANT_GOVERNANCE_READ')
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code = 'TENANT_GOVERNANCE_MANAGE'
WHERE r.code = 'TENANT_OWNER';

-- ---------------------------------------------------------------------------------------------------------------------
-- grants. The audit log keeps SELECT and INSERT only (V5): nobody changes or deletes an audit row, and there is no purge.
-- ---------------------------------------------------------------------------------------------------------------------
GRANT SELECT, INSERT, UPDATE ON governance.retention_bounds TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON governance.retention_policies TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON governance.legal_holds TO ${app_role};
GRANT EXECUTE ON FUNCTION governance.legal_hold_active(UUID) TO ${app_role};
-- the retention job deletes usage records; the policy below and the trigger of V30 decide which rows
GRANT DELETE ON usage.usage_records TO ${app_role};
-- housekeeping of old invitations; the trigger of V30 allows only rows expired for more than 30 days
GRANT DELETE ON identity.invitations TO ${app_role};

ALTER TABLE governance.audit_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE governance.retention_bounds ENABLE ROW LEVEL SECURITY;
ALTER TABLE governance.retention_policies ENABLE ROW LEVEL SECURITY;
ALTER TABLE governance.legal_holds ENABLE ROW LEVEL SECURITY;

-- audit log: anyone may append (a failed sign-in has no tenant and no user yet); reading is limited to the own tenant, and
-- platform scope also sees the events that belong to no tenant.
CREATE POLICY audit_logs_insert ON governance.audit_logs FOR INSERT TO ${app_role} WITH CHECK (true);
CREATE POLICY audit_logs_select ON governance.audit_logs FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');

-- retention bounds: everybody reads them (the owner needs them to validate a period), only platform scope writes
CREATE POLICY retention_bounds_select ON governance.retention_bounds FOR SELECT TO ${app_role} USING (true);
CREATE POLICY retention_bounds_update ON governance.retention_bounds FOR UPDATE TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');

-- retention periods: the owner writes the own tenant only; platform scope reads; the retention job reads all to find its work
CREATE POLICY retention_policies_select ON governance.retention_policies FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on'
        OR current_setting('sp3.retention_job', true) = 'on');
CREATE POLICY retention_policies_insert ON governance.retention_policies FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY retention_policies_update ON governance.retention_policies FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

-- legal hold: placed and lifted by the tenant owner (own tenant) or by a platform administrator (any tenant)
CREATE POLICY legal_holds_select ON governance.legal_holds FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on'
        OR current_setting('sp3.retention_job', true) = 'on');
CREATE POLICY legal_holds_insert ON governance.legal_holds FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
             OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY legal_holds_update ON governance.legal_holds FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
             OR current_setting('sp3.platform_scope', true) = 'on');

-- ---------------------------------------------------------------------------------------------------------------------
-- retention job: a delete policy per table. The job works one tenant at a time (sp3.tenant_id) with sp3.retention_job = 'on'.
-- A row can go only if the tenant explicitly set a period, the row is older than it, and no legal hold is active.
-- ---------------------------------------------------------------------------------------------------------------------
CREATE POLICY conversations_retention_delete ON conversation.conversations FOR DELETE TO ${app_role}
    USING (current_setting('sp3.retention_job', true) = 'on'
       AND tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND NOT governance.legal_hold_active(tenant_id)
       AND EXISTS (SELECT 1 FROM governance.retention_policies rp
                   WHERE rp.tenant_id = conversations.tenant_id AND rp.conversation_days IS NOT NULL
                     AND conversations.last_message_at < now() - make_interval(days => rp.conversation_days)));
-- the job also needs to see the rows it deletes
CREATE POLICY conversations_retention_select ON conversation.conversations FOR SELECT TO ${app_role}
    USING (current_setting('sp3.retention_job', true) = 'on'
       AND tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY usage_records_retention_delete ON usage.usage_records FOR DELETE TO ${app_role}
    USING (current_setting('sp3.retention_job', true) = 'on'
       AND tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND NOT governance.legal_hold_active(tenant_id)
       AND EXISTS (SELECT 1 FROM governance.retention_policies rp
                   WHERE rp.tenant_id = usage_records.tenant_id AND rp.usage_record_days IS NOT NULL
                     AND usage_records.occurred_at < now() - make_interval(days => rp.usage_record_days)));

-- a person's own deletion of a conversation (EPIC-09) is refused while a legal hold is active. This replaces the policy of V27.
-- BEHAVIOUR CHANGE to flag: under a hold the "delete conversation" action returns no row and the application reports it.
DROP POLICY conversations_delete ON conversation.conversations;
CREATE POLICY conversations_delete ON conversation.conversations FOR DELETE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
       AND user_id = nullif(current_setting('sp3.user_id', true), '')::uuid
       AND NOT governance.legal_hold_active(tenant_id));
