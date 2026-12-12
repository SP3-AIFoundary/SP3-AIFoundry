-- One-time local setup for a NATIVE PostgreSQL 16 server (no Docker). Safe to re-run.
-- Run as a superuser, passing two passwords of your choice (never commit them):
--
--   psql -U postgres -v migrator_pw="<password>" -v app_pw="<password>" -f native-postgres-setup.sql
--
-- Uses the database "SP3AIFoundry" (mixed case, so it must always be quoted in SQL; in JDBC URLs it is written as-is).
-- Creates two roles, mirroring initdb/00-roles.sh:
--   sp3_migrator  owns the database and its schemas, and is the only role Flyway should use (DDL).
--   sp3_app       runtime role used by the service. Not a superuser, owns nothing, no BYPASSRLS.
-- Migration V5 grants sp3_app its privileges; it needs this role to exist first.
-- If the database already exists it is kept, and ownership is given to sp3_migrator so Flyway can create schemas in it.

SELECT format('CREATE ROLE sp3_migrator LOGIN PASSWORD %L NOSUPERUSER NOBYPASSRLS', :'migrator_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sp3_migrator') \gexec

SELECT format('CREATE ROLE sp3_app LOGIN PASSWORD %L NOSUPERUSER NOBYPASSRLS', :'app_pw')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'sp3_app') \gexec

SELECT 'CREATE DATABASE "SP3AIFoundry" OWNER sp3_migrator'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'SP3AIFoundry') \gexec

ALTER DATABASE "SP3AIFoundry" OWNER TO sp3_migrator;
