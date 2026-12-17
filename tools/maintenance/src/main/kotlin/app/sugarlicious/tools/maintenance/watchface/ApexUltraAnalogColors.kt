package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.nio.file.Files

internal const val APEX_SOLID_ACCENT = "solidAccent"
internal const val APEX_METALLIC_ACCENT = "metallicAccent"
internal const val APEX_METALLIC_STYLE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"metallic\""
private const val METALLIC_PREFIX = "ultra_analog_metallic_"
private const val METALLIC_COLOR = "[CONFIGURATION.$APEX_METALLIC_ACCENT.0]"
private const val METALLIC_BACKGROUND = "[CONFIGURATION.$APEX_METALLIC_ACCENT.1]"

internal fun configureApexModeColors(face: Element) {
    val settings = face.need("UserConfigurations")
    val rows = Files.readAllLines(watchfaceRepositoryRoot().resolve("tools/watchface-assets/ultra_analog_palette.csv")).drop(1)
    val (metallic, solid) = rows.partition { it.startsWith(METALLIC_PREFIX) }
    val legacy = settings.need("ColorConfiguration[@id='normalAccent']")
    val palettes =
        mapOf(
            APEX_SOLID_ACCENT to solid + "apex_salbei,#FFE1ECE9 #FFCCE4DF #FFBBF6E6",
            APEX_METALLIC_ACCENT to metallic,
        )
    for ((id, choices) in palettes) {
        val config =
            settings.one("ColorConfiguration[@id='$id']") ?: settings
                .add(
                    "ColorConfiguration",
                    "id" to id,
                    "displayName" to "apex_${id.lowercase()}",
                    "defaultValue" to choices.first().substringBefore(','),
                ).also { settings.insertBefore(it, legacy) }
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
    for ((reference, fallback) in mapOf("apexEditorAccent" to legacyAccent, "apexEditorHandAccent" to legacyHands)) {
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
        carrier.need("Transform[@target='tintColor']").set(
            "value" to "$APEX_METALLIC_STYLE ? $METALLIC_COLOR : ($APEX_NORMAL_STYLE ? $solidColor : $fallback)",
        )
    }
}

private fun highlightApexMetallicTone(color: String): String {
    val rgb = color.takeLast(6).toInt(16)
    val highlight = lighterApexIndexInk(lighterApexIndexInk(rgb))
    return "#FF" + highlight.toString(16).padStart(6, '0').uppercase()
}

internal fun configureApexMetallicDial(face: Element) {
    val dial = face.need("Scene//Group[@name='background-web']/..")
    dial.all("PartDraw[starts-with(@name,'apex-metallic-dial-')]").forEach(Element::remove)
    val dialArtwork = dial.need("PartImage[@name='numeric-dial']")
    val spectrum =
        face
            .need("UserConfigurations/ColorConfiguration[@id='$APEX_METALLIC_ACCENT']/ColorOption[@id='${METALLIC_PREFIX}15']")
            .attr("colors")
            .split(' ')
            .drop(1)
    val isSpectrum = "$METALLIC_BACKGROUND == ${spectrum.first()}"

    fun layer(name: String, condition: String, alpha: Int): Element {
        val part = dial.add("PartDraw", "name" to "apex-metallic-dial-$name", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        dial.insertBefore(part, dialArtwork)
        part.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        part.add("Transform", "target" to "alpha", "value" to "($condition) ? $alpha : 0")
        val ellipse = part.add("Ellipse", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        return ellipse.add("Fill", "color" to "#FFFFFFFF")
    }

    layer("base", "$APEX_METALLIC_STYLE && !($isSpectrum)", 200).set("color" to METALLIC_BACKGROUND)
    layer("spectrum", "$APEX_METALLIC_STYLE && $isSpectrum", 200).add(
        "SweepGradient",
        "centerX" to 256,
        "centerY" to 256,
        "startAngle" to 0,
        "endAngle" to 360,
        "colors" to (spectrum + spectrum.first()).joinToString(" "),
        "positions" to "0 .33 .67 1",
    )
    layer("reflection", APEX_METALLIC_STYLE, 255).add(
        "SweepGradient",
        "centerX" to 256,
        "centerY" to 256,
        "startAngle" to 0,
        "endAngle" to 360,
        "colors" to "#33000000 #30FFFFFF #44000000 #16FFFFFF #55000000 #29FFFFFF #33000000",
        "positions" to "0 .12 .29 .44 .59 .82 1",
    )
}
