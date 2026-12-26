package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.pow
import kotlin.math.roundToInt

internal const val APEX_SOLID_BUNT_ID = "apex_solid_bunt"
private const val SOLID_BUNT_SWATCH = "#FF46DF7A"
private const val METALLIC_BUNT_SWATCH = "#FFB6C620"
private const val SPECTRUM = "#FFFF4747 #FFFFBA36 #FF27ADFF #FFB64EFF"
internal const val APEX_SOLID_ACCENT = "solidAccent"
internal const val APEX_BLACK_ACCENT = "blackAccent"
internal const val APEX_METALLIC_ACCENT = "metallicAccent"
internal const val APEX_DEFAULT_METALLIC = "ultra_analog_metallic_15"
internal const val APEX_BLACK_SURFACE = "[REFERENCE.apexBlackSurface]"
private const val APEX_SOLID_SURFACE = "[REFERENCE.apexSolidSurface]"
internal const val APEX_METALLIC_STYLE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"metallic\""

internal fun apexMetallicTexture(number: String): String = if (number == "15") "13" else number

private const val METALLIC_PREFIX = "ultra_analog_metallic_"
private const val APEX_SAGE_METALLIC_ID = "apex_salbei"
private const val APEX_SAGE_METALLIC_SWATCH = "#FF729789"
private const val APEX_NATIVE_DIAL_TILT = "[ACCELEROMETER_IS_SUPPORTED] ? -1.33333 * [ACCELEROMETER_ANGLE_XY] : 0"
private const val APEX_NATIVE_INSET_TILT = "[ACCELEROMETER_IS_SUPPORTED] ? 2.22222 * [ACCELEROMETER_ANGLE_XY] : 0"
private const val APEX_SAGE_INSET_FLOOR = 12
private const val SAGE_ACCENT = "#FFE1ECE9"
internal const val APEX_AMOLED_STYLE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"custom\""
internal const val APEX_AMOLED_SAGE = "$APEX_AMOLED_STYLE && [CONFIGURATION.materialAccent.0] == $SAGE_ACCENT && [CONFIGURATION.materialAccent.2] == #FF78A597"
private const val METALLIC_SWATCH = "[CONFIGURATION.$APEX_METALLIC_ACCENT.0]"
internal const val APEX_REFERENCE_COLORS = "($APEX_SOLID_STYLE || $APEX_METALLIC_STYLE)"
internal const val APEX_AMOLED_ACCENT = "materialAccent"
internal const val APEX_AMOLED_DETAIL = "materialSubTheme"
internal const val APEX_AMOLED_INDEX = "indexInk"
internal const val APEX_AMOLED_BUNT_ID = "apex_amoled_bunt"
internal const val APEX_AMOLED_BUNT_SWATCH = "#FF000000 #FFFF4137 #FFFEBA18"
internal const val APEX_METALLIC_MULTICOLOR = "$APEX_METALLIC_STYLE && [CONFIGURATION.$APEX_METALLIC_ACCENT.0] == $METALLIC_BUNT_SWATCH"
internal const val APEX_SOLID_MULTICOLOR = "$APEX_NORMAL_STYLE && [CONFIGURATION.$APEX_SOLID_ACCENT.0] == $SOLID_BUNT_SWATCH"
internal const val APEX_SOLID_OR_METALLIC_BUNT = "(($APEX_SOLID_MULTICOLOR) || ($APEX_METALLIC_MULTICOLOR))"
internal const val APEX_BUNT_HAND_INK = "[CONFIGURATION.$APEX_AMOLED_INDEX.2]"
internal const val APEX_AMOLED_MULTICOLOR = "$APEX_AMOLED_STYLE && [CONFIGURATION.$APEX_AMOLED_ACCENT.0] == #FF000000 && [CONFIGURATION.$APEX_AMOLED_ACCENT.1] == #FFFF4137"
internal const val APEX_AMOLED_DETAIL_ENABLED = "($APEX_AMOLED_STYLE && !($APEX_AMOLED_MULTICOLOR))"
internal const val APEX_NATIVE_PALETTE = "($APEX_SOLID_OR_METALLIC_BUNT || ($APEX_AMOLED_MULTICOLOR))"
internal const val APEX_REFERENCE_INDEX = "[REFERENCE.apexReferenceIndex]"
internal const val APEX_REFERENCE_ICON = "[REFERENCE.apexReferenceIcon]"
internal const val APEX_REFERENCE_SECONDS = "[REFERENCE.apexReferenceSeconds]"
internal val apexComplicationPaletteInk = Regex("""\[(?:CONFIGURATION\.material(?:Accent|SubTheme)\.|REFERENCE\.apex(?:ComplicationInk|AmoledDetailInk))([012])\](\s*(?:==|!=))?""")
private val sageMetallicLight = listOf(.35, .43, .35, .27, .35, .43, .35, .27, .35, .43, .35, .27, .35)
private val sageMetallicPositions = sageMetallicLight.indices.map { it.toDouble() / sageMetallicLight.lastIndex }

internal data class ApexPaletteChoice(
    val id: String,
    val swatches: List<String>,
    val inks: List<String>,
) {
    fun selectedBy(config: String) = "[CONFIGURATION.$config.0] == ${swatches.first()}"
}

internal fun apexModePalettes(): Map<String, List<ApexPaletteChoice>> {
    val rows = Files.readAllLines(watchfaceRepositoryRoot().resolve("tools/watchface-assets/ultra_analog_palette.csv")).drop(1)
    val (metallic, monochrome) = rows.partition { it.startsWith(METALLIC_PREFIX) }
    val (black, solid) = monochrome.partition { it.startsWith("ultra_analog_solid_black_") }
    // Sampled from the watch's editor previews. Preserve the visible swatch separately from the rendered ink.
    val renderedColors = apexRenderedColors()
    val sage = "apex_salbei,$SAGE_ACCENT"
    val palettes =
        mapOf(
            APEX_SOLID_ACCENT to solid + sage + "$APEX_SOLID_BUNT_ID,$SOLID_BUNT_SWATCH $SPECTRUM",
            APEX_BLACK_ACCENT to black + sage,
            APEX_METALLIC_ACCENT to metallic + "$APEX_SAGE_METALLIC_ID,$APEX_SAGE_METALLIC_SWATCH",
        )
    return palettes.mapValues { (id, palette) ->
        val usedSwatches = mutableSetOf<String>()
        palette.sortedBy { ' ' in it.substringAfter(',') }.map { row ->
            val label = row.substringBefore(',')
            val tones =
                if (label == APEX_DEFAULT_METALLIC) {
                    "$METALLIC_BUNT_SWATCH $SPECTRUM".split(' ')
                } else {
                    row.substringAfter(',').split(' ')
                }
            val swatch = tones.first()
            // Samsung has a few identical-looking swatches with distinct dial colors.
            val selection =
                if (usedSwatches.add(swatch)) {
                    swatch
                } else {
                    val alternate = "#" + (swatch.drop(1).toLong(16) xor 1).toString(16).uppercase()
                    check(usedSwatches.add(alternate)) { "Too many identical ApeX swatches for $id" }
                    alternate
                }
            val inks =
                renderedColors[label]?.let { listOf(it[1], it[2], it[4], it[5]) }
                    ?: listOf("#FFFAFAFA", if (label == APEX_SOLID_BUNT_ID) "#FF252525" else swatch, "#FFBBF6E6", "#FFBBF6E6")
            val dial = renderedColors[label]?.first() ?: swatch
            val rendering =
                if (id == APEX_SOLID_ACCENT) {
                    val (index, surface, icon, seconds) = inks
                    listOf(readableApexInk(index, dial, 4.5), readableApexInk(surface, "#FFFAFAFA", 4.5), icon, readableApexInk(seconds, dial, 3.0))
                } else {
                    inks
                }
            ApexPaletteChoice(label, listOf(selection) + tones.drop(1), listOf(swatch) + rendering)
        }
    }
}

internal fun configureApexModeColors(face: Element) {
    val settings = face.need("UserConfigurations")
    val paletteAnchor = settings.need("ColorConfiguration[@id='materialAccent']")
    val palettes = apexModePalettes()
    for ((id, choices) in palettes) {
        val config =
            settings.one("ColorConfiguration[@id='$id']") ?: settings
                .add(
                    "ColorConfiguration",
                    "id" to id,
                    "displayName" to "apex_${id.lowercase()}",
                    "defaultValue" to choices.first().id,
                ).also { settings.insertBefore(it, paletteAnchor) }
        config.all("ColorOption").forEach(Element::remove)
        for ((label, swatches) in choices) {
            config.add("ColorOption", "id" to label, "displayName" to label, "screenReaderText" to label, "colors" to swatches.joinToString(" "))
        }
        if (id == APEX_METALLIC_ACCENT) {
            config.appendChild(config.need("ColorOption[@id='$APEX_DEFAULT_METALLIC']"))
            config.set("defaultValue" to APEX_DEFAULT_METALLIC)
        } else if (config.one("ColorOption[@id='${config.attr("defaultValue")}']") == null) {
            config.set("defaultValue" to choices.first().id)
        }
    }

    val scene = face.need("Scene")
    settings.one("BooleanConfiguration[@id='amoledSage']")?.remove()
    if (paletteAnchor.one("ColorOption[@id='apex_salbei']") == null) {
        paletteAnchor.add("ColorOption", "id" to "apex_salbei", "displayName" to "apex_salbei", "screenReaderText" to "apex_salbei", "colors" to "$SAGE_ACCENT #FFCCE4DF #FF78A597")
    }
    val options = paletteAnchor.all("ColorOption").filter { it.attr("id") != APEX_AMOLED_BUNT_ID }
    for (option in options) {
        option.set(
            "colors" to
                option
                    .attr("colors")
                    .split(' ')
                    .take(3)
                    .joinToString(" "),
        )
    }
    val firstCombination =
        options.first {
            it
                .attr("colors")
                .split(' ')
                .distinct()
                .size > 1
        }
    for (option in options) {
        if (option
                .attr("colors")
                .split(' ')
                .distinct()
                .size == 1
        ) {
            paletteAnchor.insertBefore(option, firstCombination)
        }
    }
    paletteAnchor.one("ColorOption[@id='$APEX_AMOLED_BUNT_ID']")?.remove()
    paletteAnchor.add("ColorOption", "id" to APEX_AMOLED_BUNT_ID, "displayName" to APEX_AMOLED_BUNT_ID, "screenReaderText" to APEX_AMOLED_BUNT_ID, "colors" to APEX_AMOLED_BUNT_SWATCH)
    configureApexAmoledColorSettings(settings, paletteAnchor)
    scene.all("PartDraw[@name='apexReferenceCircle' or @name='apexReferenceDial']").forEach(Element::remove)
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
    val roles = listOf("apexReferenceIndex", "apexEditorAccent", "apexReferenceIcon", "apexReferenceSeconds")
    val fallbacks = mapOf("apexReferenceIndex" to "#FFFAFAFA", "apexReferenceSeconds" to "#FFFF0000", "apexEditorHandAccent" to "#FFFF5F0D")

    fun ink(config: String, index: Int, fallback: String): String =
        palettes.getValue(config).groupBy { it.inks[index] }.entries.toList().foldRight(fallback) { (color, matches), rest ->
            val selected = matches.joinToString(" || ") { it.selectedBy(config) }
            "($selected) ? $color : ($rest)"
        }

    scene.setApexColorReference("apexSolidSurface", "$APEX_NORMAL_STYLE ? (${ink(APEX_SOLID_ACCENT, 2, "#FF494949")}) : #FF000000")
    scene.setApexColorReference("apexBlackSurface", "$APEX_BLACK_STYLE ? (${ink(APEX_BLACK_ACCENT, 2, "#FF404040")}) : #FF404040")
    for (reference in roles + "apexEditorHandAccent") {
        val fallback = fallbacks[reference] ?: "#FF000000"
        val index = roles.indexOf(reference) + 1
        val legacyColor =
            when (reference) {
                "apexEditorAccent" -> "[CONFIGURATION.$APEX_AMOLED_ACCENT.0]"
                "apexEditorHandAccent" -> "($APEX_AMOLED_SAGE ? $SAGE_ACCENT : $fallback)"
                else -> fallback
            }
        val solidFallback =
            when (reference) {
                "apexEditorAccent" -> "#FF696969"
                "apexReferenceIcon" -> "#FFFFFFFF"
                else -> fallback
            }
        val modeColor =
            if (reference == "apexEditorHandAccent") {
                "$APEX_NATIVE_PALETTE || $APEX_REFERENCE_COLORS ? #FFFAFAFA : $legacyColor"
            } else {
                val solidIndex = if (reference == "apexEditorAccent") 1 else index
                val metallicInk = ink(APEX_METALLIC_ACCENT, index, fallback)
                // Samsung's editor can render complication samples using the base accent.
                val metallicPaint = if (reference == "apexEditorAccent") "$APEX_METALLIC_LIGHT_SURFACE ? #FFFAFAFA : ($metallicInk)" else metallicInk
                "$APEX_METALLIC_STYLE ? ($metallicPaint) : " +
                    "($APEX_BLACK_STYLE ? (${ink(APEX_BLACK_ACCENT, index, fallback)}) : ($APEX_NORMAL_STYLE ? (${ink(APEX_SOLID_ACCENT, solidIndex, solidFallback)}) : $legacyColor))"
            }
        val tint = if (reference in setOf("apexEditorAccent", "apexReferenceIcon")) "$APEX_NATIVE_PALETTE ? $fallback : ($modeColor)" else modeColor
        scene.setApexColorReference(reference, tint)
    }
    for (role in 0..2) {
        scene.setApexColorReference(
            "apexComplicationInk$role",
            "$APEX_NATIVE_PALETTE ? #FFFFFFFF : ($APEX_AMOLED_STYLE ? [CONFIGURATION.$APEX_AMOLED_ACCENT.$role] : $EDITOR_ACCENT)",
        )
    }
    for (role in 0..1) {
        scene.setApexColorReference(
            "apexAmoledDetailInk$role",
            "$APEX_AMOLED_DETAIL_ENABLED ? [CONFIGURATION.$APEX_AMOLED_DETAIL.$role] : [REFERENCE.apexComplicationInk$role]",
        )
    }
    scene.setApexColorReference(
        "apexAmoledDetailAccent",
        "$APEX_AMOLED_DETAIL_ENABLED ? [CONFIGURATION.$APEX_AMOLED_DETAIL.1] : $EDITOR_ACCENT",
    )
}

private fun configureApexAmoledColorSettings(settings: Element, paletteAnchor: Element) {
    val choices = paletteAnchor.all("ColorOption").filter { it.attr("id").toIntOrNull() != null }
    val settingsToRestore =
        listOf(
            Triple(APEX_AMOLED_DETAIL, "watchface_color_two", "61"),
            Triple(APEX_AMOLED_INDEX, "watchface_color_three", "999"),
        )
    for ((id, label, default) in settingsToRestore) {
        val existing = settings.one("ColorConfiguration[@id='$id']")
        if (existing == null) {
            val config = settings.add("ColorConfiguration", "id" to id, "displayName" to label, "defaultValue" to default)
            choices.forEach { config.appendChild(it.copy()) }
        }
        for (flavor in settings.all("Flavors/Flavor")) {
            if (flavor.one("Configuration[@id='$id']") != null) continue
            val preset =
                if (id == APEX_AMOLED_DETAIL && flavor.attr("id") != "profile_standard") {
                    flavor.one("Configuration[@id='$APEX_AMOLED_ACCENT']")?.attr("optionId")
                } else {
                    null
                }
            val choice = choices.firstOrNull { it.attr("id") == preset }?.attr("id") ?: default
            flavor.add("Configuration", "id" to id, "optionId" to choice)
        }
    }
}

internal fun configureApexComplicationInks(face: Element) {
    for (slot in face.all("Scene/ComplicationSlot[not(@slotId='7')]")) {
        val slotId = slot.attr("slotId")
        for (element in slot.all("descendant-or-self::*")) {
            val paint = if (element.tagName == "Transform") (element.parentNode as Element).tagName else element.tagName
            for ((attribute, value) in element.attrs()) {
                val mapped =
                    apexComplicationPaletteInk.replace(value) { match ->
                        val (role, comparison) = match.destructured
                        when {
                            comparison.isNotEmpty() -> "[CONFIGURATION.$APEX_AMOLED_ACCENT.$role]$comparison"
                            usesApexAmoledDetail(slotId, paint, role) -> "[REFERENCE.apexAmoledDetailInk$role]"
                            else -> "[REFERENCE.apexComplicationInk$role]"
                        }
                    }
                // Switch only the fallback whose selected detail color would be hidden by this accent.
                val paintValue =
                    mapped.replace(
                        "$ACCENT_ENABLED ? $EDITOR_ACCENT : [REFERENCE.apexAmoledDetailInk",
                        "($ACCENT_ENABLED && !($APEX_AMOLED_STYLE)) ? $EDITOR_ACCENT : [REFERENCE.apexAmoledDetailInk",
                    )
                if (paintValue != value) element.set(attribute to paintValue)
            }
        }
        if (slotId in setOf("4", "5", "6")) applyApexAmoledMiddleDetail(slot)
    }
}

private fun applyApexAmoledMiddleDetail(slot: Element) {
    val bottom = slot.attr("slotId") == "6"
    for (artwork in slot.all(".//Group[@name='apex-normal-palette']")) {
        val ranged = artwork.need("ancestor::Complication").attr("type") == "RANGED_VALUE"
        for (font in artwork.all(".//Font[@color and .//Parameter]")) {
            if (bottom && ranged) continue
            val title = font.one(".//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]") != null
            val weekday = slot.attr("slotId") == "4" && title
            val condition = if (weekday) "$APEX_AMOLED_DETAIL_ENABLED && !($APEX_WEEKDAY_TITLE)" else APEX_AMOLED_DETAIL_ENABLED
            val role = if (bottom && !title) 0 else 1
            val ink = if (role == 0) "[REFERENCE.apexAmoledDetailInk0]" else "[REFERENCE.apexAmoledDetailAccent]"
            font.setApexPaint("color", condition, ink)
        }
        for (icon in artwork.all(".//PartImage[@tintColor and Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
            icon.setApexPaint("tintColor", APEX_AMOLED_DETAIL_ENABLED, "[REFERENCE.apexAmoledDetailInk1]")
        }
    }
}

internal fun Element.setApexPaint(attribute: String, condition: String, color: String) {
    val transform = one("Transform[@target='$attribute']")
    val prior = transform?.attr("value")?.ifBlank { attr(attribute) } ?: attr(attribute)
    if (prior.startsWith("$condition ? ($color) :")) return
    val fallback = prior.ifBlank { "#FFFFFFFF" }
    (transform ?: add("Transform", "target" to attribute).also { insertBefore(it, firstChild) })
        .set("value" to "$condition ? ($color) : ($fallback)")
}

internal fun clearApexModeOverrides(scene: Element) {
    val guards = listOf("($GLUCOSE_STATUS)", "$APEX_AMOLED_DETAIL_ENABLED && !($APEX_WEEKDAY_TITLE)", APEX_AMOLED_DETAIL_ENABLED)
    for (transform in scene.all("ComplicationSlot//Transform[@target='color' or @target='tintColor']")) {
        val original = transform.attr("value")
        var value = original
        while (true) {
            val guard = guards.firstOrNull { value.startsWith("$it ? (") } ?: break
            // The chosen paint is parenthesized, so the first closing parenthesis at depth zero ends it.
            var depth = 1
            val end =
                (guard.length + 4 until value.length).first { index ->
                    when (value[index]) {
                        '(' -> depth++
                        ')' -> depth--
                    }
                    depth == 0
                }
            value = value.substring(end + " : (".length + 1, value.lastIndex)
        }
        if (value != original) transform.set("value" to value)
    }
}

private fun usesApexAmoledDetail(slot: String, paint: String, role: String): Boolean =
    when (slot) {
        "4", "5" -> role == "1" && paint in setOf("Font", "PartImage")
        "6" -> (role == "0" && paint == "Font") || (role == "1" && paint in setOf("Font", "PartImage", "Stroke"))
        else -> false
    }

internal fun Element.setApexColorReference(name: String, tint: String) {
    val carrier =
        one("PartDraw[@name='$name']") ?: add("PartDraw", "name" to name, "x" to 0, "y" to 0, "width" to 1, "height" to 1, "tintColor" to "#FF000000").also {
            insertBefore(it, firstChild)
            it.add("Transform", "target" to "tintColor")
            it.add("Reference", "name" to name, "source" to "tintColor", "defaultValue" to "#FF000000")
            it.add("Rectangle", "x" to 0, "y" to 0, "width" to 1, "height" to 1).add("Fill", "color" to "#01000000")
        }
    carrier.need("Transform[@target='tintColor']").set("value" to tint)
}

internal fun blendApexColor(color: String, toward: String, amount: Double): String {
    val source = color.takeLast(6).toInt(16)
    val target = toward.takeLast(6).toInt(16)
    val blended =
        listOf(16, 8, 0).fold(0) { rgb, shift ->
            val from = source shr shift and 255
            val to = target shr shift and 255
            rgb or ((from + (to - from) * amount).roundToInt() shl shift)
        }
    return "#FF" + blended.toString(16).padStart(6, '0').uppercase()
}

private fun apexLuminance(color: String): Double {
    val rgb = color.takeLast(6).toInt(16)
    return listOf(16 to .2126, 8 to .7152, 0 to .0722).sumOf { (shift, weight) ->
        val channel = (rgb shr shift and 255) / 255.0
        weight * if (channel <= .04045) channel / 12.92 else ((channel + .055) / 1.055).pow(2.4)
    }
}

private fun apexContrast(first: String, second: String): Double {
    val a = apexLuminance(first)
    val b = apexLuminance(second)
    return (maxOf(a, b) + .05) / (minOf(a, b) + .05)
}

internal fun readableApexInk(ink: String, background: String, minimum: Double): String {
    val black = "#FF000000"
    val white = "#FFFFFFFF"
    val endpoint = if (apexContrast(black, background) > apexContrast(white, background)) black else white
    return (0..100)
        .asSequence()
        .map { blendApexColor(ink, endpoint, it / 100.0) }
        .firstOrNull { apexContrast(it, background) >= minimum } ?: endpoint
}

internal fun apexRenderedColors(): Map<String, List<String>> =
    Files
        .readAllLines(watchfaceRepositoryRoot().resolve("tools/watchface-assets/ultra_analog_rendered_colors.csv"))
        .drop(1)
        .associate { row -> row.substringBefore(',') to row.substringAfter(',').split(',') }

internal fun configureApexMetallicDial(face: Element) {
    val scene = face.need("Scene")
    scene.all(".//PartDraw[starts-with(@name,'apex-metallic-dial-')] | Group[@name='apex-metallic-background']").forEach(Element::remove)
    val metallicDial = scene.add("Group", "name" to "apex-metallic-background", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
    scene.insertBefore(metallicDial, scene.need("Group[@name='fixed-outer-indices']"))
    val baseDial = scene.need(".//PartImage[@name='numeric-dial-background']")
    val backgroundOpacity = baseDial.need("Transform[@target='alpha']")
    backgroundOpacity.set("value" to "$APEX_REFERENCE_COLORS ? 0 : ($APEX_HOUR_NUMBERS ? 255 : 0)")
    val erasedDots = scene.need(".//PartDraw[@name='remove-baked-minute-dots']")
    val dotOpacity =
        erasedDots.one("Transform[@target='alpha']") ?: erasedDots
            .add("Transform", "target" to "alpha")
            .also { erasedDots.insertBefore(it, erasedDots.firstChild) }
    dotOpacity.set("value" to "$APEX_REFERENCE_COLORS ? 0 : 255")
    metallicDial.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    val mode = metallicDial.add("Condition")
    val modeExpression = mode.add("Expressions")
    modeExpression.add("Expression", "name" to "apex_metallic_active").textContent = APEX_METALLIC_STYLE
    val palette = mode.add("Compare", "expression" to "apex_metallic_active").add("Condition")
    val colors = palette.add("Expressions")
    for (option in face.all("UserConfigurations/ColorConfiguration[@id='$APEX_METALLIC_ACCENT']/ColorOption")) {
        val id = option.attr("id")
        val name = "apex_dial_$id"
        val swatch = option.attr("colors").substringBefore(' ')
        colors.add("Expression", "name" to name).textContent = "$METALLIC_SWATCH == $swatch"
        val choice = palette.add("Compare", "expression" to name)
        val number = id.removePrefix(METALLIC_PREFIX)
        if (number.toIntOrNull() != null) {
            val image = choice.add("PartImage", "name" to name, "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            image.add("Image", "resource" to "ultra_analog_metal_bg_${apexMetallicTexture(number)}")
            image.addApexMetallicRotation(id)
            continue
        }
        val part = choice.add("PartDraw", "name" to name, "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        val ellipse = part.add("Ellipse", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        // Keep the entire dark reflection in one paint, including the first frame after ambient.
        ellipse.add("Fill", "color" to "#FF000000").add(
            "SweepGradient",
            "centerX" to 256,
            "centerY" to 256,
            "startAngle" to 0,
            "endAngle" to 360,
            "colors" to sageMetallicLight.joinToString(" ") { light -> blendApexColor("#FF000000", swatch, light) },
            "positions" to sageMetallicPositions.joinToString(" "),
        )
    }
    (palette.parentNode as Element).addUltraMetallicLight(0, 0, 512, 90)
    configureApexReferenceSurfaces(face, scene, palette)
    metallicDial.addBrushedMetal().add(
        "Transform",
        "target" to "alpha",
        "value" to "$APEX_METALLIC_SAGE ? 255 : 0",
    )
}

private fun configureApexReferenceSurfaces(face: Element, scene: Element, palette: Element) {
    val background = scene.need("Group[@name='apex-metallic-background']/Condition")
    val modes = background.need("Expressions")
    modes.add("Expression", "name" to "apex_solid_dial_active").textContent = APEX_NORMAL_STYLE
    modes.add("Expression", "name" to "apex_black_dial_active").textContent = APEX_BLACK_STYLE
    val rendered = apexRenderedColors()
    val solid = background.add("Compare", "expression" to "apex_solid_dial_active").add("Condition")
    val solidColors = solid.add("Expressions")
    for (option in face.all("UserConfigurations/ColorConfiguration[@id='$APEX_SOLID_ACCENT']/ColorOption[starts-with(@id,'ultra_analog_solid_color_')]")) {
        val id = option.attr("id")
        val dial = rendered.getValue(id).first()
        val swatch = option.attr("colors").substringBefore(' ')
        if (dial == swatch) continue
        val name = "apex_solid_dial_$id"
        solidColors.add("Expression", "name" to name).textContent = "[CONFIGURATION.$APEX_SOLID_ACCENT.0] == $swatch"
        solid.add("Compare", "expression" to name).addApexDialFill(dial)
    }
    solidColors.add("Expression", "name" to "apex_solid_bunt_dial").textContent = APEX_SOLID_MULTICOLOR
    solid.add("Compare", "expression" to "apex_solid_bunt_dial").addApexDialFill("#FF252525")
    solid.add("Default").addApexDialFill("[CONFIGURATION.$APEX_SOLID_ACCENT.0]")
    val black = background.add("Compare", "expression" to "apex_black_dial_active").add("Condition")
    val blackColors = black.add("Expressions")
    val blackOptions = face.all("UserConfigurations/ColorConfiguration[@id='$APEX_BLACK_ACCENT']/ColorOption[starts-with(@id,'ultra_analog_solid_black_') or @id='apex_salbei']")
    for (option in blackOptions) {
        val id = option.attr("id")
        val name = "apex_dial_$id"
        val swatch = option.attr("colors").substringBefore(' ')
        blackColors.add("Expression", "name" to name).textContent = "[CONFIGURATION.$APEX_BLACK_ACCENT.0] == $swatch"
        black.add("Compare", "expression" to name).addApexDialFill(rendered[id]?.first() ?: "#FF162520")
    }
    black.add("Default").addApexDialFill("#FF131313")
    val backing = scene.need(".//PartDraw[@name='erase-baked-circles']")
    val host = backing.parentNode as Element
    host.one("Group[@name='apex-reference-circle-textures']")?.remove()
    backing.all("Ellipse/Fill").forEach { fill ->
        val transform = fill.one("Transform[@target='color']") ?: fill.add("Transform", "target" to "color")
        transform.set("value" to "$APEX_NORMAL_STYLE ? $APEX_SOLID_SURFACE : #FF000000")
    }
    val textures = host.add("Group", "name" to "apex-reference-circle-textures", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
    textures.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    val conditions = textures.add("Condition")
    val expressions = conditions.add("Expressions")
    for (entry in palette.all("Compare")) {
        val name = entry.attr("expression")
        val id = name.removePrefix("apex_dial_")
        val selected = palette.need("Expressions/Expression[@name='$name']").textContent
        expressions.add("Expression", "name" to name).textContent = "$APEX_METALLIC_STYLE && $selected"
        val group = conditions.add("Compare", "expression" to name)
        val texture = apexMetallicInsetTexture(id)
        for ((index, ellipse) in backing.all("Ellipse").withIndex()) {
            val suffix = if (index < 2) "_small" else ""
            val bounds = listOf("x", "y", "width", "height").map { attribute -> attribute to ellipse.attr(attribute).toDouble().roundToInt() }
            val image = group.add("PartImage", *bounds.toTypedArray())
            image.add("Image", "resource" to "$texture$suffix")
            image.addApexMetallicRotation(id, inset = true)
        }
    }
}

internal fun Element.addApexMetallicRotation(metallicId: String, inset: Boolean = false) {
    set("pivotX" to "0.5", "pivotY" to "0.5")
    val angle =
        when {
            metallicId == APEX_SAGE_METALLIC_ID -> BRUSHED_METAL_TILT
            inset -> APEX_NATIVE_INSET_TILT
            else -> APEX_NATIVE_DIAL_TILT
        }
    add("Gyro", "angle" to angle)
}

internal fun apexMetallicInsetTexture(id: String): String =
    if (id == APEX_SAGE_METALLIC_ID) {
        "apex_metal_comp_sage"
    } else {
        "ultra_analog_metal_comp_${apexMetallicTexture(id.substringAfterLast('_'))}"
    }

internal fun writeApexSageMetallicInsets(drawable: Path) {
    val tint = Color(APEX_SAGE_METALLIC_SWATCH.takeLast(6).toInt(16))
    val target = apexMetallicInsetTexture(APEX_SAGE_METALLIC_ID)
    for (suffix in listOf("", "_small")) {
        val source = ImageIO.read(drawable.resolve("ultra_analog_metal_comp_13$suffix.png").toFile())
        val result = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val pixel = source.getRGB(x, y)
                val green = ((pixel and 0xFF) + APEX_SAGE_INSET_FLOOR).coerceAtMost(255)
                val light = green.toDouble() / tint.green
                val red = (tint.red * light).roundToInt()
                val blue = (tint.blue * light).roundToInt()
                result.setRGB(x, y, (pixel and 0xFF000000.toInt()) or (red shl 16) or (green shl 8) or blue)
            }
        }
        ImageIO.write(result, "png", drawable.resolve("$target$suffix.png").toFile())
    }
}

private fun Element.addApexDialFill(color: String) {
    add("PartDraw", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        .add("Ellipse", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        .add("Fill", "color" to color)
}
