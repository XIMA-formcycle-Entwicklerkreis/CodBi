# Inserts the per-element loading-animation disable section into ElementFunctionalityConfigEditor.ts
# plus the supporting helper methods and wiring. Operates from BOTTOM to TOP by target line number so
# earlier insertions never shift the indices of later targets.
$ErrorActionPreference = "Stop"

$file = Join-Path $PSScriptRoot "..\src\main\web\packages\designer\src\js\ElementFunctionalityConfigEditor.ts"
$file = [System.IO.Path]::GetFullPath($file)

$lines = New-Object 'System.Collections.Generic.List[string]'
[System.IO.File]::ReadAllLines($file) | ForEach-Object { $lines.Add($_) }

# --- op1: syncCodBiEnabledVisibility - hide loaderSection alongside the others (after line 1232).
$op1 = @'
    this.loaderSection.style.display = contentHidden;
'@
$lines.InsertRange(1232, ($op1 -split "`r?`n"))

# --- op3: helper methods (before line 855 doc comment).
$op3 = @'
  /**
   * Writes OR removes the per-element loader-disable attribute (`data-cb-LOADER="none"`) on the
   * SELECTED element. Called from the loader section's switch. Since the runtime's `loaderDisabledFor`
   * treats `=== "none"` as "skip the spinner", switching the toggle ON persists the attribute and OFF
   * removes it (case-resolved, so no `cbLOADER`/`data-cb-LOADER` duplicate is ever created).
   */
  private writeLoaderAttribute(disabled: boolean): void {
    const item = this.targetElement();
    if (!item) {
      // No element selected - cannot persist; reflect that by resetting the switch to OFF.
      this.loaderSwitchInput.checked = false;
      return;
    }
    const resolved = this.resolveAttributeCase(item, LOADER_DISABLE_ATTRIBUTE);
    if (disabled) {
      setItemAttributeValueQuiet(item as never, resolved, LOADER_DISABLE_VALUE);
    } else {
      removeFuncAttributeQuiet(item as never, resolved);
    }
    this.writeFuncAttribute(item, this.selected.join(","));
  }

  /**
   * Syncs the loader-disable switch to the CURRENT value of `data-cb-LOADER` on the selected element,
   * so the switch reflects the true per-element state whenever the editor (re)opens.
   */
  private syncLoaderSwitchState(): void {
    const item = this.targetElement();
    const value = this.resolveAttributeCaseValue(item, LOADER_DISABLE_ATTRIBUTE);
    this.loaderSwitchInput.checked =
      value.trim().toLocaleLowerCase() === LOADER_DISABLE_VALUE.toLocaleLowerCase();
  }

'@
$lines.InsertRange(854, ($op3 -split "`r?`n"))

# --- op2: setValue - sync the switch (after line 690).
$op2 = @'
    // Sync the per-element loader-disable switch to the selected element's attribute.
    this.syncLoaderSwitchState();
'@
$lines.InsertRange(690, ($op2 -split "`r?`n"))

# --- op4: root.append - include loaderSection (replace line 657).
$lines[656] = '    this.root.append(stdSection, funcSection, loaderSection, paramSection, codBiDisabledHint);'

# --- op5: constructor loader-section block (after line 620, region 2 end).
$op5 = @'
    // #region 2b. Loading-animation disable. A ruler below the functionality double-button opens a new
    // section holding exactly ONE setting: a switch that, when ON, writes `data-cb-LOADER="none"` onto
    // the element so the runtime skips the loading spinner FOR THIS element - overriding BOTH the
    // form-level "disable loader" switch and the plugin property (see loaderDisabledFor in global-scope).
    const loaderSection = document.createElement("div");
    loaderSection.className = "codbi-func-config__section codbi-func-config__section--loader";
    const loaderRuler = document.createElement("hr");
    loaderRuler.className = "codbi-func-config__ruler";
    loaderRuler.style.cssText = "margin-top:2em;border:0;border-top:1px solid rgba(0,0,0,0.15);";
    const loaderTitle = document.createElement("strong");
    loaderTitle.className = "codbi-func-config__title";
    loaderTitle.textContent = kI18n("designer.element.property.loader.title");
    const loaderLabel = document.createElement("label");
    loaderLabel.className = "codbi-switch";
    loaderLabel.title = kI18n("designer.element.property.loader.disable");
    const loaderSwitch = document.createElement("input");
    loaderSwitch.type = "checkbox";
    loaderSwitch.className = "codbi-switch__input";
    loaderSwitch.title = kI18n("designer.element.property.loader.disable");
    loaderSwitch.addEventListener("change", () => this.writeLoaderAttribute(loaderSwitch.checked));
    const loaderTrack = document.createElement("span");
    loaderTrack.className = "codbi-switch__track";
    const loaderThumb = document.createElement("span");
    loaderThumb.className = "codbi-switch__thumb";
    loaderTrack.appendChild(loaderThumb);
    loaderLabel.append(loaderSwitch, loaderTrack);
    loaderSection.append(loaderRuler, loaderTitle, loaderLabel);
    this.loaderSection = loaderSection;
    this.loaderSwitchInput = loaderSwitch;
    // #endregion 2b. Loading-animation disable.
'@
$lines.InsertRange(620, ($op5 -split "`r?`n"))

[System.IO.File]::WriteAllLines($file, $lines.ToArray())
Write-Output "OK: wrote $($lines.Count) lines to $file"