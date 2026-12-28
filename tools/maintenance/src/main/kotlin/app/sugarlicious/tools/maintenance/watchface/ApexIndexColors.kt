package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.nio.file.Files
import kotlin.math.roundToInt

internal const val APEX_OUTER_BRIGHTNESS = "outerIndexBrightness"
private const val OUTER_RING = "[CONFIGURATION.outerIndexRing]"
private const val OUTER_PLAIN = "$OUTER_RING == \"fixed\""
private const val OUTER_COLORED = "$OUTER_RING == \"colored\""
internal const val OUTER_VISIBLE = "($OUTER_PLAIN || $OUTER_COLORED)"
private const val HOURS = "[CONFIGURATION.indexStyle]"
private const val HOUR_NUMBERS_PLAIN = "$HOURS == \"0\""
private const val HOUR_LINES_PLAIN = "$HOURS == \"1\""
internal const val APEX_HOUR_NUMBERS = "($HOUR_NUMBERS_PLAIN || $HOURS == \"numbers_colored\")"
internal const val APEX_HOUR_LINES = "($HOUR_LINES_PLAIN || $HOURS == \"lines_colored\")"
private const val HOUR_COLORED = "($HOURS == \"numbers_colored\" || $HOURS == \"lines_colored\")"

private const val AMBIENT_DIAL = "[REFERENCE.apexAmbientDial] == #FFFFFFFF"
private const val AMBIENT_PROGRESS = "[REFERENCE.apexAmbientProgress]"
private const val NEUTRAL_INDEX = "#FF8A8D94"

// The Samsung masks cover x/y 60..419 on a 480 px dial. The WFF canvas is 512 units wide.
internal const val APEX_PATTERN_RADIUS = 192.0
internal val apexPatternRadii = listOf(37.4, 65.4, 94.55, 120.0, 150.6, 178.6)
private const val WHITE_INDEX = "#FFFFFFFF"

// The palette contains the source ARGB values, including the independent opacities of the two outer scales.
internal data class ApexDialColors(
    val even: String,
    val odd: String,
    val minuteDot: String,
    val outerHour: String,
    val outerMinor: String,
    val base: String,
    val web: String,
    val hand: String,
    val inset: String,
    val seconds: String,
    val handTwo: String,
    val insetTwo: String,
    val secondsTwo: String,
    val edgeBase: String,
    val edgeActive: String,
    val circleBase: String,
    val circleIcon: String,
    val circleValue: String,
    val secondTrail: String,
)

internal fun apexDialColors(): Map<String, ApexDialColors> =
    Files
        .readAllLines(watchfaceRepositoryRoot().resolve("tools/watchface-assets/ultra_analog_dial_colors.csv"))
        .drop(1)
        .associate { row ->
            val fields = row.split(',')
            require(fields.size == 20 && fields.drop(1).all { it.matches(Regex("#[0-9A-F]{8}")) }) { row }
            fields[0] to
                ApexDialColors(
                    fields[1],
                    fields[2],
                    fields[3],
                    fields[4],
                    fields[5],
                    fields[6],
                    fields[7],
                    fields[8],
                    fields[9],
                    fields[10],
                    fields[11],
                    fields[12],
                    fields[13],
                    fields[14],
                    fields[15],
                    fields[16],
                    fields[17],
                    fields[18],
                    fields[19],
                )
        }

private fun configureApexDialPaint(scene: Element) {
    val palettes = apexModePalettes()
    val colors = apexDialColors()
    val black = (1..24).map { colors.getValue("ultra_analog_solid_black_%02d".format(it)) }
    val sage =
        ApexDialColors(
            "#FFE1ECE9",
            "#FFE1ECE9",
            "#80CCE4DF",
            "#FFCCE4DF",
            "#9ACCE4DF",
            "#1AE1ECE9",
            "#1AE1ECE9",
            "#FFE1ECE9",
            "#FF78A597",
            "#FFCCE4DF",
            "#FFE1ECE9",
            "#FF78A597",
            "#FFCCE4DF",
            "#FF729789",
            "#FFE1ECE9",
            "#FF456557",
            "#FFE1ECE9",
            "#FFFAFAFA",
            "#5ACCE4DF",
        )
    val bunt = colors.getValue(APEX_DEFAULT_METALLIC).copy(circleBase = "#FF191919")
    val selections =
        palettes.mapValues { (config, options) ->
            options.associateWith { option ->
                val active =
                    when (option.id) {
                        "apex_salbei" -> sage
                        APEX_SOLID_BUNT_ID -> bunt
                        else -> colors.getValue(option.id)
                    }
                // Ultra Analog switches to the corresponding black palette in ambient mode.
                val ambient =
                    when {
                        config == APEX_BLACK_ACCENT || option.id == "apex_salbei" -> active
                        option.id == APEX_SOLID_BUNT_ID -> black.last()
                        config == APEX_METALLIC_ACCENT -> black[(option.id.takeLast(2).toInt() - 1).coerceAtMost(11)]
                        else -> black[(option.id.takeLast(2).toInt() - 1) % 12]
                    }
                active to ambient
            }
        }

    scene.setApexColorReference("apexAmbientDial", "#FF000000")
    val marker = scene.need("PartDraw[@name='apexAmbientDial']")
    if (marker.one("Variant") == null) marker.add("Variant", "mode" to "AMBIENT", "target" to "tintColor", "value" to WHITE_INDEX)
    scene.one("PartDraw[@name='apexAmbientProgress']")?.remove()
    val progress = scene.add("PartDraw", "name" to "apexAmbientProgress", "x" to 0, "y" to 0, "width" to 1, "height" to 1, "alpha" to 0)
    scene.insertBefore(progress, marker)
    progress.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 255)
    progress.add("Reference", "name" to "apexAmbientProgress", "source" to "alpha", "defaultValue" to 0)
    progress.add("Rectangle", "x" to 0, "y" to 0, "width" to 1, "height" to 1).add("Fill", "color" to "#00000000")

    fun paint(name: String, custom: String, role: (ApexDialColors) -> String) {
        fun lookup(config: String, ambient: Boolean, transition: Boolean = false): String {
            val groups =
                selections.getValue(config).entries.groupBy { (_, colors) ->
                    when {
                        transition -> ambientInk(role(colors.first), role(colors.second))
                        ambient -> role(colors.second)
                        else -> role(colors.first)
                    }
                }
            return groups.entries.toList().dropLast(1).foldRight(groups.keys.last()) { (ink, options), fallback ->
                val selected = options.joinToString(" || ") { it.key.selectedBy(config) }
                "($selected) ? $ink : ($fallback)"
            }
        }

        fun mode(config: String): String {
            val active = lookup(config, false)
            if (config == APEX_BLACK_ACCENT) return active
            val ambient = lookup(config, true)
            if (ambient == active) return active
            val blend = lookup(config, false, transition = true)
            return "$AMBIENT_DIAL ? ($ambient) : ($AMBIENT_PROGRESS == 0 ? ($active) : ($blend))"
        }
        val value =
            "$APEX_BLACK_STYLE ? (${mode(APEX_BLACK_ACCENT)}) : " +
                "($APEX_NORMAL_STYLE ? (${mode(APEX_SOLID_ACCENT)}) : ($APEX_METALLIC_STYLE ? (${mode(APEX_METALLIC_ACCENT)}) : ($custom)))"
        scene.setApexColorReference(name, value)
    }

    val hours = "[CONFIGURATION.$APEX_AMOLED_INDEX.0]"
    val index = "[CONFIGURATION.$APEX_AMOLED_INDEX.1]"
    paint("apexEvenHour", hours, ApexDialColors::even)
    paint("apexOddHour", index, ApexDialColors::odd)
    paint("apexMinuteDot", "#FF61646A", ApexDialColors::minuteDot)
    paint("apexOuterHour", "#FF61646A", ApexDialColors::outerHour)
    paint("apexOuterMinor", "#FF61646A", ApexDialColors::outerMinor)
    paint("apexDialBase", "#00000000", ApexDialColors::base)
    paint("apexDialWeb", "#28FFFFFF", ApexDialColors::web)
    paint("apexEditorHandAccent", hours, ApexDialColors::hand)
    paint("apexHandInset", index, ApexDialColors::inset)
    paint("apexHandSetTwoFill", index, ApexDialColors::insetTwo)
    paint("apexHandSetTwoInk", hours, ApexDialColors::handTwo)
    paint("apexReferenceSeconds", "[REFERENCE.apexComplicationInk1]", ApexDialColors::seconds)
    paint("apexHandSetTwoSeconds", "[REFERENCE.apexComplicationInk1]", ApexDialColors::secondsTwo)
    paint("apexOuterReferenceInk", EDITOR_ACCENT, ApexDialColors::edgeActive)
    paint("apexOuterTrackInk", "[REFERENCE.apexComplicationInk1]", ApexDialColors::edgeBase)
    paint("apexInnerReferenceIcon", "[REFERENCE.apexAmoledDetailInk1]", ApexDialColors::circleIcon)
    paint("apexInnerReferenceValue", "[REFERENCE.apexAmoledDetailInk0]", ApexDialColors::circleValue)
    paint("apexCircleBase", "#FF000000", ApexDialColors::circleBase)
    paint("apexSecondTrail", "#00000000", ApexDialColors::secondTrail)
}

private fun ambientInk(active: String, ambient: String): String {
    if (active == ambient) return active
    val channels =
        (1..7 step 2).joinToString(", ") { index ->
            val start = active.substring(index, index + 2).toInt(16)
            val end = ambient.substring(index, index + 2).toInt(16)
            if (start == end) "$start" else "round($start + ($end - $start) * $AMBIENT_PROGRESS / 255.0)"
        }
    return "colorArgb($channels)"
}

internal fun configureApexIndexColors(face: Element) {
    val settings = face.need("UserConfigurations")
    val removed = setOf("indexColorAreas", "individualComplicationColors")
    settings.all("*[@id] | Flavors/Flavor/Configuration[@id]").filter { it.attr("id") in removed }.forEach(Element::remove)

    val outerSettings = settings.need("ListConfiguration[@id='outerIndexRing']")
    outerSettings.one("ListOption[@id='compass']")?.remove()
    val fixed = outerSettings.need("ListOption[@id='fixed']").set("displayName" to "outer_index_ring_static", "screenReaderText" to "outer_index_ring_static")
    val colored = outerSettings.one("ListOption[@id='colored']") ?: outerSettings.add("ListOption", "id" to "colored", "displayName" to "outer_index_ring_colored")
    outerSettings.insertBefore(colored, fixed.nextSibling)
    val brightness =
        settings.one("ListConfiguration[@id='$APEX_OUTER_BRIGHTNESS']") ?: settings.add(
            "ListConfiguration",
            "id" to APEX_OUTER_BRIGHTNESS,
            "displayName" to "outer_index_brightness",
            "defaultValue" to "100",
        )
    val levels = 0..100 step 10
    for (level in levels) {
        if (brightness.one("ListOption[@id='$level']") == null) {
            brightness.add("ListOption", "id" to level, "displayName" to "outer_index_brightness_$level")
        }
    }
    val opacity =
        levels.toList().dropLast(1).foldRight("255") { level, rest ->
            "[CONFIGURATION.$APEX_OUTER_BRIGHTNESS] == \"$level\" ? ${((255 * level / 100.0).roundToInt())} : ($rest)"
        }
    val hours = settings.need("ListConfiguration[@id='indexStyle']")
    hours.set("defaultValue" to "numbers_colored")
    settings.all("Flavors/Flavor/Configuration[@id='indexStyle' and @optionId='0']").forEach {
        it.set("optionId" to "numbers_colored")
    }
    for ((id, label) in listOf("0" to "index_numeric", "numbers_colored" to "index_numeric_colored", "1" to "index_lines", "lines_colored" to "index_lines_colored")) {
        val option = hours.one("ListOption[@id='$id']") ?: hours.add("ListOption", "id" to id)
        option.set("displayName" to label, "screenReaderText" to label)
        hours.appendChild(option)
    }

    val scene = face.need("Scene")
    scene.one("Group[@name='compass-indices']")?.remove()

    fun update(value: String): String {
        var result = value.replace("$OUTER_PLAIN || $OUTER_RING == \"compass\"", "$OUTER_PLAIN || $OUTER_COLORED")
        if (APEX_HOUR_NUMBERS !in result) result = result.replace(HOUR_NUMBERS_PLAIN, APEX_HOUR_NUMBERS)
        if (APEX_HOUR_LINES !in result) result = result.replace(HOUR_LINES_PLAIN, APEX_HOUR_LINES)
        return result
    }
    scene.rewriteAttributes(::update)
    scene.all(".//Expression").forEach { it.textContent = update(it.textContent) }

    configureApexDialPaint(scene)
    configureApexHandColors(scene)
    scene.insertBefore(scene.need("PartDraw[@name='apexAmbientDial']"), scene.firstChild)
    scene.insertBefore(scene.need("PartDraw[@name='apexAmbientProgress']"), scene.firstChild)
    val decoration = scene.need("Group[@name='inset-dial-decoration']/Group[@name='dial-decoration']")
    val numeric = decoration.need("PartImage[@name='numeric-dial']")
    val odd =
        decoration.one("PartImage[@name='numeric-dial-odd']") ?: numeric.copy().also {
            it.set("name" to "numeric-dial-odd")
            decoration.insertBefore(it, numeric)
        }
    odd.need("Image").set("resource" to "ultra_analog_index_duo_num_01")
    numeric.need("Image").set("resource" to "ultra_analog_index_duo_num_02")
    val useHourInk = "($APEX_REFERENCE_COLORS || $HOUR_COLORED)"
    numeric.setIndexTint(WHITE_INDEX, "$useHourInk ? [REFERENCE.apexEvenHour] : $WHITE_INDEX")
    odd.setIndexTint(WHITE_INDEX, "$useHourInk ? [REFERENCE.apexOddHour] : $WHITE_INDEX")
    decoration.need("Group[@name='hour-lines']").setIndexTint(WHITE_INDEX, "$useHourInk ? [REFERENCE.apexEvenHour] : $WHITE_INDEX")

    val dots = decoration.need("Group[@name='minute-dots']")
    dots.setIndexTint(WHITE_INDEX, "[REFERENCE.apexMinuteDot]")
    dots.setIndexAlpha("255")
    val numericDots =
        dots.one("PartImage[@name='inner-minute-markers']")
            ?: dots.add("PartImage", "name" to "inner-minute-markers", "x" to 0, "y" to 0, "width" to 512, "height" to 512).also {
                it.add("Image", "resource" to "ultra_analog_index_num_dot")
            }
    numericDots.setIndexAlpha("$APEX_HOUR_NUMBERS ? 255 : 0")
    // The line style has room for 48 dots. The original bitmap leaves gaps for the digits.
    dots.all("PartDraw").forEach { it.setIndexAlpha("$APEX_HOUR_LINES ? 255 : 0") }

    val outer = scene.need("Group[@name='fixed-outer-indices']")
    outer.removeAttribute("tintColor")
    outer.one("Transform[@target='tintColor']")?.remove()
    outer.setIndexAlpha("!($APEX_AMOLED_STYLE && $AMBIENT_DIAL) && $OUTER_VISIBLE ? ($opacity) : 0")
    val hour = outer.need("PartImage[@name='outer-hour-markers']")
    val minor = outer.need("PartImage[Image/@resource='original_outer_indices']")
    for ((image, ink) in listOf(hour to "apexOuterHour", minor to "apexOuterMinor")) {
        image.setIndexTint(NEUTRAL_INDEX, "($APEX_REFERENCE_COLORS || $OUTER_COLORED) ? [REFERENCE.$ink] : $NEUTRAL_INDEX")
    }
    hour.setIndexAlpha("255")
    minor.setIndexAlpha("255")

    val backdrop = scene.need("Group[@name='inset-dial-background']")
    // The full-size pattern is independent of the optional outer index ring.
    backdrop.all("Transform[@target='scaleX' or @target='scaleY']").forEach(Element::remove)
    val background = backdrop.need("Group[@name='dial-background']")
    configureApexBackgroundPatterns(background)
    configureApexSecondTrail(backdrop)
    // Keep the AMOLED always-on display sparse. The three Ultra Analog modes use their own ambient palette.
    for (layer in listOf(outer, decoration, background)) layer.one("Variant[@target='alpha']")?.remove()
    for (layer in listOf(decoration, background)) layer.setIndexAlpha("$APEX_AMOLED_STYLE && $AMBIENT_DIAL ? 0 : 255")
}

private fun configureApexSecondTrail(backdrop: Element) {
    backdrop.one("PartImage[@name='second-trail']")?.remove()
    val trail = backdrop.add("PartImage", "name" to "second-trail", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
    // The mask fades from 9 to 12 o'clock. Its bright edge follows the sweeping hand.
    trail.set("pivotX" to 0.5, "pivotY" to 0.5)
    trail.setIndexTint(WHITE_INDEX, "[REFERENCE.apexSecondTrail]")
    trail.setIndexAlpha("$APEX_SOLID_STYLE && [CONFIGURATION.secondStyle] != \"2\" ? 255 : 0")
    trail.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0, "duration" to 0.5)
    trail.add("Transform", "target" to "angle", "value" to "[SECOND_MILLISECOND] * 6")
    trail.add("Image", "resource" to "ultra_analog_sec_vi")
}

private fun configureApexBackgroundPatterns(background: Element) {
    val web = background.need("Group[@name='background-web']")
    val circles = background.need("Group[@name='background-target']")
    val base =
        background.one("Group[@name='background-base']") ?: web.copy().also {
            it.set("name" to "background-base")
            background.insertBefore(it, web)
        }
    val pattern = "[CONFIGURATION.backgroundPattern]"
    for ((layer, condition) in listOf(base to "$pattern != \"0\"", web to "$pattern == \"1\"", circles to "$pattern == \"2\"")) {
        val ink = if (layer == base) "apexDialBase" else "apexDialWeb"
        layer.removeAttribute("scaleX")
        layer.removeAttribute("scaleY")
        layer.set("alpha" to 255)
        layer.setIndexTint(WHITE_INDEX, "[REFERENCE.$ink]")
        layer.setIndexAlpha("$condition ? 255 : 0")
    }
    for ((layer, resource) in listOf(base to "ultra_analog_index_bg_02", web to "ultra_analog_index_bg_01")) {
        layer.all("PartDraw").forEach(Element::remove)
        val image = layer.one("PartImage") ?: layer.add("PartImage", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        val source = image.one("Image") ?: image.add("Image")
        source.set("resource" to resource)
    }
    // The original web includes the rings. The circles option draws only those six lines over the same base.
    val rings = circles.need("PartDraw")
    rings.all("Ellipse").forEach(Element::remove)
    for (radiusPx in apexPatternRadii) {
        val radius = radiusPx * 512 / 480
        rings
            .add("Ellipse", "x" to 256 - radius, "y" to 256 - radius, "width" to 2 * radius, "height" to 2 * radius)
            .add("Stroke", "color" to WHITE_INDEX, "thickness" to 1.5 * 512 / 480)
    }
}

private fun Element.setIndexAlpha(expression: String) {
    val transform = one("Transform[@target='alpha']") ?: add("Transform", "target" to "alpha").also { insertBefore(it, firstChild) }
    transform.set("value" to expression)
}

private fun Element.setIndexTint(base: String, expression: String) {
    set("tintColor" to base)
    val transform = one("Transform[@target='tintColor']") ?: add("Transform", "target" to "tintColor").also { insertBefore(it, firstChild) }
    transform.set("value" to expression)
}
