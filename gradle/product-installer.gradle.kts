import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "Installs packages on connected devices")
abstract class ProductInstallerTask : DefaultTask() {
    @get:InputFiles
    abstract val phoneApks: ConfigurableFileCollection

    @get:InputFiles
    abstract val watchApks: ConfigurableFileCollection

    @get:Input
    abstract val requiresPhone: Property<Boolean>

    @get:Input
    abstract val legacyMigration: Property<Boolean>

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun install() {
        if (legacyMigration.get()) {
            throw GradleException("Legacy migration artifacts are not normal product installers")
        }
        val devices = adb("devices").lineSequence()
            .drop(1)
            .map { it.trim() }
            .filter { it.endsWith("\tdevice") }
            .map { it.substringBefore('\t') }
            .distinctBy(::physicalId)
            .toList()
        val (watches, phones) = devices.partition(::isWatch)
        if (watches.size != 1) {
            throw GradleException("Genau eine Wear-OS-Watch wird erwartet: ${describe(watches)}")
        }
        if (requiresPhone.get() && phones.size != 1) {
            throw GradleException("Genau ein Smartphone wird erwartet: ${describe(phones)}")
        }

        // Validate every artifact before installing any package.
        for (apk in phoneApks.files + watchApks.files) {
            if (!apk.isFile) throw GradleException("APK fehlt: ${apk.absolutePath}")
        }
        if (requiresPhone.get()) {
            for (apk in phoneApks.files) installApk(phones.single(), apk)
        }
        for (apk in watchApks.files) installApk(watches.single(), apk)
    }

    private fun isWatch(serial: String): Boolean =
        deviceProperty(serial, "ro.build.characteristics").split(',').any { it.trim().equals("watch", ignoreCase = true) }

    private fun model(serial: String): String =
        deviceProperty(serial, "ro.product.model").ifEmpty { "unbekannt" }

    private fun physicalId(serial: String): String =
        deviceProperty(serial, "ro.serialno").ifEmpty { serial }

    private fun deviceProperty(serial: String, key: String): String =
        adb("-s", serial, "shell", "getprop", key).trim()

    private fun describe(serials: List<String>): String =
        serials.joinToString { "${model(it)} [$it]" }.ifEmpty { "0" }

    private fun installApk(serial: String, apk: File) {
        logger.lifecycle("Installiere ${apk.name} auf ${model(serial)} [$serial]")
        val output = adb("-s", serial, "install", "-r", "-t", apk.absolutePath)
        if (output.lineSequence().none { it.trim().equals("Success", ignoreCase = true) }) {
            throw GradleException("ADB bestaetigt die Installation nicht: $output")
        }
    }

    private fun adb(vararg arguments: String): String {
        val executable = adbExecutable()
        val stdout = ByteArrayOutputStream()
        val stderr = ByteArrayOutputStream()
        val result = execOperations.exec {
            commandLine(executable, *arguments)
            standardOutput = stdout
            errorOutput = stderr
            isIgnoreExitValue = true
        }
        if (result.exitValue != 0) {
            throw GradleException("ADB fehlgeschlagen (${result.exitValue}): $stderr\n$stdout")
        }
        return stdout.toString(Charsets.UTF_8.name())
    }

    private fun adbExecutable(): String {
        val name = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "adb.exe" else "adb"
        val sdk = System.getenv("ANDROID_SDK_ROOT").orEmpty().ifEmpty { System.getenv("ANDROID_HOME").orEmpty() }
        val executable = File(sdk, "platform-tools/$name")
        return if (sdk.isNotEmpty() && executable.isFile) executable.absolutePath else name
    }
}

tasks.register<ProductInstallerTask>(rootProject.property("productInstallTaskName").toString()) {
    group = "install"
    phoneApks.from(rootProject.property("productPhoneApks"))
    watchApks.from(rootProject.property("productWatchApks"))
    requiresPhone.set(!phoneApks.isEmpty)
    legacyMigration.set(providers.gradleProperty("legacyProductMigration").map { it == "true" }.orElse(false))
}
