package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val GLUCOSE_INDICATOR_GAP = 16.3851

internal fun configureProgressOptions(face: Element) {
    val settings = face.need("UserConfigurations")
    val gradient = settings.need("*[@id='progressGradient']")
    if (gradient.tagName == "BooleanConfiguration") {
        val config = settings.add("ListConfiguration", "id" to "progressGradient", "displayName" to "glucose_progress", "defaultValue" to gradient.attr("defaultValue"))
        settings.replaceChild(config, gradient)
        for ((id, label) in listOf(
            "FALSE" to "outer_progress_style_gap",
            "indicator" to "outer_progress_style_indicator",
            "TRUE" to "glucose_gap_gradient",
            "indicatorGradient" to "glucose_indicator_gradient",
        )) {
            config.add("ListOption", "id" to id, "displayName" to label)
        }
    }
}

internal fun configureApexGlucoseProgress(face: Element) {
    configureProgressOptions(face)
    val content = face.need("Scene/ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']")
    // Account for both rounded caps on the smaller radius to preserve the visible outer-ring gap.
    val indicator = "([CONFIGURATION.progressGradient] == \"indicator\" || [CONFIGURATION.progressGradient] == \"indicatorGradient\")"
    val valid = "[COMPLICATION.RANGED_VALUE_MAX] > [COMPLICATION.RANGED_VALUE_MIN]"
    val fraction = "clamp(([COMPLICATION.RANGED_VALUE_VALUE] - [COMPLICATION.RANGED_VALUE_MIN]) / ($valid ? [COMPLICATION.RANGED_VALUE_MAX] - [COMPLICATION.RANGED_VALUE_MIN] : 1), 0, 1)"
    val angle = "(220 + 280 * $fraction)"
    val ringSize = APEX_BOTTOM_RING
    val center = ringSize.box / 2
    val radius = ringSize.diameter / 2
    val dotOrigin = center - ringSize.stroke / 2
    for (palette in content.all(".//Group[Group[@name='progress-gap-6']]")) {
        palette.all(".//PartText").forEach { value ->
            value.one("Transform[@target='y']")?.remove()
            value.need("Text").set("isAutoSize" to "TRUE", "maxLines" to "1")
        }
        val icon = palette.need(".//PartImage[Image[@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']]")
        icon.all("Transform[@target='x' or @target='y' or @target='width' or @target='height']").forEach { it.remove() }
        val trend = "[COMPLICATION.RANGED_VALUE_MIN] == 40 && [COMPLICATION.RANGED_VALUE_MAX] >= 200"
        val trendOrigin = center - APEX_TREND_BOX / 2
        val bounds = mapOf("x" to trendOrigin, "y" to trendOrigin + APEX_TREND_OFFSET, "width" to APEX_TREND_BOX, "height" to APEX_TREND_BOX)
        for ((key, size) in bounds) {
            icon.add("Transform", "target" to key, "value" to "$trend ? $size : ${icon.attr(key)}")
        }
        val gap = palette.need("Group[@name='progress-gap-6']")
        gap.need("Transform[@target='alpha']").set("value" to "!($indicator) && $valid && $fraction < 1 ? 55 : 0")
        for (arc in gap.all(".//Arc")) {
            arc.need("Transform[@target='endAngle']").set("value" to "clamp($angle + 19 * ($fraction > 0), 220, 500)")
        }
        val fill = palette.need(".//Group[@name='progress-fill-6']")
        for (arc in fill.all(".//Arc")) {
            val offset = if (arc.attr("startAngle") == "220") "" else " - ${220 - arc.attr("startAngle").toInt()}"
            arc.need("Transform[@target='endAngle']").set("value" to "($indicator && $valid ? 500 : $angle)$offset")
        }
        // The indicator mask clips its parent group. Keep the text and arrow outside it.
        val ring =
            palette.one("Group[@name='glucose-ring']")
                ?: palette
                    .add(
                        "Group",
                        "name" to "glucose-ring",
                        "x" to "0",
                        "y" to "0",
                        "width" to ringSize.box,
                        "height" to ringSize.box,
                    ).also {
                        palette.insertBefore(it, fill)
                        it.appendChild(fill)
                    }
        ring.one("Condition[Expressions/Expression[@name='glucose_indicator']]")?.remove()
        val condition = ring.add("Condition")
        condition.add("Expressions").add("Expression", "name" to "glucose_indicator").textContent = "$indicator && $valid"
        val branch = condition.add("Compare", "expression" to "glucose_indicator")
        val mask = branch.add("PartDraw", "name" to "glucose-indicator", "renderMode" to "MASK", "x" to "0", "y" to "0", "width" to ringSize.box, "height" to ringSize.box)
        for ((start, end) in listOf("220" to "clamp($angle - $GLUCOSE_INDICATOR_GAP, 220, 500)", "clamp($angle + $GLUCOSE_INDICATOR_GAP, 220, 500)" to "500")) {
            val arc = mask.add("Arc", "centerX" to center, "centerY" to center, "width" to ringSize.diameter, "height" to ringSize.diameter, "startAngle" to "220", "endAngle" to "500")
            arc.add("Transform", "target" to "startAngle", "value" to start)
            arc.add("Transform", "target" to "endAngle", "value" to end)
            val visible = if (start == "220") "$angle - $GLUCOSE_INDICATOR_GAP > 220" else "$angle + $GLUCOSE_INDICATOR_GAP < 500"
            arc.addIndicatorCap(ringSize.stroke.toString(), visible)
        }
        val dot = mask.add("Ellipse", "x" to "0", "y" to "0", "width" to ringSize.stroke, "height" to ringSize.stroke)
        dot.add("Transform", "target" to "x", "value" to "$dotOrigin + $radius * sin($angle * 0.017453292519943295)")
        dot.add("Transform", "target" to "y", "value" to "$dotOrigin - $radius * cos($angle * 0.017453292519943295)")
        dot.add("Fill", "color" to "#FFFFFFFF")
    }
}
