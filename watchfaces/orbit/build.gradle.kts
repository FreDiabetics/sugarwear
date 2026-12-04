plugins { id("com.android.application") }

val orbitWff5 = providers.gradleProperty("orbitWff5").map(String::toBoolean).getOrElse(false)
if (orbitWff5) {
    layout.buildDirectory.set(layout.projectDirectory.dir("build/wff5"))
}

// Keep the same face and saved option IDs on API 36. API 37 adds nested editor settings.
val wff5Resources = layout.buildDirectory.dir("generated/orbit-wff5/res")
val generateOrbitWff5Resources =
    tasks.register<Sync>("generateOrbitWff5Resources") {
        val paletteNames = listOf("primary", "secondary", "tertiary")
        val orange = listOf("#FFFFCCB1", "#FFFF935C", "#FFFF5F0D")
        val custom = "[CONFIGURATION.originalMetalBackground] == &quot;custom&quot;"
        val paletteSources =
            paletteNames.flatMap { palette ->
                orange.mapIndexed { index, color ->
                    val setting = "[CONFIGURATION.$palette.$index]"
                    val reference = "orbit${palette.replaceFirstChar(Char::uppercaseChar)}$index"
                    Triple(setting, reference, color)
                }
            }
        val declarations =
            paletteSources.joinToString("") { (setting, reference, color) ->
                """<PartDraw name="$reference" width="1" height="1" x="0" y="0" tintColor="$color">""" +
                    """<Transform target="tintColor" value="$custom ? $setting : $color"/>""" +
                    """<Reference name="$reference" source="tintColor" defaultValue="$color"/>""" +
                    """<Rectangle width="1" height="1" x="0" y="0"><Fill color="#01000000"/></Rectangle></PartDraw>"""
            }
        inputs.property("paletteDeclarations", declarations)
        into(wff5Resources)
        from("src/main/res") {
            filesMatching("raw/watchface.xml") {
                filter { line: String ->
                    var result = line
                    paletteSources.forEach { (setting, reference, _) ->
                        result = result.replace(setting, "[REFERENCE.$reference]")
                    }
                    result
                        .replace(Regex("""<ListOption\b(?=[^>]*\bdisplayName="orbit_style_custom")[^>]*?\s*/>""")) {
                            it.value.dropLast(2).trimEnd() + """ childSettingIds="${paletteNames.joinToString(" ")}"/>"""
                        }.replace(Regex("""<Scene\b[^>]*>""")) { it.value + declarations }
                }
            }
        }
    }

android {
    enableKotlin = false
    namespace = "app.sugarwear.watchface.orbit"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.sugarwear.watchfacepush.orbit"
        minSdk = if (orbitWff5) 37 else 36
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
    if (orbitWff5) {
        sourceSets.named("main") {
            res.directories.removeAll { file(it) == file("src/main/res") }
            res.directories.add(wff5Resources.get().asFile.path)
        }
        sourceSets.named("debug") { manifest.srcFile("src/wff5/AndroidManifest.xml") }
        sourceSets.named("release") { manifest.srcFile("src/wff5/AndroidManifest.xml") }
    }
}
if (orbitWff5) {
    tasks.named("preBuild") { dependsOn(generateOrbitWff5Resources) }
}

configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") ||
        name.endsWith("CompileClasspath")
    ) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
}
