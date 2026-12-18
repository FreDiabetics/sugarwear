plugins { id("com.android.application") }

val apexWff5 = providers.gradleProperty("apexWff5").map(String::toBoolean).getOrElse(false)
if (apexWff5) {
    layout.buildDirectory.set(layout.projectDirectory.dir("build/wff5"))
}

val wff5Resources = layout.buildDirectory.dir("generated/apex-wff5/res")
val generateApexWff5Resources =
    tasks.register<Sync>("generateApexWff5Resources") {
        val modeSettings =
            mapOf(
                "apex_complication_color_custom" to "amoledSage backgroundPattern",
                "apex_complication_color_black" to "solidAccent individualComplicationColors materialAccent materialSubTheme indexInk",
                "apex_complication_color_normal" to "solidAccent backgroundPattern",
                "apex_complication_color_metallic" to "metallicAccent individualComplicationColors materialAccent materialSubTheme indexInk",
            )
        val modeOption = Regex("""<ListOption\b(?=[^>]*\bdisplayName="(apex_complication_color_(?:custom|black|normal|metallic))")[^>]*?\s*/>""")
        inputs.property("modeSettings", modeSettings)
        into(wff5Resources)
        from("src/main/res") {
            filesMatching("raw/watchface.xml") {
                filter { line: String ->
                    line.replace(modeOption) {
                        it.value.dropLast(2).trimEnd() + """ childSettingIds="${modeSettings.getValue(it.groupValues[1])}"/>"""
                    }
                }
            }
        }
    }

android {
    enableKotlin = false
    namespace = "app.sugarwear.watchface.apex"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.sugarwear.watchfacepush.apex"
        minSdk = if (apexWff5) 37 else 36
        targetSdk = 37
        versionCode = rootProject.extra["sugarwearVersionCode"] as Int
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
    lint { checkReleaseBuilds = false }
    if (apexWff5) {
        sourceSets.named("main") {
            res.directories.removeAll { file(it) == file("src/main/res") }
            res.directories.add(wff5Resources.get().asFile.path)
        }
        sourceSets.named("debug") { manifest.srcFile("src/wff5/AndroidManifest.xml") }
        sourceSets.named("release") { manifest.srcFile("src/wff5/AndroidManifest.xml") }
    }
}
if (apexWff5) {
    tasks.named("preBuild") { dependsOn(generateApexWff5Resources) }
}

configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") ||
        name.endsWith("CompileClasspath")
    ) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
}
