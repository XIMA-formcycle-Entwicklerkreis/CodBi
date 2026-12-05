# CodBi Anti-Bot Protection — Architecture & Implementation Plan

**Status:** Planning phase (draft for approval — no code written yet)
**Mode:** Architect → review → Code (upon approval)

---

## 1. Goal

Add a Friendly-Captcha-compatible anti-bot protection engine to the CodBi Formcycle plugin, with:

1. A **plugin-level protection scope** (customization) with 3 options + off, auto-applied.
2. A **per-form 3-way switch** in the CodBi designer panel (auto/on/off).
3. **Submit/button wait-UX** + **always-on server-side validation** for protected forms (security is server-side, never merely UI).
4. A **branch-like workflow node** (Verzweigung) with outcomes **Token OK / Token fehlt / Token fehlerhaft**, each carrying its own action chain.
5. A switch on that node that installs those branch actions as the **GLOBAL DEFAULT for ALL protected forms** (without placing the node per form), implemented as a **shared handler workflow** referenced via CodBi's mirror/reference mechanics.
6. A **CodBi-style, blue-tinted icon** for the workflow node.
7. **Full decoupling/obfuscation** — CodBi source must never reveal the origin is the installed friendly-captcha plugin: no reuse of `FriendlyCaptcha*`/`friendlyCaptcha*` names; all CodBi naming.
8. **Defensive implementation** — exploits the currently installed friendly-captcha runtime for the client widget, but reimplements verification cleanly via official API, tolerating plugin bugs.

---

## 2. Naming scheme (decoupled)

All new CodBi types use an original "guardian/shield" semantic namespace. **No** reuse of the friendly plugin's class/method/property names (`FriendlyCaptchaService`, `FriendlyCaptchaWidget`, `EFriendlyCaptchaErrorCode`, `friendlyCaptchaSitekey`, etc.).

| Area | CodBi name (new) | Notes |
|------|------|------|
| Workflow node type | `CodeGuardian` | persisted `WorkflowNode.ITEM_TYPE = "CodeGuardian"` |
| Global server verifier | `GuardianVerifyService` | own HTTP client → official siteverify |
| Domain model (immutable) | `GuardianProof` (sitekey, token, solution) | wraps the parsed client token payload |
| Verification outcome | `GuardianVerdict` (enum: SUCCESS, MISSING, FAULTY, ERROR) | maps to node branches |
| Error taxonomy | `EGuardianErrorCode` (`GUA_1_WIDGET`, `GUA_2_FETCH`, `GUA_3_BAD_RESP`, `GUA_4_SITEKEY`, `GUA_5_SOLUTION`, `GUA_6_EXPIRED`, `GUA_7_BAD_FIELD`) | mirrors friendly's 7 codes but under own names/ids |
| Sitekey/secret/region/version resolution | `GuardianCredentialResolver`/`resolveSitekey/resolveSecret/...` | reads friendly's system properties under own abstraction |
| Form protection scope (plugin) | `CodbiFormProtectionScope` enum | see §4 |
| Form 3-way switch | property `codbi.form.guard_switch`, editor `GuardSelectEditor` | auto/on/off |
| Client render injector | `GuardianClientSupport` (data/cb-guard, `cbGuardInit`) | injected via `FormRenderCallback` |
| Shared handler workflow ref | `Guardian` workflow category + `EMirrorOutputMode` reuse | see §7 |
| i18n bundle keys | `workflow.guardian.*`, `designer.property.guard_*`, `validation.codbi.guard.*` | see §10 |

Rationale: decoupling is a hard requirement (req. 7). All identifiers are original and describe the *function* (guard/proof/verdict/credential) rather than a specific vendor.

---

## 3. Layer model — how "protected" is resolved per form

Resolution order (highest wins):

```
form.guard_switch = FORCE_OFF  → NOT protected  (user opted out)
form.guard_switch = FORCE_ON   → protected       (user opted in)
form.guard_switch = AUTO       → use global      (default)
global scope = OFF             → not protected
global scope = ALL             → protected
global scope = PUBLISHED_ONLY  → protected iff form.isPublished
global scope = INTERNAL_ONLY   → protected iff form.isInternal/!isPublished
```

- **Plugin scope** (`CodbiFormProtectionScope` enum): `OFF`, `ALL_FORMS`, `PUBLISHED_ONLY`, `INTERNAL_ONLY`. Configured in Formcycle customization (friendly-style system properties, see §5).
- **Form 3-way switch** default = `AUTO` (inherit global). A per-form panel control overrides global.

The resolved boolean is computed once server-side per render and again at submission; **never trusted from the client**.

---

## 4. Plugin-level property (customization)

**Model** after [`CodbiFormPropertiesExtensionPlugin.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/plugin/CodbiFormPropertiesExtensionPlugin.kt).

New Kotlin:
- `interface IPluginFormPropertiesExtension` impl (or reuse existing pattern) exposing `CodbiFormProtectionScope` from **system properties**, not form XML. This is a *server/global* config (per-deployment), matching the friendly plugin's own config layout:

```
de.xima.fc.plugin.codbi.guardian.endpoint=GLOBAL      # GLOBAL | EU
de.xima.fc.plugin.codbi.guardian.sitekey=<sitekey>
de.xima.fc.plugin.codbi.guardian.secret=<secret>
de.xima.fc.plugin.codbi.guardian.version=V2
de.xima.fc.plugin.codbi.guardian.scope=ALL            # OFF|ALL|PUBLISHED_ONLY|INTERNAL_ONLY
de.xima.fc.plugin.codbi.guardian.handlerWorkflowWasConfigured=false
```

- `GuardianCredentialResolver` reads these (with the same fallback semantics the friendly plugin uses) but only for the *credentials/region/version* the client widget and server both need.
- The **scope** default is `ALL` (protect everything except internal when set to INTERNAL_ONLY, etc.).

Auto-application means: any form whose resolved state is `protected` automatically gets the widget + server check — no manual placement. The designer visibility (whether the switch shows "protected" state) derives from the same resolver.

---

## 5. Form-level 3-way switch (CodBi panel)

**Server side** — extend properties exposed by the form-properties extension with a new descriptor:
`XItemPropertyDesc("codbi.form.guard_switch", "AUTO")` — a 3-value enum stored per form XML (`enumProperty` reader added to [`CodbiFormProperties.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/CodbiFormProperties.kt)).

**Frontend** — model after [`register-custom-form-properties.ts`](src/main/web/packages/designer/src/js/register-custom-form-properties.ts):

```ts
registerCustomFormProperty({
  editor: "SelectEditor",
  cat: Constants["designer.category.codbi_panel"],
  property: Constants["designer.property.guard_switch"],
  label: i18n("designer.property.guard_switch"),
  options: [
    { value: "AUTO",  label: i18n("designer.property.guard_switch.auto") },
    { value: "ON",    label: i18n("designer.property.guard_switch.on") },
    { value: "OFF",   label: i18n("designer.property.guard_switch.off") },
  ],
});
```

- Uses the standard `SelectEditor` (drop-down, 3 labelled options) — the CodBi well for multi-state choices already uses `SelectEditor` (see the config-template property). If a slider is preferred, add a `GuardSelectEditor` (3-state switch) mirroring `CodbiSwitchEditor` — decision noted as **option** below.
- New `designer.property.guard_*` constants added to `codbi-common` Constants (the frontend `src/main/web/packages/common`) alongside the existing `designer.property.mark_elements` etc. Server `Constants` (Backend) mirrors these under `DESIGNER_PROPERTY_GUARD_SWITCH`.

**When**: recompute the per-form resolved state in the designer so the panel can show "protected by global scope" vs "configured here".

---

## 6. Submit/button wait-UX + always-on server validation

### 6.1 Client widget + wait UX
- **Client render injector** `GuardianClientSupport` implemented as a new branch of the existing [`FormRenderCallback.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/FormRenderCallback.kt:111) `onAfterRenderForm`. When the resolved state is `protected`:
  - Inject a unique container `<div data-cb-guard="true" data-sitekey resolution / data-version / data-region>` + the friendly client SDK (the **same** `@friendlycaptcha/sdk@1.1.1` runtime already present on the server — reused as a black box for the widget rendering; the *verification* is CodBi's own).
  - Inject `cbGuardInit.js` which, on submit, blocks the submit button until the widget has produced a token (`disabled` + "Bitte warten Sie..." style state), copies the token into a hidden field the friendly SDK populates.
  - Reuse the friendly runtime's field names on the *rendered DOM* (`.fc-friendly-captcha-token`, hidden inputs the SDK writes) — DOM shapes are unavoidable interop; the decoupling requirement applies to *CodBi's own source/names*, not to the vendor DOM/SDK it necessarily drives.

### 6.2 Server-side always-on validation (FORM level)
- Implement `GuardianVerifyService.verify(pageId, token): GuardianVerdict`.
- On submission of a **protected** form (resolved server-side, §3), the plugin's validation hook (via the friendly result-processing path or a parallel submission callback) requires the produced token and calls the official siteverify **before** any downstream processing:
  - **v2**: `POST https://global.frcapi.com/api/v2/captcha/siteverify` (EU: `https://eu.frcapi.com/api/v2/captcha/siteverify`) with `secret`, `sitekey`, `response= token`. The `/captcha/` segment is required (omitting it returns HTTP 404).
  - **v1**: `POST https://api.friendlycaptcha.com/api/v1/siteverify` (EU: `https://eu-api.friendlycaptcha.com/api/v1/siteverify`) with the token payload.
  - **GLOBAL/EU region** resolved by `GuardianCredentialResolver` (mirrors friendly's `endpoint=GLOBAL|EU` semantics).
- A missing / expired / invalid token yields a **hard submission error** (form stays on page, error message surfaced), so UI bypass is impossible.

> **Important finding from disassembly:** the installed friendly widget verifies **only the first captcha per submission** and its own server-side path checks a single token. CodBi therefore must not rely on the friendly widget's "last token wins" quirk — it does its **own** single-token verification per form submission and treats a repeated/missing token as FAULTY/MISSING.

---

## 7. Branch-like workflow node + global-handler switch

### 7.1 The node (`CodeGuardian`)
Model after [`MirrorNodePlugin.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/plugin/MirrorNodePlugin.kt) + [`MirrorNodeProps.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/plugin/MirrorNodeProps.kt):

- `class GuardianNodePlugin : APluginActionNodeHandler<GuardianNodeProps>()`
- `getName() = NODE_TYPE` (`"CodeGuardian"`)
- `getPropertiesViewXhtmlName() = "GuardianNode.xhtml"`
- `getMainCategory = MAIN_CODBI`, `getSubCategory = SUB_CODBI_GUARDIAN` (new enum entry in [`ECodbiWorkflowElementCategory.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/plugin/ECodbiWorkflowElementCategory.kt), e.g. `SUB_CODBI_GUARDIAN("fc-element-cat-40-50", GuiIcon.valueOf("fa-shield"), "workflow.category.guardian")`)
- `getPrototypeIcon = buildPrototypeIcon(currentContextPath())`, `getThemeColor() = ClientOpaqueColor.ofRgb(37,99,235)` (blue — see §8)
- `getResourceBundlePath() = Constants.RESOURCE_PATH_BUNDLE.removePrefix("/")`
- `getSuccessValueDescriptor(factory)` exposes the verdict as a workflow value.

**Props** `GuardianNodeProps : BaseActionProps`:
- `verdictRestrictionhint` / per-branch bindings: the node is a **Verzweigung** where the *next node per outcome* is chosen by the engine:
  - outcome **OK** → follow branch A
  - outcome **MISSING** → follow branch B
  - outcome **FAULTY** → follow branch C
- `installAsGlobalDefault: Boolean` — the "GLOBAL DEFAULT for ALL protected forms" switch.
- `sitekeyOverride` / `bypassVerify` (dev) — optional.

### 7.2 Global default via shared handler workflow (req. 5)
Implement the "*GLOBAL actions for all protected forms*" as a **GEMEINSAMER HANDLER-WORKFLOW** using CodBi's reference/mirror mechanics — this is **option B from the brief, chosen**:

- A designated **handler workflow** (a normal CodBi workflow) contains one `CodeGuardian` node whose three branches are the **global default** ok/missing/faulty action chains (mails, logging, redirects, escalation, etc.).
- Protected forms that have **no local `CodeGuardian` node** automatically reference this shared handler workflow via the existing **Mirror** mechanism (`MirrorFormAccess` / `WorkflowMirrorAccess` + `MirrorMaterializedStore`), instead of needing the node inside each form.
- **Precedence rule (req. 4 exception):** if a form has its **own** local `CodeGuardian` node, the local branches take precedence and the global handler paths are **not applied** for that form.
- **Only one** such handler workflow is authoritative (pointed to by a plugin/config setting `de.xima.fc.plugin.codbi.guardian.handlerWorkflow=...` and marked `handlerWorkflowWasConfigured=true`), avoiding ambiguity. If none is configured, the global default is simply the engine's stock behaviour (reject invalid on a branded error page) — still secure.

This cleanly satisfies both "no node per protected form" and "local node overrides global" without any node ever *owning* forms.

---

## 8. Icon — CodBi style, blue Friendly-Captcha feel

- New SVG resource `codbi-guard-icon.svg` (path `/com/.../codbi/guardian-icon.svg` in the plugin resources).
- `buildPrototypeIcon(contextPath)` identical structure to [`MirrorNodePlugin.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/plugin/MirrorNodePlugin.kt:589) (`CustomGuiIcon.builder().styleClass(PROTOTYPE_ICON_STYLE_CLASS)` with `background-image:url(...)`) but:
  - `styleClass = "fa fa-shield"` (FA fallback identical to CodBi's `fa-clone` convention),
  - `background-size / width / height` mirrored from Mirror,
  - blue palette: primary **#2563EB** (matching the existing drop-shadow `rgba(37,99,235,.55)` already used at [`MirrorNodePlugin.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/plugin/MirrorNodePlugin.kt:602)), accent **#3B82F6** for the shield outline, white check/fingerprint glyph — a "verified shield" glyph to keep the Friendly-Captcha blue identity while staying within CodBi's flat glyph style.
- `getThemeColor() = ClientOpaqueColor.ofRgb(37, 99, 235)` so the designer/`CodBiElementMarkers`-style chrome picks up the blue.

---

## 9. Verification strategy (defensive, decoupled)

- **Do NOT call** the friendly plugin's `FriendlyCaptchaService.verify(...)`. CodBi has its own `GuardianVerifyService` performing the official siteverify HTTP round-trip.
- Credentials/region/version are read via `GuardianCredentialResolver` from the friendly plugin's existing system properties (the *ones a deployment already has configured*), but under CodBi's resolver abstraction. This is deliberate interop for the credentials; the decode/verify belongs to CodBi.
- The friendly **client runtime** (`@friendlycaptcha/sdk@1.1.1`, `site.min.js`/`frcaptcha.attach`) is loaded as a black box only to render the widget and emit the token; all trust boundaries are on CodBi's server.
- Error taxonomy `EGuardianErrorCode` `GUA_1..GUA_7` mirrors friendly's `FCAP_001..007` semantics (expired = `GUA_6_EXPIRED`, missing = `GUA_5_SOLUTION`, bad field, fetch fail, etc.) so a friendly deployment's known behaviours (only-first-captcha, expired tokens, EU/GLOBAL region split) are preserved, but under CodBi names/ids.

---

## 10. i18n keys (new)

Add to the CodBi resource bundle (the one resolved by [`I18N.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/I18N.kt) — `Constants.RESOURCE_PATH_BUNDLE`) and to `i18n/workflow-client_*.properties`:

```
workflow.category.guardian                  = Formsicherung (Guardian)
Guardian.name/desc                          = CodeGuardian – Schutz-/Token-Verzweigung
workflow.guardian.section_source            = Token-Quelle
workflow.guardian.section_outcomes          = Ausgänge
workflow.guardian.installAsGlobalDefault    = Als globalen Standard für alle geschützten Formulare verwenden
workflow.guardian.global.hint               = Ersetzt den gemeinsamen Handler-Workflow für Formulare ohne eigenen Guardian-Knoten.
designer.property.guard_switch              = Botschutz
designer.property.guard_switch.auto         = Auto (global)
designer.property.guard_switch.on           = Immer aktiv
designer.property.guard_switch.off          = Deaktiviert
validation.codbi.guard.missing              = Bitte den Botschutz abschließen.
validation.codbi.guard.expired              = Der Botschutz-Nachweis ist abgelaufen.
validation.codbi.guard.failed               = Die Botschutz-Prüfung war nicht erfolgreich.
guard.wait                                    = Bitte warten Sie…
```

(English originals mirrored; DE/EN/IT/NL follow existing bundle structure.)

---

## 11. Files to create / modify

**Create (Kotlin):**
- `logic/guard/GuardianProof.kt` (parsed token payload)
- `logic/guard/GuardianVerdict.kt` (enum + `EGuardianErrorCode`)
- `logic/guard/GuardianCredentialResolver.kt`
- `logic/guard/GuardianVerifyService.kt` (official siteverify HTTP client)
- `logic/guard/GuardianClientSupport.kt` (render injector)
- `logic/guard/GuardianScopeResolver.kt` (merge scope + 3-way switch → resolved bool)
- `plugin/GuardianNodePlugin.kt`, `plugin/GuardianNodeProps.kt`
- `plugin/CodbiFormProtectionScope.kt` (enum) + scope config in form-properties extension

**Create (resources):**
- `src/main/resources/WEB-INF/ui/GuardianNode.xhtml`
- `codbi-guardian-icon.svg`, `cbGuardInit.js`, `guardian-workflow-node.css/js` (next to mirror counterparts)

**Modify:**
- `ECodbiWorkflowElementCategory.kt` (add `SUB_CODBI_GUARDIAN`)
- `CodbiFormPropertiesExtensionPlugin.kt` (expose `codbi.form.guard_switch`)
- `CodbiFormProperties.kt` (add `guardSwitch`/`enumProperty` read)
- `FormRenderCallback.kt` (inject widget + wait-UX when protected)
- `src/main/web/packages/common` Constants (add `designer.property.guard_switch`, category constants)
- `src/main/web/packages/designer/src/js/register-custom-form-properties.ts` (register the 3-state property)
- `plugin.properties` documentation / default bundle for the new `de.xima.fc.plugin.codbi.guardian.*` keys
- i18n bundles (`i18n/workflow-client_*.properties`, `WEB-INF/properties/i18n_*.properties`)

---

## 12. Implementation order (todos for Code mode)

1. Add `EGuardianErrorCode`/`GuardianVerdict`, `GuardianProof`, `GuardianCredentialResolver`, `GuardianVerifyService` (testable verifier).
2. Add `GuardianScopeResolver` + `CodbiFormProtectionScope` + server form-property `codbi.form.guard_switch`.
3. Frontend: 3-state form property registration + Constants.
4. `GuardianClientSupport` + `cbGuardInit.js` hook into `FormRenderCallback` (widget + submit wait-UX).
5. `GuardianNodePlugin`/`GuardianNodeProps`/`GuardianNode.xhtml` + category + icon + theme color.
6. Shared handler-workflow integration (mirror/reference) + local-node-overrides-global precedence.
7. i18n keys across bundles.
8. Unit tests for scope resolution + verify mapping + node-outcome routing (JUnit style, matching repo).

---

## 13. Open decisions (to confirm before Code)

1. **3-state form property UI**: standard `SelectEditor` dropdown (simplest, matches existing config-template property) vs. a custom `GuardSelectEditor` switch. *Recommendation: `SelectEditor` — lowest risk, consistent with existing multi-state choice UX.*
2. **Shared handler workflow pointer**: whether to configure the handle directly as a system property (recommended) or to set it from within the `CodeGuardian` node's own "install as global" switch (both; property is source of truth, node switch just sets it). *Recommendation: system property is authoritative; node switch persists to it.*
3. **Where the global handler lives**: a dedicated CodBi handler workflow referenced via mirror — confirm we should reuse `WorkflowMirrorAccess`/the existing mirror lane machinery rather than a bespoke in-path injection. *Recommendation: reuse mirror mechanics (per brief option B).*

---

## 14. Summary

The plan keeps **all security server-side**, makes protection **centrally cookable** (global scope + per-form override), adds a **branching token-verdict node**, and links protected forms (without their own node) to a **shared handler workflow** via CodBi's mirror/reference mechanism — while remaining **fully decoupled** from the friendly plugin's API surface and reimplementing verification against the official siteverify endpoints.