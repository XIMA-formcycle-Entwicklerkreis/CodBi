$file = 'src/main/web/packages/designer/src/js/ElementFunctionalityConfigEditor.ts'
$enc = New-Object System.Text.UTF8Encoding($false)

$raw = [System.IO.File]::ReadAllLines((Resolve-Path $file))
$l = New-Object System.Collections.Generic.List[string]
foreach ($ln in $raw) { $l.Add($ln) }

# Guards: the loader section currently spans lines 621..650 (0-based 620..649).
if ($l[620] -notlike '*#region 2b. Loading-animation disable.*') { throw "start guard fail: $($l[620])" }
if ($l[649] -notlike '*#endregion 2b. Loading-animation disable.*') { throw "end guard fail: $($l[649])" }

$block = @'
    // #region 2b. Loading-animation disable. A ruler below the functionality double-button opens a new
    // section holding exactly ONE setting: a switch that, when ON, writes `data-cb-LOADER="none"` onto
    // the element so the runtime skips the loading spinner FOR THIS element - overriding BOTH the
    // form-level "disable loader" switch and the plugin property (see loaderDisabledFor in global-scope).
    // The section is a FOLDABLE `<details>`: the ruler + title header stay visible as the summary, and
    // the switch collapses / expands on the header click (mirrors the CodBi-inactive notice so the
    // panel stays compact until the user wants to configure the loader).
    const loaderSection = document.createElement("details");
    loaderSection.className = "codbi-func-config__section codbi-func-config__section--loader";
    loaderSection.open = false;
    const loaderRuler = document.createElement("hr");
    loaderRuler.className = "codbi-func-config__ruler";
    loaderRuler.style.cssText = "margin-top:2em;border:0;border-top:1px solid rgba(0,0,0,0.15);";
    const loaderTitle = document.createElement("summary");
    loaderTitle.className = "codbi-func-config__title";
    loaderTitle.style.cursor = "pointer";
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

$newLines = $block -split "`r?`n"
$l.RemoveRange(620, 30)
for ($i = 0; $i -lt $newLines.Count; $i++) { $l.Insert(620 + $i, $newLines[$i]) }

[System.IO.File]::WriteAllLines((Resolve-Path $file), $l, $enc)
Write-Output "DONE newLineCount=$($newLines.Count)"