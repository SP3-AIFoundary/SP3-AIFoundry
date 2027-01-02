# EPIC-12 GCP deployment and observability: Phase 1 analysis and plan

Status: analysis only. **Nothing is built.** Decisions G-01 to G-12 need your answer (or "approve defaults").
Sources: `DEPLOYMENT_GCP.md`, the operational monitoring list, the CI/CD sequence, the architecture and risk sections of the consolidated documentation, and the code as it is today.

**Important limit:** I have no GCP project, no network access to GCP and no Docker in my sandbox. I can write container files, deployment scripts, configuration and runbooks, and test the application changes, but **I cannot deploy or test anything in GCP.** Every cloud artefact will be marked "written, not executed" until you run it and send me the output. I will not claim a working deployment without that evidence.

## 1. Requirements
| ID | Requirement | Source |
|---|---|---|
| R-01 | Run the Java API on Cloud Run; avoid Kubernetes and Kafka | DEPLOYMENT_GCP 1, 2 |
| R-02 | Cloud SQL PostgreSQL with pgvector validated | 2, 6 |
| R-03 | Original documents in Cloud Storage: tenant-scoped names, no public access, lifecycle rules | 5 |
| R-04 | Secrets in Secret Manager; images in Artifact Registry | 2 |
| R-05 | Separate environments (dev, test, staging, production); production in a separate project; no shared secrets or data | 3 |
| R-06 | One service account per deployable, least privilege; private DB access; managed TLS; protected admin endpoints | 4 |
| R-07 | Backups, point-in-time recovery and a tested restore | 6 |
| R-08 | CI/CD: build, test, static analysis, dependency scan, image build and scan, publish, deploy to non-production, smoke tests, approval for production, controlled rollout, health check and rollback | 7 |
| R-09 | Monitoring: request rate, errors, latency; provider errors; ingestion queue depth and job age; processing failures; DB load and connections; retrieval latency; tokens and cost per tenant; quota exhaustion; authentication failures | 8 |
| R-10 | Budgets and alerts; cost per tenant | 9 |
| R-11 | Containerised services and externalised configuration (private deployment stays a roadmap item, not a promise) | 10 |

**Not this epic:** penetration testing, load tests, performance targets and AI evaluation (EPIC-13), legal text, a Python AI runtime (see G-01).

## 2. What exists and what is missing
**Exists**
- Structured JSON logs (ECS) with a trace id on every request and in every error body (`TraceIdFilter`). Actuator exposes `health` only, details hidden.
- Configuration by environment variables; runtime and migrator database roles are separate; Flyway migrations run at start-up with the migrator role.
- Local development only: `sp3-deployment/local` (Docker Compose Postgres, role scripts).
- Usage records per tenant (EPIC-10) already hold tokens and counts, the basis for cost per tenant.

**Missing, and each is a blocker for a real deployment**
1. **No Dockerfile or image build** for the API or for the two Angular apps, and no CI pipeline.
2. **Document storage has only a local-disk adapter**, which refuses to start outside the `local` profile. Without a Cloud Storage adapter, **no document can be uploaded in the cloud.**
3. **Secret references only resolve `env:NAME`** in the local profile. Model provider keys cannot be used in the cloud until a Secret Manager resolver exists (postponed earlier; it is now required).
4. **`application.properties` contains a default database password** (`Sanjay@c1312`, for the runtime and migrator users). That password is in git history. A cloud deployment must not start with a fallback password: the fallback must be removed so the service fails when the variable is missing. This changes a properties file you own, so **I need your approval (G-03)**. Rotating the password remains yours to do.
5. **The Ollama adapter is local only.** In the cloud the chat and embedding providers are the external ones already built (OpenAI, Anthropic, Gemini, NVIDIA). Their egress and data-protection position is your decision (open item F-12).
6. **Background work runs inside the API process**: the ingestion worker and the indexing worker poll every 5 seconds, and the retention job uses a daily cron. On Cloud Run, an instance with no traffic may be stopped or scaled to zero, so polling stops; and with several instances, every instance polls and runs the cron. Job claiming in the database is already safe for several pollers (to be re-verified, see below), but the retention job has no lock of its own.
7. **Health is one endpoint.** Cloud Run needs start-up and liveness checks; readiness should include the database but must not leak details.
8. **No metrics.** Only logs exist. No Micrometer registry, no counters for queue depth, job age, provider errors, latency histograms or quota events. The Angular apps have no container or static hosting plan. Admin endpoints (actuator) have no protection plan.
9. **Infrastructure is not described as code anywhere.**
10. **No backup, restore, or rollback procedure is written.**
11. **pgvector on Cloud SQL is not validated**, and the vector index size and rebuild procedure are not written.

## 3. Proposed plan (phases)
- **Phase 2 "Database":** Cloud SQL requirements and a validation script (extensions, roles, RLS with the non-owner application role, pgvector, Flyway run); document any migration needs. Expected: no new tables.
- **Phase 3 "Backend":** Cloud Storage adapter; Secret Manager resolver; production profile with no fallbacks for secrets; split health (liveness, readiness); worker mode switch (API only, worker only, or both) and a database lock for the retention job; Micrometer metrics with the monitoring list above, exported through the Prometheus endpoint or OpenTelemetry (G-06); trace correlation fields for Cloud Logging; graceful shutdown; tests.
- **Phase 4 "Delivery assets" (replaces the Angular step):** Dockerfiles (API, Admin UI, Studio UI), infrastructure as code for the chosen tool (G-05), GitHub Actions pipeline with workload identity federation, dashboards and alert definitions, budget alerts. The UIs get a runtime configuration approach instead of build-time API URLs if needed.
- **Phase 5 "Verification and runbooks":** deployment guide, environment matrix, IAM table, backup and restore runbook, rollback runbook, monitoring guide, cost guide, completion report. Everything I cannot execute is listed with the exact commands for you to run and the evidence I need back.

## 4. Decisions needed (defaults in bold)
| ID | Decision | Options | Default |
|---|---|---|---|
| G-01 | The documents describe a separate **Python AI runtime**. Today retrieval, RAG and model calls run inside the Java service. | (a) keep one Java deployable; (b) build a Python service | **(a)**. Splitting now would be a large change to finished epics and is not needed for the demo. It stays an open roadmap item. |
| G-02 | Environments to define now | (a) staging and production; (b) dev, test, staging, production | **(a) as definitions, parameterised so dev and test are the same code with other values.** Production in its own project. |
| G-03 | Remove the fallback DB passwords from `application.properties` (fail if variables are missing) | yes / no | **Yes**, as a small, flagged patch. The local profile keeps working with your env variables. |
| G-04 | Region | your choice (data residency, latency) | **None chosen by me; I need your region.** Variable in all scripts. |
| G-05 | Infrastructure as code tool | Terraform / gcloud scripts | **Terraform** (declarative, reviewable). Not executed by me. |
| G-06 | Metrics and traces | (a) Micrometer with OpenTelemetry export to Cloud Monitoring and Trace; (b) Prometheus endpoint only | **(a)**; the export is switched off unless an endpoint is configured. |
| G-07 | Background work in the cloud | (a) same service with workers on, minimum 1 instance; (b) separate Cloud Run service from the same image running workers only, API with workers off | **(b)**. The API can scale to zero; the worker keeps one instance. One lock for the retention job. |
| G-08 | Cloud Tasks / Pub/Sub for async work | (a) keep database-polling now; (b) introduce Tasks | **(a)**. The documents allow it for the demo scale. Revisit after EPIC-13 load data. |
| G-09 | Database connectivity | private IP with VPC connector, or Cloud SQL connector | **Cloud SQL Auth Proxy / connector over private IP**, no public IP. |
| G-10 | Malware scanning in the cloud | (a) leave as today (scan status stays NOT_SCANNED, documented); (b) add a scanner service now | **(a)**, recorded as a known limitation; scanner choice is a separate security decision. |
| G-11 | Ingress for the two UIs | (a) Cloud Run services serving static files behind the same domain and a load balancer; (b) Cloud Storage + CDN | **(a)**; same origin as the API, which keeps the no-CORS design. |
| G-12 | Budgets and alerts | thresholds are business numbers | **Mechanism only; you give the amounts.** |

## 5. Risks
1. **Untested in cloud by me.** Mitigation: exact run commands, expected output and a checklist; you send results.
2. **Secrets.** No secret in images, Terraform state, logs or UI config. Secret Manager references only; Terraform creates empty secrets and you add the values. The fallback password must go (G-03), and the old password must be rotated.
3. **Row-level security depends on the application role not owning the tables.** A deployment that connects the API as the schema owner would silently bypass tenant isolation. The readiness check and a start-up guard will refuse to run as the owner in the production profile.
4. **Several instances** running the retention job or polling workers. Covered by G-07 and a lock.
5. **Cost.** Always-on worker, Cloud SQL sizing and model calls. Budgets and per-tenant usage are described in Phase 5; real numbers need load data from EPIC-13.
6. **Data location.** Chunk text and questions go to external model providers (F-12). Region and provider choice must be consistent with your customers' residency terms.

## 6. Questions to answer with the decisions
1. Approve defaults, or list changes to G-01 to G-12.
2. Your GCP region (G-04) and whether you already have projects, a domain name and a GitHub organisation I should name in the scripts (placeholders otherwise).
3. Confirm you can run `gcloud`, `terraform` and `docker` commands and report the output back.
