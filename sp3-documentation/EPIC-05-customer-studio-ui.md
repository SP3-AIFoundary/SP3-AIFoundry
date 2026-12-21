# EPIC-05 Phase 4: Documents in Customer Studio

Customer Studio (`sp3-customer-studio-ui`, port 4201) gets the documents of a knowledge base. Nothing changes in the admin app.

## Screens

- **Knowledge base page** (`/knowledge-bases/:id`): the former "not available yet" note is replaced by a **Documents** section.
  - Table of the documents: file name (link), type, size, processing state as text, last change. Search by file name, status filter (Active, Archived, All), Previous/Next paging.
  - **Upload document** button for users with `TENANT_DOC_MANAGE` while the knowledge base is active. One file at a time, PDF, DOCX, TXT or Markdown up to 25 MB. The browser checks extension, emptiness and size first; the server decides the rest (content type, duplicates, quota) and its reason is shown in a banner.
  - Users with only `TENANT_KB_*` permissions see a note instead of the list; the studio then makes no document request.
  - The section refreshes itself every 3 seconds while any listed document is waiting or being processed, and stops when none is.
- **Document page** (`/documents/:id`, new route, needs `TENANT_DOC_READ` or `TENANT_DOC_MANAGE`):
  - Header with file name, archive badge and processing badge; a plain-language reason when processing failed (for example "No text could be read from this file. Scanned documents and images are not supported.").
  - Current version details (type, size, pages, passages, virus scan state, upload time), all versions, and the processing history with attempts and reasons. Checksums, storage keys and paths are never shown.
  - Actions for `TENANT_DOC_MANAGE`: **Upload new version**, **Retry processing** (only when the current version failed), **Archive** / **Restore** with a confirmation dialog and `If-Match`. A stale-version conflict explains itself and offers "Reload document".
  - Refreshes itself every 3 seconds while the current version is not finished.

State is always text: the badges carry the words (Ready, Failed, Waiting to be processed, Processing), colour only reinforces them. Files are chosen through a visually hidden file input behind a normal button, so the page works with keyboard and screen readers.

## Files

New under `src/app/features/documents/`: `document.models.ts`, `document.api.ts`, `document.text.ts`, `document.testing.ts`, `processing-badge.ts`, `documents-section.{ts,html}`, `document-detail.page.{ts,html}` and five spec files. Changed: `app.routes.ts` (new route), `kb-detail.page.{ts,html}` (section instead of placeholder), `styles.css` (processing badge colours), `testing/helpers.ts` (the default test user also holds the two document permissions), `kb-detail.page.spec.ts` (expects the section).

## Verification status

No Angular toolchain or `node_modules` exists in the authoring sandbox. The new and changed TypeScript and templates were checked only with a Prettier parse. **`npm test` and `npm run build` must be run by you.**

## Known limitations

- One file per upload; no drag-and-drop and no upload progress bar (the button shows "Uploading…").
- The 25 MB client limit is a constant in `document.text.ts`; if the server limit is configured differently, the server's answer (`FILE_TOO_LARGE`) is shown.
- No download or preview of originals (decision E-14), no document search across knowledge bases, no bulk actions.
- The list refreshes by polling every 3 seconds; there is no push channel.
