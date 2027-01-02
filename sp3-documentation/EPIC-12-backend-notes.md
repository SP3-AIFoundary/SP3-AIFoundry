# EPIC-12 backend notes (Phase 3a)

## What changed
| Change | Where | Profile |
|---|---|---|
| Fallback DB user and passwords removed (G-03): `SP3_DB_USER`, `SP3_DB_PASSWORD`, `SP3_MIGRATOR_USER`, `SP3_MIGRATOR_PASSWORD` have no default in `application.properties` | `application.properties` | all (the `local` profile still defaults the two USER names) |
| Cloud Storage adapter for documents (JSON API, service-account token, random tenant-scoped keys, upload only if absent) | `document/GcsDocumentStorage`, `DocumentConfig` | `cloud` |
| Secret Manager resolver (`projects/<p>/secrets/<n>[/versions/<v>]`, in-memory cache 5 min) | `aimodel/gateway/SecretManagerSecretResolver` | `cloud` |
| Token of the Cloud Run service account from the metadata server (no key file) | `common/gcp/*` | `cloud` |
| Start-up guard: refuses to start on unsafe settings or if the DB role is a superuser, has BYPASSRLS, or owns tables | `config/CloudProfileRules`, `RoleSafetyCheck`, `CloudStartupGuard` | `cloud` |
| Cloud defaults: graceful shutdown, forwarded headers, secure cookie | `application-cloud.properties` | `cloud` |

## Local development
Unchanged, with one action for you: **set `SP3_DB_PASSWORD` and `SP3_MIGRATOR_PASSWORD` in your IntelliJ run configuration** (the values you use today). Without them the service now stops with an unresolved-placeholder error instead of using a built-in password. Everything else (local disk, `env:NAME`, Ollama, Flyway as `sp3_migrator`) works as before.

## Cloud variables
`SP3_DB_URL`, `SP3_DB_USER` (sp3_app), `SP3_DB_PASSWORD`, `SP3_MIGRATOR_USER`, `SP3_MIGRATOR_PASSWORD`, `SP3_JWT_PRIVATE_KEY_FILE` (mount the secret as a file), `SP3_DOCUMENTS_GCS_BUCKET`, `SP3_INVITATION_BASE_URL`. Active profile: `cloud`.
Service account roles needed: Storage Object Admin on the documents bucket only; Secret Accessor on the named secrets only; Cloud SQL Client.

## Design choice to confirm
The Google calls use the public REST APIs with the JDK HTTP client instead of the Google client libraries. Reason: I cannot download libraries in my sandbox, so this way I could run the logic against fake servers. Trade-off: less retry and resumable-upload logic than the official SDK (fine for files up to 25 MB). Say so if you prefer the official SDK; it would replace these two classes.

## Evidence
- 38 checks ran for real against fake Google servers (storage put/get/delete, key validation, too-large, errors, missing token; Secret Manager path, cache, rotation, failures never echo the body; token caching and refresh).
- Not run here (no Maven, Docker or Google): the JUnit versions of these tests, the Spring wiring, `RoleSafetyCheckIT`, and anything against real Google services. `mvn clean verify` is needed.

## Limitations found
1. **No e-mail sender exists.** In the cloud, invitations are created but `NOT_DELIVERED` (the local-file sender is refused by the guard). A real sender needs a provider decision.
2. Malware scanning is still the no-op scanner (G-10).
3. Secret values stay in memory for the cache time; rotation takes effect within 5 minutes.

---

# Phase 3b: health, workers, retention lock, metrics

## What changed
| Change | Where |
|---|---|
| Migration **V32** `knowledge.queue_statistics()`: counts and ages of the ingestion and indexing queues across tenants; returns no identifiers; runtime role may execute it, PUBLIC may not | `db/migration/V32__queue_statistics_for_monitoring.sql` |
| Queue gauges, read at most every 30 s, a failed read keeps the last values | `observability/QueueMetrics` |
| OTLP metrics export: dependency `micrometer-registry-otlp` (version managed by Spring Boot); **off** unless `SP3_OTLP_METRICS_ENABLED=true` (lowest-precedence default, so it is also off locally and in tests) | `pom.xml`, `observability/MetricsDefaultsPostProcessor`, `META-INF/spring.factories`, `application-cloud.properties` |
| One instance at a time runs the retention purge: PostgreSQL advisory lock on a dedicated connection, freed automatically if the instance dies | `governance/AdvisoryLock`, `governance/RetentionJob` |
| Health probes `/actuator/health/liveness` and `/actuator/health/readiness` (readiness includes the database) | `application-cloud.properties` |
| Worker mode by settings (no new code): API service `SP3_WORKER_ENABLED=false`, worker service `SP3_WORKER_ENABLED=true`, `SP3_RETENTION_JOB_ENABLED` only on the worker | `application-cloud.properties` |

Local development and the existing tests are unaffected (no profile change, export off).

## Metrics and what to alert on
| Need (R-09) | Source | Alert idea (thresholds are yours) |
|---|---|---|
| Request rate, errors, latency | `http.server.requests` (Spring MVC), by `uri`, `status` | 5xx rate; p95 latency |
| Authentication failures | `http.server.requests` with `status=401` on the login URI; audit trail `LOGIN_FAILED`-type entries | burst of 401 |
| Quota exhaustion | `http.server.requests` with `status=429`-type quota answers (see the quota error code) and the usage pages | sustained rise |
| Provider errors and retrieval latency | `http.server.requests` on the chat and retrieval URIs (502/504, duration) | 5xx on chat |
| Ingestion queue depth and job age | `sp3.ingestion.jobs.due`, `sp3.ingestion.jobs.oldest.due.seconds` | oldest due age above your limit |
| Indexing queue depth and age | `sp3.indexing.versions.due`, `sp3.indexing.versions.oldest.due.seconds` | same |
| Processing failures | `sp3.ingestion.jobs.failed.last.hour`, `sp3.indexing.versions.failed.last.hour` | above 0 for some time |
| Database load and connections | `hikaricp.connections.*`, Cloud SQL metrics | pool saturation |
| Tokens and cost per tenant | **not a metric**: the usage API and usage records (EPIC-10) hold per-tenant tokens and counts; a tenant id is deliberately not a metric label | use the usage reports |

**Not added, by design:** provider-level error counters and per-tenant labels. They would need changes inside finished epics (gateway, quota) and a privacy decision on tenant labels. The HTTP metrics above cover the same failures from the outside. Say so if you want dedicated counters.

## Evidence
- V32 run on PostgreSQL 16: returns one row of zeros, is executable by the runtime role, counts a due job and its age correctly (tested with seeded data, rolled back).
- Advisory lock semantics checked with two real sessions: the second one sees the lock held and gets it after the first session ends.
- Not run here: the JUnit/IT versions (`AdvisoryLockIT`, `QueueMetricsIT`, `MetricsDefaultsPostProcessorTest`), the Spring wiring, and the OTLP export. `mvn clean verify` is needed.
- **Check on first deployment:** `/actuator/health/readiness` returns UP; with `SP3_OTLP_METRICS_ENABLED=true` and a collector, the `sp3.*` gauges appear.
