param(
    [string]$Configuration = "release",
    [string[]]$WatchfaceModules
)

$ErrorActionPreference = "Stop"
$projectRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
if (-not $WatchfaceModules) {
    $WatchfaceModules = @('vigil', 'apex', 'orbit', 'aapsv4', 'axis', 'pulse', 'atlas', 'aktiv', 'tinte', 'ultraanalog')
}
$apks = @(
    foreach ($module in $WatchfaceModules) {
        $outputDirectory = Join-Path $projectRoot "watchfaces/$module/build/outputs/apk/$Configuration"
        $moduleApks = @(Get-ChildItem $outputDirectory -Filter "*.apk" -ErrorAction SilentlyContinue)
        if ($moduleApks.Count -ne 1) {
            throw "Expected exactly one $Configuration APK for $module, found $($moduleApks.Count)."
        }
        $moduleApks[0]
    }
)

if (-not $apks) { throw "No $Configuration watchface APKs found" }
foreach ($apk in $apks) {
    $entries = & jar tf $apk.FullName
    if ($LASTEXITCODE -ne 0) { throw "Cannot inspect APK archive: $($apk.FullName)." }
    if ($entries | Where-Object { $_ -match "(^|/)classes[0-9]*\.dex$" }) {
        throw "$($apk.FullName) contains executable DEX code"
    }
    $hash = (Get-FileHash $apk.FullName -Algorithm SHA256).Hash
    Write-Host "PASS code-free: $($apk.Name) SHA-256 $hash"
}

