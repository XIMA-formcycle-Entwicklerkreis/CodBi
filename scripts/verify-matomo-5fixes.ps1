$ErrorActionPreference = "Stop"
$root = "c:\Users\callari\Git\CodBi-Dev"
$jar = Join-Path $root "target\fc-plugin-codbi-1.1.0.jar"
$extract = Join-Path $root "target\extract5"

if (-not (Test-Path $jar)) { Write-Error "Jar not found: $jar"; exit 1 }
if (Test-Path $extract) { Remove-Item $extract -Recurse -Force }
New-Item -ItemType Directory -Path $extract -Force | Out-Null

$prev = Get-Location
Push-Location $extract
try {
    jar xf $jar
} finally {
    Pop-Location
}

$bundle = Get-ChildItem -Path $extract -Recurse -Filter "cb-manager.js" | Select-Object -First 1
if (-not $bundle) { Write-Error "cb-manager.js not found in jar extraction"; exit 1 }
$content = Get-Content $bundle.FullName -Raw

function Check([string]$name, [string]$pattern) {
    if ($content -match $pattern) {
        Write-Output "[OK]   $name"
    } else {
        Write-Output "[MISS] $name  (pattern: $pattern)"
    }
}

Write-Output "=== Verify value line of cb-manager.js: $($bundle.Length) chars ==="
Write-Output ""

Write-Output "--- Issue 1: white chart ticks / labels ---"
Check "timings y/x white ticks"       'f1f5f9'
Check "timings indexAxis y"           'indexAxis'
Write-Output ""

Write-Output "--- Issue 2: list-bar-fill display block ---"
Check "cb-matomo-list-bar-fill display:block" 'cb-matomo-list-bar-fill[^}]*display:block'
Write-Output ""

Write-Output "--- Issue 3: period p-select ---"
Check "cb-matomo-period-select style" 'cb-matomo-period-select'
Check "cb-matomo-period-panel style"  'cb-matomo-period-panel'
Check "dashboardPeriodOptions labels" 'Aktueller Monat'
Write-Output ""

Write-Output "--- Issue 4: graph restore button ---"
Check "cb-matomo-graph-restore"       'cb-matomo-graph-restore'
Check "Wiederherstellen label"        'Wiederherstellen'
Write-Output ""

Write-Output "--- Issue 5: close animation + mask sweep ---"
Check "cb-matomo-dialog-out keyframes" 'cb-matomo-dialog-out'
Check "cb-matomo-dialog--closing"      'cb-matomo-dialog--closing'
Check "cb-matomo-mask--closing"        'cb-matomo-mask--closing'
Check "sweepDashboardMasks method"     'sweepDashboardMasks'
Write-Output ""
Write-Output "Done."