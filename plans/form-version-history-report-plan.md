# Form & Workflow Version History — "What changed lately?" report

**Status:** Design proposal (verified against FORMCYCLE 8.5.3 jars + H2 schema)
**Implementation status (2026-11-22):** Phases 1–3 are implemented.
- Data access: [`MirrorFormAccess`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/mirror/MirrorFormAccess.kt) region "Version history" (`formVersions`, `formJsonForVersion`, `formVersionBackups`, `formVersionBackupJson`, `activeWorkflowVersionId`, `workflowVersionBackups`, `workflowBackupJson`). The APIProvider field is `WORKFLOW_VERSION_API` (verified via `javap`), not `WORKFLOW_VERSION`.
- **Live finding (2026-11-22): the plan's "each publish appends a FormVersion" assumption was WRONG.** FORMCYCLE logs `[Publish] Updating form version …` and mutates the active `FormVersion` in place. The per-SAVE history is `FormVersionBackup` (`file_form_version_bak`): `doBackup` copies the form file data byte-for-byte and `FormVersionAPI.getFormAsString` proves it is UTF-8 JSON. `FormHistoryReport` therefore diffs save backups (labelled `Speicherung`) plus explicit versions (labelled `Version N`), de-duplicates payloads and sorts by timestamp; `snapshotCounts` + explicit warnings report when only one snapshot exists.
- Diff engines: [`FormHistoryDiff`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/history/FormHistoryDiff.kt), [`WorkflowHistoryDiff`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/history/WorkflowHistoryDiff.kt).
- Report: [`FormHistoryReport`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/history/FormHistoryReport.kt) (date/version addressing, newest-pairs cap, 26k-char context budget, warnings).
- Chat wiring: `need_form_history` signal + `## VERSION HISTORY (FORMCYCLE)` injection + `history` reply key in [`AICodBiAssistant.kt`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt); prompt [`codbi-chat-history.md`](../src/main/resources/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/prompts/codbi-chat-history.md) registered in `index.json`.
- UI: history card with Chart.js timeline, per-version delta lists and **dependency-free SVG diagrams** — a left-to-right tree of the form structure (parent index → elbow connectors with arrowheads) and a vertical workflow flow — in [`ai-assistant.html`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant/ai-assistant.html) / [`ai-assistant.ts`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant/ai-assistant.ts) / [`ai-assistant.scss`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant/ai-assistant.scss). The layouts are cached per report in a `WeakMap`; the graphic is scrollable so large forms stay readable.
- **Interactive graph + maximizable popup (2026-11-22):** each diagram node carries `events[]` (`snapshot`, `at`, `author`, `action`, `fields`) and `created`; clicking a node toggles a floating detail card ("Erstellt in … von …", one entry per change with old → new values). A parent whose descendants changed shows a count badge; its detail card lists the changed descendants with action/snapshot/author, and clicking a descendant badge scrolls to that node and opens its details. The graph is shared via `<ng-template #historyGraphTpl>` and can be opened in a modal/draggable/resizable/maximizable PrimeNG dialog whose size transitions animate maximize/restore (0.22 s).
- Verification: Kotlin compile green; `FormHistoryDiffTest`, `WorkflowHistoryDiffTest`, `FormHistoryReportTest` green; Angular `tsc --noEmit` green. Angular AOT build and live-server verification are still pending (the workspace build currently fails on PRE-EXISTING unresolved `codbi-common` / `xdbc` paths).
- Not yet implemented: evolution aggregation over months, PDF export. (The graphical representation is now an SVG tree/flow — no Mermaid dependency needed; the prompt no longer asks the model to print diagram code.)

**Goal:** Teach the CodBi chat assistant to answer questions like
„Welche Änderungen hatte dieses Formular in letzter Zeit?", "What did xy change in the last save?",
"Show me the Entwicklung of this form since January" — with authors, timestamps, element/node-level
deltas and optional diagrams.

---

## 1. What FORMCYCLE actually stores (verified)

### 1.1 Form versions — full, durable snapshots

| Fact | Evidence |
|---|---|
| Each publish creates a `FormVersion` row with `versionsNummer` | `FormVersion` fields; `FormVersionAPI.getByProjekt` / `getByVersionNumber` / `getFormVersionCount` (`fc-api-8.5.3.jar`) |
| Every version's **complete** form is retrievable | `FormVersionAPI.getFormAsJSON(UserContext, FormVersion)` and `getFormAsString(...)` |
| Author + editor + timestamps per version | `FormVersion.getErsteller()` / `getBearbeiter()` / `getAngelegtAm()` / `getLetzteAenderungAm()` delegate to `FormVersionDatei` (`AFileEntity`), columns `user_name_created`, `user_name_modified`, `date_created`, `date_modified` |
| Intermediate saves are kept as backups | `FormVersionBackup` (`@Table("file_form_version_bak")`, `AFileEntity<FormVersion,…>`) + `IFormVersionBackupDao.allByFormVersion(...)` / `doBackup(ctx, formVersion, int)` |

### 1.2 Workflow versions — in-place edits + rotated backups

| Fact | Evidence |
|---|---|
| The active `WorkflowVersion` is **mutated in place** on save (`flag_wf_invalid`), so a version id is not a change detector | [`plans/workflow-path-mirror-node-feasibility.md:234`](workflow-path-mirror-node-feasibility.md:234) |
| `workflow_version` has **no** author/date columns | DDL `7.x/changelog-7.0.xml` (`fc-dao-8.5.3.jar`): id, lockingversion, uuid, project_id, description, version_number, flag_wf_invalid, max_backups |
| Backups carry author + editor + timestamps | `WorkflowVersionBackup` (`@Table("file_wf_version_bak")`) extends `AFileEntity` → `user_name_created`, `user_name_modified`, `date_created`, `date_modified` |
| Backup payload is a **workflow JSON** | `WorkflowVersionBackup.getPersistJson()` |
| Backups are rotated, default 10 | `workflow_version.max_backups INT DEFAULT 10`; `WorkflowPersistHelper.createNewBackup(...)` |
| Backups are listable per version | `IWorkflowVersionBackupDao.allByWorkflowVersion(ctx, workflowVersion)` |
| A ready-made diagram exists per backup | `WorkflowPersistHelper.loadSnapshotForBackup(ctx, backup)` → `FlowchartSnapshot`; also `loadSnapshotForPersisted(mandant, locale, versionId)` |
| Older versions are addressable | `WorkflowVersionAPI.getById` (AEntityAPI) and `getByVersionNumber(ctx, project, long)` |

### 1.3 CodBi's own change log (complementary)

`codbi_ai_assistant_log` stores, per AI run: `username`, `ts`, `workflow_version_id`,
`form_changes`, `workflow_changes`, `items` (full applied specs), `trips`
([`CodbiAiAssistantLog.kt:29`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/CodbiAiAssistantLog.kt:29)).
That is attribution for **AI-made** changes, not for manual designer edits.

### 1.4 Known limits

- Usernames are plain strings (no user id, no FK) → renames/deletions are not retroactively resolved.
- Workflow history granularity = backup rotation (`max_backups`); deep history can be pruned.
- `FormElement.uuid` uniqueness is `(uuid, form_version_id)` — stability across publishes must be
  confirmed (Phase 0) before relying on it as the diff key.
- `FormVersion` declares `ATTR_DATUM_PUBLIZIERUNG` but exposes no getter → use the file entity's
  `date_created` as the publish timestamp.

---

## 2. Product shape

Three user-facing capabilities, all served by one backend history service:

1. **Delta report** — "What changed in the last save?" / "Was hat xy geändert?"
   → compare version N-1 ↔ N (or backup B-1 ↔ B), attribute to author/editor + timestamp.
2. **Point-in-time report** — "What did the form look like on 2026-07-14?" / "Vergleiche Version 7
   mit Version 12" → resolve versions by date/time, version number or "the save before the last".
3. **Evolution report** — "Zeig mir die Entwicklung dieses Formulars seit Januar"
   → aggregate all versions in a range: growth of pages/fields, most-changed elements, workflow
   paths/nodes added over time, timeline chart; optional Mermaid diagram of the current or historic
   structure.

Language-agnostic: the intent is decided by the AI prompt, not by keyword matching (same philosophy
as the existing Matomo rule in [`codbi-chat-matomo-configured.md:2`](../src/main/resources/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/prompts/codbi-chat-matomo-configured.md:2)).

---

## 3. Architecture — mirror the existing `need_matomo_stats` round-trip

The chat already supports: AI emits `{"status":"need_<x>", ...}` → backend fetches data → model
re-runs with an injected `## …` section → structured data returned to the frontend for charts
([`AICodBiAssistant.kt:33696`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt:33696),
injection at [`AICodBiAssistant.kt:6386`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt:6386),
frontend rendering at [`ai-assistant.ts:4502`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant/ai-assistant.ts:4502)).

Reuse it 1:1:

### 3.1 Signal (AI → backend)

```json
{"status":"need_form_history","scope":"form","from":"2026-08-01","to":"2026-08-20","limit":10}
{"status":"need_form_history","scope":"workflow","compare":"last_two"}
{"status":"need_form_history","scope":"both","fromVersion":7,"toVersion":12}
```

Fields (all optional except `status`): `scope` = `form` | `workflow` | `both` (default `form`),
`from`/`to` ISO dates, `fromVersion`/`toVersion`, `compare` = `adjacent` | `last_two` | `range`,
`limit` (max pairs diffed, default 10, hard cap ~20).

### 3.2 Context block (backend → AI)

Injected exactly like the Matomo block:

```
## FORM VERSION HISTORY (FORMCYCLE)
{ "versions":[…], "summary":{…}, "warnings":[…] }
```

Compact schema (no raw HTML, no full payloads):

```json
{
  "form": {"title":"…", "key":"…"},
  "versions": [
    {
      "version": 12,
      "publishedAt": "2026-08-20T09:14:00+02:00",
      "author": "m.mustermann",
      "editor": "a.schmidt",
      "source": "publish",
      "changesSincePrevious": {
        "added":   [{"path":"Seite 1 / Container / Feld E-Mail","type":"XInput"}],
        "removed": [{"path":"Seite 1 / Alter Hinweis","type":"XSpan"}],
        "moved":   [{"path":"…","from":"Seite 1","to":"Seite 2"}],
        "changed": [{
          "path":"Seite 1 / Kontakt / Telefon","name":"telefon","type":"XInput",
          "fields":[{"attr":"label","from":"Telefon","to":"Telefonnummer"},
                    {"attr":"required","from":"0","to":"1"}]
        }],
        "workflow": {
          "addedNodes":  [{"path":"Verarbeitungskette 1","name":"Mail senden","type":"FC_MAIL"}],
          "removedNodes":[],
          "changedNodes":[{"name":"HTTP Request","type":"FC_HTTP_REQUEST",
                           "params":[{"key":"url","from":"…/v1","to":"…/v2"}]}]
        }
      }
    }
  ],
  "summary": {"versionsInRange":5,"added":12,"removed":3,"changed":27,"mostChanged":["telefon","iban"]}
}
```

### 3.3 Reply payload (backend → frontend)

Extend the existing chat reply JSON (`buildChatReplyJson`,
[`AICodBiAssistant.kt:34136`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt:34136)):

```json
{"text":"…Markdown report…",
 "history":{"kind":"delta|range|evolution","rows":[…]},
 "diagrams":[{"type":"mermaid","title":"Aufbau Version 12","code":"flowchart TD …"}]}
```

`history.rows` feeds a Chart.js timeline (the lib is already imported:
[`ai-assistant.ts:37`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant/ai-assistant.ts:37)).

---

## 4. Diff engine

### 4.1 Form diff (`FormHistoryDiffer`)

Input: two `getFormAsJSON` documents (or two backup payloads).

1. **Normalize** the JSON exactly like the rest of CodBi does: flat `items` array is authoritative,
   containers reference children via `properties.elements`; reconstruct the tree and record
   `path` = `Page / FieldSet / Container / Element` (names only, so it is language-stable).
2. **Match** elements by `uuid` when stable, else by `name` (unique per version via
   `uk (form_version_id, alias)`); unmatched old → `removed`, unmatched new → `added`.
3. **Classify** a matched pair:
   - `moved` when `parentid` changes but the element is otherwise identical;
   - `changed` when any comparable attribute differs.
4. **Attribute-level deltas** for: type, label/caption, placeholder, required, disabled/readonly,
   status/user-group visibility flags (`statusdependent`, `viewstatus`, `usergrouppendent`, …),
   options (label/value lists), validation rules, style/`attr`/size, prefill/default value,
   CodBi functionality attributes (`data-cb-*`), and rich text `rtevalue`.
5. **Rich text**: never emit the full HTML. Emit `{"attr":"rtevalue","textFrom":"…","textTo":"…",
   "htmlHashFrom":"…","htmlHashTo":"…"}` plus a short plain-text excerpt (≤200 chars), so the AI can
   say "the greeting text was replaced" without leaking the whole content.
6. **Ignore noise**: regenerated internal ids, ordering-only changes inside `properties`, editor
   metadata that does not render.

### 4.2 Workflow diff (`WorkflowHistoryDiffer`)

Sources, in preference order:
1. `WorkflowVersionBackup.getPersistJson()` for two adjacent backups of the same version
   (`allByWorkflowVersion`),
2. two distinct `WorkflowVersion`s (when the project actually holds several) via
   `getById` / `getByVersionNumber` → tasks + nodes + triggers,
3. fallback: current persisted nodes vs. newest backup.

Match by `WorkflowNode.uuid`/NodeKey, tasks by `uuid`, triggers by `uuid`+type. Report node
add/remove/move (parent/order index) and `customParameters` deltas with volatile display fields
stripped. Map node/trigger types to human labels using the existing catalogs in
[`formcycle-workflow-nodes.md`](../src/main/resources/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/prompts/formcycle-workflow-nodes.md).

### 4.3 Token budget

- Summarize per version: counts + at most N=25 detailed changes; the rest aggregated
  ("+7 weitere Änderungen an Seite 2").
- The AI can ask for a narrower range in a follow-up turn instead of receiving everything.

---

## 5. Time / version addressing

Resolution rules (backend, deterministic):

| User phrasing | Resolution |
|---|---|
| "the last save", "die letzte Änderung" | newest version vs. the one before it |
| "yesterday", "letzte Woche", "seit dem 01.07." | versions whose `date_created` falls in the range |
| "Version 7", "Stand vom 14.07." | exact by `versionsNummer`, or nearest version on/before that date |
| "the save before the last" | N-2 ↔ N-1 |
| ambiguous (several versions same day) | list candidates with author/time; AI asks via `need_clarification` |

Every reported change must cite `version`, `publishedAt` and `author`/`editor`, so the answer reads
like an audit trail ("In Version 12 (20.08.2026, 09:14, bearbeitet von a.schmidt) wurde …").

---

## 6. Diagrams

| Request | Implementation |
|---|---|
| "Zeig den Aufbau als Diagramm" | Mermaid `flowchart TD` generated from the normalized element tree (pages → containers → elements) |
| "Zeig den Workflow als Diagramm" | Mermaid flowchart from tasks/triggers/nodes (type + name); optionally render FORMCYCLE's own `FlowchartSnapshot` for full fidelity |
| "Entwicklung als Chart" | Chart.js timeline: changes per version/month, add/remove/change counts (lib already bundled) |

Frontend: add `mermaid` to the manager bundle and render fenced ` ```mermaid ` blocks in chat
bubbles (sanitized). Fallback when Mermaid is unavailable: a `<pre>` block, so the answer still
works.

---

## 7. Guardrails

- **Permissions:** history is read with the current user's `UserContext`; a user who cannot open the
  form must not receive its history.
- **Sensitive content:** structural diffs only; rich text as hashes + short excerpts. Never dump
  values of password/IBAN/health fields (`codbi_liefert` already knows the sensitive attributes).
- **Performance:** `getFormAsJSON` decrypts file data per version — cache parsed documents in an
  in-memory LRU keyed by `(formVersionId, date_modified)`; diff only the requested pairs; hard cap.
- **Retention honesty:** if backups were pruned, say so ("nur die letzten N Sicherungen sind
  verfügbar") instead of implying completeness.
- **Naming:** the existing "CHANGE HISTORY" means CodBi's AI log — call this feature
  **VERSION HISTORY / ENTWICKLUNG** everywhere (prompt, UI, logs) to avoid confusion.

---

## 8. Implementation phases

**Phase 0 — spikes (½ day)**
1. Confirm that a designer Save creates a `file_form_version_bak` row and a workflow Save creates a
   `file_wf_version_bak` row (row counts before/after; inspect `user_name_*`, `date_*`).
2. Confirm `FormElement.uuid` stability across two published versions of the same form.
3. Confirm the `int` argument of `IFormVersionBackupDao.doBackup` (backup retention) and where it
   comes from.
4. Measure `getFormAsJSON` size/time for a large form and both versions.

**Phase 1 — data access + diff engine (1–2 days)**
- `FormHistoryService` (list versions/backups, resolve by date/number, load JSON, cache).
- `FormHistoryDiffer` + `WorkflowHistoryDiffer`, pure functions with fixtures from two real versions
  of a test form (incl. added/removed/moved/renamed/changed, rich text, options, visibility flags).

**Phase 2 — chat wiring (1 day)**
- New signal parsing next to `parseMatomoRequest` (`AICodBiAssistant`);
- `buildFormHistoryContext(...)` injected as `## FORM VERSION HISTORY`;
- new prompt `codbi-chat-history.md` (seeded like `codbi-chat-context.md`, see
  [`AICodBiAssistant.kt:32861`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt:32861)) + `index.json` entry;
- reply JSON extension.

**Phase 3 — report UI (1–2 days)**
- version timeline table (author/time/version), diff chips (added/removed/changed), grouping by page;
- Mermaid rendering for structure/workflow diagrams;
- Chart.js evolution chart;
- persist the report in `chat_reply` so the change-log viewer can re-render it
  ([`ai-assistant-log.ts:1799`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant-log/ai-assistant-log.ts:1799)).

**Phase 4 — evolution + export (optional)**
- aggregate over a range (per month/quarter), most-changed elements, workflow path growth;
- export the report as Markdown/PDF.

---

## 9. Files to touch

| File | Change |
|---|---|
| new `src/main/kotlin/…/logic/cb/history/FormHistoryService.kt` | version/backup listing, date addressing, JSON loading + cache |
| new `…/history/FormHistoryDiffer.kt` | element-tree normalization + attribute diff |
| new `…/history/WorkflowHistoryDiffer.kt` | node/trigger/task diff over backup JSON / versions |
| [`AICodBiAssistant.kt`](../src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt:33664) | signal parsing, context builder, injection, reply payload |
| new `src/main/resources/…/prompts/codbi-chat-history.md` | intent rule + report wording + diagram contract (DE/EN, language-agnostic) |
| `…/prompts/index.json` | register the new prompt |
| [`ai-assistant.ts`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant/ai-assistant.ts:4502) | render `history` rows, timeline chart, Mermaid diagrams |
| [`ai-assistant-log.ts`](../src/main/web/packages/designer/Angular/Components/codbi-apidoc/projects/manager/src/app/ai-assistant-log/ai-assistant-log.ts:2007) | re-render stored history replies |
| `src/main/web/package.json` | add `mermaid` dependency |
| tests | differ unit tests with two real version fixtures; context-size guard tests |

---

## 10. Open questions

1. Should workflow **backups** be the primary history source, or should CodBi additionally snapshot
   the workflow JSON into its own table on every detected publish (survives `max_backups` pruning)?
2. May the report include CodBi's own AI log entries merged into the timeline (author = user,
   "via CodBi")? Recommended: yes, marked with a distinct source.
3. Which roles may request history (everyone who can open the form, or admins only)?
4. Is a retention guarantee needed for audits (e.g. keep a compact per-version change summary in a
   CodBi table so history survives backup pruning)?
