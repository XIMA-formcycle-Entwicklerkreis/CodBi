$de = 'src/main/resources/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/i18n_de.properties'
$en = 'src/main/resources/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/i18n_en.properties'

$enc = New-Object System.Text.UTF8Encoding($false)

# ---- GERMAN ----
$g = New-Object System.Collections.Generic.List[string]
foreach ($ln in [System.IO.File]::ReadAllLines((Resolve-Path $de))) { $g.Add($ln) }
$g.Insert(32, 'designer.property.disable_loader               = Lade-Animation deaktivieren')
$g.Insert(167, 'designer.element.property.loader.title              = Lade-Animation')
$g.Insert(168, 'designer.element.property.loader.disable            = Lade-Animation f\u00FCr dieses Element deaktivieren')
[System.IO.File]::WriteAllLines((Resolve-Path $de), $g, $enc)

# ---- ENGLISH ----
$e = New-Object System.Collections.Generic.List[string]
foreach ($ln in [System.IO.File]::ReadAllLines((Resolve-Path $en))) { $e.Add($ln) }
$e.Insert(32, 'designer.property.disable_loader               = Disable loading animation')
$e.Insert(166, 'designer.element.property.loader.title              = Loading animation')
$e.Insert(167, 'designer.element.property.loader.disable            = Disable the loading animation for this element')
[System.IO.File]::WriteAllLines((Resolve-Path $en), $e, $enc)

Write-Output 'DONE'