# Build and install

Use JDK 21 and Android SDK platform 37, build tools 37.0.0, and platform tools. Set `ANDROID_HOME` or `ANDROID_SDK_ROOT` to your SDK directory. SugarWear builds from its own checkout with the included Gradle wrapper.

Run checks from this repository root:

```sh
./gradlew :tools:maintenance:test
./gradlew test assembleDebug :watchfaces:vigil:assembleRelease detekt ktlintCheck lint
```

CI also validates Vigil using the official pinned WFF validator and checks that its release APK has no DEX code.
The shared Kotlin maintenance module replaces the former Python tools and tests.
Raster parity tests require Cairo 1.18.4; setup and commands are documented in
`tools/maintenance/README.md`.

Connect exactly one Wear OS watch through ADB and enable debugging. Other connected phones are ignored; multiple physical watches cause an explicit error. Duplicate wireless transports are grouped by hardware serial. In the Android Studio terminal on Windows, build and install with this single command:

```powershell
.\gradlew.bat installSugarWearDebug
```

This installs SugarWear, Vigil, ApeX and Orbit from this checkout on the selected watch. ADB must confirm `Success` for each package.

The `core-model`, `cgm-protocol`, `wear-protocol`, `wear-storage`, `ui-shared` and `complications` library projects live at the repository root.

## Source provenance

The SugarWear application and Vigil sources were originally extracted from FreDiabetics/sugarlicious at commit `4d394c92be946dbb7101c9f026e0abedd7d84f1c`. See `NOTICE.md` and `LICENSES/` for source and artwork attribution.
