-- EPIC-10 / V29: permissions, least-privilege grants and row-level security for plans, subscriptions and usage (decision U-13).
--   PLATFORM_PLAN_MANAGE      platform administrator: create and edit plans, assign plans and overrides, change subscription status.
--   PLATFORM_USAGE_READ       platform administrator: view usage totals of any tenant (no content exists in them).
--   TENANT_SUBSCRIPTION_READ  tenant owner, admin: view the own plan, limits and current use.
--   TENANT_USAGE_READ         tenant owner, admin: view usage per day, user, assistant and model of the own tenant.
-- A person's own usage needs no permission (the application returns only the caller's rows).
-- Row-level security is defence in depth only; the service layer still authorises every request:
--   * plans and subscriptions are WRITTEN only inside a platform-scoped transaction (sp3.platform_scope = 'on'), so a tenant can never
--     change its own plan or limits, even through a bug; a tenant READS its own subscription and the plan it points at (and the
--     DEFAULT plan), never another tenant's negotiated plan.
--   * usage rows are written and read inside the tenant's own context; platform operators read only the daily totals.
--   * usage records cannot be changed or deleted (no UPDATE or DELETE right, and a trigger in V28).

INSERT INTO identity.permissions (code, scope, description) VALUES
    ('PLATFORM_PLAN_MANAGE',     'PLATFORM', 'Create, edit and retire subscription plans, assign plans to tenants, set limit overrides and change subscription status'),
    ('PLATFORM_USAGE_READ',      'PLATFORM', 'View the model usage totals of any tenant (counts, tokens and estimated cost, never content)'),
    ('TENANT_SUBSCRIPTION_READ', 'TENANT',   'View the plan, limits and current use of the own tenant'),
    ('TENANT_USAGE_READ',        'TENANT',   'View the model usage of the own tenant per day, user, assistant and model (never content)');

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'PLATFORM'
FROM identity.roles r JOIN identity.permissions p ON p.code IN ('PLATFORM_PLAN_MANAGE', 'PLATFORM_USAGE_READ')
WHERE r.code = 'PLATFORM_ADMIN';

INSERT INTO identity.role_permissions (role_id, permission_id, scope)
SELECT r.role_id, p.permission_id, 'TENANT'
FROM identity.roles r JOIN identity.permissions p ON p.code IN ('TENANT_SUBSCRIPTION_READ', 'TENANT_USAGE_READ')
WHERE r.code IN ('TENANT_OWNER', 'TENANT_ADMIN');

-- plans and subscriptions are never deleted: retire or end them
GRANT SELECT, INSERT, UPDATE ON platform.subscription_plans TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON platform.subscriptions TO ${app_role};

GRANT USAGE ON SCHEMA usage TO ${app_role};
GRANT SELECT, INSERT ON usage.usage_records TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON usage.usage_daily TO ${app_role};
-- old minute windows are purged by a maintenance task, so DELETE is granted on this table only
GRANT SELECT, INSERT, UPDATE, DELETE ON usage.rate_counters TO ${app_role};

ALTER TABLE platform.subscription_plans ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.subscriptions ENABLE ROW LEVEL SECURITY;
ALTER TABLE usage.usage_records ENABLE ROW LEVEL SECURITY;
ALTER TABLE usage.usage_daily ENABLE ROW LEVEL SECURITY;
ALTER TABLE usage.rate_counters ENABLE ROW LEVEL SECURITY;

-- subscriptions
CREATE POLICY subscriptions_select ON platform.subscriptions FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY subscriptions_insert ON platform.subscriptions FOR INSERT TO ${app_role}
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY subscriptions_update ON platform.subscriptions FOR UPDATE TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');

-- plans: platform operators see all; a tenant sees the DEFAULT plan and the plan of its own subscriptions only
CREATE POLICY subscription_plans_select ON platform.subscription_plans FOR SELECT TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on'
        OR code = 'DEFAULT'
        OR EXISTS (SELECT 1 FROM platform.subscriptions s
                   WHERE s.plan_id = subscription_plans.plan_id
                     AND s.tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid));
CREATE POLICY subscription_plans_insert ON platform.subscription_plans FOR INSERT TO ${app_role}
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY subscription_plans_update ON platform.subscription_plans FOR UPDATE TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');

-- usage records: the tenant's own context only (platform operators read the daily totals, not the per-request rows)
CREATE POLICY usage_records_select ON usage.usage_records FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY usage_records_insert ON usage.usage_records FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY usage_daily_select ON usage.usage_daily FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY usage_daily_insert ON usage.usage_daily FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY usage_daily_update ON usage.usage_daily FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);

CREATE POLICY rate_counters_select ON usage.rate_counters FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY rate_counters_insert ON usage.rate_counters FOR INSERT TO ${app_role}
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
CREATE POLICY rate_counters_update ON usage.rate_counters FOR UPDATE TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid);
-- the purge task runs without a tenant in force, so it may delete expired windows of any tenant, but only expired ones
CREATE POLICY rate_counters_delete ON usage.rate_counters FOR DELETE TO ${app_role}
    USING (window_start < now() - interval '1 hour');

REVOKE ALL ON FUNCTION platform.guard_subscription_plans() FROM PUBLIC;
REVOKE ALL ON FUNCTION platform.guard_subscriptions() FROM PUBLIC;
REVOKE ALL ON FUNCTION usage.reject_usage_record_change() FROM PUBLIC;
