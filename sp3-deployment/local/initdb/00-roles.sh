#!/bin/bash
# Creates the two application roles for local development.
#  - sp3_migrator: owns the schemas and runs Flyway (DDL).
#  - sp3_app:      runtime role used by the service. It is NOT a superuser, does not own tables
#                  and does not have BYPASSRLS, so it can never bypass row-level security later.
# Passwords come from environment variables; nothing is hardcoded.
set -euo pipefail

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v migrator_pw="$SP3_MIGRATOR_PASSWORD" -v app_pw="$SP3_APP_PASSWORD" <<'EOSQL'
CREATE ROLE sp3_migrator LOGIN PASSWORD :'migrator_pw' NOSUPERUSER NOBYPASSRLS CREATEROLE;
CREATE ROLE sp3_app      LOGIN PASSWORD :'app_pw'      NOSUPERUSER NOBYPASSRLS;
GRANT CREATE ON DATABASE "SP3AIFoundry" TO sp3_migrator;
-- pg_trgm is a trusted extension on PostgreSQL 13+, so the migrator can create it.
EOSQL
