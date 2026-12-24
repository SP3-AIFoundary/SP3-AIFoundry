# EPIC-08 Phase 4: Assistant screens in Customer Studio

Needs `TENANT_ASSISTANT_MANAGE` (tenant owner, admin). Members and reviewers do not see the menu entry; a direct link sends them to the "no permission" page. Choosing an assistant to chat with comes with EPIC-09.

## Screens
| Route | Screen |
|---|---|
| `/assistants` | list: search by name, filter (draft and published, draft, published, archived, all), paging; status as text, "Needs attention" as a second badge, "unpublished changes" hint |
| `/assistants/new` | create with name and description, then the editor opens |
| `/assistants/:id` | editor with four sections: Configuration, Access, Versions, Try a question |

Filter, page and search text live in the URL; invalid values are ignored.

## Editor
- **Configuration**: name, description, instructions (4000), chat model, knowledge bases (1 to 10), temperature, longest answer, passages per question (1 to 20), minimum match, "nothing found" message. "Save draft" sends the whole draft with `If-Match`. It never publishes. Save is disabled until something changes; "Discard changes" resets the form. A chosen knowledge base that was archived, or a chat model that is no longer enabled, stays visible with a warning so it can be replaced.
- **Publish** (header): disabled while there are unsaved changes or no draft. The dialog lists everything that still blocks publishing (from the server's readiness check) and offers the button only when nothing blocks. If the server refuses, its list is shown in the dialog.
- **Access**: everyone, or restricted to roles and departments. Takes effect at once, not part of a version. A restricted assistant gives owners and administrators no automatic use.
- **Versions**: history; view a version (instructions are shown to managers only); copy an older version into the draft after a confirmation that says the current draft is replaced.
- **Try a question**: retrieval preview with the saved draft or live settings. No model answers. Shows passages with source file, version, page and section, the match as a percentage, and what a chat would say when evidence is too weak. Unsaved edits are not used, and the page says so.
- Archive and restore, each with a confirmation. An archived assistant is read-only.
- A change made by someone else (`ASSISTANT_VERSION_CONFLICT`) shows "Changed by someone else" with a reload button.

## Privacy
Questions are sent in the request body only, never in the URL, and are not stored or shown again after the page is left. Instructions are shown only on screens that need `TENANT_ASSISTANT_MANAGE`.

## Accessibility
Tabs follow the WAI-ARIA pattern (arrow keys, Home, End); every field has a label and an associated error; errors are announced with `role="alert"`; the list announces its result count; status is never colour only; dialogs are native `<dialog>`.

## Small shared changes
`styles.css` (badge colours for Published, Draft, Replaced, Needs attention; tab and layout classes), `app.routes.ts` (three routes), `app.html` (menu entry). One backend endpoint was added for this phase: `GET /api/v1/assistants/access-options`.

## Tests
Specs for text rules, API client, list, create, editor (publish, blockers, conflict, archived, tabs), configuration panel and access panel. Not run in the sandbox (no npm registry): run `npm test` and `npm run build` in `sp3-customer-studio-ui`.
