-- EPIC-01 / V1: schemas and extensions needed by tenant management.
-- Only schemas used by EPIC-01 are created. Other schemas from DATABASE_DDL_STARTER.md
-- (identity, knowledge, assistant, ...) are created by the epics that own them.
-- The 'vector' extension is intentionally NOT created here (not needed until EPIC-06, see O-003).

CREATE SCHEMA IF NOT EXISTS platform;
CREATE SCHEMA IF NOT EXISTS governance;

-- Trigram support for tenant name/slug search (decision D-11). Trusted extension on PostgreSQL 13+.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
