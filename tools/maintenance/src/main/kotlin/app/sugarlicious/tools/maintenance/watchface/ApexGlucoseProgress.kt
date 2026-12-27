package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val GLUCOSE_INDICATOR_GAP = 16.3851

internal fun configureApexGlucoseProgress(face: Element) {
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
    val content = face.need("Scene/ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']")
    // Account for both rounded caps on the smaller radius to preserve the visible outer-ring gap.
    val indicator = "([CONFIGURATION.progressGradient] == \"indicator\" || [CONFIGURATION.progressGradient] == \"indicatorGradient\")"
    val valid = "[COMPLICATION.RANGED_VALUE_MAX] > [COMPLICATION.RANGED_VALUE_MIN]"
    val fraction = "clamp(([COMPLICATION.RANGED_VALUE_VALUE] - [COMPLICATION.RANGED_VALUE_MIN]) / ($valid ? [COMPLICATION.RANGED_VALUE_MAX] - [COMPLICATION.RANGED_VALUE_MIN] : 1), 0, 1)"
    val angle = "(220 + 280 * $fraction)"
    for (palette in content.all(".//Group[Group[@name='progress-gap-6']]")) {
        palette.all(".//PartText").forEach { value ->
            value.set("y" to "49", "x" to "15", "width" to "120")
            value.one("Transform[@target='y']")?.remove()
            value.need("Text").set("isAutoSize" to "TRUE", "maxLines" to "1")
            value.need("Text/Font").set("size" to "43")
        }
        val icon = palette.need(".//PartImage[Image[@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']]")
        icon.set("x" to "59", "y" to "110", "width" to "32", "height" to "32")
        icon.all("Transform[@target='x' or @target='y' or @target='width' or @target='height']").forEach { it.remove() }
        val trend = "[COMPLICATION.RANGED_VALUE_MIN] == 40 && [COMPLICATION.RANGED_VALUE_MAX] >= 200"
        for ((key, size) in mapOf("x" to "50", "y" to "101", "width" to "50", "height" to "50")) {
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
        for (arc in palette.all(".//Arc[@startAngle!='0']")) {
            arc.set("width" to "120", "height" to "120")
            arc.one("Stroke")?.set("thickness" to "13")
        }
        // The indicator mask clips its parent group. Keep the text and arrow outside it.
        val ring = palette.one("Group[@name='glucose-ring']") ?: palette.add(
            "Group", "name" to "glucose-ring", "x" to "0", "y" to "0", "width" to "150", "height" to "149",
        ).also {
            palette.insertBefore(it, fill)
            it.appendChild(fill)
        }
        ring.one("Condition[Expressions/Expression[@name='glucose_indicator']]")?.remove()
        val condition = ring.add("Condition")
        condition.add("Expressions").add("Expression", "name" to "glucose_indicator").textContent = "$indicator && $valid"
        val branch = condition.add("Compare", "expression" to "glucose_indicator")
        val mask = branch.add("PartDraw", "name" to "glucose-indicator", "renderMode" to "MASK", "x" to "0", "y" to "0", "width" to "150", "height" to "149")
        for ((start, end) in listOf("220" to "clamp($angle - $GLUCOSE_INDICATOR_GAP, 220, 500)", "clamp($angle + $GLUCOSE_INDICATOR_GAP, 220, 500)" to "500")) {
            val arc = mask.add("Arc", "centerX" to "75", "centerY" to "76.2622", "width" to "120", "height" to "120", "startAngle" to "220", "endAngle" to "500")
            arc.add("Transform", "target" to "startAngle", "value" to start)
            arc.add("Transform", "target" to "endAngle", "value" to end)
            val visible = if (start == "220") "$angle - $GLUCOSE_INDICATOR_GAP > 220" else "$angle + $GLUCOSE_INDICATOR_GAP < 500"
            arc.add("Stroke", "cap" to "ROUND", "thickness" to "13", "color" to "#FFFFFFFF")
                .add("Transform", "target" to "color", "value" to "$visible ? #FFFFFFFF : #00000000")
        }
        val dot = mask.add("Ellipse", "x" to "0", "y" to "0", "width" to "13", "height" to "13")
        dot.add("Transform", "target" to "x", "value" to "68.5 + 60 * sin($angle * 0.017453292519943295)")
        dot.add("Transform", "target" to "y", "value" to "69.7622 - 60 * cos($angle * 0.017453292519943295)")
        dot.add("Fill", "color" to "#FFFFFFFF")
    }
}
