plugins { id("com.android.application") }

android {
    enableKotlin = false
    namespace = "app.sugarwear.watchface.ultraanalog"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.sugarwear.watchface.ultraanalog"
        minSdk = 36
        targetSdk = 37
        versionCode = 1
        versionName = rootProject.extra["sugarwearVersionName"] as String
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
}
configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") ||
        name.endsWith("CompileClasspath")
    ) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
}
