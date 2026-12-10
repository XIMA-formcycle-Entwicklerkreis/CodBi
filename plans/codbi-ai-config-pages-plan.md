# CodBi — AI Config Pages (System / Form Assistant / Matomo / Frontend)

## Goal

Split the deployment-wide AI plugin properties into per-mandant configuration pages, while
keeping infrastructure/secrets/pricing as plugin-only properties.

- **Plugin-only (no UI):** `AI_LLAMA_STD_ExternalUrl`, `AI_LLAMA_STD_ExternalApiKey`,
  `AI_LLAMA_STD_ExternalModel`, `AI_LLAMA_STD_MaxTokens`, `AI_LLAMA_STD_MaxPixels`,
  `AI_LLAMA_STD_MaxUploadBytes`, `AI_CachedImageExpiration`, `AI_LLAMA_STD_PriceCurrency`,
  `AI_LLAMA_STD_PricePerMInput`, `AI_LLAMA_STD_PricePerMOutput`,
  `AI_LLAMA_STD_PricePerMCachedInput`, `AI_LLAMA_STD_ThinkingPrice*`,
  `AI_LLAMA_STD_ModelUrl`, `AI_LLAMA_STD_MmprojUrl`, `AI_LLAMA_STD_ThinkingModelUrl`,
  `Active_AI` (already handled on the System page).
- **Frontend page:** `AI_QueueBadge`.
- **Matomo page:** `AI_FormAssistant_Matomo_*`.
- **Form Assistant page:** form-assistant behavior + workflow + `AI_Log_SensitiveElements`.
- **System page:** existing external switch + a new **Mail Bridge** section.

## Final menu structure

```mermaid
graph TD
    A[CodBi] --> B[AI]
    B --> C[System]
    B --> D[Specialists]
    B --> E[Form Assistant]
    B --> F[Matomo]
    B --> G[Frontend]
```

All five AI leaves reuse the single portal page `protected/ai-system-config.xhtml` (FORMCYCLE
only registers web endpoints for top-level entries + direct children), switching tabs via URL
fragments `#system`, `#specialists`, `#formassistant`, `#matomo`, `#frontend`.

## Storage model (one JPA entity + store per page)

Follow the existing [`CodbiAiSystemSettings`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/CodbiAiSystemSettings.kt:30) /
[`AiSystemSettingsStore`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AiSystemSettingsStore.kt:24)
pattern. Every column is nullable so a `NULL` means "inherit"; the store merges
`mandant row > system row (mandant 0) > plugin property > hardcoded default`.

### 1. `codbi_ai_system_settings` (extend)

Add nullable columns (new changeSet in `codbi-ai-system-settings-changelog.xml`):

| Column | Property | Default |
|---|---|---|
| `mail_enabled` | `AI_Mail_Enabled` | `true` |
| `mail_allowed_recipients` | `AI_Mail_AllowedRecipients` | `null` |
| `mail_max_per_hour` | `AI_Mail_MaxPerHour` | `10` |
| `mail_max_per_session` | `AI_Mail_MaxPerSession` | `3` |
| `mail_disclaimer` | `AI_Mail_Disclaimer` | `AI-Generated` |

### 2. `codbi_ai_form_assistant_settings` (new)

| Column | Property | Default |
|---|---|---|
| `web_access_enabled` | `AI_FormAssistant_WebAccess` | `false` |
| `max_form_reruns` | `AI_FormAssistant_MaxFormReruns` | `2` |
| `reasoning_effort` | `AI_Assistant_ReasoningEffort` | `null` |
| `aux_model` | `AI_Assistant_AuxModel` | `null` |
| `prompt_caching` | `AI_Assistant_PromptCaching` | `false` |
| `workflow_existing_structure_cap` | `AI_Workflow_ExistingStructureCap` | `4096` |
| `workflow_existing_structure_preview` | `AI_Workflow_ExistingStructurePreview` | `128` |
| `workflow_default_from_email` | `AI_Workflow_DefaultFromEmail` | `null` |
| `log_sensitive_elements` | `AI_Log_SensitiveElements` | `null` (CSV) |

### 3. `codbi_ai_matomo_settings` (new)

| Column | Property | Default |
|---|---|---|
| `matomo_url` | `AI_FormAssistant_Matomo_URL` | `null` |
| `matomo_api_key` | `AI_FormAssistant_Matomo_APIKey` | `null` |
| `matomo_site_id` | `AI_FormAssistant_Matomo_SiteID` | `null` |
| `matomo_thresholds_usage` | `AI_FormAssistant_Matomo_FieldThresholds_Usage` | `5,15,30` |
| `matomo_thresholds_dwell` | `AI_FormAssistant_Matomo_FieldThresholds_Dwell` | `10,20,30` |
| `matomo_thresholds_corrections` | `AI_FormAssistant_Matomo_FieldThresholds_Corrections` | `1,3,10` |

### 4. `codbi_ai_frontend_settings` (new)

| Column | Property | Default |
|---|---|---|
| `queue_badge_enabled` | `AI_QueueBadge` | `false` |

## New/changed Kotlin files

### Storage
- `CodbiAiFormAssistantSettings.kt` (new entity)
- `AiFormAssistantSettingsStore.kt` (new store)
- `CodbiAiMatomoSettings.kt` (new entity)
- `AiMatomoSettingsStore.kt` (new store)
- `CodbiAiFrontendSettings.kt` (new entity)
- `AiFrontendSettingsStore.kt` (new store)
- `CodbiAiSystemSettings.kt` (add 5 mail columns + extend `copyForMandant`)
- `AiSystemSettingsStore.kt` (extend field-level inheritance for the 5 mail columns)

### Changelogs
- `codbi-ai-form-assistant-settings-changelog.xml` (new)
- `codbi-ai-matomo-settings-changelog.xml` (new)
- `codbi-ai-frontend-settings-changelog.xml` (new)
- `codbi-ai-system-settings-changelog.xml` (add `codbi-ai-system-settings-2` changeSet)
- `CodbiEntities.kt` (register the 3 new changelogs in `getLiquibaseScripts`)

### Config pages
- `AiFormAssistantConfigServletAction.kt` (new, `CodBi_AiFormAssistantConfig`)
- `AiMatomoConfigServletAction.kt` (new, `CodBi_AiMatomoConfig`)
- `AiFrontendConfigServletAction.kt` (new, `CodBi_AiFrontendConfig`)
- `AiSystemConfigServletAction.kt` (add Mail Bridge section)

### Menu / portal
- `CodBiMenuEntries.kt` (3 new leaves + literal-label support in `MenuEntry`)
- `ai-system-config.xhtml` (5 tabs + 3 new iframes + extend `tabFromHash`)
- `i18n_en.properties`, `i18n_de.properties` (field labels, hints, scope strings)

## Runtime resolution

Extend [`AiSystemConfigProvider`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AiSystemConfigProvider.kt:24)
to cache the plugin-property defaults for all moved fields in `apply(properties)` and expose
per-mandant effective getters (each merges mandant row → system row → plugin property → default):

`queueBadgeEnabledFor`, `matomoUrlFor`, `matomoApiKeyFor`, `matomoSiteIdFor`,
`matomoThresholdsFor`, `webAccessEnabledFor`, `maxFormRerunsFor`, `reasoningEffortFor`,
`auxModelFor`, `promptCachingFor`, `workflowExistingStructureCapFor`,
`workflowExistingStructurePreviewFor`, `workflowDefaultFromEmailFor`,
`logSensitiveElementsFor`, `mailConfigFor` (returns an immutable `MailConfig` data class).

```mermaid
graph TD
    R[request] --> M[resolve mandantId]
    M --> P1[mandant row value]
    P1 -->|null| P2[system row value]
    P2 -->|null| P3[plugin property default]
    P3 -->|null| P4[hardcoded default]
    P1 -->|non-null| OUT[effective value]
    P2 -->|non-null| OUT
    P3 -->|non-null| OUT
    P4 --> OUT
```

### Read points to switch from init-time to request-time

| Current reader | Fields | Target |
|---|---|---|
| [`AI.initialize`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AI.kt:351) | `queueBadgeEnabled`, `logSensitiveElements`, `matomo*` | keep `AI_CachedImageExpiration`; drop the rest |
| [`AIFormAssistant.initialize`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AIFormAssistant.kt:108) | `matomo*` | drop Matomo reads |
| [`AICodBiAssistant.initialize`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt:803) | `matomo*`, `maxFormReruns`, `specialistMaxFormReruns`, `workflow*`, `promptCaching`, `auxModel*` | per-mandant getters inside `handleRun` |
| [`Standard.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/llama/Standard.kt:369) | `webAccessEnabled`, `reasoningEffort`, `MailBridge` | per-mandant getters (ThreadLocal `currentMandant`) |
| [`Standard.kt` queue badge](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/llama/Standard.kt:1906) | `queueBadgeEnabled` | `queueBadgeEnabledFor(mandantId)` |
| [`Tesseract.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/Tesseract.kt:178) | `queueBadgeEnabled` | `queueBadgeEnabledFor(mandantId)` |
| [`MailBridge.sendMail`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/MailBridge.kt:122) | `enabled`, `allowedRecipientPattern`, `maxMailsPerHour`, `maxMailsPerSession`, `aiDisclaimer` | accept an effective `MailConfig`; [`AICodBiAssistant.handleMailSend`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AICodBiAssistant.kt:541) resolves mandant and passes it |

## Out-of-scope (kept plugin-only, flagged for confirmation)

- Per-specialist / per-role overrides: `AI_FormAssistant_MaxFormReruns_<name>`,
  `AI_Assistant_ReasoningEffort_<name>`, `AI_Assistant_AuxModel_<role>` — remain plugin-only;
  a keyed-override UI can follow later.
- `AI_FormAssistant_ForbiddenElements_NonSyncUsers` / `…_<username>` (access control).
- `AI_BraveSearch_ApiKey` / `AI_BraveSearch_MaxResults` / `AI_BraveSearch_FilterResults`.
- Prompt (re-)seed flags `AI_Prompt_Reseed` / `AI_FormAssistant_Prompt_Reseed` /
  `AI_FormAssistant_Prompt_Overwrite`.

## Migration / compatibility

- Additive only: new tables + new nullable columns; no data loss.
- Existing plugin properties continue to work as fallback until an admin saves a page.
- Oracle `NULL`-as-empty caveat (see `CodbiGuardianSettings`) handled defensively in stores.

## Verification

1. `mvnw` compile + spotless (ktfmt / biome).
2. Unit tests for each store's field-level inheritance (mandant > system > property > default).
3. Resolver precedence tests per field.
4. Servlet save/load round-trip per page.
5. Menu/xhtml tab switching smoke test (5 tabs, fragment routing, localStorage).
6. Existing specialist/system tests stay green.
