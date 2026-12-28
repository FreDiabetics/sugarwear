plugins { id("com.android.application") }

val apexWff5 = providers.gradleProperty("apexWff5").map(String::toBoolean).getOrElse(false)
if (apexWff5) {
    layout.buildDirectory.set(layout.projectDirectory.dir("build/wff5"))
}

object ApexEditorOptions {
    fun apply(xml: String): String {
        val children =
            mapOf(
                "apex_complication_color_custom" to "materialAccent materialSubTheme indexInk progressGradient backgroundPattern",
                "apex_complication_color_black" to "blackAccent progressGradient backgroundPattern",
                "apex_complication_color_normal" to "solidAccent referenceProgress backgroundPattern",
                "apex_complication_color_metallic" to "metallicAccent referenceProgress backgroundPattern",
                "outer_index_ring_colored" to "outerIndexBrightness",
            )
        // Keep the 20 available settings for distinct choices. The AMOLED index palette also supplies the hands.
        val handSwitch = Regex("""<BooleanConfiguration\b(?=[^>]*\bid="hourMinuteColor")[^>]*/>""")
        val withoutSwitch =
            handSwitch
                .replace(xml, "")
                .replace("""[CONFIGURATION.hourMinuteColor] == &quot;TRUE&quot;""", "true")
                .replace("""[CONFIGURATION.hourMinuteColor] == "TRUE"""", "true")
        val options = Regex("""<ListOption\b[^>]*/>""")
        var result =
            options.replace(withoutSwitch) { option ->
                val label = Regex("""\bdisplayName="([^"]+)"""").find(option.value)?.groupValues?.get(1)
                val ids = children[label] ?: return@replace option.value
                option.value.dropLast(2) + """ childSettingIds="$ids"/>"""
            }

        // Only the AMOLED palette and black support gradients. Other modes offer the two ring shapes.
        // The automatic seconds color still permits hiding the second hand.
        fun restrict(setting: String, reference: String, allowed: Set<String>, modes: String) {
            val config = Regex("""<ListConfiguration\b(?=[^>]*\bid="$setting")[^>]*>.*?</ListConfiguration>""").find(result)!!.value
            val copy =
                options
                    .replace(config) { option ->
                        val id = Regex("""\bid="([^"]+)"""").find(option.value)!!.groupValues[1]
                        if (id in allowed) option.value else ""
                    }.replace("""id="$setting"""", """id="$reference"""")
                    .replace("""defaultValue="TRUE"""", """defaultValue="FALSE"""")
            result = result.replace("[CONFIGURATION.$setting]", "($modes ? [CONFIGURATION.$reference] : [CONFIGURATION.$setting])")
            result = result.replace(config, config + copy)
        }
        val seconds = Regex("""<ListConfiguration\b(?=[^>]*\bid="secondStyle")[^>]*>.*?</ListConfiguration>""")
        result =
            seconds.replace(result) { match ->
                options.replace(match.value) { option ->
                    val id = Regex("""\bid="([^"]+)"""").find(option.value)!!.groupValues[1]
                    if (id == "1" || id == "2") option.value.replace("seconds_theme", "option_on") else ""
                }
            }
        result =
            result
                .replace("""id="secondStyle" optionId="0"""", """id="secondStyle" optionId="1"""")
                .replace("""id="secondStyle" optionId="3"""", """id="secondStyle" optionId="1"""")
        restrict(
            "progressGradient",
            "referenceProgress",
            setOf("FALSE", "indicator"),
            "[CONFIGURATION.complicationColorStyle] == &quot;normal&quot; || [CONFIGURATION.complicationColorStyle] == &quot;metallic&quot;",
        )

        // All color choices live under AMOLED. In the other modes the same controls choose only geometry.
        val pattern = Regex("""<ListConfiguration\b(?=[^>]*\bid="(indexStyle|outerIndexRing)")[^>]*>.*?</ListConfiguration>""")
        result =
            pattern.replace(result) { match ->
                val config = match.groupValues[1]
                val choices = if (config == "indexStyle") setOf("0", "1") else setOf("fixed")
                options.replace(match.value) { option ->
                    val id = Regex("""\bid="([^"]+)"""").find(option.value)!!.groupValues[1]
                    if (id in choices) "" else option.value
                }
            }
        result =
            result
                .replace("""id="indexStyle" optionId="1"""", """id="indexStyle" optionId="lines_colored"""")
                .replace("""id="outerIndexRing" optionId="fixed"""", """id="outerIndexRing" optionId="colored"""")
        return result
    }
}

val wff5Resources = layout.buildDirectory.dir("generated/apex-wff5/res")
val generateApexWff5Resources =
    tasks.register<Sync>("generateApexWff5Resources") {
        inputs.property("apexEditorVersion", 8)
        into(wff5Resources)
        from("src/main/res") {
            filesMatching("raw/watchface.xml") {
                filter { line: String -> ApexEditorOptions.apply(line) }
            }
            filesMatching("values/outer_progress.xml") {
                filter { line: String ->
                    line
                        .replace(">Zahlen gefärbt<", ">Zahlen<")
                        .replace(">Striche gefärbt<", ">Striche<")
                        .replace(">Gefärbt<", ">Ein<")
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
    apply(from = "../wff5-editor.gradle.kts")
    tasks.named("preBuild") { dependsOn(generateApexWff5Resources) }
}

configurations.configureEach {
    if (name.endsWith("RuntimeClasspath") ||
        name.endsWith("CompileClasspath")
    ) {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    }
}
