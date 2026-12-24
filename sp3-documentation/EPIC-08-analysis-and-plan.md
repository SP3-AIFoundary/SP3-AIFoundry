# EPIC-08 Assistant configuration and publishing: Phase 1 analysis and plan

Status: analysis only. Nothing is built. Section 5 lists the decisions with my default first. **Who may author and use assistants, and what "publish" means for your customers, are business rules that are yours to decide**; my defaults are proposals, not facts. New permissions in particular are an invention of mine (H-01): the documents name an "Assistant Author" user type but no permission or role for it exists.

Sources: consolidated documentation (FR-AST-001 to FR-AST-006, FR-RAG-003 to FR-RAG-008, BR-004, BR-005, BR-007, "Assistant configuration and publishing" and "Question answering" flows, the publish validation list, the data model `assistants`, `assistant_versions`, `assistant_knowledge_bases`, the endpoints `GET/POST /assistants` and `POST /assistants/{id}/publish`, the screens Assistant List, Assistant Configuration and Assistant Playground, the Maintenance Assistant scenario, "Caching" rules).

## 1. Requirements
| # | Requirement | Source |
|---|---|---|
| R-01 | Authorised users create and edit assistants | FR-AST-001 |
| R-02 | An assistant has name, description, instructions, model configuration and one or more knowledge bases | FR-AST-002 |
| R-03 | States Draft, Published, Archived | FR-AST-003 |
| R-04 | Only published assistants are available to ordinary users | FR-AST-004 |
| R-05 | Access to an assistant is configurable by tenant roles or groups | FR-AST-005 |
| R-06 | Changes to published configuration are versioned and auditable | FR-AST-006 |
| R-07 | Publish validates: caller permission; assistant in caller's tenant; all knowledge bases in the tenant; the model profile enabled for the tenant; access policy valid; required configuration present | API spec, publish |
| R-08 | An assistant retrieves only from its configured, active knowledge bases | BR-004 |
| R-09 | Document permissions apply before any content goes to an AI provider (assistant access never widens document access) | BR-005 |
| R-10 | Author tests in a playground and inspects citations before publishing | flow step 6, Assistant Playground |
| R-11 | Instructions are author-written; document text stays untrusted data | FR-RAG-008 |
| R-12 | Insufficient evidence must lead to an abstention, configurable per assistant (EPIC-07 left the threshold for this epic) | BR-007, EPIC-07 G-09 |
| R-13 | No cross-tenant access, including guessed ids | standing rule |

**Not this epic:** the chat itself, conversations, prompt assembly and the call to the language model (EPIC-09), usage, quotas and plan limits (EPIC-10), the end-user chat screen.

## 2. What exists and what is missing
| Exists | Missing |
|---|---|
| Tenant model configurations with purpose CHAT, listed by `GET /models?purpose=CHAT` (needs `TENANT_MODEL_READ`, owner and admin) (EPIC-03) | Any link from a model to an assistant |
| `RetrievalService.retrieve` with the document rule, QUERY embedding, fail-closed errors (EPIC-07) | A retrieval that takes an assistant's settings (knowledge bases, limit, threshold) |
| Departments and membership; `PUT .../access` pattern with If-Match, audited (EPIC-07) | Roles or departments as principals of an assistant |
| Knowledge bases with a chosen embedding model, ACTIVE or ARCHIVED (EPIC-04, EPIC-06) | A check that all bases of one assistant share one embedding model at publish time and later |
| Permissions: `TENANT_KB_MANAGE`, `TENANT_DOC_MANAGE`, `TENANT_USER_*`, `TENANT_MODEL_READ` | **No assistant permission, no assistant schema, tables or screens**; no "Assistant Author" role |

## 3. Risks that need your attention first
1. **A published assistant depends on things other people can change later**: a knowledge base can be archived, its embedding model changed by re-index, a chat model disabled, a department deleted. The plan makes the assistant visibly "needs attention" and unusable for chat in these cases; it never silently falls back to other sources or models (BR-004, fail closed).
2. **Two gates, one meaning each.** Assistant access decides who may *ask*; the document rule decides which text may be *used*. A person allowed on an assistant can still get "I cannot find a reliable answer" because the documents are not open to them. This must be explained in the screens.
3. **The playground cannot show a real answer in this epic** unless generation is built here, which duplicates EPIC-09 (prompt assembly, injection defence, provider call). H-10 proposes a retrieval preview now. You may prefer otherwise.
4. **Chat models are only partly verified.** NVIDIA chat worked once (2026-12-17) and is currently degraded on NVIDIA's side; OpenAI, Anthropic and Gemini chat adapters were never run live. Publishing does not call the model.
5. **Instructions are trusted text written by an author**, but they must not be able to switch off the platform's rules (answer only from evidence, abstain, cite, treat documents as data). EPIC-09 puts platform rules around the instructions; this epic limits length and stores them.
6. **Every playground question is sent to the embedding provider** (F-12). No quotas until EPIC-10.
7. **No hard delete.** Conversations (EPIC-09) and audit refer to assistants, so assistants are archived, never removed.

## 4. Proposed design (nothing built)
**Schema `assistant` (migration V24, grants and row-level security V25).**
- `assistant.assistants(assistant_id, tenant_id, name, description, status DRAFT|PUBLISHED|ARCHIVED, current_version_id, access_mode ALL|RESTRICTED, version, created_by, created_at, updated_by, updated_at)`; name unique per tenant ignoring case.
- `assistant.assistant_versions(version_id, tenant_id, assistant_id, version_number, state DRAFT|PUBLISHED|SUPERSEDED, instructions, model_config_id, max_output_tokens, temperature, retrieval_limit, min_similarity, abstain_message, created_by, created_at, published_by, published_at)`: at most one DRAFT per assistant, at most one PUBLISHED; published and superseded rows are never updated.
- `assistant.assistant_version_knowledge_bases(tenant_id, version_id, knowledge_base_id)`: composite tenant keys.
- `assistant.assistant_access(tenant_id, assistant_id, principal_type ROLE|DEPARTMENT, role_id, department_id)`: rows only when RESTRICTED (same trigger idea as `document_acl`).
- Function `assistant.can_use_assistant(tenant, assistant, user)`: assistant PUBLISHED, user an active member with `TENANT_ASSISTANT_USE`, and access `ALL` or one of the user's roles or departments listed. Set form inlined into queries like `readable_documents`.

**Versioning (H-02).** Editing a draft assistant changes its DRAFT version. Editing a published assistant creates a DRAFT copy of the published version (the published one keeps serving users). Publish validates the draft, makes it PUBLISHED, marks the previous one SUPERSEDED and moves `current_version_id`. Version rows keep the full configuration, so "what was live on a given day" can be answered. An earlier version can be copied back into the draft.

**Publish validation (R-07)**, all in one transaction with the row locked: caller holds `TENANT_ASSISTANT_MANAGE`; assistant and every knowledge base belong to the token's tenant and are ACTIVE; 1 to 10 knowledge bases; every base has an embedding model and all use the same one (the question is embedded once); chat model configuration enabled for the tenant, model ACTIVE, provider ACTIVE with a key, supports chat; instructions not blank; numbers within limits; access policy valid (RESTRICTED needs at least one principal that still exists). Errors are field-level, so the screen can list everything that blocks publishing at once.

**Retrieval for an assistant.** `RetrievalService` gets an entry point that takes an assistant version's settings and the user. The tester in the playground and (later) the chat user are the `user`; document ACL applies to them exactly as in EPIC-07. Threshold: the version's `min_similarity` if set, otherwise the platform setting.

**Playground (H-10).** `POST /assistants/{id}/playground/search` `{query, useDraft}`: retrieval preview with the draft (or published) settings, shows passages, scores, sources and whether the assistant would abstain, plus its abstain message. No call to a language model. EPIC-09 adds "answer" to the same screen.

**End users.** `GET /assistants/available` returns published assistants the caller may use (id, name, description, version number). The chat screen is EPIC-09.

**API (all `/api/v1`, If-Match on changes):** `GET/POST /assistants`, `GET/PUT /assistants/{id}` (edits the draft), `POST /assistants/{id}/publish`, `/archive`, `/restore`, `GET /assistants/{id}/versions`, `GET /assistants/{id}/versions/{n}`, `POST /assistants/{id}/versions/{n}/copy-to-draft`, `GET/PUT /assistants/{id}/access`, `POST /assistants/{id}/playground/search`, `GET /assistants/available`.

**Audit** (resource type ASSISTANT; ids, counts and names of changed fields only, never instructions or abstain text): `ASSISTANT_CREATED`, `ASSISTANT_UPDATED` (changed fields), `ASSISTANT_PUBLISHED` (version number, counts), `ASSISTANT_ARCHIVED/RESTORED`, `ASSISTANT_ACCESS_CHANGED`, `ASSISTANT_PLAYGROUND_USED` (counts). The version rows hold the full text and are the record of what was published.

**Studio.** Assistants list (state, version, needs attention), editor with Configuration, Access and Versions sections, publish dialog that lists every blocker, playground panel. People without manage rights see only `available` once EPIC-09 exists.

**Security.** Tenant from the token only; all tables under tenant row-level security (tenant-only: platform administrators see nothing); fail closed; no instructions, questions, passages or credentials in logs or audit details.

## 5. Decisions (my default is the first option; reply "approve defaults" or list changes)
| # | Decision | Default | Alternatives |
|---|---|---|---|
| H-01 | Permissions | New `TENANT_ASSISTANT_MANAGE` (owner, admin: create, edit, publish, archive, playground) and `TENANT_ASSISTANT_USE` (all four roles; used by chat in EPIC-09) | Reuse `TENANT_KB_MANAGE` for authors and no use-permission (no new permissions, but an author cannot be separated from a knowledge manager); also add an "Assistant Author" role (needs a role-management decision) |
| H-02 | Versioning | One editable draft, immutable published versions, publish moves the current one; copy an old version back into the draft | Edit published in place with a change log (simpler, but "what was live" is lost) |
| H-03 | Who may use an assistant | Mode ALL (every active member with `TENANT_ASSISTANT_USE`) or RESTRICTED to listed **roles and departments**; assistant-level, effective at once, audited, not versioned | Also individual users; or version the access policy with the rest (every audience change then needs a publish) |
| H-04 | Starting access mode | ALL, shown plainly in the publish dialog ("Everyone in your organisation can use this assistant"); document rules still apply | RESTRICTED from the start (safer, but an assistant with nobody listed cannot be published) |
| H-05 | Owners and admins as users | No automatic use of a restricted assistant (same stance as G-03); they can change the policy and test in the playground | Always allowed |
| H-06 | Model | One chat model configuration of the tenant per version, optional `maxOutputTokens` (within the model's limit) and `temperature` 0 to 1; no fallback model | A second fallback model; per-assistant provider parameters |
| H-07 | Knowledge bases | 1 to 10 ACTIVE bases, all with the same embedding model; a later change (archive, re-index with another model) marks the assistant "needs attention" and blocks chat, never silently drops a base | Allow mixed models by embedding per base (more provider calls); skip archived bases silently (violates BR-004's intent) |
| H-08 | Retrieval settings per version | passage limit (default 8, at most 20), optional minimum similarity (default: the platform setting, off), optional abstain message (default platform text) | Fixed platform values only |
| H-09 | Instructions | Plain text up to 4000 characters, required; wrapped by platform rules in EPIC-09 that instructions cannot override; kept in version rows, never in audit or logs | Structured fields (tone, language, forbidden topics) |
| H-10 | Playground | Retrieval preview with draft or published settings, as the person testing, no language-model call; generation comes with EPIC-09 | Build generation now in the playground (overlaps EPIC-09, needs prompt and injection design first) |
| H-11 | Lifecycle | DRAFT, PUBLISHED, ARCHIVED; archive hides and disables, restore returns the earlier state; no hard delete; a published assistant can be archived (no separate unpublish) | Add UNPUBLISHED state |
| H-12 | Names and limits | Name 1..100 unique per tenant ignoring case, description up to 500, at most 50 assistants per tenant as a technical safety setting (`sp3.assistants.max-per-tenant`); plan limits belong to EPIC-10 | No limit now |
| H-13 | End-user list | `GET /assistants/available` built now (published and allowed), consumed by EPIC-09 | Leave to EPIC-09 |
| H-14 | Concurrency | `If-Match` on the assistant (draft edits, publish, archive, access) with `ASSISTANT_VERSION_CONFLICT` | Last write wins |

## 6. Phases
1. This analysis. 2. Database: schema `assistant`, V24 tables and function, V25 grants, permissions seed and role grants (H-01), row-level security, migration IT, SQL checks in a temporary PostgreSQL. 3. Backend: assistant CRUD and draft editing, versions, publish validation, access policy, `can_use_assistant`, available list, playground retrieval, audit; unit and integration tests (two tenants, owner/admin/member/reviewer, a publish that fails for every blocker, change of a base or model after publishing, restricted assistant by role and by department). 4. Customer Studio screens and specs. 5. Verification: completion report, API spec, evidence, limitations.

## 7. Before Phase 2 I need from you
- **"Approve defaults"**, or the changes you want to H-01 to H-14. H-01 (new permissions), H-03/H-04 (who may use an assistant) and H-10 (playground without an answer) matter most.
- Still open and not blocking: F-12 (question and chunk text going to the embedding provider), C-13, C-14, and the 5 to 10 real example questions for calibrating the evidence threshold.
