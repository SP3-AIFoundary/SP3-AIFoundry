# EPIC-12 Completion report: GCP deployment and observability

## 1. Requirement mapping
| Decision | Delivered in |
|---|---|
| G-01 one Java deployable | `sp3-platform-service/Dockerfile`; API and worker are the same image |
| G-02 staging and production, separate projects | Terraform variables, `deploy.yml` environments |
| G-03 no fallback DB passwords | `application.properties`, `application-cloud.properties`, `CloudProfileRules` |
| G-05 Terraform | `sp3-deployment/gcp/terraform/` |
| G-06 metrics, OTLP off unless configured | `QueueMetrics`, `MetricsDefaultsPostProcessor` |
| G-07 worker as separate service, retention lock | `run.tf`, `AdvisoryLock`, `RetentionJob` |
| G-08 DB polling | unchanged (no Cloud Tasks) |
| G-09 private IP | `main.tf` (private Cloud SQL), JDBC `sslmode=require` |
| G-10 malware scanning stays a limitation | see section 6 |
| G-11 UIs same-origin | nginx `/api/` forwarding |
| G-12 budget mechanism only | `monitoring.tf` |
| G-04 region, projects, domain, GitHub org | **Still needed from you** (placeholders used) |

## 2. Migrations
V32 `knowledge.queue_statistics()` (counts and ages only). Plus `database/01-roles-and-extensions.sql` and `02-validate-deployment.sql` (run by hand, not Flyway).

## 3. Backend changes
Google token provider, GCS document storage, Secret Manager resolver, cloud-profile startup guards and role safety check, queue metrics, advisory lock. Details: `EPIC-12-backend-notes.md`.

## 4. Delivery assets
Three Dockerfiles, two nginx templates, Terraform (7 files), `ci.yml`, `deploy.yml`, `gcp/README.md`, `EPIC-12-monitoring-and-cost.md`.

## 5. Test and verification evidence
| Check | Result | Who ran it |
|---|---|---|
| `mvn clean verify` after Phase 3b (incl. new unit and integration tests) | green | you |
| 38 checks of the Google adapters against fake Google HTTP servers | passed | me (sandbox) |
| Roles/validation SQL on a local PostgreSQL 16 | passed (expected local FAILs: TLS, pgvector) | me (sandbox) |
| Rollout and rollback script with stubbed gcloud/curl | passed (staging, production canary, rollback) | me (sandbox) |
| `terraform validate` | **Success** | you |
| `docker build` of API, Admin UI, Studio UI | **no errors** | you |

## 6. Written but NOT executed (evidence still needed)
| Item | Command or action | Send back |
|---|---|---|
| Terraform plan and apply | `terraform plan -var-file=staging.tfvars` then apply | plan summary, apply errors |
| Secrets and DB roles | steps 3 and 4 in `gcp/README.md` | confirmation |
| Database check on Cloud SQL | `02-validate-deployment.sql` | full output (TLS and vector checks must pass) |
| Container start | `docker run` with cloud settings, or first Cloud Run revision | startup log lines (no secrets) |
| nginx forwarding | open the UI, sign in, watch `/api/` calls | success or status codes |
| CI workflow | open a pull request | run result |
| Deploy workflow | run for staging | run result, smoke test output |
| Production canary and rollback | run once with a deliberate failure in staging | run log |
| Backup restore test | see monitoring and cost guide | date and result |
| Alerts | trigger one test alert | received or not |

**Not production-ready until the rows above are filled with real evidence.**

## 7. Known limitations
- Malware scanning is a no-op (G-10).
- No e-mail sender exists: invitations are not delivered in the cloud.
- The API holds both DB passwords because it migrates at start-up (separate migration job is the better design).
- JDBC to the private IP is encrypted but the server certificate is not verified.
- No OpenTelemetry collector is provisioned, so no alerts on the `sp3.*` metrics.
- Cloud Run `allUsers` access may be blocked by organisation policy.
- A failed later service in a rollout leaves earlier services on the new version.
- Five tables without RLS remain flagged for EPIC-13.
- Run.app host format is assumed; compare Terraform outputs after first apply.

## 8. Open decisions and parked items
Region, projects, domain, GitHub org (G-04); budget amounts (G-12); rotate the DB password in git history; independent review of the authentication code; F-12 (text sent to providers); C-13 tenant picker; C-14 invitation link per user type; legal retention and archive periods; mail provider; EPIC-03 Test button approval; live Secret Manager check; min-similarity calibration questions.

## 9. Files
See `EPIC12-phase3a-backend`, `phase3b-backend`, `phase3b-autowired-fix` and `phase4-delivery-assets` patches plus this report.
