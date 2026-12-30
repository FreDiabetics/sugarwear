# Quality gates and developer workflow

## Local gate

Use JDK 21, Android SDK platforms 37.0 and 37.1, and Build Tools 37.0.0.
Run these commands from the repository root in PowerShell 7.

```powershell
$faces = 'vigil', 'apex', 'orbit', 'aapsv4', 'axis', 'pulse', 'atlas', 'aktiv', 'tinte', 'simpleultra'
$releases = $faces | ForEach-Object { ":watchfaces:${_}:assembleRelease" }
$checks = '--continue', '--no-daemon', '--no-problems-report', '--warning-mode', 'all'

.\gradlew.bat assembleDebug detekt ktlintCheck test @releases @checks
if ($LASTEXITCODE -ne 0) { throw 'Build or test failure' }
.\gradlew.bat lint @checks
if ($LASTEXITCODE -ne 0) { throw 'Android Lint failed' }

$files = $faces | ForEach-Object { Join-Path $PWD "watchfaces/$_/src/main/res/raw/watchface.xml" }
.\tools\wff-validator\validate.ps1 -WatchfaceFiles $files
.\tools\verify-codefree-watchfaces.ps1 -WatchfaceModules $faces
.\gradlew.bat :tools:maintenance:run --args=verify-codefree-vigil
if ($LASTEXITCODE -ne 0) { throw 'Vigil APK verification failed' }

.\tools\wff-validator\validate.ps1 -FormatVersion 4 -WatchfaceFiles watchfaces/vigil/src/wff4/res/raw/watchface.xml
.\gradlew.bat :watchfaces:vigil:assembleRelease -PvigilWff4=true @checks
if ($LASTEXITCODE -ne 0) { throw 'Vigil WFF 4 build failed' }
.\gradlew.bat :tools:maintenance:run --args=verify-codefree-vigil
if ($LASTEXITCODE -ne 0) { throw 'Vigil WFF 4 APK verification failed' }
```

Use focused tests while developing, but do not substitute them for the complete
gate. The `--no-problems-report` flag avoids a known Windows report-file ACL
collision and does not suppress compiler, test or Android Lint findings.
The `test` task includes the maintenance suite that checks the standalone
module and product contracts. Run Lint in a fresh process after the tests
to release the test and renderer memory first.

Maintenance raster tests require Cairo 1.18.6 and its native dependencies;
see the [maintenance guide](../tools/maintenance/README.md). Gradle builds use Kotlin DSL.

## GitHub Actions

The [build workflow](../.github/workflows/build.yml) runs on pushes and pull requests.
It scans commits for secrets and runs the following checks on Ubuntu.

1. Run Kotlin maintenance tests, Detekt and ktlint.
2. Run all unit tests, assemble debug builds and build ten release watch face APKs.
3. Upload collector visual QA previews and run Android Lint.
4. Validate all ten WFF definitions and verify that the Vigil APK contains no DEX.
5. Validate, build and verify the alternative Vigil WFF 4 package.
6. Generate an SPDX JSON software bill of materials.

On pull requests, dependency review also rejects new dependencies with
moderate-or-higher known vulnerabilities.

New third-party security actions are pinned to immutable commit hashes. Updating
them requires verifying the upstream release tag and reviewing the action diff.

## Change discipline

- Verify the runtime owner before editing a renderer or state holder.
- Put shared data, freshness, graph and classification rules in `core-model`.
- Keep source/protocol adapters source-specific; never duplicate canonical
  resolution in a UI module.
- Use stable measurement identity (`sensor/session + measuredAt`) rather than a
  sequence number alone.
- Make retries durable, coalesced and event-driven. Do not add blind periodic
  BLE or history polling.
- Add a regression test that fails for the observed defect before changing the
  implementation when the defect is reproducible in software.
- Treat process death, duplicate delivery, reordered input and repeated success
  callbacks as normal lifecycle cases.
- Never claim hardware, battery or visual acceptance from compilation alone.

## Hardware evidence

Every hardware result records the commit, APK hash, device model, Wear/Android
version, package, start/end time and whether actual sensor state was changed.
Collector testing additionally preserves LIVE/BACKFILL origin, `measuredAt`,
`receivedAt`, sensor/session identity and the complete intended observation
window. Pairing or unlinking a live medical sensor requires an explicit test
window and must not be inferred from a general build request.

## Release and rollback

- Build releases from a clean, identified commit with a private production key.
- Archive checksums, SBOM, test reports, WFF validation and device evidence.
- Roll out in stages and monitor crash, ANR, collector recovery and battery
  budgets before widening distribution.
- Persisted schema changes must be monotonic and tested for upgrade, downgrade
  handling where supported, process restart and rollback safety.
