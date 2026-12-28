# EPIC-09 Phase 3: chat backend

Package `com.sp3.foundry.platform.conversation` (plus `assistant/AssistantRuntime`). Decisions I-01 to I-16 are in `EPIC-09-decisions-and-database.md`.

## Flow of one question (`ChatService`)

1. **Prepare**, one transaction: tenant not closed; `AssistantRuntime.resolve` (the caller may use the assistant by the EPIC-08 database rule, the live version is ready, otherwise 404 `ASSISTANT_NOT_FOUND` or 409 `ASSISTANT_NOT_READY` with no details); conversation created or locked (only the owner can find it); an answer stuck in progress longer than `sp3.chat.answer-timeout-seconds` is marked FAILED `ANSWER_TIMED_OUT`, a younger one gives 409 `ANSWER_IN_PROGRESS`; at most `sp3.chat.max-messages` messages (409 `CONVERSATION_FULL`); question saved with an answer row in state PENDING.
2. **Answer**, no transaction open: permission-aware retrieval as the caller (EPIC-07). With no readable passage, or a best score under the version's minimum similarity, the model is **not called** and the abstain message is the answer. Otherwise the prompt is built (`ChatPrompt`) and the gateway's chat call is made.
3. **Finish**, one transaction: the answer row becomes COMPLETED with its sources, or FAILED with a safe error code. Audit entry with ids and counts only.

## What the server decides (I-06)

The model must reply with one JSON object. The server keeps only citations that name a passage it really sent. No valid citation, an empty answer, or the model's own INSUFFICIENT_EVIDENCE gives the abstain message and no sources. PARTIAL needs at least one valid citation. A reply that is not the expected JSON is an error (`MODEL_RESPONSE_INVALID`), never shown.

## Prompt (I-05, I-14)

Platform rules, the author's instructions, the passages between two marker lines that carry a random 32-character boundary per request (a passage cannot forge it; the boundary text is removed from passages), the last 6 completed messages, then the question. Passages and history are cut to 1500 characters.

## Errors

A provider problem after the question is saved returns HTTP 200 with `answerStatus: ERROR` and `errorCode`: `EMBEDDING_NOT_CONFIGURED`, `EMBEDDING_UNAVAILABLE`, `MODEL_NOT_CONFIGURED`, `MODEL_UNAVAILABLE`, `MODEL_RESPONSE_INVALID`, `ANSWER_FAILED`, or another retrieval code. The question is kept; `POST /conversations/{id}/messages/{answerId}/retry` reuses the same answer row (only the last answer, only when failed).

## Settings (all optional, `sp3.chat.*`)

`max-question-chars` (4000), `max-messages` (200), `history-messages` (6), `passage-chars` (1500), `history-chars` (1500), `max-page-size` (50), `answer-timeout-seconds` (180).

## Known limitations

- The effective question limit is the smaller of `sp3.chat.max-question-chars` (4000) and `sp3.retrieval.max-query-chars` (2000, EPIC-07). To allow 4000 characters, raise the retrieval setting too. I did not change the EPIC-07 default without approval.
- A very late first request could finish an answer that was meanwhile retried (needs the answer timeout to pass while the provider call is still running). Rare; the provider timeouts are far shorter than 180 seconds.
- Tokens are stored per answer; cost limits and rate limits belong to EPIC-10.
- Not run here: Maven and Docker are not available in my environment. `ChatApiIT`, `ChatPromptTest` and the code have only been checked by reading and by a partial compiler check. The prompt builder and reply parser were run directly against Jackson with the expected results.
