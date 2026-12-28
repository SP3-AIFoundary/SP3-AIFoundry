# EPIC-09 Chat with assistants: decisions and database (Phase 2)

Status: Phase 2 (database) complete, validated against PostgreSQL 16. Phases 3 to 5 follow.

## 1. Approved decisions (all defaults approved on 2026-12-26)

| Id | Decision |
|----|----------|
| I-01 | Chatting needs `TENANT_ASSISTANT_USE` plus the assistant's access policy. No new permission. |
| I-02 | Only the owner of a conversation can read it. Not a tenant owner or admin, not a platform operator. Later, only aggregate counts. |
| I-03 | The live (published) version of the assistant answers each question. Its version number is stored on the answer. |
| I-04 | Only the new question is embedded. The model gets the last 6 messages. |
| I-05 | Prompt order: platform rules, author instructions, passages in a delimited block with a random boundary per request, recent turns, question. The model returns JSON (answer, status, passage numbers). The server drops unknown numbers and does not trust the model's status blindly. |
| I-06 | An answer without a valid citation is not shown. The user gets the abstain message with status `INSUFFICIENT_EVIDENCE`. `PARTIAL` only when the model says part is unsupported and at least one valid citation exists. |
| I-07 | Kept until the user deletes it (hard delete including sources; audit keeps ids only). No retention period and no purge job in this epic. Per-tenant retention is EPIC-11. |
| I-08 | A source name is shown only while the user can still read the document, otherwise "A source you can no longer access". |
| I-09 | Question up to 4000 characters, one question in flight per conversation, up to 200 messages per conversation, 50 conversations per page. No per-user rate limit until EPIC-10. |
| I-10 | A failed answer keeps the question. "Try again" regenerates the same answer row. |
| I-11 | Feedback UP or DOWN with an optional comment up to 1000 characters, changeable. Comments are visible only to their author for now. |
| I-12 | Title is the first question cut to 80 characters, renamable, no model call. |
| I-13 | No streaming in this epic. |
| I-14 | Each passage cut to 1500 characters, each history message cut to 1500, output up to the version's max tokens (default 1024). |
| I-15 | The chat screen lives in Customer Studio at `/chat`. |
| I-16 | Audit holds only ids, assistant id and version, answer status, number of sources, token counts and outcome. Never text. |

Still open: F-12 (question and passage text goes to the provider), C-13, C-14, and 5 to 10 real example questions for threshold calibration.

## 2. Schema (migrations V26 and V27, schema `conversation`)

| Table | Purpose |
|-------|---------|
| `conversations` | One per chat: owner, assistant, title (max 100, trimmed, no control characters), timestamps, version for ETag. Foreign keys to the tenant membership and to the assistant, both RESTRICT. |
| `messages` | Questions (role USER, always COMPLETED) and answers (role ASSISTANT: PENDING, COMPLETED or FAILED). An answer points to its question (`in_reply_to`) and carries the assistant version number, answer status, safe error code, provider, model, token counts, latency, trace id. |
| `message_sources` | Citations of a completed answer: rank, chunk id, document id and version, page, section, score. No passage text and no document name are stored (I-08, I-16). |
| `message_feedback` | One rating per completed answer, with an optional comment. |

Rules enforced by the database itself:

- One answer row per question, and at most one PENDING answer per conversation.
- An answer must reply to a question of the same conversation. The owner (`user_id`) of every row must equal the conversation's owner (composite foreign key).
- Questions never change. A completed answer never changes. FAILED goes to PENDING (retry) and then to COMPLETED or FAILED. FAILED straight to COMPLETED is refused.
- Sources only for a COMPLETED answer. Feedback only on a COMPLETED answer.
- Deleting a conversation removes its messages, sources and feedback through the cascade. The runtime role has no DELETE right on messages and sources, so nothing can be removed one by one.
- An assistant or a document that is referenced cannot be removed (RESTRICT).

Row-level security is on for all four tables. Every policy requires both `sp3.tenant_id` and `sp3.user_id` to match the row. Without either setting, or in platform scope, nothing is visible. The three guard functions are not executable by PUBLIC.

## 3. Validation results

- `validate_conv.sh` (plain SQL against PostgreSQL 16, as the real `sp3_migrator` and `sp3_app` roles): 90 checks, 90 passed.
- `ConversationSchemaMigrationIT` repeats the key checks in Java. **It has not been run in my environment** (no Maven here). Please run `mvn clean verify` and report the result.
- Not changed: `IdentitySchemaMigrationIT` permission counts (no new permission).

## 4. Limitations

- Vector type was replaced by a plain array in my SQL check because pgvector is not installed there. The conversation tables do not use vectors.
- No retention period or purge job (I-07).
