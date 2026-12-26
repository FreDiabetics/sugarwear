package app.sugarlicious.tools.maintenance.watchface

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

internal data class SamsungFace(val source: String, val name: String, val id: String)

internal val samsungFaces = listOf(
    SamsungFace("balance", "Axis", "axis"),
    SamsungFace("informative", "Pulse", "pulse"),
    SamsungFace("ultra", "Atlas", "atlas"),
)

internal fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

internal fun File.auditFace(face: SamsungFace) {
    val index = resolve("${face.name}-files.tsv")
    val palette = resolve("${face.name}-colors.tsv")
    index.bufferedWriter().use { files ->
        palette.bufferedWriter().use { colors ->
            files.appendLine("bytes\tsha256\tpath")
            colors.appendLine("path\tARGB / constant")
            fun inspect(name: String, bytes: ByteArray) {
                files.appendLine("${bytes.size}\t${bytes.sha256()}\t$name")
                if (name.endsWith(".zip")) {
                    ZipInputStream(bytes.inputStream()).use { archive ->
                        while (true) {
                            val entry = archive.nextEntry ?: break
                            if (!entry.isDirectory) inspect("$name!/${entry.name}", archive.readBytes())
                        }
                    }
                }
                if (name.endsWith(".png")) {
                    val image = checkNotNull(ImageIO.read(bytes.inputStream())) { name }
                    val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
                    val values = pixels.toSet().sorted().joinToString(" ") { "%08X".format(it) }
                    colors.appendLine("$name\t$values")
                }
            }
            ZipFile(resolve("${face.source}.apk")).use { archive ->
                archive.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
                    inspect(entry.name, archive.getInputStream(entry).readBytes())
                }
            }
            val code = resolve("${face.source}-code/smali")
            check(code.isDirectory)
            val constants = Regex("""(?:const(?:/high16|/16|/4)? v\d+, |^\s+)(-?0x[0-9a-f]+)(?:\s*#.*)?$""")
            val literals = Regex("""#[0-9a-fA-F]{6,8}\b""")
            code.walkTopDown().filter { it.extension == "smali" }.forEach { file ->
                val path = file.relativeTo(code).invariantSeparatorsPath
                file.useLines { lines ->
                    lines.forEachIndexed { index, line ->
                        val value = constants.find(line)?.groupValues?.get(1)
                        if (value != null && value.startsWith("-")) {
                            val argb = -value.removePrefix("-0x").toLong(16)
                            colors.appendLine("$path:${index + 1}\t%08X".format(argb.toInt()))
                        }
                        literals.findAll(line).forEach {
                            colors.appendLine("$path:${index + 1}\t${it.value}")
                        }
                    }
                }
            }
        }
    }
}

private fun ByteArray.littleEndian(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)

// Keep Samsung's compiled resources and fully qualified service names intact.
private fun rewriteManifest(bytes: ByteArray, face: SamsungFace): ByteArray {
    val manifest = bytes.littleEndian()
    val pool = 8
    check(manifest.getShort(pool).toInt() == 1)
    val size = manifest.getInt(pool + 4)
    val count = manifest.getInt(pool + 8)
    check(manifest.getInt(pool + 12) == 0)
    val utf8 = manifest.getInt(pool + 16) and 256 != 0
    val offsets = pool + 28
    val data = pool + manifest.getInt(pool + 20)
    val strings = List(count) { index ->
        val start = data + manifest.getInt(offsets + index * 4)
        if (utf8) {
            val length = start + if (bytes[start].toInt() < 0) 2 else 1
            val wide = bytes[length].toInt() < 0
            val n = if (wide) (bytes[length].toInt() and 127) * 256 + (bytes[length + 1].toInt() and 255) else bytes[length].toInt()
            String(bytes, length + if (wide) 2 else 1, n, Charsets.UTF_8)
        } else {
            val n = manifest.getShort(start).toInt() and 65535
            String(bytes, start + 2, n * 2, Charsets.UTF_16LE)
        }
    }
    val original = strings.single { it.matches(Regex("""com\.samsung\.android\.watch\.watchface\.(baseclock|informative|ultrainfoboard)""")) }
    val target = "app.sugarwear.watchface.${face.id}"
    val changed = strings.map {
        when (it) {
            original, "$original.androidx-startup", "$original.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" -> it.replace(original, target)
            else -> it
        }
    } + listOf(face.name, "app.sugarwear.permission.READ_G7_DATA", "app.sugarwear")
    val output = ByteArrayOutputStream()
    val positions = changed.map { string ->
        val start = output.size()
        if (utf8) {
            val value = string.toByteArray()
            for (n in listOf(string.length, value.size)) {
                if (n >= 128) output.write((n shr 8) or 128)
                output.write(n)
            }
            output.write(value)
            output.write(0)
        } else {
            output.write(string.length)
            output.write(string.length shr 8)
            output.write(string.toByteArray(Charsets.UTF_16LE))
            output.write(0)
            output.write(0)
        }
        start
    }
    while (output.size() % 4 != 0) output.write(0)
    val newSize = 28 + positions.size * 4 + output.size()
    val result = ByteArray(bytes.size + newSize - size).littleEndian()
    result.put(bytes, 0, offsets)
    positions.forEach { result.putInt(it) }
    result.put(output.toByteArray())
    result.put(bytes, pool + size, bytes.size - pool - size)
    result.putInt(4, result.capacity())
    result.putInt(pool + 4, newSize)
    result.putInt(pool + 8, positions.size)
    result.putInt(pool + 16, manifest.getInt(pool + 16) and 1.inv())
    result.putInt(pool + 20, 28 + positions.size * 4)
    var chunk = pool + newSize
    var permission = -1
    var query = -1
    while (chunk < result.capacity()) {
        val length = result.getInt(chunk + 4)
        check(length > 0)
        if (result.getShort(chunk).toInt() == 0x102) {
            val tag = strings[result.getInt(chunk + 20)]
            if (tag == "uses-permission" && permission < 0) permission = chunk
            if (tag == "package" && query < 0) query = chunk
            val first = chunk + 16 + result.getShort(chunk + 24)
            val stride = result.getShort(chunk + 26).toInt()
            repeat(result.getShort(chunk + 28).toInt()) { index ->
                val attribute = first + index * stride
                if (strings[result.getInt(attribute + 4)] == "label" && tag in setOf("application", "service")) {
                    result.putInt(attribute + 8, count)
                    result.put(attribute + 15, 3)
                    result.putInt(attribute + 16, count)
                }
            }
        }
        chunk += length
    }
    if (face.id == "axis") return result.array()
    // Duplicate the original one-attribute manifest nodes and retain their Android resource IDs.
    fun duplicateNode(position: Int, value: Int): ByteArray {
        check(position > 0 && result.getShort(position + 28).toInt() == 1)
        val end = position + result.getInt(position + 4)
        check(result.getShort(end).toInt() == 0x103)
        val node = result.array().copyOfRange(position, end + result.getInt(end + 4)).littleEndian()
        val attribute = 16 + node.getShort(24)
        node.putInt(attribute + 8, value)
        node.put(attribute + 15, 3)
        node.putInt(attribute + 16, value)
        return node.array()
    }
    val extra = sortedMapOf(permission to duplicateNode(permission, count + 1), query to duplicateNode(query, count + 2))
    val expanded = ByteArrayOutputStream()
    var start = 0
    extra.forEach { (position, node) ->
        expanded.write(result.array(), start, position - start)
        expanded.write(node)
        start = position
    }
    expanded.write(result.array(), start, result.capacity() - start)
    return expanded.toByteArray().also { it.littleEndian().putInt(4, it.size) }
}

internal fun File.packageFace(face: SamsungFace) {
    val target = resolve("${face.name}-unsigned.apk")
    ZipFile(resolve("${face.source}.apk")).use { source ->
        ZipOutputStream(target.outputStream().buffered()).use { output ->
            source.entries().asSequence().forEach { entry ->
                if (entry.name.startsWith("META-INF/") && entry.name.matches(Regex(".*(\\.SF|\\.RSA|\\.DSA|\\.EC|MANIFEST.MF)"))) return@forEach
                val bytes = source.getInputStream(entry).readBytes()
                val contents = when (entry.name) {
                    "AndroidManifest.xml" -> rewriteManifest(bytes, face)
                    "classes.dex" -> if (face.id == "axis") bytes else resolve("${face.source}-patched.dex").readBytes()
                    else -> when {
                        entry.name.endsWith("Service_settings.xml") || entry.name.endsWith("Service_result.xml") ->
                            updateEditor(face, entry.name, bytes)
                        entry.name.endsWith("Service.zip") -> updateEditorArchive(face, bytes)
                        else -> bytes
                    }
                }
                val copy = ZipEntry(entry.name)
                if (entry.method == ZipEntry.STORED && contents === bytes) {
                    copy.method = ZipEntry.STORED
                    copy.size = entry.size
                    copy.crc = entry.crc
                }
                output.putNextEntry(copy)
                output.write(contents)
                output.closeEntry()
            }
            if (face.id != "axis") {
                output.putNextEntry(ZipEntry("classes2.dex"))
                output.write(resolve("overlay/classes.dex").readBytes())
                output.closeEntry()
            }
        }
    }
}

fun main(args: Array<String>) {
    val directory = File(args[0])
    if (args[1] == "build") {
        directory.buildSamsungFaces(File(args[2]), File(args[3]), File(args[4]), File(args[5]))
        return
    }
    for (face in samsungFaces) {
        when (args[1]) {
            "audit" -> directory.auditFace(face)
            "prepare" -> if (face.id != "axis") directory.prepareSamsungRenderer(face)
            "package" -> directory.packageFace(face)
            else -> error("Expected audit, prepare or package")
        }
    }
}
