package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.Color
import java.nio.file.Files

private const val SAGE = "69"
private const val METALLIC_PREFIX = "ultra_analog_metallic_"
private const val METALLIC_ACCENT = "[CONFIGURATION.materialAccent.0]"

private data class ApexDialColor(
    val id: String,
    val tones: List<String>,
) {
    val label = if (id == SAGE) "apex_salbei" else id
}

private fun apexDialColors(): List<ApexDialColor> =
    Files.readAllLines(watchfaceRepositoryRoot().resolve("tools/watchface-assets/ultra_analog_palette.csv")).drop(1).map { row ->
        ApexDialColor(row.substringBefore(','), row.substringAfter(',').split(' '))
    } + ApexDialColor(SAGE, listOf("#FFE1ECE9", "#FFCCE4DF", "#FFBBF6E6"))

internal fun configureApexUltraAnalogColors(face: Element) {
    val choices = apexDialColors()
    val settings = face.need("UserConfigurations")
    for (id in listOf("normalAccent", "materialAccent", "materialSubTheme", "indexInk")) {
        val config = settings.need("ColorConfiguration[@id='$id']")
        val previous = config.all("ColorOption").associate { it.attr("id") to it.attr("colors").substringBefore(' ') }
        val available = choices.mapTo(mutableSetOf()) { it.id }.apply { if (id == "normalAccent") add("individual") }
        for (reference in listOf(config) + settings.all("Flavors/Flavor/Configuration[@id='$id']")) {
            val attribute = if (reference == config) "defaultValue" else "optionId"
            val old = reference.attr(attribute)
            if (old in available) continue
            val color = Color.decode("#${previous.getValue(old).takeLast(6)}")
            val nearest = choices.minBy { rgbDistance(color, Color.decode("#${it.tones.first().takeLast(6)}")) }
            reference.set(attribute to nearest.id)
        }
        config.all("ColorOption[@id!='individual']").forEach(Element::remove)
        for (choice in choices) {
            val (key, tones) = choice
            val first = tones.first()
            val middle = tones.getOrElse(1) { first }
            val last = tones.last()
            val colors =
                when (id) {
                    "normalAccent" -> listOf(first, first, last)
                    "materialAccent" -> listOf(first, middle, last, "#FF${shade(middle.takeLast(6), .32)}")
                    "indexInk" -> listOf(first, middle, last, first)
                    else -> listOf(first, middle, last)
                }
            config.add("ColorOption", "id" to key, "displayName" to choice.label, "screenReaderText" to choice.label, "colors" to colors.joinToString(" "))
        }
    }

    configureApexMetallicDial(face, choices.filter { it.id.startsWith(METALLIC_PREFIX) })
}

private fun rgbDistance(first: Color, second: Color): Int {
    val red = first.red - second.red
    val green = first.green - second.green
    val blue = first.blue - second.blue
    return red * red + green * green + blue * blue
}

private fun configureApexMetallicDial(face: Element, metallic: List<ApexDialColor>) {
    val pattern = face.need("Scene//Group[@name='background-web']")
    val dial = pattern.parentNode as Element
    val flat = dial.need("PartDraw[@name='apex-pattern-accent-fill']")
    val dialArtwork = dial.need("PartImage[@name='numeric-dial']")
    val source = "($ACCENT_ENABLED ? $EDITOR_ACCENT : $METALLIC_ACCENT)"
    val selectedMetallic = metallic.joinToString(" || ") { "$source == ${it.tones.first()}" }
    val isMetallic = "(!($APEX_NORMAL_STYLE) || $ACCENT_ENABLED) && ($selectedMetallic)"
    val spectrum = metallic.last().tones
    val isSpectrum = "$source == ${spectrum.first()}"
    flat.need("Transform[@target='alpha']").set(
        "value" to "($APEX_NORMAL_STYLE && $ACCENT_ENABLED && [CONFIGURATION.backgroundPattern] != \"0\" && !($isMetallic)) ? 77 : 0",
    )
    dial.all("PartDraw[starts-with(@name,'apex-metallic-dial-')]").forEach(Element::remove)

    fun layer(name: String, condition: String, alpha: Int): Element {
        val part = dial.add("PartDraw", "name" to "apex-metallic-dial-$name", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        dial.insertBefore(part, dialArtwork)
        part.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        part.add("Transform", "target" to "alpha", "value" to "($condition) ? $alpha : 0")
        val ellipse = part.add("Ellipse", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        return ellipse.add("Fill", "color" to "#FFFFFFFF")
    }

    layer("base", "$isMetallic && !($isSpectrum)", 200).add("Transform", "target" to "color", "value" to source)
    layer("spectrum", "$isMetallic && $isSpectrum", 200).add(
        "SweepGradient",
        "centerX" to 256,
        "centerY" to 256,
        "startAngle" to 0,
        "endAngle" to 360,
        "colors" to (spectrum + spectrum.first()).joinToString(" "),
        "positions" to "0 .33 .67 1",
    )
    layer("reflection", isMetallic, 255).add(
        "SweepGradient",
        "centerX" to 256,
        "centerY" to 256,
        "startAngle" to 0,
        "endAngle" to 360,
        "colors" to "#33000000 #30FFFFFF #44000000 #16FFFFFF #55000000 #29FFFFFF #33000000",
        "positions" to "0 .12 .29 .44 .59 .82 1",
    )
}
