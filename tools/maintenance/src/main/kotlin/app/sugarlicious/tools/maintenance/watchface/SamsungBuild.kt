package app.sugarlicious.tools.maintenance.watchface

import java.io.File
import java.util.zip.ZipFile

private val supportedSources = mapOf(
    "balance" to "be254810d01c3369b60b3118abc522b9c72111579292c08738e6c3798cb3b6f2",
    "informative" to "4bf026bdf4f082ac74ef7c2c617413b14d0f55ccee48bd3445a1bb8494324212",
    "ultra" to "fc3548a45dfe8284bd3fa01ed9d65c344686037677fbfa119e72caa00fed034a",
)

private fun File.runTool(vararg arguments: String) {
    val process = ProcessBuilder(*arguments).directory(this).inheritIO().start()
    check(process.waitFor() == 0) { "Failed to run ${arguments.first()}" }
}

internal fun File.buildSamsungFaces(source: File, apktool: File, sdk: File, overlay: File) {
    mkdirs()
    val android = sdk.resolve("platforms/android-37.0/android.jar")
    val tools = sdk.resolve("build-tools/36.0.0")
    val java = File(System.getProperty("java.home"), "bin/java").absolutePath
    val classpath = System.getProperty("java.class.path")
    val compiler = "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"
    val debugKey = File(System.getProperty("user.home"), ".android/debug.keystore")
    val output = resolve("overlay").apply { mkdirs() }
    val aligned = if (System.getProperty("os.name").startsWith("Windows")) "zipalign.exe" else "zipalign"

    for (face in samsungFaces) {
        val input = source.resolve("${face.source}.apk")
        check(input.readBytes().sha256() == supportedSources.getValue(face.source)) { "Unexpected Samsung APK: $input" }
        val copy = resolve(input.name)
        if (!copy.isFile || copy.readBytes().sha256() != supportedSources.getValue(face.source)) {
            input.copyTo(copy, overwrite = true)
        }
    }
    runTool(
        java, "-cp", classpath, compiler, "-no-stdlib", "-no-reflect", "-jvm-target", "17",
        "-Xmetadata-version=2.1.0", "-Xno-param-assertions", "-Xno-call-assertions", "-Xno-receiver-assertions",
        "-classpath", "$classpath${File.pathSeparator}$android", "-d", "overlay.jar", overlay.absolutePath,
    )
    runTool(
        java, "-cp", tools.resolve("lib/d8.jar").absolutePath, "com.android.tools.r8.D8",
        "--release", "--min-api", "30", "--lib", android.absolutePath, "--output", output.absolutePath, "overlay.jar",
    )
    for (face in samsungFaces) {
        val sourceName = face.source
        val decoded = resolve("$sourceName-code")
        val stamp = decoded.resolve("source.sha256")
        if (!stamp.isFile || stamp.readText() != supportedSources.getValue(sourceName)) {
            runTool(java, "-jar", apktool.absolutePath, "d", "-f", "-r", "-j", "3", "$sourceName.apk", "-o", "$sourceName-code")
            auditFace(face)
            stamp.writeText(supportedSources.getValue(sourceName))
        }
        if (face.id != "axis") {
            prepareSamsungRenderer(face)
            val patched = resolve("$sourceName-patched.dex")
            val renderer = if (face.id == "atlas") "k3/w" else "k3/u"
            val changed = listOf(renderer, "k4/e").map { decoded.resolve("smali/$it.smali") }
            if (!patched.isFile || changed.any { it.lastModified() > patched.lastModified() }) {
                runTool(java, "-jar", apktool.absolutePath, "b", "-f", "-j", "3", "$sourceName-code", "-o", "$sourceName-intermediate.apk")
                decoded.resolve("build/apk/classes.dex").copyTo(patched, overwrite = true)
            }
        }
        packageFace(face)
        val name = face.name
        runTool(tools.resolve(aligned).absolutePath, "-f", "-p", "4", "$name-unsigned.apk", "$name-aligned.apk")
        val signer = tools.resolve("lib/apksigner.jar").absolutePath
        runTool(
            java, "-jar", signer, "sign", "--ks", debugKey.absolutePath, "--ks-key-alias", "androiddebugkey",
            "--ks-pass", "pass:android", "--key-pass", "pass:android", "--v4-signing-enabled", "false",
            "--out", "$name.apk", "$name-aligned.apk",
        )
        runTool(java, "-jar", signer, "verify", "$name.apk")
        verifyOriginalFiles(face)
    }
}

private fun File.verifyOriginalFiles(face: SamsungFace) {
    ZipFile(resolve("${face.source}.apk")).use { source ->
        ZipFile(resolve("${face.name}.apk")).use { target ->
            for (file in source.entries()) {
                if (file.isDirectory || file.name.startsWith("META-INF/")) continue
                val result = checkNotNull(target.getEntry(file.name)) { "Missing ${file.name}" }
                if (file.name == "AndroidManifest.xml" || file.name == "classes.dex" && face.id != "axis") continue
                if (file.name.matches(Regex(""".*Service(_settings.xml|_result.xml|\.zip)"""))) continue
                check(file.crc == result.crc && file.size == result.size) { "Changed original file ${file.name}" }
            }
        }
    }
}
