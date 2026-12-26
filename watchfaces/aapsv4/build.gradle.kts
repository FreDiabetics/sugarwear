plugins { id("com.android.application") }

android {
    enableKotlin = false
    namespace = "app.aapswear.watchface.aapsv4"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.aapswear.watchface.aapsv4"
        minSdk = 36
        targetSdk = 36
        versionCode = 4
        versionName = "0.4.0"
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = false
        }
    }
    buildFeatures { buildConfig = false }
    packaging { resources.excludes += setOf("kotlin/**", "META-INF/*.version", "META-INF/*.kotlin_module") }
}

configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") || name.endsWith("CompileClasspath")) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
}
