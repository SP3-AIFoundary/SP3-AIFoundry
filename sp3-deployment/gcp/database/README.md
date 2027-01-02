# Cloud SQL database preparation (EPIC-12, Phase 2)

**Status: written, not executed on Cloud SQL.** The scripts were tested on a local PostgreSQL 16 (see `sp3-documentation/EPIC-12-decisions-and-database.md` for what was and was not covered). Nothing here contains a password.

## Instance requirements (for your Terraform or console)
- PostgreSQL 16 (or the newest version Cloud SQL supports with **pgvector**; confirm with `gcloud sql instances describe` and the supported-extensions list for your region).
- **Private IP only**, no public IP. Connections through the Cloud SQL Auth Proxy or the connector, with TLS.
- Automated backups and **point-in-time recovery** on. High availability for production (staging may go without).
- Deletion protection on for production. Flags: `max_connections` sized as (API instances + worker instances) x pool size, with headroom; log slow statements (`log_min_duration_statement`).
- Region: yours (decision G-04); choose it for data residency first.

## Order of work
1. Create the instance and the `postgres` password (keep it in Secret Manager, not in files).
2. Create three secrets in Secret Manager: migrator password, app password, and (already planned) the JWT signing key material. Generate random values; never reuse local ones.
3. Run `01-roles-and-extensions.sql` once as `postgres` (commands are in the file header). It creates `sp3_migrator` and `sp3_app`, the database `SP3AIFoundry`, and the `vector` and `pg_trgm` extensions.
4. Start the service once with the **migrator** credentials for Flyway (Flyway uses `SP3_MIGRATOR_USER` / `SP3_MIGRATOR_PASSWORD`; the runtime connects as `sp3_app`). Migrations V1 to V31 must complete.
5. Run `02-validate-deployment.sql` as `sp3_migrator`. **Every line must be PASS or INFO**; send me the output.

## Things to know
- The migrator is **not** allowed to create pgvector on Cloud SQL, which is why step 3 creates it first. Migration V20 already works with this (`IF NOT EXISTS`).
- `sp3_app` must never own tables: the owner bypasses row-level security. The validation script checks this.
- The API must connect as `sp3_app`, never as `sp3_migrator` or `postgres`. A start-up guard for this comes in Phase 3.
- Five tables have no row-level security today (listed in the script output as INFO); this is existing behaviour, flagged for the EPIC-13 security review.
- The check "connection uses TLS" fails over a local socket by design; it must PASS on Cloud SQL.
