# EPIC-12: Monitoring and cost guide

**Status: written, not executed.** Nothing here has run against a real GCP project.

## Alerts defined in Terraform (`monitoring.tf`)
| Alert | Meaning | First action |
|---|---|---|
| API 5xx rate | Server errors on the API service | Check Cloud Run logs for the failing revision; roll back (see rollback below) |
| API p95 latency | Slow responses | Check database CPU and provider (embedding/chat) latency |
| Database CPU | Cloud SQL CPU high | Look for slow queries; consider a bigger tier |
| Database disk | Disk filling | Raise disk size; check document and chunk growth |
| Worker absent | No worker instance running | Check worker revision logs; ingestion and indexing stop while it is down |

Alert e-mail goes to the address in `alert_email` (optional). If empty, alerts only show in the console.

## Application metrics (EPIC-12 Phase 3b)
Seven gauges exist in the API and worker: `sp3.ingestion.jobs.{due,oldest.due.seconds,running,failed.last.hour}` and
`sp3.indexing.versions.{due,oldest.due.seconds,failed.last.hour}`. They leave the service only if `SP3_OTLP_METRICS_ENABLED=true` and
`SP3_OTLP_METRICS_URL` points to an OpenTelemetry collector. **No collector is provisioned**, so no alert on these metrics is defined.
Suggested thresholds once a collector exists (proposals, not decisions): oldest due job older than 15 minutes; any failures in the last hour for 3 consecutive checks.

## Logs
Cloud Run writes container logs to Cloud Logging. By design they contain no chunk text, questions, answers, vectors, instructions or credentials.
Do not add log sinks that copy request bodies.

## Rollback
The deploy workflow restores the previous revision automatically when the smoke test fails. Manual rollback:
`gcloud run services update-traffic <service> --region <region> --to-revisions=<previous-revision>=100`.
Database migrations are not rolled back; every migration must therefore work with both the old and the new application version.

## Backup and restore
Cloud SQL has automated daily backups and point-in-time recovery (enabled by Terraform). A backup that was never restored is not a backup:
restore into a NEW instance (`gcloud sql backups restore` or clone with `--point-in-time`), run `database/02-validate-deployment.sql`,
check row counts, then delete the test instance. Document bucket versioning keeps overwritten/deleted files; the noncurrent-version
lifetime (`documents_noncurrent_days`) is empty until you give a period. Record the date of your first restore test.

## Cost
Main cost drivers, largest first (no prices quoted: check the current GCP price list for your region):
1. Cloud SQL instance (runs 24 h; tier and high availability setting) and its disk and backups.
2. Worker Cloud Run service: one instance always allocated (`cpu_idle=false`), so it bills continuously.
3. Cloud Run API and UI services: billed by use; `min instances` above zero adds a standing cost.
4. Storage for documents and backups; Artifact Registry images; Secret Manager access; logging volume.
5. Embedding and chat provider charges (outside GCP): see usage records per tenant.

Budget: set `billing_account_id` and `budget_amount` in the tfvars to create a budget with 50/90/100 percent e-mail thresholds.
Amounts are your decision (G-12); a budget alerts, it does not stop spending.
Cheap staging: smallest Cloud SQL tier, no HA, `worker_instances = 1`, UI min instances 0.
