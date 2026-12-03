plugins { id("com.android.application") }

// The Wear OS 6 APK upgrades the existing package and uses the same style and slot IDs.
val vigilWff4 = providers.gradleProperty("vigilWff4").map(String::toBooleanStrict).orElse(false)

android {
    enableKotlin = false
    namespace = "app.sugarwear.watchface.vigil"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.sugarwear.watchfacepush.vigil"
        minSdk = if (vigilWff4.get()) 36 else 33
        targetSdk = 37
        versionCode = rootProject.extra["sugarwearVersionCode"] as Int
        versionName = rootProject.extra["sugarwearVersionName"] as String
    }
    if (vigilWff4.get()) {
        listOf("debug", "release").forEach { variant ->
            sourceSets.named(variant) {
                manifest.srcFile("src/wff4/AndroidManifest.xml")
                res.directories.add("src/wff4/res")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = false }
    packaging { resources.excludes += setOf("kotlin/**", "META-INF/*.version", "META-INF/*.kotlin_module") }
    lint { checkReleaseBuilds = false }
}
configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") ||
        name.endsWith("CompileClasspath")
    ) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
}
