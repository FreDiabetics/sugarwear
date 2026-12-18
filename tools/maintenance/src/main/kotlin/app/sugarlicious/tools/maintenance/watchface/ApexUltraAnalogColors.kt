package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.nio.file.Files
import kotlin.math.roundToInt

internal const val APEX_SOLID_ACCENT = "solidAccent"
internal const val APEX_METALLIC_ACCENT = "metallicAccent"
internal const val APEX_METALLIC_STYLE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"metallic\""
private const val METALLIC_PREFIX = "ultra_analog_metallic_"
private const val SAGE_ACCENT = "#FFE1ECE9"
private const val AMOLED_SAGE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"custom\" && [CONFIGURATION.amoledSage]"
private const val METALLIC_COLOR = "[CONFIGURATION.$APEX_METALLIC_ACCENT.0]"
private const val METALLIC_BACKGROUND = "[CONFIGURATION.$APEX_METALLIC_ACCENT.1]"
private val metallicPositions = listOf(0.0, .08333, .125, .20833, .25, .29167, .375, .41667, .5, .58333, .625, .70833, .75, .79167, .875, .91667, 1.0)
private val metallicLight = listOf(42, 43, 30, 18, 16, 18, 30, 42, 42, 42, 30, 19, 17, 19, 31, 43, 42)

internal fun configureApexModeColors(face: Element) {
    val settings = face.need("UserConfigurations")
    val rows = Files.readAllLines(watchfaceRepositoryRoot().resolve("tools/watchface-assets/ultra_analog_palette.csv")).drop(1)
    val (metallic, solid) = rows.partition { it.startsWith(METALLIC_PREFIX) }
    val paletteAnchor = settings.need("ColorConfiguration[@id='materialAccent']")
    val palettes =
        mapOf(
            APEX_SOLID_ACCENT to solid + "apex_salbei,$SAGE_ACCENT #FFCCE4DF #FFBBF6E6",
            APEX_METALLIC_ACCENT to metallic + "apex_salbei,#FF729789 #FF9FC7B5 #FF527568",
        )
    for ((id, choices) in palettes) {
        val config =
            settings.one("ColorConfiguration[@id='$id']") ?: settings
                .add(
                    "ColorConfiguration",
                    "id" to id,
                    "displayName" to "apex_${id.lowercase()}",
                    "defaultValue" to choices.first().substringBefore(','),
                ).also { settings.insertBefore(it, paletteAnchor) }
        config.all("ColorOption[@id!='individual']").forEach(Element::remove)
        for (row in choices) {
            val label = row.substringBefore(',')
            val tones = row.substringAfter(',').split(' ')
            val swatch = List(3) { tones[it.coerceAtMost(tones.lastIndex)] }
            val colors = if (id == APEX_METALLIC_ACCENT) listOf(highlightApexMetallicTone(tones.first())) + swatch else swatch
            config.add("ColorOption", "id" to label, "displayName" to label, "screenReaderText" to label, "colors" to colors.joinToString(" "))
        }
    }
    val solidPalette = settings.need("ColorConfiguration[@id='$APEX_SOLID_ACCENT']")
    if (solidPalette.one("ColorOption[@id='individual']") == null) {
        solidPalette.add(
            "ColorOption",
            "id" to "individual",
            "displayName" to "apex_individual_accent",
            "screenReaderText" to "apex_individual_accent",
            "colors" to "#FF000000 #FFFF5F0D #FF42B9E1",
        )
    }
    solidPalette.appendChild(solidPalette.need("ColorOption[@id='individual']"))

    val scene = face.need("Scene")
    val legacyAccent = "[CONFIGURATION.normalAccent.0]"
    val legacyHands = "[CONFIGURATION.normalAccent.1]"
    val handAccent = "[REFERENCE.apexEditorHandAccent]"
    if (scene.one("PartDraw[@name='apexEditorAccent']") == null) {
        for (element in scene.all(".//*[@*]")) {
            for ((attribute, value) in element.attrs()) {
                val mapped = value.replace(legacyAccent, EDITOR_ACCENT).replace(legacyHands, handAccent)
                if (mapped != value) element.set(attribute to mapped)
            }
            if (element.tagName == "Expression" && legacyAccent in element.textContent) {
                element.textContent = element.textContent.replace(legacyAccent, EDITOR_ACCENT)
            }
        }
    }
    settings.one("ColorConfiguration[@id='normalAccent']")?.remove()
    for ((reference, fallback) in mapOf("apexEditorAccent" to "#FF000000", "apexEditorHandAccent" to "#FFFF5F0D")) {
        // A single reference also supplies color attributes that do not accept expressions.
        val carrier =
            scene.one("PartDraw[@name='$reference']") ?: scene
                .add("PartDraw", "name" to reference, "x" to 0, "y" to 0, "width" to 1, "height" to 1, "tintColor" to "#FF000000")
                .also {
                    scene.insertBefore(it, scene.firstChild)
                    it.add("Transform", "target" to "tintColor")
                    it.add("Reference", "name" to reference, "source" to "tintColor", "defaultValue" to "#FF000000")
                    it.add("Rectangle", "x" to 0, "y" to 0, "width" to 1, "height" to 1).add("Fill", "color" to "#01000000")
                }
        val solid = "[CONFIGURATION.$APEX_SOLID_ACCENT.0]"
        val solidColor = if (reference == "apexEditorHandAccent") "($solid == #FF000000 ? [CONFIGURATION.$APEX_SOLID_ACCENT.1] : $solid)" else solid
        val modeColor = "$APEX_METALLIC_STYLE ? $METALLIC_COLOR : ($APEX_SOLID_STYLE ? $solidColor : ($AMOLED_SAGE ? $SAGE_ACCENT : $fallback))"
        val individualColors = "($APEX_BLACK_STYLE || $APEX_METALLIC_STYLE) && [CONFIGURATION.individualComplicationColors]"
        val tint = if (reference == "apexEditorAccent") "$individualColors ? $fallback : ($modeColor)" else modeColor
        carrier.need("Transform[@target='tintColor']").set("value" to tint)
    }
}

private fun highlightApexMetallicTone(color: String): String {
    val rgb = color.takeLast(6).toInt(16)
    val highlight = lighterApexIndexInk(lighterApexIndexInk(rgb))
    return "#FF" + highlight.toString(16).padStart(6, '0').uppercase()
}

internal fun configureApexMetallicDial(face: Element) {
    val scene = face.need("Scene")
    scene.all(".//PartDraw[starts-with(@name,'apex-metallic-dial-')] | Group[@name='apex-metallic-background']").forEach(Element::remove)
    val metallicDial = scene.add("Group", "name" to "apex-metallic-background", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
    scene.insertBefore(metallicDial, scene.need("Group[@name='fixed-outer-indices']"))
    val baseDial = scene.need(".//PartImage[@name='numeric-dial-background']")
    val backgroundOpacity = baseDial.need("Transform[@target='alpha']")
    backgroundOpacity.set("value" to "$APEX_METALLIC_STYLE ? 0 : ([CONFIGURATION.indexStyle] == \"0\" ? 255 : 0)")
    val erasedDots = scene.need(".//PartDraw[@name='remove-baked-minute-dots']")
    val dotOpacity =
        erasedDots.one("Transform[@target='alpha']") ?: erasedDots
            .add("Transform", "target" to "alpha")
            .also { erasedDots.insertBefore(it, erasedDots.firstChild) }
    dotOpacity.set("value" to "$APEX_METALLIC_STYLE ? 0 : 255")
    metallicDial.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    val mode = metallicDial.add("Condition")
    val modeExpression = mode.add("Expressions")
    modeExpression.add("Expression", "name" to "apex_metallic_active").textContent = APEX_METALLIC_STYLE
    val palette = mode.add("Compare", "expression" to "apex_metallic_active").add("Condition")
    val colors = palette.add("Expressions")
    for (option in face.all("UserConfigurations/ColorConfiguration[@id='$APEX_METALLIC_ACCENT']/ColorOption")) {
        val name = "apex_dial_${option.attr("id")}"
        val tones = option.attr("colors").split(' ').drop(1)
        colors.add("Expression", "name" to name).textContent = "$METALLIC_BACKGROUND == ${tones.first()}"
        val choice = palette.add("Compare", "expression" to name)
        val part = choice.add("PartDraw", "name" to name, "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        val ellipse = part.add("Ellipse", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        // Keep the entire dark reflection in one paint, including the first frame after ambient.
        ellipse.add("Fill", "color" to "#FF000000").add(
            "SweepGradient",
            "centerX" to 256,
            "centerY" to 256,
            "startAngle" to 0,
            "endAngle" to 360,
            "colors" to metallicPositions.zip(metallicLight).joinToString(" ") { (position, light) -> metallicStop(tones, position, light) },
            "positions" to metallicPositions.joinToString(" "),
        )
    }
}

private fun metallicStop(tones: List<String>, position: Double, light: Int): String {
    val progress = position * tones.size
    val index = progress.toInt()
    val fraction = progress - index
    val from = tones[index % tones.size].takeLast(6).toInt(16)
    val to = tones[(index + 1) % tones.size].takeLast(6).toInt(16)
    val rgb =
        listOf(16, 8, 0).fold(0) { rgb, shift ->
            val start = (from shr shift) and 255
            val end = (to shr shift) and 255
            val channel = ((start + (end - start) * fraction) * light / 255).roundToInt()
            rgb or (channel shl shift)
        }
    return "#FF" + rgb.toString(16).padStart(6, '0').uppercase()
}
