package app.sugarlicious.tools.maintenance.watchface

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val OVERLAY = "Lapp/sugarwear/watchface/SamsungOverlay;"

internal fun updateEditor(face: SamsungFace, name: String, data: ByteArray): ByteArray {
    val result = name.endsWith("Service_result.xml")
    var xml = data.decodeToString()
        .replace(Regex("""<PackageName>[^<]+</PackageName>"""), "<PackageName>app.sugarwear.watchface.${face.id}</PackageName>")
        .replace(Regex("""<DisplayName>[^<]+</DisplayName>"""), "<DisplayName>${face.name}</DisplayName>")
    val originals = when (face.id) {
        "atlas" -> mapOf("complication-box" to "box_sugarwear", "complication-middle" to "circle_none")
        "pulse" -> mapOf("complication-bottom" to "circle_none")
        else -> emptyMap()
    }
    for ((slot, id) in originals) {
        val section = Regex("""(?s)<Item name="$slot"[^>]*>.*?</Item>""")
        val item = checkNotNull(section.find(xml)) { "Missing $slot" }
        val value = if (result) {
            item.value.replace(Regex("""<Selection id="[^"]+"\s*/>"""), """<Selection id="$id" />""")
        } else {
            val original = item.value.replace(""" default="true"""", "").replace("""default="true" """, "")
            val label = if (id == "box_sugarwear") "CGM-Graph" else "Glukose · Trend · Fortschritt"
            val icon = if (id == "box_sugarwear") "gw_watch_complication_ic_step_1" else "gw_watch_complication_ic_none"
            val choice = """
                <Selection id="$id" default="true">
                    <DisplayContent type="icon_image_preload">$icon</DisplayContent>
                    <DisplayContent type="name">$label</DisplayContent>
                    <DisplayContent type="category_type">private</DisplayContent>
                </Selection>
            """.trimIndent()
            val first = checkNotNull(Regex("""<Selection [^>]+>""").find(original))
            original.replaceRange(first.range, "$choice\n                ${first.value}")
        }
        xml = xml.replaceRange(item.range, value)
    }
    return xml.encodeToByteArray()
}

internal fun updateEditorArchive(face: SamsungFace, data: ByteArray): ByteArray {
    val output = ByteArrayOutputStream()
    ZipInputStream(data.inputStream()).use { input ->
        ZipOutputStream(output).use { archive ->
            while (true) {
                val entry = input.nextEntry ?: break
                val contents = input.readBytes()
                val updated = if (entry.name.endsWith("Service_settings.xml") || entry.name.endsWith("Service_result.xml")) {
                    updateEditor(face, entry.name, contents)
                } else {
                    contents
                }
                archive.putNextEntry(ZipEntry(entry.name))
                archive.write(updated)
                archive.closeEntry()
            }
        }
    }
    return output.toByteArray()
}

private fun String.replaceOnce(before: String, after: String): String {
    check(indexOf(before) >= 0 && indexOf(before) == lastIndexOf(before)) { "Unexpected hook location: $before" }
    return replace(before, after)
}

/** The two firmware versions use different obfuscated names for the same renderer. */
internal fun File.prepareSamsungRenderer(face: SamsungFace) {
    val atlas = face.id == "atlas"
    val renderer = if (atlas) "k3/w" else "k3/u"
    val implementation = if (atlas) "r5/q" else "e5/o"
    val context = if (atlas) "c" else "d"
    val config = if (atlas) "W:Lo5/i;" else "Y:Lq5/h;"
    val tapPoint = if (atlas) "x1/l0" else "x1/j0"
    val file = resolve("${face.source}-code/smali/$renderer.smali")
    val original = resolve("${face.source}-renderer.original")
    if (!original.isFile) file.copyTo(original)
    val color = if (atlas) {
        """
        iget-object v5, v5, Lr5/q;->a0:Lr5/g;
        invoke-virtual {v5}, Lr5/g;->j()I
        move-result v6
        invoke-virtual {v5}, Lr5/g;->w()Le1/h;
        move-result-object v5
        iget v5, v5, Le1/h;->b:I
        """
    } else {
        """
        iget-object v5, v5, Le5/o;->W:Lf5/d;
        invoke-virtual {v5}, Lf5/d;->a()Landroidx/wear/protolayout/protobuf/h;
        move-result-object v5
        iget v6, v5, Landroidx/wear/protolayout/protobuf/h;->g:I
        iget v5, v5, Landroidx/wear/protolayout/protobuf/h;->c:I
        """
    }
    val draw = """
        invoke-virtual {p0}, L$renderer;->l()Z
        move-result v4
        if-nez v4, :sugarwear_done
        move-object v5, p0
        check-cast v5, L$implementation;
        iget-object v3, v5, L$implementation;->$config
        $color
        iget-object v1, p0, L$renderer;->$context:Lu3/l;
        move-object v2, p1
        invoke-static/range {v1 .. v6}, $OVERLAY->draw(Landroid/content/Context;Landroid/graphics/Canvas;Ljava/lang/Object;ZII)V
        :sugarwear_done
    """.trimIndent()
    val tap = """
        iget-object v0, p0, L$renderer;->$context:Lu3/l;
        iget v1, p2, L$tapPoint;->a:I
        iget v2, p2, L$tapPoint;->b:I
        invoke-static {v0, p1, v1, v2}, $OVERLAY->tap(Landroid/content/Context;III)Z
        move-result v0
        if-eqz v0, :sugarwear_original_tap
        return-void
        :sugarwear_original_tap
    """.trimIndent()
    val drawAnchor = "    :cond_6\n    iget-boolean p1, p0, L$renderer;->"
    val tapAnchor = ".method public final b(IL$tapPoint;Lx1/j;)V\n    .locals 9"
    val raw = original.readText().replace("\r\n", "\n").replace(Regex("""(?m)^ *\.line \d+ *$"""), "")
    var code = raw.replace(Regex("\n{2,}"), "\n")
        .replaceOnce(drawAnchor, "    :cond_6\n$draw\n    iget-boolean p1, p0, L$renderer;->")
        .replaceOnce(tapAnchor, "$tapAnchor\n$tap")
    if (!atlas) {
        val root = "    iget-object v4, p0, Lk3/u;->j:Lk3/t;\n    invoke-virtual {v4, p1}, Lcom/samsung/android/watch/watchface/widget/FaceWidget;->draw(Landroid/graphics/Canvas;)V"
        val prepare = """
            move-object v5, p0
            check-cast v5, Le5/o;
            iget-object v6, v5, Le5/o;->Y:Lq5/h;
            iget-object v5, v5, Le5/o;->e0:Ljava/util/HashMap;
            invoke-static {v6, v5}, $OVERLAY->preparePulse(Ljava/lang/Object;Ljava/util/HashMap;)V
        """.trimIndent()
        code = code.replaceOnce(root, "$prepare\n$root")
    }
    if (file.readText() != code) file.writeText(code)
    patchComplicationColors(face)
}

private fun File.patchComplicationColors(face: SamsungFace) {
    val atlas = face.id == "atlas"
    val file = resolve("${face.source}-code/smali/k4/e.smali")
    val original = resolve("${face.source}-circles.original")
    if (!original.isFile) file.copyTo(original)
    val colorMethod = if (atlas) "n" else "h"
    val metadata = if (atlas) "C" else "E"
    val matcher = Regex("""invoke-virtual \{[^}]+}, Lk4/b;->$colorMethod\(I\)I\s+(?:\.line \d+\s+)*move-result (v1|v6|p1|v0)""")
    val raw = original.readText()
    check(matcher.findAll(raw).count() == 3)
    val patched = matcher.replace(raw) { match ->
        val output = match.groupValues[1]
        val slot = when (output) {
            "p1" -> "v0"
            "v0" -> "v1"
            else -> "v5"
        }
        val owner = if (slot == "v5") "v0" else "p0"
        "${match.value}\n    iget-object $slot, $owner, Lk4/e;->$metadata:Lk4/c;\n    invoke-static {$slot, $output}, $OVERLAY->color(Ljava/lang/Object;I)I\n    move-result $output"
    }
    if (file.readText() != patched) file.writeText(patched)
}
