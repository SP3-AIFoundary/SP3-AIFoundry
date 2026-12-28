# EPIC-09 completion report: employee chat with citations

Status: **database, backend and Customer Studio verified by your runs (`mvn clean verify`, `npm test`, `npm run build` reported "All green" after phases 2, 3 and 4). No real chat model has answered a real question yet, and retrieval quality has not been measured.** Read section 2. I did not record test counts.

## 1. Requirement mapping
| Requirement | Status | Where |
|---|---|---|
| Ask an assistant a question and get an answer (I-01, I-03) | Done, tested with a scripted fake model | `ChatService`, `POST /assistants/{id}/chat` |
| Answers only from documents the asker may read (permission-aware) | Done by reusing EPIC-07 retrieval as the caller; tested with a restricted document | `ChatApiIT.documentAccess` |
| Citations on every answer; no citation, no answer (I-06) | Done: the server validates the model's citations; tested with invented numbers, PARTIAL, prose replies | `ChatPrompt`, `ChatApiIT.decidesOnTheReply` |
| Not enough evidence: say so, do not call the model (I-06, H-08) | Done (no readable passage, or best score under the version's minimum) | `ChatApiIT.abstains` |
| Hostile document text is data, not instructions (I-05) | Prompt design with a random boundary per request and tests of the prompt; **not proven against a real model** | `ChatPromptTest`, `ChatApiIT.hostileDocument` |
| Conversations kept, listed, renamed, deleted (I-07, I-12) | Done | `ConversationService`, Studio |
| Only the owner reads a conversation (I-02) | Done in the database (row-level security on user and tenant) and checked through the API with other members, owners, admins and another tenant | V27, `ChatApiIT.ownerOnly` |
| Source names only while readable (I-08) | Done | `ChatApiIT.documentAccess`, Studio |
| Limits (I-09) | Done, except the question length: effective 2000, not 4000 (see 4.1) | `ConversationProperties` |
| Failed answer keeps the question, retry (I-10) | Done | `ChatApiIT.failuresAndRetry` |
| Feedback UP/DOWN with comment (I-11) | Done; comments visible only to the author | `ChatApiIT.feedback` |
| Audit without text (I-16) | Done, tested | `ChatApiIT.happyPath` |
| Chat screen (I-15) | Done in Customer Studio `/chat` | `features/chat` |
| Streaming (I-13) | Not built, as decided | |

## 2. Evidence
- **Database (V26, V27):** 90 SQL checks passed on PostgreSQL 16 in my sandbox; `ConversationSchemaMigrationIT` ran green on your machine.
- **Backend:** `mvn clean verify` green on your machine after the `AssistantApiIT` compile fix. New tests: `ChatPromptTest`, `ChatApiIT` (happy path with history, abstain paths, the server's decision on the model's reply, hostile document text, provider failures and retry, assistant access rules, document access, owner-only conversations, feedback, rename, delete, limits, audit contents).
- **Customer Studio:** `npm test` and `npm run build` green. Specs: API client, wording, and the chat page.
- **Not tested anywhere:**
  - Any real chat model (OpenAI, Anthropic, Gemini, NVIDIA) answering through this path, including whether real models follow the JSON reply format. If one does not, answers will show as `MODEL_RESPONSE_INVALID` and need a prompt or adapter change.
  - Resistance of real models to prompt injection in documents.
  - Retrieval quality and the minimum-match setting (no real questions yet).
  - Studio against a running service in a browser; screen-reader use; load and speed; an independent security review.

## 3. Deliverables
| Item | Where |
|---|---|
| Migrations | `V26__conversations.sql`, `V27__conversation_grants_and_row_level_security.sql` |
| Backend | `conversation/` (new), `assistant/AssistantRuntime`, small additive `chatTarget` and `canUse` queries in `AssistantRepository` |
| Customer Studio | `features/chat/*` (new), `app.routes.ts`, `app.html`, `styles.css` |
| Tests | `ConversationSchemaMigrationIT`, `ChatPromptTest`, `ChatApiIT`, Studio specs; one-line compile fix in `AssistantApiIT` |
| API spec | `EPIC-09-api-spec.md` |
| Other docs | `EPIC-09-analysis-and-plan.md`, `EPIC-09-decisions-and-database.md`, `EPIC-09-backend-chat.md`, `EPIC-09-chat-studio-ui.md` |
| Patches (in order) | `phase1-analysis`, `phase2-database`, `EPIC08-assistant-it-compile-fix`, `phase3-backend`, `phase4-studio`, `phase5-docs` |

## 4. Known limitations
1. **Question length:** the effective limit is 2000 characters, because retrieval (EPIC-07) allows 2000. Raise `sp3.retrieval.max-query-chars` to allow the approved 4000, and the Studio constant `MAX_QUESTION_CHARS` with it.
2. No streaming; the whole answer arrives at once.
3. No retention period or purge job: conversations stay until the user deletes them (I-07). Per-tenant retention is EPIC-11.
4. No rate limit or cost limit per user (EPIC-10). Tokens are stored per answer.
5. A conversation cannot change its assistant; a new conversation is needed.
6. A very late first request could finish an answer that was retried meanwhile (only possible if a provider call outlasts the 180 second timeout; provider timeouts are much shorter).
7. History sent to the model is the last 6 completed messages, each cut to 1500 characters; long documents are cut to 1500 characters per passage. Quality effects are unmeasured.
8. Each question, with its passages, goes to the chat provider chosen for the assistant (F-12).
9. Search inside conversations, sharing, export and admin review of conversations do not exist (I-02: only the owner reads).
10. The embedding indexing problem seen with NVIDIA `snowflake/arctic-embed-l` (documents ending as `EMBEDDING_FAILED`) was parked and is not solved. Chat needs indexed documents to find anything.

## 5. Decisions
I-01..I-16 were approved ("approve defaults", 2026-12-26). Added without a prior question, for you to confirm or change:
- Provider failures return HTTP 200 with `answerStatus: ERROR` (the plan listed ERROR as a status), instead of an HTTP error.
- A stuck answer is given up on after 180 seconds (`sp3.chat.answer-timeout-seconds`).
- Users get no configuration details when an assistant is not ready (`ASSISTANT_NOT_READY`); managers see them on the assistant.
- **F-12 is yours to confirm** (questions and passages leave the platform).
- Still open: **C-13**, **C-14**, 5 to 10 real example questions to calibrate the minimum match.

## 6. Setup
- No new software. Flyway applies V26 and V27 on start.
- Settings (all optional, `sp3.chat.*`): `max-question-chars` (4000), `max-messages` (200), `history-messages` (6), `passage-chars` (1500), `history-chars` (1500), `max-page-size` (50), `answer-timeout-seconds` (180).
- To try it: publish an assistant (EPIC-08) on a knowledge base whose documents are indexed, sign in as any tenant user, open **Chat**, pick the assistant and ask. A platform administrator must have enabled a chat model and its credential for the tenant.
