# EPIC-07 Customer Studio: departments, "who can see this" and "try a question"

Status: written in Phase 4. Evidence: `npm test` and `npm run build` results are recorded in the completion report (Phase 5).

## 1. Screens

| Screen | Route | Shown to |
|---|---|---|
| Departments (list, search, create) | `/departments` | `TENANT_USER_READ` or `TENANT_USER_MANAGE`; creating needs `TENANT_USER_MANAGE` |
| One department (rename, members, delete) | `/departments/:id` | same; changing needs `TENANT_USER_MANAGE` |
| Who can see this (panel on the document page) | `/documents/:id` | people with `TENANT_DOC_MANAGE`; everyone with read access sees a one-line "Visible to" |
| Try a question | `/try-a-question` | `TENANT_KB_MANAGE` |

The navigation shows "Departments" and "Try a question" only to people who may open them. The server enforces the same permissions; hiding a link is
convenience, not security.

## 2. Behaviour

- **Departments.** Name 1..100, description up to 500. A server refusal (duplicate name, bad characters) is shown next to the field. Members are chosen by
  searching the organisation's people (deactivated people are not offered). Member changes are saved as a whole with `If-Match`; unsaved changes are
  marked and can be discarded. Deleting asks for confirmation; a department that protects a document gives the plain message "Department still in use".
- **Who can see this.** Two choices: everyone in the organisation, or only listed people and departments. "Restricted with nobody listed" cannot be saved
  (the server refuses it as well, and it would hide the document from everybody). Saving uses the document version as `If-Match`; on a conflict the
  person is told to reload. The panel is read-only while the document is archived. The text explains that owners and administrators get no automatic
  access to restricted documents.
- **Try a question.** Choose up to 10 active knowledge bases, type a question (up to 2000 characters), choose how many passages to show. Each passage shows
  rank, match percentage, file (linked to the document page), version, page and section when known, and the knowledge base. Passage text is shown as
  plain text only (it is untrusted document content). When nothing readable is found the page says so; when the best match is weak it says that an
  assistant would not treat it as enough evidence. The page states that the question goes to the embedding provider.
- Errors use the shared wording (`describeProblem`); server messages are shown only for client errors the API wrote for people; server faults show a
  generic message and the trace reference.

## 3. Accessibility measures (not yet tested with a screen reader)

Labelled fields, `aria-invalid` and `aria-describedby` for errors, `role="alert"` for failures, a polite live region for search and result changes, native
`<dialog>` for confirmation, `fieldset`/`legend` for the choice groups, tables with captions and column headers, buttons named with the person they act on.

## 4. Tests

Vitest specs: `access.api.spec`, `access.text.spec`, `departments.page.spec`, `department-detail.page.spec`, `access-panel.spec`,
`retrieval-test.page.spec`, and the updated `document-detail.page.spec` (the panel is replaced there by a test-only stub, `access-panel.stub.ts`).
Run `npm test` and `npm run build` in `sp3-customer-studio-ui`.

## 5. Limitations

- Not run against a live service in a browser; no screen-reader test.
- People are searched by name or e-mail (first 10 matches); there is no bulk import of members.
- The "Visible to" line and the panel show the mode; whether a particular person can read a document is not previewed.
- Retrieval quality is not judged here; the score is shown as a percentage of cosine similarity.
