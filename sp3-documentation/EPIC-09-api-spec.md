# EPIC-09 API specification: chat

Base path `/api/v1`. JSON. Bearer access token. Errors: `{code, message, traceId, details[{field,message}]}`.
Written by hand from the controllers; a generated OpenAPI file has **not** been exported (the service publishes one through springdoc when running).
There is no tenant or user parameter: both come from the verified token. Every endpoint needs `TENANT_ASSISTANT_USE`. A conversation can only be seen by the person who started it; someone else's conversation, message or feedback is always 404 (even for tenant owners and admins).
Renaming uses `If-Match: "<version>"` (428 `IF_MATCH_REQUIRED`, 400 `INVALID_IF_MATCH`, 409 `CONVERSATION_VERSION_CONFLICT`). `GET /conversations/{id}` returns the version as `ETag` and in `version`.

## Endpoints
| Method and path | Request | Success | Specific errors |
|---|---|---|---|
| POST `/assistants/{id}/chat` | `{conversationId?, question}`; no `conversationId` starts a new conversation | 200 `ChatResponse` | 400 `VALIDATION_FAILED` (field `question`: empty, over 2000 characters, NUL character); 404 `ASSISTANT_NOT_FOUND` (unknown, not allowed for the caller, draft only, archived, other tenant), 404 `CONVERSATION_NOT_FOUND` (not the caller's, or of another assistant); 409 `ASSISTANT_NOT_READY` (no details), `ANSWER_IN_PROGRESS`, `CONVERSATION_FULL`; 403 `TENANT_CLOSED` |
| POST `/conversations/{cid}/messages/{mid}/retry` | none | 200 `ChatResponse` (same answer row) | 404 `CONVERSATION_NOT_FOUND`, `MESSAGE_NOT_FOUND`, `ASSISTANT_NOT_FOUND`; 409 `ANSWER_NOT_RETRYABLE` (not failed, or not the last answer), `ASSISTANT_NOT_READY` |
| GET `/conversations?assistantId&page&size` | size 1..50 (default 20) | 200 page of `ConversationSummary`, most recent first, only the caller's | 400 |
| GET `/conversations/{id}` | | 200 + ETag: `ConversationDetail` | 404 `CONVERSATION_NOT_FOUND` |
| PATCH `/conversations/{id}` | `{title}` (1..100, trimmed, no control characters), If-Match | 200 + new ETag: `ConversationSummary` | 400; 404; 409 `CONVERSATION_VERSION_CONFLICT` |
| DELETE `/conversations/{id}` | | 204; removes messages, sources and feedback for good | 404 |
| PUT `/messages/{mid}/feedback` | `{rating: UP or DOWN, comment?}` (comment trimmed, at most 1000) | 200 `Feedback`; replaces an earlier rating | 400; 404 `MESSAGE_NOT_FOUND`; 409 `FEEDBACK_NOT_ALLOWED` (a question, or an answer that did not complete) |
| DELETE `/messages/{mid}/feedback` | | 204 | 404 `MESSAGE_NOT_FOUND`, `FEEDBACK_NOT_FOUND` |

## Fields
- **ChatResponse:** `conversationId, messageId, answer, answerStatus (GROUNDED, PARTIAL, INSUFFICIENT_EVIDENCE, ERROR), errorCode, sources[], usage{inputTokens, outputTokens}, traceId`. With `ERROR`, `answer` is null, `errorCode` says why, the question is kept and the answer can be retried. Provider failures are HTTP 200 with `ERROR`, not an HTTP error.
- **Source:** `rank, documentId, documentName, accessible, documentVersion, pageNumber, section`. `documentName` is null and `accessible` false when the reader may no longer read the document.
- **ConversationSummary:** `conversationId, assistantId, assistantName, title, createdAt, lastMessageAt, version`.
- **ConversationDetail:** summary fields plus `messages[]`: `messageId, role (USER, ASSISTANT), content, status (PENDING, COMPLETED, FAILED), answerStatus, errorCode, assistantVersion, createdAt, sources[], feedback{rating, comment, updatedAt}`.
- **Never returned:** instructions, provider or model names, secret references, passage text, vectors.

## Error codes in `ChatResponse.errorCode`
`EMBEDDING_NOT_CONFIGURED`, `EMBEDDING_UNAVAILABLE`, `MODEL_NOT_CONFIGURED`, `MODEL_UNAVAILABLE`, `MODEL_RESPONSE_INVALID`, `ANSWER_TIMED_OUT` (shown on the old answer when a newer question released a stuck one), `ANSWER_FAILED`, and other retrieval codes such as `KB_ARCHIVED`.

## Rules
- Who may use an assistant is decided by the EPIC-08 database rule; a user who may not looks the same as a missing assistant (404).
- Retrieval runs as the caller (EPIC-07), so only documents the caller may read are used. With no readable passage, or a best score under the version's minimum, the model is not called and the answer is the abstain message (`INSUFFICIENT_EVIDENCE`).
- The live version answers each question; its number is stored on the answer. Instructions are never returned.
- The server keeps only citations that name a passage it sent. No valid citation means the abstain message. `PARTIAL` needs at least one citation.
- At most 200 messages per conversation, one answer in flight per conversation (an answer stuck for 180 seconds is given up on).
- Audit actions (ids and counts only, never text): `CHAT_ANSWERED`, `CHAT_ANSWER_FAILED`, `CONVERSATION_RENAMED`, `CONVERSATION_DELETED`, `ANSWER_FEEDBACK_GIVEN`, `ANSWER_FEEDBACK_REMOVED`.
