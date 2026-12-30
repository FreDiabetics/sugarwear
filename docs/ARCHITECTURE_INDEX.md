# SugarWear architecture index

The [module list](../settings.gradle.kts) defines the Wear OS app, shared
libraries, ten Watch Face Format (WFF) packages and the Kotlin maintenance tool.
The app's [manifest](../app-sugarwear/src/main/AndroidManifest.xml) declares the
entry points for the collector, activities, tiles, receivers and providers.

## Runtime data path

| Concern | Owner |
|---|---|
| G7 protocol, sensor session and reading pipeline | `cgm-protocol` |
| Bluetooth collection and reconnect scheduling | `app-sugarwear`, `CgmCollectorService.kt` |
| Sensor state and reading history | `app-sugarwear`, `CgmStateStore.kt` and `CgmReadingDatabase.kt` |
| Runtime recovery and state reconciliation | `app-sugarwear`, `CgmRecoveryReceivers.kt` and `CgmRuntimeReconciler.kt` |
| Alarm decisions, presentation and audio | `app-sugarwear`, `CgmAlarms.kt`, `CgmAlarmActivity.kt` and `CgmAlarmAudioService.kt` |
| Shared CGM history, trend and graph policies | `core-model` |
| Wear data contracts and persisted therapy state | `wear-protocol` and `wear-storage` |
| G7 data access for other apps | `app-sugarwear`, `CgmReadingProvider.kt` |
| Sugarlicious therapy data and complication providers | `complications`, `SugarliciousTherapySource.kt`, `TherapyComplications.kt` and `DirectToWatchComplications.kt` |
| Overview, pairing and tiles | `app-sugarwear`, `CgmWatchActivity.kt`, `CgmCollectorTileService.kt` and `CgmGraphTileService.kt` |
| Shared UI components and trend assets | `ui-shared` |
| Watch face definitions and artwork | `watchfaces/<module>/src/main/res` |
| Watch face generation, artwork and standalone product tests | `tools/maintenance` |

## Build and verification

The root [build script](../build.gradle.kts) applies Gradle Kotlin DSL
conventions from `gradle/`. The `installSugarWearDebug` task targets a single
connected watch. See the [installation guide](INSTALLATION.md) for the package
list and platform requirements.

Run `./gradlew :tools:maintenance:test` after changing module boundaries,
manifests or watch face assets. The standalone tests check the product layout
and package contracts. Follow the [quality gates](QUALITY_GATES.md) for the
full build, unit tests, static analysis and WFF checks.

## Change checklist

1. Check the current implementation and the relevant [architecture decisions](architecture/decisions/README.md).
2. Keep shared classification, freshness and graph policy in `core-model`.
3. Test time-dependent behavior with an injected clock and verify recovery after process restart.
4. Record state transitions with stable diagnostic codes and omit sensitive values.
5. Review visual changes against the reference artwork and device output.
6. Version persisted schema changes and test upgrades from existing data.
