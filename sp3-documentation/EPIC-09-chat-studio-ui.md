# EPIC-09 Phase 4: chat screen in Customer Studio

Route `/chat` and `/chat/:id` (one route, so the page and its conversation list stay alive when the person moves between conversations). Shown in the top menu as **Chat** to everyone who holds `TENANT_ASSISTANT_USE` (all four tenant roles). Files: `src/app/features/chat/*`, plus small edits to `app.routes.ts`, `app.html` and `styles.css`.

## What the person sees

- **Left:** their own conversations, most recent first (50 per page, "Show older conversations"), and **New conversation**. Only the owner ever sees a conversation; the screen says so.
- **New conversation:** choose an assistant (only those that are ready), read its description, ask. The question stays in the box if the server refuses it.
- **Thread:** questions and answers as plain text, never HTML. Under an answer: a note when it is only partly covered or when no supporting passage was found; **Sources** (document name with page and section; a link to the document only when the person may open documents; otherwise, or when access was lost, the fixed sentence "A source you can no longer access"); **Helpful / Not helpful** (toggle buttons with `aria-pressed`), and for "Not helpful" an optional comment that only the author can see.
- **Failed answer:** a plain sentence for the reason (no codes) and **Try again** on the last answer only; the same answer row is reused.
- **Rename** (If-Match from the conversation version) and **Delete** (confirmation dialog, deleted for good).
- **Assistant no longer available** (archived, access removed, not ready): the history stays readable, the composer is hidden and a note says so.
- Ctrl+Enter sends. Waiting state is announced in a live region. Nothing is stored in the browser.

## Notes and limits

- The screen limits a question to 2000 characters (the effective server limit, see `EPIC-09-backend-chat.md`). The server is authoritative; its messages are shown for anything missed.
- Answers are not streamed (decision I-13): the screen shows "Looking through your documents…" until the whole answer arrives.
- A conversation's assistant cannot be changed; start a new conversation to use another assistant.

## Tests (Vitest)

`chat.api.spec.ts` (URLs, bodies, If-Match, error conversion), `chat.text.spec.ts` (wording, source names, fixed sentence), `chat.page.spec.ts` (new conversation, send/wait/open, refusal keeps the question, too-long question, plain-text rendering, source links by permission, not-found, follow-up, failed answer and retry, older failed answers, assistant gone, feedback flow, rename and stale rename, delete with confirmation, older conversations, route matcher).

Not run in my environment (no Angular, no node_modules, no npm registry): the files were only parsed with Prettier. Please run `npm test` and `npm run build` and send me the result.
