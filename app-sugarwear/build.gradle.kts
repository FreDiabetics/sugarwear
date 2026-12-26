import java.io.ByteArrayOutputStream

plugins {
    id("com.google.dagger.hilt.android")
    id("com.google.devtools.ksp")
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "app.sugarwear"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 1
            }
    }
    defaultConfig {
        applicationId = "app.sugarwear"
        minSdk = 33
        targetSdk = 37
        testInstrumentationRunner = "app.sugarwear.CgmDeviceScenarioInstrumentation"
        versionCode = rootProject.extra["sugarwearVersionCode"] as Int
        versionName = rootProject.extra["sugarwearVersionName"] as String
    }
    useLibrary("wear-sdk", false)
    buildFeatures { compose = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

tasks.withType<Test>().configureEach {
    // Robolectric loads Android resources and Compose classes for multiple SDKs in the same worker.
    maxHeapSize = "1536m"
}

val vigilPreviewDebugAssets = layout.buildDirectory.dir("generated/vigilPreviewDebug/assets")
val syncVigilPreviewDebugAssets =
    tasks.register<Sync>("syncVigilPreviewDebugAssets") {
        into(vigilPreviewDebugAssets)
        from(rootProject.file("watchfaces/vigil/src/main/res/raw/watchface.xml")) {
            // Reference application data, not a res/raw Watch Face Format application.
            rename { "vigil_preview_definition.xml" }
        }
        from(rootProject.file("watchfaces/vigil/src/main/res/drawable-nodpi")) {
            include("vigil_*markers_close.png", "vigil_*markers_wide.png", "second_hand_transparent.png")
        }
    }
android.sourceSets
    .getByName("debug")
    .assets.directories
    .add(vigilPreviewDebugAssets.get().asFile.path)
tasks.configureEach {
    if (name == "preDebugBuild") dependsOn(syncVigilPreviewDebugAssets)
}

dependencies {
    implementation("com.google.dagger:hilt-android:2.61")
    ksp("com.google.dagger:hilt-compiler:2.61")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.fragment:fragment-ktx:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    implementation(project(":cgm-protocol"))
    implementation(project(":wear-storage"))
    implementation(project(":wear-protocol"))
    implementation(project(":ui-shared"))
    implementation(project(":complications"))
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("androidx.wear:wear-ongoing:1.1.1")
    implementation("androidx.core:core:1.20.0")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.wear.tiles:tiles:1.6.2")
    implementation("androidx.wear.protolayout:protolayout:1.4.2")
    implementation("com.google.guava:guava:33.8.0-android")
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
}

abstract class PrepareVigilWatchFace : DefaultTask() {
    @get:Classpath
    abstract val validator: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @get:OutputDirectory
    abstract val resources: DirectoryProperty

    @get:javax.inject.Inject
    abstract val execOperations: org.gradle.process.ExecOperations

    @TaskAction
    fun prepare() {
        val output = ByteArrayOutputStream()
        val result =
            execOperations.javaexec {
                classpath(validator)
                mainClass.set("com.google.android.wearable.watchface.validator.cli.DwfValidation")
                args("--apk_path=${apk.get().asFile.absolutePath}", "--package_name=app.sugarwear")
                standardOutput = output
                errorOutput = output
                isIgnoreExitValue = true
            }
        val report = output.toString(Charsets.UTF_8)
        check(result.exitValue == 0) { report }
        val token =
            Regex("""(?im)(?:validation token:|generated token:)\s*([A-Za-z0-9+/=:]+)""")
                .find(report)
                ?.groupValues
                ?.get(1) ?: error("Vigil validation token is missing:\n$report")
        apk.get().asFile.copyTo(assets.file("default_watchface.apk").get().asFile, overwrite = true)
        resources.file("values/vigil_watchface_token.xml").get().asFile.apply {
            parentFile.mkdirs()
            writeText("""<resources><string name="vigil_watchface_token" translatable="false">$token</string></resources>""")
        }
    }
}

val vigilValidator = configurations.create("vigilWatchFaceValidator") { isTransitive = false }
dependencies {
    vigilValidator("com.google.android.wearable.watchface.validator:validator-push-cli:1.0.0-alpha09")
}

val prepareVigilWatchFace =
    tasks.register<PrepareVigilWatchFace>("prepareVigilWatchFace") {
        dependsOn(":watchfaces:vigil:assembleRelease")
        validator.from(vigilValidator)
        apk.set(rootProject.layout.projectDirectory.file("watchfaces/vigil/build/outputs/apk/release/vigil-release.apk"))
        assets.set(layout.buildDirectory.dir("generated/defaultVigil/assets"))
        resources.set(layout.buildDirectory.dir("generated/defaultVigil/res"))
    }

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareVigilWatchFace, PrepareVigilWatchFace::assets)
    variant.sources.res?.addGeneratedSourceDirectory(prepareVigilWatchFace, PrepareVigilWatchFace::resources)
}
