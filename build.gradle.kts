import com.android.build.api.dsl.ApplicationExtension
import dev.detekt.gradle.Detekt

plugins {
    id("com.google.dagger.hilt.android") version "2.61" apply false
    id("com.google.devtools.ksp") version "2.3.13" apply false
    id("org.jetbrains.kotlinx.kover") version "0.9.11"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10" apply false

    id("com.android.application") version "9.5.3" apply false
    id("com.android.library") version "9.5.3" apply false
    kotlin("android") version "2.4.10" apply false
    kotlin("jvm") version "2.4.10" apply false
    kotlin("plugin.serialization") version "2.4.10" apply false
    id("dev.detekt") version "2.0.0-alpha.7" apply false
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0" apply false
}

extra["sugarwearVersionCode"] = 72
extra["sugarwearVersionName"] = "0.7.2"

// The root plugin classpath exposes the Android and Detekt types to all subprojects.
subprojects {
    tasks.withType<Test>().configureEach {
        jvmArgs("--add-opens=java.base/jdk.internal.access=ALL-UNNAMED")
    }
    listOf(
        "org.jetbrains.kotlin.android",
        "org.jetbrains.kotlin.jvm",
        "com.android.application",
        "com.android.library",
    ).forEach { pluginId ->
        pluginManager.withPlugin(pluginId) {
            pluginManager.apply("dev.detekt")
            pluginManager.apply("org.jlleitschuh.gradle.ktlint")
        }
    }
    pluginManager.withPlugin("com.android.application") {
        val isWatchFace = path.startsWith(":watchfaces:")
        extensions.configure<ApplicationExtension> {
            packaging.jniLibs.keepDebugSymbols.addAll(
                listOf("**/libandroidx.graphics.path.so", "**/libdatastore_shared_counter.so"),
            )
            if (isWatchFace) {
                sourceSets.getByName("main").res.directories.add(
                    rootProject.file("watchfaces/shared-res").absolutePath,
                )
                // WFF XML/schema and code-free APK checks cover platform-loaded resources.
                lint.disable.addAll(
                    listOf("UnusedResources", "NotShrinkingResources", "IconLauncherShape", "VectorRaster"),
                )
            }
        }
    }
    pluginManager.withPlugin("dev.detekt") {
        tasks.withType<Detekt>().configureEach {
            jvmTarget.set("17")
            buildUponDefaultConfig.set(true)
            config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        }
    }
}

apply(from = "gradle/coverage-conventions.gradle.kts")

extra["productInstallTaskName"] = "installSugarWearDebug"
extra["productPhoneApks"] = emptyList<String>()
extra["productWatchApks"] = listOf(
    "app-sugarwear/build/outputs/apk/debug/app-sugarwear-debug.apk",
    "watchfaces/vigil/build/outputs/apk/debug/vigil-debug.apk",
    "watchfaces/apex/build/outputs/apk/debug/apex-debug.apk",
    "watchfaces/orbit/build/outputs/apk/debug/orbit-debug.apk",
    "watchfaces/axis/build/outputs/apk/debug/axis-debug.apk",
    "watchfaces/pulse/build/outputs/apk/debug/pulse-debug.apk",
    "watchfaces/atlas/build/outputs/apk/debug/atlas-debug.apk",
    "watchfaces/aktiv/build/outputs/apk/debug/aktiv-debug.apk",
    "watchfaces/tinte/build/outputs/apk/debug/tinte-debug.apk",
    "watchfaces/simpleultra/build/outputs/apk/debug/simpleultra-debug.apk",
)
apply(from = "gradle/product-installer.gradle.kts")
tasks.named("installSugarWearDebug") {
    description = "Builds and installs SugarWear, Vigil, ApeX, Orbit, Axis, Pulse, Atlas, Aktiv, Tinte and Einfach Ultra on exactly one connected Wear OS watch."
    dependsOn(":app-sugarwear:assembleDebug", ":watchfaces:vigil:assembleDebug", ":watchfaces:apex:assembleDebug", ":watchfaces:orbit:assembleDebug", ":watchfaces:axis:assembleDebug", ":watchfaces:pulse:assembleDebug", ":watchfaces:atlas:assembleDebug", ":watchfaces:aktiv:assembleDebug", ":watchfaces:tinte:assembleDebug", ":watchfaces:simpleultra:assembleDebug")
}
