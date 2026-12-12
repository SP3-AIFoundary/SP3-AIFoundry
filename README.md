# SP3 AI Foundry (SP3-AIFoundry monorepo)

Multi-tenant enterprise AI / RAG platform. Layout follows the repository proposal in `MODULE_INDEX.md`.

| Folder | Purpose | Status |
|---|---|---|
| `sp3-platform-service/` | Platform Core (Java 21, Spring Boot): tenants, later identity, plans, models | EPIC-01: database (Phase 2) and backend API (Phase 3) written, not yet built or tested |
| `sp3-admin-ui/` | SP3 Platform Admin Portal (Angular standalone) | EPIC-01: tenant screens written (Phase 4), not yet built or tested |
| `sp3-deployment/` | Local development environment now; GCP deployment later (EPIC-12) | Local PostgreSQL only |
| `sp3-documentation/` | ADRs, decisions, setup notes | Started |

Not yet created (later epics): `sp3-knowledge-service/`, `sp3-ai-runtime/`, `sp3-customer-studio-ui/`, `sp3-employee-chat-ui/`.

## Quick start (local database)

See `sp3-documentation/EPIC-01-setup.md`.
