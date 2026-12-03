package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val APEX_COLOR_STYLE = "complicationColorStyle"
internal const val APEX_NORMAL_STYLE = "[CONFIGURATION.$APEX_COLOR_STYLE] == \"normal\""
private const val APEX_GLUCOSE_PROVIDER = "app.sugarwear/app.sugarlicious.complications.ApexGlucoseRangeComplication"
private const val EXISTING_GLUCOSE_PROVIDER = "app.sugarwear/app.sugarlicious.complications.GlucoseTrendRangedValueComplication"
private const val TITLE = "[COMPLICATION.TITLE]"
private const val TEXT = "[COMPLICATION.TEXT]"
private const val MIN = "[COMPLICATION.RANGED_VALUE_MIN]"
private const val MAX = "[COMPLICATION.RANGED_VALUE_MAX]"
private const val GLUCOSE_STATUS = "subText($TITLE, 0, 11) == \"ApexGlucose\""
internal const val GREEN = "#FF14DC6F"
private const val BLUE = "#FF42B9E1"
internal const val ORANGE = "#FFFD861D"
internal const val YELLOW = "#FFFEBA18"
internal const val RED = "#FFFF4137"
internal const val PINK = "#FFFF3174"
private const val WHITE = "#FFFAFAFA"
private const val UNAVAILABLE_COLOR = "#FF9E9E9E"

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
    if (settings.one("ListConfiguration[@id='$APEX_COLOR_STYLE']") != null) return

    val choice = settings.add("ListConfiguration", "id" to APEX_COLOR_STYLE, "displayName" to "apex_complication_color_style", "defaultValue" to "custom")
    choice.add("ListOption", "id" to "custom", "displayName" to "apex_complication_color_custom")
    choice.add("ListOption", "id" to "normal", "displayName" to "apex_complication_color_normal")
    applyApexNormalRendering(face, hideStatusTitles = true)
}

private fun configureInactiveApexScales(scene: Element) {
    val scales =
        mapOf(
            "outer-upper_left-available-track" to PINK,
            "outer-upper_left-delta-scale" to PINK,
            "outer-lower_right-available-track" to YELLOW,
            "outer-lower_right-age-scale" to YELLOW,
        )
    for ((name, color) in scales) {
        for (stroke in scene.all("Group/Group[@name='$name']//Stroke")) {
            if (stroke.one("Transform[@target='color']") == null) {
                stroke.add("Transform", "target" to "color", "value" to "$APEX_NORMAL_STYLE ? $color : ${stroke.attr("color")}")
            }
        }
    }
}

internal fun rebuildApexCustomProgress(face: Element, rebuild: () -> Unit) {
    val colors = face.all("Scene/ComplicationSlot//Transform[(@target='color' or @target='tintColor') and not(ancestor::Group[@name='apex-uv-ticks'])]")
    for (transform in colors) {
        val previous = customColorBranch(transform.attr("value")) ?: continue
        val parent = transform.parentNode as Element
        if (previous == parent.attr(transform.attr("target"))) transform.remove() else transform.set("value" to previous)
    }
    val visibility = face.all("Scene/ComplicationSlot//Group/Transform[@target='alpha']")
    for (transform in visibility) {
        val expression = transform.attr("value")
        val prefix = "$APEX_NORMAL_STYLE && ($GLUCOSE_STATUS) ? "
        if (expression.startsWith(prefix)) transform.set("value" to expression.substringAfter(" : (").dropLast(1))
    }
    rebuild()
    applyApexNormalRendering(face, hideStatusTitles = false)
}

private fun customColorBranch(expression: String): String? {
    val prefix = "$APEX_NORMAL_STYLE ? ("
    if (!expression.startsWith(prefix)) return null
    var depth = 1
    for (index in prefix.length until expression.length) {
        when (expression[index]) {
            '(' -> depth++
            ')' -> depth--
        }
        if (depth == 0) return expression.substring(index + ") : (".length, expression.lastIndex)
    }
    error("Unbalanced ApeX style expression")
}

private fun applyApexNormalRendering(face: Element, hideStatusTitles: Boolean) {
    for (slot in face.all("Scene/ComplicationSlot[@isCustomizable='TRUE']")) {
        for (content in slot.all("Complication")) {
            val type = content.attr("type")
            if (type !in setOf("RANGED_VALUE", "SHORT_TEXT", "GOAL_PROGRESS")) continue
            applyNormalColors(content, slot.attr("slotId"), type)
            if (hideStatusTitles && type == "RANGED_VALUE") hideGlucoseStatusTitle(content)
        }
    }
}

private fun applyNormalColors(content: Element, slotId: String, type: String) {
    for (node in content.all(".//*[(@color or @tintColor) and not(ancestor::Group[@name='apex-uv-ticks'])]")) {
        val attribute = if (node.hasAttribute("color")) "color" else "tintColor"
        val existing = node.one("Transform[@target='$attribute']")
        val prior = existing?.attr("value") ?: node.attr(attribute)
        if ("[CONFIGURATION.materialAccent." !in prior && "[CONFIGURATION.materialSubTheme." !in prior && "[COMPLICATION.RANGED_VALUE_COLORS]" !in prior) continue
        val transform = existing ?: node.add("Transform", "target" to attribute).also { node.insertBefore(it, node.firstChild) }
        val normal = normalColor(slotId, type, attribute == "tintColor", node.attr(attribute))
        transform.set("value" to "$APEX_NORMAL_STYLE ? ($normal) : ($prior)")
    }
    if (type != "RANGED_VALUE") return
    for (group in content.all(".//Group[contains(@name,'progress-solid') or contains(@name,'progress-gradient')]")) {
        val alpha = group.need("Transform[@target='alpha']")
        val value = if ("solid" in group.attr("name")) 255 else 0
        alpha.set("value" to "$APEX_NORMAL_STYLE && ($GLUCOSE_STATUS) ? $value : (${alpha.attr("value")})")
    }
}

private fun normalColor(slotId: String, type: String, icon: Boolean, prior: String): String {
    val conditions = mutableListOf<Pair<String, String>>()
    if (type == "RANGED_VALUE") {
        conditions += "$TITLE == \"ApexGlucoseLow\"" to RED
        conditions += "$TITLE == \"ApexGlucoseTarget\"" to GREEN
        conditions += "$TITLE == \"ApexGlucoseHigh\"" to YELLOW
        conditions += "$TITLE == \"ApexGlucoseUnavailable\"" to UNAVAILABLE_COLOR
        if (slotId == "6") conditions += "$MIN == 40 && $MAX >= 200" to UNAVAILABLE_COLOR
    }
    conditions += titleIs("Delta", "Δ") to PINK
    conditions += titleIs("Alter", "Age", "Sensor age", "Sensoralter") to YELLOW
    val lastCharacter = "subText($TEXT, clamp(textLength($TEXT) - 1, 0, textLength($TEXT)), textLength($TEXT))"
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
        conditions += "(${titleIs("Wetter", "Weather")}) || (textLength($TEXT) > 1 && $degree)" to
            if (icon) "([WEATHER.CONDITION] == 1 || [WEATHER.CONDITION] == 8 ? $YELLOW : $BLUE)" else WHITE
    }
    return conditions.asReversed().fold(prior) { otherwise, (test, color) -> "($test) ? $color : ($otherwise)" }
}

private fun titleIs(vararg names: String): String = names.joinToString(" || ") { "$TITLE == \"$it\"" }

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
