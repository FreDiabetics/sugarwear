param(
    [string]$Sdk = "$env:LOCALAPPDATA/Android/Sdk",
    [string]$Output = "$PSScriptRoot/../../build/sweep-probe",
    [string]$DebugKeystore = "$env:USERPROFILE/.android/debug.keystore",
    [switch]$DeviceSweep
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$project = Join-Path $PSScriptRoot '../..'
$fixture = Join-Path $PSScriptRoot 'sweep-probe'
$buildTools = Join-Path $Sdk 'build-tools/36.0.0'
$outputDirectory = New-Item -ItemType Directory -Force -Path $Output
$resources = New-Item -ItemType Directory -Force -Path (Join-Path $outputDirectory 'res/drawable-nodpi')
Copy-Item -Path (Join-Path $fixture 'res/*') -Destination (Join-Path $outputDirectory 'res') -Recurse -Force
Copy-Item -LiteralPath (Join-Path $project 'watchfaces/apex/src/main/res/drawable-nodpi/second_hand_transparent.png') -Destination $resources.FullName
$manifest = Join-Path $fixture 'AndroidManifest.xml'
if ($DeviceSweep) {
    $probeFace = Join-Path $outputDirectory 'res/raw/watchface.xml'
    (Get-Content -Raw -LiteralPath $probeFace).Replace('defaultValue="fixed"', 'defaultValue="device"') |
        Set-Content -Encoding utf8NoBOM -NoNewline -LiteralPath $probeFace
    $deviceManifest = Join-Path $outputDirectory 'AndroidManifest.xml'
    (Get-Content -Raw -LiteralPath $manifest).Replace('app.sugarwear.sweepprobe', 'app.sugarwear.sweepprobe.device') |
        Set-Content -Encoding utf8NoBOM -NoNewline -LiteralPath $deviceManifest
    $manifest = $deviceManifest
}
$compiled = Join-Path $outputDirectory 'compiled.zip'
$unsigned = Join-Path $outputDirectory 'unsigned.apk'
$aligned = Join-Path $outputDirectory 'aligned.apk'
$apk = Join-Path $outputDirectory 'sweep-probe.apk'
& (Join-Path $buildTools 'aapt2.exe') compile --dir (Join-Path $outputDirectory 'res') -o $compiled
& (Join-Path $buildTools 'aapt2.exe') link -I (Join-Path $Sdk 'platforms/android-36/android.jar') --manifest $manifest -o $unsigned $compiled
& (Join-Path $buildTools 'zipalign.exe') -f -p 4 $unsigned $aligned
& (Join-Path $buildTools 'apksigner.bat') sign --ks $DebugKeystore --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out $apk $aligned
Get-Item -LiteralPath $apk
