-- One-time database preparation for Cloud SQL for PostgreSQL (EPIC-12, Phase 2). NOT EXECUTED by the author: see README.md.
-- Run as the built-in "postgres" user (a member of cloudsqlsuperuser) against the instance, passing passwords from Secret Manager:
--
--   psql "host=127.0.0.1 port=5432 dbname=postgres user=postgres sslmode=require" \
--        -v migrator_pw="$SP3_MIGRATOR_PASSWORD" -v app_pw="$SP3_APP_PASSWORD" -f 01-roles-and-extensions.sql
--
-- (through the Cloud SQL Auth Proxy, private IP). Passwords are never written in this file. Safe to re-run.
-- The roles are the same as in local development: sp3_migrator owns the schemas (Flyway only); sp3_app is the runtime role.
-- sp3_app must never own tables, be a superuser or have BYPASSRLS, otherwise tenant isolation (row-level security) is bypassed.

SELECT format('CREATE ROLE sp3_migrator LOGIN PASSWORD %L NOSUPERUSER NOBYPASSRLS', :'migrator_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sp3_migrator') \gexec
SELECT format('CREATE ROLE sp3_app LOGIN PASSWORD %L NOSUPERUSER NOBYPASSRLS', :'app_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sp3_app') \gexec

-- Cloud SQL: the postgres user can only hand over ownership to a role it is a member of.
GRANT sp3_migrator TO postgres;

SELECT 'CREATE DATABASE "SP3AIFoundry" OWNER sp3_migrator'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'SP3AIFoundry') \gexec
ALTER DATABASE "SP3AIFoundry" OWNER TO sp3_migrator;

-- Extensions are created once here by the administrator, because the migrator role is not allowed to create pgvector.
-- The migrations use CREATE EXTENSION IF NOT EXISTS, which then does nothing.
\connect "SP3AIFoundry"
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;

-- The migrator must be able to use the extension types, and create schemas.
GRANT CREATE ON DATABASE "SP3AIFoundry" TO sp3_migrator;
GRANT USAGE ON SCHEMA public TO sp3_migrator, sp3_app;
-- No other role gets anything here. Migration V5 and later grant sp3_app exactly what it needs.
