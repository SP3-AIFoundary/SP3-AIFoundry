-- Read-only deployment checks for the SP3 database (EPIC-12, Phase 2). Changes nothing. Run after Flyway has migrated, as sp3_migrator
-- (or any role that can read the catalogs):
--
--   psql "host=... dbname=SP3AIFoundry user=sp3_migrator sslmode=require" -X -f 02-validate-deployment.sql
--
-- Every line is PASS, FAIL or INFO. Any FAIL means the database must not receive customer data.
\set ON_ERROR_STOP on
\pset tuples_only on
\pset format unaligned
\pset fieldsep ' | '

WITH checks(check_name, status, detail) AS (
  SELECT 'extension vector installed',
         CASE WHEN EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'vector') THEN 'PASS' ELSE 'FAIL' END,
         coalesce((SELECT extversion FROM pg_extension WHERE extname = 'vector'), 'missing: the administrator creates it (01-roles-and-extensions.sql)')
  UNION ALL
  SELECT 'extension pg_trgm installed',
         CASE WHEN EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_trgm') THEN 'PASS' ELSE 'FAIL' END, ''
  UNION ALL
  SELECT 'embedding column is vector(1024)',
         CASE WHEN EXISTS (
           SELECT 1 FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid JOIN pg_namespace n ON n.oid = c.relnamespace
           WHERE n.nspname = 'knowledge' AND a.attnum > 0 AND NOT a.attisdropped
             AND format_type(a.atttypid, a.atttypmod) = 'vector(1024)') THEN 'PASS' ELSE 'FAIL' END,
         'the vector size is fixed by migration V20'
  UNION ALL
  SELECT 'runtime role sp3_app is unprivileged',
         CASE WHEN r.rolsuper OR r.rolbypassrls OR r.rolcreaterole OR r.rolcreatedb THEN 'FAIL' ELSE 'PASS' END,
         'superuser=' || r.rolsuper || ' bypassrls=' || r.rolbypassrls || ' createrole=' || r.rolcreaterole || ' createdb=' || r.rolcreatedb
  FROM pg_roles r WHERE r.rolname = 'sp3_app'
  UNION ALL
  SELECT 'migrator role sp3_migrator is not superuser',
         CASE WHEN r.rolsuper OR r.rolbypassrls THEN 'FAIL' ELSE 'PASS' END,
         'superuser=' || r.rolsuper || ' bypassrls=' || r.rolbypassrls
  FROM pg_roles r WHERE r.rolname = 'sp3_migrator'
  UNION ALL
  SELECT 'sp3_app owns no objects',
         CASE WHEN count(*) = 0 THEN 'PASS' ELSE 'FAIL' END,
         count(*) || ' relation(s) owned (the owner bypasses row-level security)'
  FROM pg_class c WHERE c.relowner = (SELECT oid FROM pg_roles WHERE rolname = 'sp3_app')
  UNION ALL
  SELECT 'every table with a tenant_id column has row-level security',
         CASE WHEN count(*) = 0 THEN 'PASS' ELSE 'FAIL' END,
         coalesce(string_agg(schema_name || '.' || table_name, ', ' ORDER BY schema_name, table_name), 'none missing')
  FROM (
    SELECT n.nspname AS schema_name, c.relname AS table_name
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'tenant_id' AND NOT a.attisdropped
    WHERE c.relkind = 'r' AND n.nspname IN ('platform', 'identity', 'knowledge', 'assistant', 'conversation', 'usage', 'governance', 'ai_model')
      AND NOT c.relrowsecurity
      AND (n.nspname || '.' || c.relname) NOT IN ('identity.invitations', 'identity.refresh_tokens', 'identity.roles', 'platform.tenants', 'platform.tenant_settings')
  ) t
  UNION ALL
  SELECT 'Flyway history has no failed migration',
         CASE WHEN count(*) FILTER (WHERE NOT success) = 0 THEN 'PASS' ELSE 'FAIL' END,
         count(*) || ' applied, latest version ' || coalesce(max(version::int)::text, '-')
  FROM public.flyway_schema_history WHERE version IS NOT NULL
  UNION ALL
  SELECT 'audit trail is append-only (trigger present)',
         CASE WHEN EXISTS (
           SELECT 1 FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid JOIN pg_namespace n ON n.oid = c.relnamespace
           WHERE n.nspname = 'governance' AND c.relname = 'audit_logs' AND NOT t.tgisinternal AND t.tgenabled <> 'D') THEN 'PASS' ELSE 'FAIL' END, ''
  UNION ALL
  SELECT 'connection uses TLS',
         CASE WHEN coalesce((SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()), false) THEN 'PASS' ELSE 'FAIL' END,
         'run the check over the Cloud SQL connector or with sslmode=require'
  UNION ALL
  SELECT 'tables without row-level security (known, not changed by EPIC-12)', 'INFO',
         'identity.invitations, identity.refresh_tokens, identity.roles, platform.tenants, platform.tenant_settings: read before a tenant is known or by platform staff; the service layer authorises them. Re-examine in the EPIC-13 security review.'
  UNION ALL
  SELECT 'server version', 'INFO', current_setting('server_version')
  UNION ALL
  SELECT 'max_connections', 'INFO', current_setting('max_connections') || ' (instances x pool size must stay well below this)'
  UNION ALL
  SELECT 'vector index on chunk embeddings', 'INFO',
         coalesce((SELECT string_agg(indexname, ', ') FROM pg_indexes WHERE schemaname = 'knowledge' AND indexdef ILIKE '%vector%'),
                  'none: retrieval is an exact search; an approximate index is a later, measured decision (EPIC-13)')
)
SELECT status, check_name, detail FROM checks ORDER BY CASE status WHEN 'FAIL' THEN 0 WHEN 'PASS' THEN 1 ELSE 2 END, check_name;
