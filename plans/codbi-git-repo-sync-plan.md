# CodBi – Git/Forgejo Repository Sync for Form Content

Status: implemented (Forgejo/Gitea REST transport, per-form token, pull-only, mapping
`form.css` / `form.js` / `files/<name>`). The write path into the form version and the
`ProjektRessource` files is reflection-based and best-effort; verify against the target FORMCYCLE
release's `FormVersionAPI` / `ProjektRessourcenAPI` method signatures in §4.2 / §7.

## 1. Question & answer

**Is it possible to link the JavaScript/CSS content of the formcycle designer and the
JS/CSS/XML/HTML files of the form's file management ("files" section) to a Forgejo (or generic
git) repository, and expose a "pull the current state into the form" button plus an up-to-date
status in a new section of the form properties CodBi panel?**

Yes. All required integration points already exist in this codebase, and none of them require
patching formcycle itself:

* Form properties are pluggable and already rendered in a "CodBi" category of the form properties
  panel – see [`registerCustomFormProperties()`](src/main/web/packages/designer/src/js/register-custom-form-properties.ts:39).
* Form-level JS/CSS is readable through the form model (`XForm#getUserCSS()`, already used in
  [`MirrorFormAccess.userCssOf()`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/mirror/MirrorFormAccess.kt:1603));
  the designer JS accessor is the analogous model method.
* Form files ("files" section) are `ProjektRessource` entities and are already listed with JPQL +
  reflection in [`XmlImportOptions.resources()`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/workflow/XmlImportOptions.kt:44),
  and there is a dedicated formcycle API `de.xima.fc.api.entity.ProjektRessourcenAPI`.
* The plugin already ships its own backend endpoints via `IPluginServletAction` (e.g.
  [`MirrorServletAction`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/mirror/MirrorServletAction.kt:32))
  that the designer frontend calls with `plugin?name=…&action=…`. This is exactly the pattern a
  `status` / `pull` endpoint needs.

What is **not** yet present is a git client: no JGit (or similar) dependency exists in
[`pom.xml`](pom.xml:241). That is the one genuinely new dependency, and the single point where a
design decision must be made (§3 and §7).

## 2. Current architecture (the pieces we will reuse)

### 2.1 Form properties → designer panel

1. Canonical property keys live in
   [`constants.properties`](src/main/resources/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/constants.properties:26)
   (`designer.property.*`, `designer.category.codbi_panel`, servlet action names).
2. Maven reads that file into build properties (`properties-maven-plugin`, keyPrefix `constants.`,
   see [`pom.xml`](pom.xml:756)) and the build regenerates the Kotlin `model.Constants` and the
   TypeScript `constants.ts` (generated files, e.g.
   [`constants.ts`](src/main/web/packages/common/src/js/constants.ts:1)).
3. The designer registers each property in
   [`register-custom-form-properties.ts`](src/main/web/packages/designer/src/js/register-custom-form-properties.ts:39)
   via `registerCustomFormProperty({ editor, cat, property, label, availableIf, … })` using the
   keys from `Constants`.
4. The backend reads the persisted values in
   [`CodbiFormProperties.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/CodbiFormProperties.kt:54),
   which wraps `XFormProperties`.

### 2.2 Form content that should be syncable

| Content | Storage | Existing accessor |
|---|---|---|
| Form designer **CSS** | form model (`XForm`) | [`MirrorFormAccess.userCssOf()`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/mirror/MirrorFormAccess.kt:1603) via `XForm#getUserCSS()` |
| Form designer **JavaScript** | form model (`XForm`) | analogous `XForm#getUserJavaScript()` (verify exact name per FC 8.5.x; reflection fallback as used everywhere else) |
| Files section (**JS/CSS/XML/HTML**) | `ProjektRessource` entities | [`XmlImportOptions.resources()`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/workflow/XmlImportOptions.kt:44) + `ProjektRessourcenAPI` |

### 2.3 Backend endpoint pattern

[`MirrorServletAction.execute()`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/mirror/MirrorServletAction.kt:51)
dispatches on `action=…`, resolves the backend user (`getBenutzer`) and a `UserContext`, and answers
with JSON via `PluginServletActionRetVal(ServletResponse(EResponseType.JSON, json))`. The entity
manager / query / close helpers are
[`WorkflowMirrorAccess`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/mirror/WorkflowMirrorAccess.kt:24).

### 2.4 Designer UI pattern

The panel currently uses stock editors (`TextEditor`, `CheckboxEditor`, `SelectEditor`) plus custom
editors (`CodbiSwitchEditor`, `CodbiSelect`, `CodbiGuardCssEditor`,
`GuardSectionDividerEditor`). A new section therefore needs a **custom editor** that renders the
repo-URL input, the status line and the pull button, and talks to the new servlet action
(compare [`CodbiGuardCssEditor.ts`](src/main/web/packages/designer/src/js/CodbiGuardCssEditor.ts:1)).

## 3. Transport: Forgejo REST API vs. JGit vs. git CLI

Recommended: **Forgejo/Gitea REST API first, JGit as a later generalization.**

| Option | Pros | Cons |
|---|---|---|
| **Forgejo REST API** (recommended) | No new heavy dependency; works over plain HTTP(S); token auth is trivial and safe to store per-form; file listing + raw content + tree/blob SHA for "up to date" are first-class (`GET /api/v1/repos/{owner}/{repo}/contents/{path}`, `/git/trees/{sha}`); identical API on Gitea, and near-identical on GitHub/GitLab | Forgejo/Gitea specific (not "generic git"); requires a token for private repos |
| **JGit** | Truly generic git (any remote incl. Forgejo); real clone/fetch/status/pull semantics | Adds a multi-MB dependency + transitive deps that must be bundled or excluded carefully (the project already bans duplicate Guava/etc. – see the `provided` scoping notes in [`pom.xml`](pom.xml:343)); local repo cache must be managed on the server filesystem; auth via credential provider is more code |
| **git CLI** | Generic git | Depends on a `git` binary on every server node; capturing output/errors is fragile; not portable |

For the stated requirement ("most important Forgejo"), the REST API is the smallest, most robust
solution and avoids the classloader/bundling pitfalls this plugin explicitly documents. The design
below is therefore Forgejo-first, with the servlet action kept behind a small `GitSyncTransport`
interface so a JGit implementation can be added later without touching the UI.

## 4. Proposed design

### 4.1 New form properties (added to `constants.properties`, then regenerated)

* `designer.property.git_repo_url` → `codbi-prop-git-repo-url` (default `""`)
* `designer.property.git_branch` → `codbi-prop-git-branch` (default `main`)
* `designer.property.git_token` → `codbi-prop-git-token` (default `""`, secret – stored in the form
  definition like `codbi-prop-guard-secret` already is)
* `designer.property.git_section` → `codbi-prop-git-section` (visual section header, no value)
* `git.servlet_action.name` → `CodBi_GitSync`

### 4.2 Backend

New package `logic/gitsync/`:

* `CodbiGitSyncServletAction.kt` – `IPluginServletAction` named `CodBi_GitSync`, dispatching:
  * `action=status&form=project-<id>` → JSON `{ status: "unconfigured|up_to_date|behind|error", … }`
    by comparing (a) the repo's current branch head/tree SHA against (b) the last-pulled SHA stored
    on the form, and/or by hashing form content vs. repo content.
  * `action=pull&form=project-<id>` → fetches the mapped files from the repo and writes them into
    the form (designer JS/CSS + `ProjektRessource` files), then returns `{ status, updatedFiles }`.
  * `action=resolve&repoUrl=…` → helper to normalise a Forgejo URL (`owner`, `repo`, API base) for
    the UI.
* `GitSyncTransport.kt` – interface (`resolve`, `listTree`, `readFile`, `headRef`) with:
  * `ForgejoGitSyncTransport.kt` (HTTP via `HttpURLConnection`, JSON via Jackson/Gson already on
    classpath; `Authorization: token <token>`).
  * Later: `JgitGitSyncTransport.kt`.
* `FormGitContent.kt` – reads/writes the four syncable content groups using the accessors in §2.2
  (write designer JS/CSS via the form model/persist JSON; write files via
  `ProjektRessourcenAPI` or the same entity path `XmlImportOptions` reads).

### 4.3 Frontend (designer)

New `CodbiGitSyncEditor.ts` (registered like `CodbiGuardCssEditor`):
* renders the repo-URL `TextEditor`, branch `TextEditor`, token `TextEditor` (password) and a
  status badge (`up to date` / `behind` / `not configured` / `error`),
* a **Pull** button calling `plugin?name=CodBi_GitSync&action=pull&form=<formKey>`,
* a **Check status** call on panel open / on URL change,
* registered in
  [`register-custom-form-properties.ts`](src/main/web/packages/designer/src/js/register-custom-form-properties.ts:39)
  under `designer.category.codbi_panel`, guarded by `WhenCodBiEnabled`, placed after the Guardian
  block with a section-divider editor.

### 4.4 File mapping convention

ALL synchronised files live under a `Form/` directory at the repository root (never in the root):

| Repository path | Maps to FORMCYCLE content |
|---|---|
| `Form/designer.css` | the form designer's custom **CSS** area (`XForm#getUserCSS`) |
| `Form/designer.js` | the form designer's custom **JS** area (`XForm#getUserJS`) |
| `Form/files/<name>` | one file of the form's **file-management** ("files" section, `ProjektRessource`), keeping its ORIGINAL file name + extension (`.js`, `.css`, `.html`, `.xml`, `.txt`, …) |

`<name>` is matched case-sensitively by file name; the pull creates/updates the `ProjektRessource`
entry with the repo content. Files under `Form/files/` that are new in the repo are created in the
form; form files absent from `Form/files/` are reported as `not_in_repo` in the status.

The mapping can later be made configurable via a JSON property; v1 hard-codes the `Form/` convention
above (`git.map.designer_css` / `git.map.designer_js` / `git.map.files_dir` in `constants.properties`).

## 5. Security considerations

* The token is a per-form secret, persisted exactly like `codbi-prop-guard-secret` (form
  definition). Never returned by `status`/`pull`; the UI writes it but only ever receives a masked
  placeholder back.
* The servlet action must re-resolve the backend user and confirm write permission before
  mutating the form (same `getBenutzer` + `UserContext` flow as
  [`MirrorServletAction`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/mirror/MirrorServletAction.kt:53)).
* Optional hardening: a plugin-property allow-list of permitted repo hosts (`GitSync_HostAllowlist`)
  so a form cannot make the server fetch arbitrary URLs.

## 6. Implementation phases

1. **Constants + properties** – add §4.1 entries to `constants.properties`; add getters to
   [`CodbiFormProperties.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/CodbiFormProperties.kt:54).
2. **Backend service** – `FormGitContent` (read/write the four groups) + `ForgejoGitSyncTransport`
   (tree list, raw file, head ref) + status/pull orchestration.
3. **Servlet action** – `CodbiGitSyncServletAction` (status/pull/resolve), mirroring
   [`XmlImportServletAction`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/workflow/XmlImportServletAction.kt:23).
4. **Designer UI** – `CodbiGitSyncEditor.ts` + registration + i18n keys
   (`i18n_en.properties`, `i18n_de.properties`).
5. **Tests** – unit tests for URL parsing, status comparison, and file mapping (following
   [`__tests__/register-custom-form-properties.spec.ts`](src/main/web/packages/designer/__tests__/register-custom-form-properties.spec.ts:1)).
6. **Build** – `mvn -P … package` + frontend build to regenerate `constants.ts`/`Constants.kt` and
   bundle the new editor.

## 7. Open decisions (blocking implementation)

1. **Transport**: Forgejo REST API only (recommended, smallest), or JGit for generic git support
   (adds a bundled dependency and a server-side clone cache)? Also: is the git server reachable
   from the **backend** (the servlet runs server-side)?
2. **Private repos / auth**: per-form token property (stored in the form definition) acceptable?
3. **Mapping**: is the v1 hard-coded convention (`form.css`, `form.js`, `files/<name>`) sufficient,
   or must the mapping be configurable per form from day one?
4. **Push direction**: requirement is pull-only. Should "push current form state into the repo"
   also be in scope now or later?

## 8. Effort estimate

Backend service + servlet action ≈ 400–600 lines; designer editor ≈ 300–400 lines; constants +
i18n + tests ≈ 200 lines; build plumbing for the transport dependency ≈ small (REST: none, JGit:
pom + assembly adjustments).
