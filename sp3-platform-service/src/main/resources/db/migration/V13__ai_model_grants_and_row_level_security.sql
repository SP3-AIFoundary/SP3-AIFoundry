-- EPIC-03 / V13: least-privilege grants for the runtime role and row-level security on the ai_model schema.
-- The runtime role (Flyway placeholder app_role) is not a superuser, owns nothing and has no BYPASSRLS, so the policies
-- apply to it. RLS is defence in depth: the service layer still authorises every request.
--
-- Rules, using the same transaction-local settings as V10:
--   * Providers, catalogue and secret references can be READ by any request context (the gateway needs them to serve a
--     tenant request), but only WRITTEN inside a platform-scoped transaction (sp3.platform_scope = 'on').
--   * A tenant sees only its own model configurations; only a platform-scoped transaction writes them.
--   * Nothing here is ever deleted (DISABLED / enabled = false are the end states), so DELETE is not granted.

GRANT USAGE ON SCHEMA ai_model TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON ai_model.model_providers, ai_model.model_catalog,
      ai_model.provider_secret_refs, ai_model.tenant_model_configs TO ${app_role};

ALTER TABLE ai_model.model_providers      ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_model.model_catalog        ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_model.provider_secret_refs ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_model.tenant_model_configs ENABLE ROW LEVEL SECURITY;

CREATE POLICY model_providers_select ON ai_model.model_providers FOR SELECT TO ${app_role} USING (true);
CREATE POLICY model_providers_insert ON ai_model.model_providers FOR INSERT TO ${app_role}
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY model_providers_update ON ai_model.model_providers FOR UPDATE TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');

CREATE POLICY model_catalog_select ON ai_model.model_catalog FOR SELECT TO ${app_role} USING (true);
CREATE POLICY model_catalog_insert ON ai_model.model_catalog FOR INSERT TO ${app_role}
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY model_catalog_update ON ai_model.model_catalog FOR UPDATE TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');

CREATE POLICY provider_secret_refs_select ON ai_model.provider_secret_refs FOR SELECT TO ${app_role} USING (true);
CREATE POLICY provider_secret_refs_insert ON ai_model.provider_secret_refs FOR INSERT TO ${app_role}
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY provider_secret_refs_update ON ai_model.provider_secret_refs FOR UPDATE TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');

CREATE POLICY tenant_model_configs_select ON ai_model.tenant_model_configs FOR SELECT TO ${app_role}
    USING (tenant_id = nullif(current_setting('sp3.tenant_id', true), '')::uuid
        OR current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY tenant_model_configs_insert ON ai_model.tenant_model_configs FOR INSERT TO ${app_role}
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');
CREATE POLICY tenant_model_configs_update ON ai_model.tenant_model_configs FOR UPDATE TO ${app_role}
    USING (current_setting('sp3.platform_scope', true) = 'on')
    WITH CHECK (current_setting('sp3.platform_scope', true) = 'on');
