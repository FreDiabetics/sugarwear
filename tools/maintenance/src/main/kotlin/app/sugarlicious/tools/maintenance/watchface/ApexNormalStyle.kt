package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal const val APEX_COLOR_STYLE = "complicationColorStyle"
internal const val APEX_NORMAL_STYLE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"normal\""
internal const val APEX_BLACK_STYLE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"black\""
internal const val APEX_SOLID_STYLE = "($APEX_NORMAL_STYLE || $APEX_BLACK_STYLE)"
internal const val APEX_PALETTE_EXPRESSION = "apex_normal_palette"
internal const val APEX_CUSTOM_ARTWORK = "apex-user-palette"
private const val NORMAL_ARTWORK = "apex-normal-palette"
private const val APEX_GLUCOSE_PROVIDER = "app.sugarwear/app.sugarlicious.complications.ApexGlucoseRangeComplication"
private const val EXISTING_GLUCOSE_PROVIDER = "app.sugarwear/app.sugarlicious.complications.GlucoseTrendRangedValueComplication"
private const val TITLE = "[COMPLICATION.TITLE]"
private const val TEXT = "[COMPLICATION.TEXT]"
private const val MIN = "[COMPLICATION.RANGED_VALUE_MIN]"
private const val MAX = "[COMPLICATION.RANGED_VALUE_MAX]"
private const val GLUCOSE_STATUS = "subText($TITLE, 0, 11) == \"ApexGlucose\""
internal const val APEX_GLUCOSE_RANGE = "($GLUCOSE_STATUS || ($MIN == 40 && $MAX >= 200))"
internal const val GREEN = "#FF14DC6F"
private const val BLUE = "#FF42B9E1"
internal const val ORANGE = "#FFFD861D"
internal const val YELLOW = "#FFFEBA18"
internal const val RED = "#FFFF4137"
internal const val PINK = "#FFFF3174"
private const val WHITE = "#FFFAFAFA"
private const val UNAVAILABLE_COLOR = "#FF9E9E9E"
internal const val APEX_METALLIC_LIGHT_SURFACE = "$APEX_METALLIC_STYLE && [CONFIGURATION.$APEX_METALLIC_ACCENT.0] == #FFE3E3E3"
internal const val APEX_LIGHT_MIDDLE_PROGRESS = "$APEX_NORMAL_STYLE || ($APEX_METALLIC_LIGHT_SURFACE)"
internal const val APEX_BUILT_IN_PALETTE = "!($APEX_METALLIC_STYLE)"
internal const val APEX_METALLIC_SAGE = "$APEX_METALLIC_STYLE && [CONFIGURATION.$APEX_METALLIC_ACCENT.0] == #FF729789"
internal const val APEX_MIDDLE_WHITE_TEXT = "$APEX_NORMAL_STYLE || ($APEX_METALLIC_LIGHT_SURFACE)"
internal const val EDITOR_ACCENT = "[REFERENCE.apexEditorAccent]"
internal const val ACCENT_ENABLED = "$EDITOR_ACCENT != #FF000000"
internal const val APEX_OUTLINE_THICKNESS = 3
internal const val APEX_OUTLINE_ALPHA = 90

// An arc is measured at its stroke center. Its outside edge reaches the backing diameter.
internal const val APEX_OUTLINE_DIAMETER_INSET = APEX_OUTLINE_THICKNESS
internal const val APEX_OUTLINE_TINT = "$APEX_NORMAL_STYLE ? $GRAPH_OUTLINE : ($ACCENT_ENABLED ? $EDITOR_ACCENT : #FFFFFFFF)"
private val accentableColor = Regex("#[0-9A-Fa-f]{8}\\b|\\[(?:CONFIGURATION\\.material(?:Accent|SubTheme)\\.[0-9]+|REFERENCE\\.apex(?:ComplicationInk[012]|AmoledDetailInk[01])|COMPLICATION\\.RANGED_VALUE_COLORS)\\]")
private val neutralColor = Regex("#[0-9a-f]{2}([0-9a-f]{2})\\1\\1", RegexOption.IGNORE_CASE)

internal fun configureApexNormalStyle(face: Element) {
    val settings = face.need("UserConfigurations")
    val scene = face.need("Scene")
    val policies =
        listOf(scene.need("ComplicationSlot[@slotId='6']/DefaultProviderPolicy")) +
            settings.all("Flavors/Flavor/ComplicationSlot[@slotId='6']/DefaultProviderPolicy[@primaryProvider='$EXISTING_GLUCOSE_PROVIDER']")
    for (policy in policies) {
        policy.set(
            "primaryProvider" to APEX_GLUCOSE_PROVIDER,
            "secondaryProvider" to EXISTING_GLUCOSE_PROVIDER,
            "secondaryProviderType" to "RANGED_VALUE",
        )
    }
    configureInactiveApexScales(scene)
    val previousChoice = settings.one("ListConfiguration[@id='$APEX_COLOR_STYLE']")
    val choice = previousChoice ?: settings.add("ListConfiguration", "id" to APEX_COLOR_STYLE, "displayName" to "apex_complication_color_style", "defaultValue" to "custom")
    if (previousChoice == null) {
        choice.add("ListOption", "id" to "custom", "displayName" to "apex_complication_color_custom")
        choice.add("ListOption", "id" to "normal", "displayName" to "apex_complication_color_normal")
    }
    if (choice.one("ListOption[@id='metallic']") == null) {
        choice.add("ListOption", "id" to "metallic", "displayName" to "apex_complication_color_metallic")
    }
    val black = choice.one("ListOption[@id='black']") ?: choice.add("ListOption", "id" to "black", "displayName" to "apex_complication_color_black")
    val amoled = choice.need("ListOption[@id='custom']")
    choice.insertBefore(black, choice.firstChild)
    choice.appendChild(amoled)
    settings.insertBefore(choice, settings.one("ColorConfiguration"))
    if (scene.one(".//Expression[@name='$APEX_PALETTE_EXPRESSION']") == null) {
        applyApexPalettes(face, hideStatusTitles = true)
        configureApexDialColors(scene)
        expandApexInnerArtworkBounds(scene)
    }
    configureApexBackgroundPatterns(scene)
    allowApexMiddleOutlinesToFit(scene)
    configureApexWeatherIcons(scene)
    configureApexSlotText(scene)
    configureApexEditorAccent(face)
}

private fun allowApexMiddleOutlinesToFit(scene: Element) {
    val clearance = 9
    for (slot in scene.all("ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']")) {
        val artwork = slot.need("Complication[@type='SHORT_TEXT']//Group[@name='complication-origin']")
        val width = artwork.attr("width").toInt()
        val height = artwork.attr("height").toInt()
        val diameter = maxOf(width, height) + 2 * clearance
        // The inset layouts scale the artwork around the dial center inside the unscaled clip.
        slot.need("BoundingOval").set(
            "x" to artwork.attr("x").toInt() - slot.attr("x").toInt() - (diameter - width) / 2,
            "y" to artwork.attr("y").toInt() - slot.attr("y").toInt() - (diameter - height) / 2,
            "width" to diameter,
            "height" to diameter,
        )
    }
}

private fun expandApexInnerArtworkBounds(scene: Element) {
    val margin = 12
    for (slot in scene.all("ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']")) {
        val oval = slot.need("BoundingOval")
        val x = slot.attr("x").toInt() - margin
        val y = slot.attr("y").toInt() - margin
        oval.set("x" to margin, "y" to margin)
        slot.set("x" to x, "y" to y, "width" to oval.attr("width").toInt() + 2 * margin, "height" to oval.attr("height").toInt() + 2 * margin)
        slot.all("Complication/Group[@name='inset-complication']").forEach { it.set("x" to -x, "y" to -y) }
    }
}

private fun configureInactiveApexScales(scene: Element) {
    val scales =
        mapOf(
            "outer-upper_left-available-track" to YELLOW,
            "outer-upper_left-delta-scale" to YELLOW,
            "outer-lower_right-available-track" to RED,
            "outer-lower_right-age-scale" to RED,
        )
    for ((name, color) in scales) {
        for (stroke in scene.all("Group/Group[@name='$name']//Stroke")) {
            val transform = stroke.one("Transform[@target='color']") ?: stroke.add("Transform", "target" to "color")
            stroke.set("color" to color)
            transform.set("value" to "$APEX_NATIVE_PALETTE ? #FFFFFFFF : ($ACCENT_ENABLED ? $EDITOR_ACCENT : $color)")
        }
    }
}

internal fun rebuildApexCustomProgress(face: Element, rebuild: () -> Unit) {
    clearApexReferenceModePaint(face.need("Scene"))
    for (mode in face.all("Scene/ComplicationSlot//Condition[Expressions/Expression[@name='$APEX_PALETTE_EXPRESSION']]")) {
        val artwork = mode.parentNode as Element
        for (child in mode.need("Default/Group[@name='$APEX_CUSTOM_ARTWORK']").children()) artwork.insertBefore(child, mode)
        mode.remove()
    }
    rebuild()
    applyApexPalettes(face, hideStatusTitles = false)
    val scene = face.need("Scene")
    configureApexWeatherIcons(scene)
    configureApexSlotText(scene)
    configureApexEditorAccent(face)
    configureApexIndexColors(face)
    configureApexReferenceModePaint(scene)
}

private fun configureApexEditorAccent(face: Element) {
    configureApexModeColors(face)
    val scene = face.need("Scene")
    scene.all(".//Compare[@expression='apex_provider_palette']").forEach(Element::remove)
    scene.all(".//Transform[@target='color' or @target='tintColor']").forEach(Element::removeLegacyMetallicOverride)
    scene.all(".//Expression[@name='$APEX_PALETTE_EXPRESSION']").forEach { it.textContent = APEX_BUILT_IN_PALETTE }
    val accentNodes = face.all("Scene//PartText//Font[@color] | Scene//PartImage[@tintColor and not(ancestor::ComplicationSlot[@slotId='7'])]")
    accentNodes.forEach { it.applyEditorAccent(if (it.tagName == "Font") "color" else "tintColor") }
    val referenceIcons =
        scene.all("ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']//PartImage[@tintColor] | .//PartImage[@tintColor='$EDITOR_ACCENT']")
    referenceIcons.forEach(Element::applyReferenceIconTint)
    val progressPaint =
        face.all("Scene//Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']//*[self::Stroke or self::Fill][@color and not(ancestor::PartDraw[contains(@name,'-local-gradient')]) and not(SweepGradient)]")
    progressPaint.forEach { it.applyEditorAccent("color", wholePaint = true) }
    configureApexCenterProgressContrast(scene)
    configureApexMiddleTextContrast(scene)
    for (paint in scene.all("ComplicationSlot//PartDraw[@name='value-indicator' or @name='cgm-value-indicator']//Transform[@target='color' and @value='#FF000000']")) {
        paint.set("value" to "$APEX_NORMAL_STYLE ? $APEX_REFERENCE_ICON : #FF000000")
    }
    val emptyTracks = face.all("Scene//Group[contains(@name,'-available-track') or contains(@name,'-delta-scale') or contains(@name,'-age-scale')]//Stroke[@color]")
    emptyTracks.forEach { it.applyEditorAccent("color", wholePaint = true) }
    face.one("Scene//Group[@name='battery-graph']")?.all(".//Stroke[@color and not(SweepGradient)]")?.forEach {
        it.applyEditorAccent("color", wholePaint = true)
    }
    for (variant in face.all("Scene//Group[starts-with(@name,'seconds-color-') or starts-with(@name,'orbit-custom-seconds-')]")) {
        val color =
            when (variant.attr("name").substringAfterLast('-')) {
                "0" -> "#FFFFFFFF"
                "1" -> "$APEX_NATIVE_PALETTE ? #FFFFFFFF : ($APEX_REFERENCE_COLORS ? $APEX_REFERENCE_SECONDS : ($ACCENT_ENABLED ? $EDITOR_ACCENT : $RED))"
                else -> "$APEX_REFERENCE_DIAL ? #FFFF4040 : ($APEX_REFERENCE_COLORS ? $APEX_REFERENCE_SECONDS : #FFFF4040)"
            }
        variant.one("Transform[@target='tintColor']")?.set("value" to color)
    }
    face.one("Scene//PartDraw[@name='apex-pattern-accent-fill']")?.remove()
    configureApexMetallicDial(face)
    alignApexMiddleOutlines(face)
    val accentIcon = "apex_use_accent_for_icon"
    val weatherIcons = face.all("Scene//Compare[@expression='apex_weather_provider_icon']/PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
    for (icon in weatherIcons) {
        val parent = icon.parentNode as Element
        val selection = parent.add("Condition")
        parent.insertBefore(selection, icon)
        selection.add("Expressions").add("Expression", "name" to accentIcon).textContent = ACCENT_ENABLED
        val tinted = icon.copy().set("tintColor" to EDITOR_ACCENT).apply { applyReferenceIconTint() }
        selection.add("Compare", "expression" to accentIcon).appendChild(tinted)
        selection.add("Default").appendChild(icon)
    }
    configureApexSageProgressTracks(scene)
    configureApexProviderPalette(scene)
    configureApexComplicationInks(face)
}

private fun Element.applyReferenceIconTint() {
    val tint = one("Transform[@target='tintColor']")
    val existing = tint?.attr("value") ?: attr("tintColor")
    if (APEX_REFERENCE_ICON in existing) return
    val referenceTint = "$APEX_REFERENCE_COLORS && $APEX_REFERENCE_ICON != #FF000000 ? $APEX_REFERENCE_ICON : ($existing)"
    (tint ?: add("Transform", "target" to "tintColor").also { insertBefore(it, firstChild) }).set("value" to referenceTint)
}

private fun alignApexMiddleOutlines(face: Element) {
    val backings = face.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
    for ((slotId, backing) in listOf("4", "5", "6").zip(backings)) {
        val diameter = backing.attr("width").toDouble()
        val backingX = backing.attr("x").toDouble() + diameter / 2
        val backingY = backing.attr("y").toDouble() + diameter / 2
        for (arc in face.all("Scene/ComplicationSlot[@slotId='$slotId']//PartDraw[@name='apex-inner-outline']/Arc")) {
            val origin = arc.need("ancestor::Group[@name='complication-origin']")
            arc.set(
                "centerX" to backingX - origin.attr("x").toDouble(),
                "centerY" to backingY - origin.attr("y").toDouble(),
                "width" to diameter - APEX_OUTLINE_DIAMETER_INSET,
                "height" to diameter - APEX_OUTLINE_DIAMETER_INSET,
            )
            val stroke = arc.need("Stroke").set("thickness" to APEX_OUTLINE_THICKNESS)
            stroke.need("Transform[@target='color']").set("value" to APEX_OUTLINE_TINT)
        }
    }
}

private fun Element.applyEditorAccent(attribute: String, wholePaint: Boolean = false) {
    val transform = one("Transform[@target='$attribute']")
    val prior = transform?.attr("value") ?: attr(attribute)
    if (ACCENT_ENABLED in prior || APEX_REFERENCE_ICON in prior || APEX_MIDDLE_WHITE_TEXT in prior || APEX_METALLIC_LIGHT_SURFACE in prior) return
    val value =
        if (wholePaint) {
            if (accentableColor.findAll(prior).none { !neutralColor.matches(it.value) }) return
            "$ACCENT_ENABLED ? $EDITOR_ACCENT : ($prior)"
        } else {
            accentableColor.replace(prior) { match ->
                val color = match.value
                if (neutralColor.matches(color)) color else "($ACCENT_ENABLED ? $EDITOR_ACCENT : $color)"
            }
        }
    if (value == prior) return
    val tint = transform ?: add("Transform", "target" to attribute).also { insertBefore(it, firstChild) }
    tint.set("value" to value)
}

private fun applyApexPalettes(face: Element, hideStatusTitles: Boolean) {
    for (slot in face.all("Scene/ComplicationSlot[@isCustomizable='TRUE']")) {
        for (content in slot.all("Complication")) {
            val type = content.attr("type")
            if (type !in setOf("RANGED_VALUE", "SHORT_TEXT", "GOAL_PROGRESS")) continue
            if (hideStatusTitles && type == "RANGED_VALUE") hideGlucoseStatusTitle(content)
            val artwork = content.complicationArtwork()
            artwork.one("PartDraw[@name='apex-inner-outline']")?.remove()
            val children = artwork.children().filterNot { it.tagName == "Variant" || it.tagName == "Transform" }
            val choice = artwork.add("Condition")
            choice.add("Expressions").add("Expression", "name" to APEX_PALETTE_EXPRESSION).textContent = APEX_BUILT_IN_PALETTE
            val normal = paletteGroup(choice.add("Compare", "expression" to APEX_PALETTE_EXPRESSION), artwork, NORMAL_ARTWORK)
            val custom = paletteGroup(choice.add("Default"), artwork, APEX_CUSTOM_ARTWORK)
            for (child in children) {
                normal.appendChild(child.copy())
                custom.appendChild(child)
            }
            applyNormalColors(normal, slot.attr("slotId"), type)
            applyOutlineColor(custom, slot.attr("slotId"), "[CONFIGURATION.materialSubTheme.1]")
            for (transform in custom.all(".//Group[@name='apex-uv-ticks']//Stroke/Transform[@target='color']")) {
                transform.set("value" to "[CONFIGURATION.materialAccent.0]")
            }
        }
    }
}

private fun paletteGroup(parent: Element, artwork: Element, name: String) =
    parent.add("Group", "name" to name, "x" to 0, "y" to 0, "width" to artwork.attr("width"), "height" to artwork.attr("height"))

private fun applyNormalColors(content: Element, slotId: String, type: String) {
    reverseApexNormalProgress(content)
    for (node in content.all(".//*[(@color or @tintColor) and not(ancestor::Group[@name='apex-uv-ticks'])]")) {
        val attribute = if (node.hasAttribute("color")) "color" else "tintColor"
        val existing = node.one("Transform[@target='$attribute']")
        val prior = existing?.attr("value") ?: node.attr(attribute)
        if (!apexComplicationPaletteInk.containsMatchIn(prior) && "[COMPLICATION.RANGED_VALUE_COLORS]" !in prior) continue
        val transform = existing ?: node.add("Transform", "target" to attribute).also { node.insertBefore(it, node.firstChild) }
        val normal = normalColor(slotId, type, WHITE)
        transform.set("value" to normal)
        if (apexComplicationPaletteInk.containsMatchIn(node.attr(attribute)) || node.attr(attribute).contains("[CONFIGURATION.")) node.set(attribute to WHITE)
    }
    for (tick in content.all(".//Group[@name='apex-uv-ticks']/PartDraw[Line]")) {
        val index = 9 - tick.attr("name").substringAfterLast('-').toInt()
        val stroke = tick.need("Line/Stroke")
        stroke.set("color" to apexUvColor(index))
        stroke.one("Transform[@target='color']")?.remove()
    }
    val paletteColor = normalColor(slotId, type, WHITE)
    val outlineColor =
        if (slotId == "6" && type == "RANGED_VALUE") {
            "$APEX_GLUCOSE_RANGE ? #FFFFFFFF : ($paletteColor)"
        } else {
            paletteColor
        }
    applyOutlineColor(content, slotId, outlineColor)
}

private fun configureApexDialColors(scene: Element) {
    scene.one("Group[@name='inset-center-contours']")?.remove()
    for (name in listOf("background-web", "background-target")) {
        val pattern = scene.need(".//Group[@name='$name']")
        if (name == "background-web") {
            val drawing = pattern.need("PartDraw")
            drawing.children().forEach { it.remove() }
            for (radius in 34..170 step 34) {
                drawing.add("Ellipse", "x" to 256 - radius, "y" to 256 - radius, "width" to 2 * radius, "height" to 2 * radius).add("Stroke")
            }
            for (angle in 0 until 360 step 15) {
                val radians = angle * PI / 180
                drawing
                    .add("Line", "startX" to 256, "startY" to 256, "endX" to fixed(256 + 170 * cos(radians), 3), "endY" to fixed(256 + 170 * sin(radians), 3))
                    .add("Stroke")
            }
        }
        for (stroke in pattern.all(".//Stroke")) stroke.set("color" to "#FFFFFFFF", "thickness" to 1)
    }
    for (node in scene.all("Group//SecondHand[@tintColor]")) {
        val group = node.parentNode.parentNode as Element
        val transform = group.add("Transform", "target" to "tintColor", "value" to "$APEX_BUILT_IN_PALETTE ? $RED : ${node.attr("tintColor")}")
        group.insertBefore(transform, group.firstChild)
        node.set("tintColor" to "#FFFFFFFF")
    }
}

private fun configureApexBackgroundPatterns(scene: Element) {
    for ((name, option) in listOf("background-web" to "1", "background-target" to "2")) {
        val pattern = scene.need(".//Group[@name='$name']")
        pattern.need("Transform[@target='alpha']").set(
            "value" to "[CONFIGURATION.backgroundPattern] == \"$option\" ? ($APEX_BLACK_STYLE ? 170 : 55) : 0",
        )
        pattern.set("tintColor" to "#FFFFFFFF")
        val tint =
            pattern.one("Transform[@target='tintColor']")
                ?: pattern.add("Transform", "target" to "tintColor").also { pattern.insertBefore(it, pattern.need("PartDraw")) }
        tint.set("value" to "$APEX_SOLID_STYLE ? $EDITOR_ACCENT : #FFFFFFFF")
    }
}

private fun applyOutlineColor(artwork: Element, slotId: String, color: String) {
    val sizes = mapOf("4" to 123, "5" to 123, "6" to 149)
    val size = sizes[slotId] ?: return
    val center = size / 2.0
    val outline = artwork.add("PartDraw", "name" to "apex-inner-outline", "x" to 0, "y" to 0, "width" to artwork.attr("width"), "height" to artwork.attr("height"), "alpha" to APEX_OUTLINE_ALPHA)
    outline.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    val arc = outline.add("Arc", "centerX" to center, "centerY" to center, "width" to size - 2, "height" to size - 2, "startAngle" to 0, "endAngle" to 360)
    val stroke = arc.add("Stroke", "color" to WHITE, "thickness" to 2)
    stroke.add("Transform", "target" to "color", "value" to color)
}

private fun normalColor(slotId: String, type: String, prior: String, glucoseTargetColor: String = GREEN): String {
    val conditions = mutableListOf<Pair<String, String>>()
    if (type == "RANGED_VALUE") {
        conditions += "$TITLE == \"ApexGlucoseLow\"" to RED
        conditions += "$TITLE == \"ApexGlucoseTarget\"" to glucoseTargetColor
        conditions += "$TITLE == \"ApexGlucoseHigh\"" to YELLOW
        conditions += "$TITLE == \"ApexGlucoseUnavailable\"" to UNAVAILABLE_COLOR
        if (slotId == "6") conditions += "$MIN == 40 && $MAX >= 200" to UNAVAILABLE_COLOR
    }
    conditions += titleIs("Delta", "Δ") to YELLOW
    conditions += titleIs("Alter", "Age", "Sensor age", "Sensoralter") to RED
    val lastCharacter = shortTextSuffix(1)
    conditions += "${titleIs("IOB", "Insulin")} || (textLength($TEXT) > 1 && $lastCharacter == \"U\")" to BLUE
    conditions += "${titleIs("COB", "Kohlenhydrate", "Carbs")} || (textLength($TEXT) > 1 && $lastCharacter == \"g\")" to ORANGE
    conditions += titleIs("Schritte", "Steps") to GREEN
    conditions += titleIs("Akku", "Battery") to BLUE
    conditions += titleIs("UV", "UV-Index", "UV index") to YELLOW
    if (slotId == "1" && type == "RANGED_VALUE") conditions += APEX_UV_SOURCE to YELLOW
    if (type == "RANGED_VALUE") {
        conditions += "$MIN == 0 && $MAX == 10 && $TITLE == \"\"" to BLUE
        conditions += "$MIN == 0 && $MAX == 150 && $TITLE == \"\"" to ORANGE
    }
    if (slotId == "1" && type == "RANGED_VALUE") {
        conditions += "$MIN == 0 && $MAX > 100 && $TITLE == \"\"" to GREEN
        conditions += "$MIN == 0 && $MAX == 100 && $TITLE == \"\"" to BLUE
    }
    if (slotId == "1" && type == "GOAL_PROGRESS") conditions += "true" to GREEN
    if (type == "SHORT_TEXT") {
        val degree = "$lastCharacter == \"°\""
        conditions += "(${titleIs("Wetter", "Weather")}) || (textLength($TEXT) > 1 && $degree)" to WHITE
    }
    return conditions.asReversed().fold(prior) { otherwise, (test, color) -> "($test) ? $color : ($otherwise)" }
}

private fun titleIs(vararg names: String): String = names.joinToString(" || ") { "$TITLE == \"$it\"" }

private fun shortTextSuffix(length: Int) = "subText($TEXT, clamp(textLength($TEXT) - $length, 0, textLength($TEXT)), textLength($TEXT))"

private fun configureApexCenterProgressContrast(scene: Element) {
    val oldSwitch = "[CONFIGURATION.individualComplicationColors]"
    val oldGuards =
        listOf(oldSwitch, "$oldSwitch == \"TRUE\"").flatMap { option ->
            listOf("$APEX_BLACK_STYLE || $APEX_METALLIC_STYLE", "$APEX_BLACK_STYLE || $APEX_METALLIC_STYLE || $APEX_AMOLED_STYLE").map { modes ->
                "!((($modes) && $option) || ($APEX_METALLIC_MULTICOLOR))"
            }
        }
    val middleSlots = scene.all("ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']/Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']")
    for (complication in middleSlots) {
        val trackDraws = complication.all(".//Group[@name='$NORMAL_ARTWORK' or @name='$APEX_CUSTOM_ARTWORK']/PartDraw[Arc/Stroke[@cap='ROUND']] | .//Group[starts-with(@name,'progress-gap-')]")
        for (track in trackDraws) {
            val alpha = track.one("Transform[@target='alpha']") ?: continue
            alpha.set("value" to alpha.attr("value").replace(Regex("\\b55\\b"), "112"))
        }
        val paint = complication.all(".//PartDraw[not(@name='apex-inner-outline')]/Arc/Stroke[not(SweepGradient)]")
        for (stroke in paint) {
            val tint = stroke.one("Transform[@target='color']") ?: stroke.add("Transform", "target" to "color")
            val original = tint.attr("value").ifBlank { stroke.attr("color") }
            val prior = oldGuards.fold(original) { value, guard -> value.replace(guard, "!($APEX_NATIVE_PALETTE)") }
            if (prior != original) tint.set("value" to prior)
            val progressInk = if (GRAPH_OUTLINE in prior) prior else "$GRAPH_USES_PALETTE && !($APEX_NATIVE_PALETTE) ? $GRAPH_OUTLINE : ($prior)"
            if (APEX_LIGHT_MIDDLE_PROGRESS !in progressInk) {
                tint.set("value" to "$APEX_LIGHT_MIDDLE_PROGRESS ? #FFFAFAFA : ($progressInk)")
            }
        }
    }
}

private fun configureApexMiddleTextContrast(scene: Element) {
    val middleFonts = scene.all("ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']//PartText//Font[@color]")
    for (font in middleFonts) {
        val tint = font.one("Transform[@target='color']") ?: font.add("Transform", "target" to "color").also { font.insertBefore(it, font.firstChild) }
        val prior =
            tint
                .attr("value")
                .ifBlank { font.attr("color") }
                .replace("$APEX_MIDDLE_WHITE_TEXT || ($APEX_METALLIC_MULTICOLOR)", APEX_MIDDLE_WHITE_TEXT)
        tint.set("value" to if (APEX_MIDDLE_WHITE_TEXT in prior) prior else "$APEX_MIDDLE_WHITE_TEXT ? #FFFAFAFA : ($prior)")
    }
    val right = scene.need("ComplicationSlot[@slotId='5']")
    val blackTitle = "$APEX_BLACK_STYLE ? $EDITOR_ACCENT : ("
    for (font in right.all(".//PartText//Font[.//Parameter[contains(@expression,'$TITLE')]]")) {
        val tint = font.one("Transform[@target='color']") ?: font.add("Transform", "target" to "color").also { font.insertBefore(it, font.firstChild) }
        val original = tint.attr("value").ifBlank { font.attr("color") }
        if (!original.startsWith(blackTitle)) tint.set("value" to "$blackTitle$original)")
    }
}

private fun Element.removeLegacyMetallicOverride() {
    val value = attr("value")
    val sagePrefix = "$APEX_METALLIC_SAGE ? #FF9FC7B5 : ("
    val underSage = value.startsWith(sagePrefix)
    val color = if (underSage) value.removePrefix(sagePrefix).removeSuffix(")") else value
    val condition = Regex("^(?:${Regex.escape(APEX_METALLIC_MULTICOLOR)}|\\(${Regex.escape(APEX_METALLIC_MULTICOLOR)}\\) && .*?) \\? #[0-9A-F]{8} : \\(")
    if (!condition.containsMatchIn(color)) return
    val original = color.replaceFirst(condition, "").removeSuffix(")")
    set("value" to if (underSage) "$sagePrefix$original)" else original)
}

private fun configureApexSageProgressTracks(scene: Element) {
    val selector =
        ".//PartDraw[@name='remainder-after-progress' or @name='progress-track']/Arc/Stroke | " +
            ".//Group[contains(@name,'-available-track') or starts-with(@name,'progress-gap-')]//Stroke[not(SweepGradient)] | " +
            ".//ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']//PartDraw[@alpha='55']/Arc/Stroke"
    for (stroke in scene.all(selector)) {
        val transform = stroke.one("Transform[@target='color']") ?: stroke.add("Transform", "target" to "color")
        val prior = transform.attr("value").ifBlank { stroke.attr("color") }
        if (APEX_METALLIC_SAGE !in prior) transform.set("value" to "$APEX_METALLIC_SAGE ? #FF9FC7B5 : ($prior)")
    }
}

private fun configureApexWeatherIcons(scene: Element) {
    val weather = "apex_weather_provider_icon"
    val degree = shortTextSuffix(1)
    val degreeUnit = shortTextSuffix(2)
    val isWeather = "(${titleIs("Wetter", "Weather")}) || (textLength($TEXT) > 1 && ($degree == \"°\" || $degreeUnit == \"°C\" || $degreeUnit == \"°F\"))"
    for (slot in scene.all("ComplicationSlot[@isCustomizable='TRUE']")) {
        val normal = slot.one("Complication[@type='SHORT_TEXT']//Group[@name='$NORMAL_ARTWORK']") ?: continue
        for (icon in normal.all("PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
            icon.one("Transform[@target='tintColor']")?.set("value" to normalColor(slot.attr("slotId"), "SHORT_TEXT", WHITE))
            val original = icon.copy()
            original.removeAttribute("tintColor")
            original.one("Transform[@target='tintColor']")?.remove()
            val selection = normal.add("Condition")
            normal.insertBefore(selection, icon)
            selection.add("Expressions").add("Expression", "name" to weather).textContent = isWeather
            selection.add("Compare", "expression" to weather).appendChild(original)
            selection.add("Default").appendChild(icon)
        }
    }
}

private fun configureApexSlotText(scene: Element) {
    val date = scene.need("ComplicationSlot[@slotId='4']/Complication[@type='SHORT_TEXT']//Compare/Group[@name='$NORMAL_ARTWORK']")
    val weekday = titleIs("MON", "DIE", "MIT", "DON", "FRE", "SAM", "SON")
    val weekdayCase = "($weekday) ? "
    val titleFont = ".//PartText//Font[.//Parameter[contains(@expression,'$TITLE')]]"
    for (font in date.all(titleFont)) {
        val color = font.need("Transform[@target='color']")
        val prior = color.attr("value")
        if (weekdayCase !in prior) color.set("value" to "$weekdayCase$RED : ($prior)")
    }
    configureApexWeatherValueFallback(scene)

    val glucose = scene.need("ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']")
    glucose.all(".//PartText[.//Parameter[contains(@expression,'$TITLE')]]").forEach { it.remove() }
    glucose.all(".//Condition[not(Compare/* or Default/*)]").forEach { it.remove() }
    val normalGlucose = glucose.need(".//Group[@name='$NORMAL_ARTWORK']")
    val valueColor = normalColor(slotId = "6", type = "RANGED_VALUE", prior = WHITE, glucoseTargetColor = "#FFFFFFFF")
    for (font in normalGlucose.all(".//PartText//Font[.//Parameter[contains(@expression,'$TEXT')]]")) {
        font.need("Transform[@target='color']").set("value" to valueColor)
    }
}

private fun configureApexWeatherValueFallback(scene: Element) {
    val right = scene.need("ComplicationSlot[@slotId='5']/Complication[@type='SHORT_TEXT']")
    val titleDegree = "subText($TITLE, clamp(textLength($TITLE) - 1, 0, textLength($TITLE)), textLength($TITLE))"
    val titleUnit = "subText($TITLE, clamp(textLength($TITLE) - 2, 0, textLength($TITLE)), textLength($TITLE))"
    val titleTemperature = "textLength($TITLE) > 1 && ($titleDegree == \"°\" || $titleUnit == \"°C\" || $titleUnit == \"°F\")"
    val weatherAvailable = "(${titleIs("Wetter", "Weather")}) && [WEATHER.IS_AVAILABLE] && ![WEATHER.IS_ERROR]"
    val missingText = "textLength($TEXT) == 0"
    for (palette in right.all(".//Group[@name='$NORMAL_ARTWORK' or @name='$APEX_CUSTOM_ARTWORK' or @name='apex-provider-palette']")) {
        palette.one("Condition[Expressions/Expression[@name='apex_weather_value_in_title']]")?.remove()
        val text = palette.need(".//Compare[@expression='hasIcon']//PartText[.//Parameter[@expression='$TEXT']]")
        val fallback = palette.add("Condition")
        val expressions = fallback.add("Expressions")
        expressions.add("Expression", "name" to "apex_weather_value_in_title").textContent = "$missingText && ($titleTemperature)"
        expressions.add("Expression", "name" to "apex_weather_value_from_system").textContent = "$missingText && ($weatherAvailable)"
        val title = text.copy()
        title.need(".//Parameter").set("expression" to TITLE)
        fallback.add("Compare", "expression" to "apex_weather_value_in_title").appendChild(title)
        val system = text.copy()
        val template = system.need(".//Template")
        template.firstChild.nodeValue = "%s°"
        template.need("Parameter").set("expression" to "numberFormat(\"0\", [WEATHER.TEMPERATURE])")
        fallback.add("Compare", "expression" to "apex_weather_value_from_system").appendChild(system)
    }
}

private fun hideGlucoseStatusTitle(content: Element) {
    for (part in content.all(".//PartText")) {
        if (part.all(".//Parameter[contains(@expression,'$TITLE')]").isNotEmpty()) {
            val alpha = part.one("Transform[@target='alpha']") ?: part.add("Transform", "target" to "alpha").also { part.insertBefore(it, part.firstChild) }
            val prior = alpha.attr("value").ifBlank { "255" }
            alpha.set("value" to "($GLUCOSE_STATUS) ? 0 : ($prior)")
        } else {
            val y = part.one("Transform[@target='y']") ?: continue
            y.set("value" to y.attr("value").replace("$TITLE == \"\"", "($TITLE == \"\" || ($GLUCOSE_STATUS))"))
        }
    }
}
