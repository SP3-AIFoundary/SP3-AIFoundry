# EPIC-12 decisions and database (Phase 2)

## Decisions approved ("approve defaults")
G-01 keep one Java deployable. G-02 staging and production defined, parameterised. G-03 remove fallback DB passwords from `application.properties` (Phase 3, flagged patch; you then set `SP3_DB_PASSWORD` and `SP3_MIGRATOR_PASSWORD` in your IntelliJ run configuration). G-04 region: **still needed from you**. G-05 Terraform. G-06 Micrometer with OpenTelemetry export (off unless configured). G-07 workers as a separate Cloud Run service from the same image; lock for the retention job. G-08 database polling, no Cloud Tasks. G-09 private IP and Cloud SQL connector. G-10 malware scanning stays a documented limitation. G-11 UIs on Cloud Run, same origin as the API. G-12 budget mechanism only.
Local development stays unchanged (the `local` profile keeps local disk, `env:NAME` secrets and Ollama).

## Database changes
**No Flyway migration.** No table, column or grant changes are needed for deployment. New files are operational only: `sp3-deployment/gcp/database/01-roles-and-extensions.sql`, `02-validate-deployment.sql`, `README.md`.

## Evidence
| Check | Where | Result |
|---|---|---|
| `01` creates roles and database, and can be re-run | local PostgreSQL 16, run twice | passed (vector line excluded: pgvector is not installed in my sandbox) |
| `02` passes on a fully migrated database | local, V1 to V31 | all PASS except three expected FAILs here: TLS (local socket), vector extension and vector(1024) column (sandbox has no pgvector; tables were created with a stand-in type) |
| `02` catches a broken database | local, row-level security switched off on `usage.usage_records` | reported FAIL naming the table; restored afterwards |
| Everything on Cloud SQL | not run | **open: you run it and send the output** |

## Limits and open items
- pgvector availability and version on your Cloud SQL region must be confirmed by you.
- `02` does not test tenant isolation behaviour; the integration tests do that (`mvn clean verify`).
- Vector index: none exists (exact search). Measure in EPIC-13 before adding one.
