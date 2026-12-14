import {
  registerCustomEditor,
  registerCustomFormProperty,
  type IEditorMap,
  type IPropertyDependencyDescriptor,
} from "@de-xima/fc-form-designer";
import { parseBoolean, recordValues } from "@de-xima/xima-common-js-lang";
import { CodbiConfigTemplate, Constants } from "codbi-common";
import { CodbiSelect, CodbiSelectType } from "./CodbiSelect.js";
import { CodbiSwitchEditor, CodbiSwitchEditorType } from "./CodbiSwitchEditor.js";
import {
  CodbiGuardAnimationEditor,
  CodbiGuardAnimationEditorType,
  CodbiGuardCssEditor,
  CodbiGuardCssEditorType,
  ensureGuardCssEditorStyle,
} from "./CodbiGuardCssEditor.js";
import {
  ensureGuardGroupEditorStyle,
  GuardCustomizationGroupEditor,
  GuardCustomizationGroupEditorType,
} from "./GuardCustomizationGroupEditor.js";
import {
  ensureGuardSectionDividerStyle,
  GuardSectionDividerEditor,
  GuardSectionDividerEditorType,
} from "./GuardSectionDividerEditor.js";
import { MultiSelectType } from "./MultiSelect.js";
import { CodbiGitSyncEditor, CodbiGitSyncType } from "./CodbiGitSyncEditor.js";
import {
  ensureGitGroupEditorStyle,
  GitSyncGroupEditor,
  GitSyncGroupEditorType,
} from "./GitSyncGroupEditor.js";
import { i18n } from "./i18n.js";
/** Defines whether the CodBi is enabled or not (for usage in {@link registerCustomFormProperties }).*/
const WhenCodBiEnabled: IPropertyDependencyDescriptor<
  keyof IEditorMap,
  [(typeof Constants)["designer.property.enable_codbi"]]
> = {
  dependencies: [Constants["designer.property.enable_codbi"]],
  test: (params) => parseBoolean(params.values[Constants["designer.property.enable_codbi"]]),
};
/** Registers the custom properties for configuring the code library. */
export function registerCustomFormProperties(): void {
  // The slider-switch editor used by the "Mark CodBi elements" property below.
  try {
    registerCustomEditor(CodbiSwitchEditorType, CodbiSwitchEditor);
  } catch (x) {
    console.error("[CodBi] Failed to register the slider switch editor", x);
  }
  // The CodBi-styled dropdown editor used by the CodBi panel's selects (the Guardian AUTO/ON/OFF
  // switch and the configuration-template select), so they get the darkorange border + translucent
  // background instead of the designer's stock dropdown.
  try {
    registerCustomEditor(CodbiSelectType, CodbiSelect);
  } catch (x) {
    console.error("[CodBi] Failed to register the CodBi select editor", x);
  }
  // The Guardian widget-presentation editors:
  //  - CodbiGuardCssEditor opens the shared CodBi CSS editor (stylesheet) for the custom CSS /
  //    dark-CSS overrides.
  //  - CodbiGuardAnimationEditor is the dedicated CSS-animation editor (same stylesheet editor, but
  //    pre-fills a ready @keyframes template) for the custom animation / dark-animation overrides.
  //  - GuardCustomizationGroupEditor renders the folded "Schutzfunktion" section header that toggles
  //    the visibility of the dropdown + the four override rows below it.
  try {
    registerCustomEditor(CodbiGuardCssEditorType, CodbiGuardCssEditor);
    registerCustomEditor(CodbiGuardAnimationEditorType, CodbiGuardAnimationEditor);
    registerCustomEditor(GuardCustomizationGroupEditorType, GuardCustomizationGroupEditor);
    // Ruler row that separates the Friendly-Captcha block from the honeypot block.
    registerCustomEditor(GuardSectionDividerEditorType, GuardSectionDividerEditor);
  } catch (x) {
    console.error("[CodBi] Failed to register the Guardian styling editors", x);
  }
  // The repository-sync editors: the repo-URL input plus the "check status" / "pull" actions and the
  // up-to-date badge (see CodbiGitSyncEditor.ts), and the foldable section header that groups the
  // repo URL, branch, token and basic-auth rows together like the Guardian section (GitSyncGroupEditor).
  try {
    registerCustomEditor(CodbiGitSyncType, CodbiGitSyncEditor);
    registerCustomEditor(GitSyncGroupEditorType, GitSyncGroupEditor);
  } catch (x) {
    console.error("[CodBi] Failed to register the repository-sync editors", x);
  }
  ensureGuardCssEditorStyle();
  ensureGuardGroupEditorStyle();
  ensureGuardSectionDividerStyle();
  ensureGitGroupEditorStyle();
  // Whether the code library is enabled
  registerCustomFormProperty({
    editor: "CheckboxEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.enable_codbi"],
    label: i18n("designer.property.enable_codbi"),
  });
  // "Mark CodBi elements in the designer": paints CodBi overlays (e.g. the Mirror badge) onto the
  // design canvas. Rendered as a slider switch and also toggled globally with ALT+V (see
  // `CodbiElementMarkers.ts`).
  registerCustomFormProperty({
    editor: CodbiSwitchEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.mark_elements"],
    label: i18n("designer.property.mark_elements"),
    // Tooltip on the editor (the label/switch itself also carry it, see `CodbiSwitchEditor`).
    title: "ALT + V",
    availableIf: WhenCodBiEnabled,
  });
  // "Preview mode": when enabled, a preview switch appears on every form element in the design
  // canvas so each element's CodBi functionalities can be previewed in isolation (see
  // `CodbiElementMarkers.ts`).
  registerCustomFormProperty({
    editor: CodbiSwitchEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.preview_elements"],
    label: i18n("designer.property.preview_elements"),
    availableIf: WhenCodBiEnabled,
    // The companion "always show the reference" (= detailed) switch belongs next to the "Mark
    // elements" marker switch only; do NOT duplicate it after the preview switch.
    showCompanion: false,
  });
  // "Disable loader": when ON, the CodBi loading animation is disabled for ALL CodBi elements of
  // the published form. Defaults to OFF and overrides the plugin-level `DISABLE_LOADER` property
  // (a per-element `data-cb-LOADER="none"` takes precedence over this form-level switch).
  registerCustomFormProperty({
    editor: CodbiSwitchEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.disable_loader"],
    label: i18n("designer.property.disable_loader"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Configuration template
  registerCustomFormProperty({
    editor: CodbiSelectType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.config_template"],
    label: i18n("designer.property.config_template"),
    options: recordValues(CodbiConfigTemplate).map((configTemplateName) => ({
      text: i18n(`designer.property.config_template.option.${configTemplateName}`),
      value: configTemplateName,
    })),
    availableIf: WhenCodBiEnabled,
  });
  // Foldable section header for the Guardian widget-presentation overrides. It carries no value; it
  // only collapses/expands the rows below it: the Schutzfunktion dropdown (guard_switch) and the four
  // widget-presentation override rows. It must be registered IMMEDIATELY before guard_switch so its
  // row is the direct sibling above those it folds (see GuardCustomizationGroupEditor).
  registerCustomFormProperty({
    editor: GuardCustomizationGroupEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_styling"],
    label: i18n("designer.property.guard_styling"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Anti-bot protection (Guardian): 3-way switch (AUTO / ON / OFF) shown in the CodBi panel. The
  // scope and credentials are configured plugin-wide via system properties; this per-form switch
  // lets a designer force the form "ON"/"OFF" or fall back to the global scope via "AUTO".
  registerCustomFormProperty({
    editor: CodbiSelectType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_switch"],
    label: i18n("designer.property.guard_switch"),
    options: [
      { value: "AUTO", text: i18n("designer.property.guard_switch.auto") },
      { value: "ON", text: i18n("designer.property.guard_switch.on") },
      { value: "OFF", text: i18n("designer.property.guard_switch.off") },
    ],
    availableIf: WhenCodBiEnabled,
  });
  // Form-level Friendly Captcha CREDENTIALS. Highest precedence layer: a non-blank value here wins
  // over the mandant configuration page, the system-wide configuration and the deployment plugin
  // property (see GuardianCredentials.withFormCredentials). Both are plain text editors; an empty
  // value means "inherit the configured credentials".
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_sitekey"],
    label: i18n("designer.property.guard_sitekey"),
    title: i18n("designer.property.guard_sitekey.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_secret"],
    label: i18n("designer.property.guard_secret"),
    title: i18n("designer.property.guard_secret.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Guardian widget-presentation overrides (folded by default, see GuardCustomizationGroupEditor).
  // Each override (non-blank) wins over the plugin-level default and is applied to the published
  // captcha widget via data-guard-* attributes (see FormRenderProcessor / cbGuardInit.js).
  // - Widget CSS (light mode stylesheet)
  registerCustomFormProperty({
    editor: CodbiGuardCssEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_widget_css"],
    label: i18n("designer.property.guard_widget_css"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // - Widget animation (CSS @keyframes animation)
  registerCustomFormProperty({
    editor: CodbiGuardAnimationEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_widget_animation"],
    label: i18n("designer.property.guard_widget_animation"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // - Dark-mode widget CSS
  registerCustomFormProperty({
    editor: CodbiGuardCssEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_widget_dark_css"],
    label: i18n("designer.property.guard_widget_dark_css"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // - Dark-mode widget animation
  registerCustomFormProperty({
    editor: CodbiGuardAnimationEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_widget_dark_animation"],
    label: i18n("designer.property.guard_widget_dark_animation"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // - Widget corner (which screen corner the always-visible widget is pinned to). "Inherit default"
  // keeps the plugin-level Guardian_Corner setting; picking a corner overrides it for THIS form. Uses
  // the CodBi-styled select (darkorange border, transparent background) like the guard_switch dropdown.
  registerCustomFormProperty({
    editor: CodbiSelectType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_corner"],
    label: i18n("designer.property.guard_corner"),
    // The Guardian-Auspassung section asks for a darkorange-bordered, transparent-background dropdown.
    transparent: true,
    options: [
      { value: "", text: i18n("designer.property.guard_corner.inherit") },
      { value: "BOTTOM_RIGHT", text: i18n("designer.property.guard_corner.BOTTOM_RIGHT") },
      { value: "BOTTOM_LEFT", text: i18n("designer.property.guard_corner.BOTTOM_LEFT") },
      { value: "TOP_RIGHT", text: i18n("designer.property.guard_corner.TOP_RIGHT") },
      { value: "TOP_LEFT", text: i18n("designer.property.guard_corner.TOP_LEFT") },
    ],
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // --- Honeypot block, separated from the captcha block by a darkorange RULER -------------------
  registerCustomFormProperty({
    editor: GuardSectionDividerEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_honeypot_section"],
    label: i18n("designer.property.guard_honeypot_section"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Per-form honeypot switch: inherit the configured scope / force off / force on.
  registerCustomFormProperty({
    editor: CodbiSelectType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_honeypot_switch"],
    label: i18n("designer.property.guard_honeypot_switch"),
    title: i18n("designer.property.guard_honeypot_switch.tooltip"),
    transparent: true,
    options: [
      { value: "AUTO", text: i18n("designer.property.guard_honeypot_switch.inherit") },
      { value: "ON", text: i18n("designer.property.guard_honeypot_switch.on") },
      { value: "OFF", text: i18n("designer.property.guard_honeypot_switch.off") },
    ],
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Number of decoy fields (empty = inherit the configured count).
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_honeypot_count"],
    label: i18n("designer.property.guard_honeypot_count"),
    title: i18n("designer.property.guard_honeypot_count.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Randomise the count between min and max per render.
  registerCustomFormProperty({
    editor: CodbiSwitchEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_honeypot_random"],
    label: i18n("designer.property.guard_honeypot_random"),
    title: i18n("designer.property.guard_honeypot_random.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_honeypot_min"],
    label: i18n("designer.property.guard_honeypot_min"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.guard_honeypot_max"],
    label: i18n("designer.property.guard_honeypot_max"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // --- Repository sync (pull JS/CSS/XML/HTML from a Forgejo/Gitea repository) --------------------
  // Foldable section header (no persisted value). It must be registered IMMEDIATELY before the repo
  // URL row so its row is the direct sibling above the five rows it folds (see GitSyncGroupEditor).
  registerCustomFormProperty({
    editor: GitSyncGroupEditorType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.git_section"],
    label: i18n("designer.property.git_section"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  registerCustomFormProperty({
    editor: CodbiGitSyncType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.git_repo_url"],
    label: i18n("designer.property.git_repo_url"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.git_branch"],
    label: i18n("designer.property.git_branch"),
    title: i18n("designer.property.git_branch.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.git_token"],
    label: i18n("designer.property.git_token"),
    title: i18n("designer.property.git_token.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Optional HTTP basic-auth credentials for repositories that require a signed-in user (e.g. an
  // internal Forgejo). Only used when BOTH a username AND a password are set; otherwise the token
  // (or unauthenticated) access path is used. The password is persisted in the form definition like
  // git_token / guard_secret and never returned to the UI.
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.git_username"],
    label: i18n("designer.property.git_username"),
    title: i18n("designer.property.git_username.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  registerCustomFormProperty({
    editor: "TextEditor",
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.git_password"],
    label: i18n("designer.property.git_password"),
    title: i18n("designer.property.git_password.tooltip"),
    availableIf: WhenCodBiEnabled,
    showCompanion: false,
  });
  // Standard Configurations
  registerCustomFormProperty({
    editor: MultiSelectType,
    cat: Constants["designer.category.codbi_panel"],
    property: Constants["designer.property.standards"],
    label: i18n("designer.property.standards"),
    availableIf: WhenCodBiEnabled,
  });
}
