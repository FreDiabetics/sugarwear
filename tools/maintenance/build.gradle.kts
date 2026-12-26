plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("net.java.dev.jna:jna:5.18.1")
    testImplementation(kotlin("test"))
}

application { mainClass.set("app.sugarlicious.tools.maintenance.MaintenanceCliKt") }

val samsungSource = providers.gradleProperty("samsungFaceSource")
val samsungApktool = providers.gradleProperty("samsungApktool")
val samsungSdk = providers.environmentVariable("ANDROID_HOME").orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
val samsungOutput = layout.buildDirectory.dir("samsung")
val samsungOverlay = rootProject.layout.projectDirectory.file("watchfaces/samsung/src/main/kotlin/app/sugarwear/watchface/SamsungOverlay.kt")

tasks.register<JavaExec>("buildSamsungFaces") {
    group = "watchfaces"
    description = "Build Axis, Pulse and Atlas from the three local Samsung APKs."
    mainClass.set("app.sugarlicious.tools.maintenance.watchface.SamsungFacesKt")
    // Load a single immutable archive while apktool runs, even if another build recompiles the tools.
    classpath = files(tasks.named("jar")) + configurations.getByName("runtimeClasspath") + configurations.getByName("kotlinCompilerClasspath")
    inputs.file(samsungOverlay)
    val source = file(samsungSource.get())
    inputs.files(listOf("balance.apk", "informative.apk", "ultra.apk").map { source.resolve(it) })
    inputs.file(samsungApktool.get())
    outputs.dir(samsungOutput)
    args(
        samsungOutput.get().asFile.absolutePath,
        "build",
        source.absolutePath,
        samsungApktool.get(),
        samsungSdk.get(),
        samsungOverlay.asFile.absolutePath,
    )
}

if (rootProject.file("app-sugarwear/build.gradle.kts").isFile) {
    kotlin.sourceSets.named("test") { kotlin.srcDir("src/standaloneTest/kotlin") }
}

// Windows resolves Cairo's dependent DLLs through PATH, even for an absolute library path.
val cairoLibrary = providers.environmentVariable("SUGARLICIOUS_CAIRO_LIBRARY")
val nativePath =
    providers.environmentVariable("PATH").zip(cairoLibrary) { path, library ->
        file(library).parent + File.pathSeparator + path
    }

tasks.withType<JavaExec>().configureEach {
    nativePath.orNull?.let { environment("PATH", it) }
    workingDir(rootProject.projectDir)
    systemProperty("maintenance.repositoryRoot", rootProject.projectDir.absolutePath)
    systemProperty("maintenance.sharedRoot", projectDir.parentFile.parentFile.absolutePath)
}
val maintenanceArgsFile = providers.gradleProperty("maintenanceArgsFile")
tasks.named<JavaExec>("run") {
    maintenanceArgsFile.orNull?.let { args("--arguments-file", it) }
}
val ownsSugarliciousProduct = rootProject.findProject(":app-mobile") != null
val contractInputs =
    setOf(rootProject.projectDir, projectDir.parentFile.parentFile).map { sourceRoot ->
        fileTree(sourceRoot) {
            include(
                "*.gradle.kts",
                "*/build.gradle.kts",
                "*/*/build.gradle.kts",
                ".github/workflows/build.yml",
                "gradle/product-installer.gradle",
                "design-assets/**",
                "watchfaces/*/src/main/**",
                "tools/maintenance/reference/**",
                "watchfaces/vigil/src/wff4/**",
                "*/src/main/AndroidManifest.xml",
                "*/src/main/res/**",
            )
        }
    }
tasks.test {
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    inputs
        .files(contractInputs)
        .withPropertyName("productContractInputs")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    nativePath.orNull?.let { environment("PATH", it) }
    useJUnitPlatform {
        // Live Mobile, Orbit and ApeX assets are only present in the Sugarlicious repository.
        if (!ownsSugarliciousProduct) excludeTags("sugarlicious-product")
    }
    systemProperty("maintenance.repositoryRoot", rootProject.projectDir.absolutePath)
    systemProperty("maintenance.sharedRoot", projectDir.parentFile.parentFile.absolutePath)
}
