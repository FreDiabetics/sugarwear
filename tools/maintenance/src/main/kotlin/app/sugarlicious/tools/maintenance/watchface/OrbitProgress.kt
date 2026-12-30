package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.asin
import kotlin.math.sin

private const val ORBIT_INDICATOR = "([CONFIGURATION.progressGradient] == \"indicator\" || [CONFIGURATION.progressGradient] == \"indicatorGradient\")"
private const val GRADIENT = "[CONFIGURATION.progressGradient] == \"TRUE\""
private const val ORBIT_GRADIENT = "($GRADIENT || [CONFIGURATION.progressGradient] == \"indicatorGradient\")"

// Match the clear space between the two round caps on ApeX, independent of the radius.
internal fun orbitIndicatorGap(radius: Double, stroke: Double): Double {
    val reference = APEX_BOTTOM_RING
    val space = reference.diameter * sin(Math.toRadians(GLUCOSE_INDICATOR_GAP / 2)) - reference.stroke
    return Math.toDegrees(2 * asin((stroke + space) / (radius * 2)))
}

internal fun configureOrbitProgress(face: Element) {
    configureProgressOptions(face)
    val scene = face.need("Scene")
    scene.rewriteAttributes { value ->
        if (ORBIT_GRADIENT in value) value else value.replace(GRADIENT, ORBIT_GRADIENT)
    }
    for (slot in scene.all("ComplicationSlot[@slotId='3' or @slotId='4' or @slotId='5']")) {
        val id = slot.attr("slotId")
        for (art in slot.all("Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']")) {
            val goal = art.attr("type") == "GOAL_PROGRESS"
            val prefix = if (id == "3") (if (goal) "round-goal" else "round") else "inner-$id"
            val track = art.need("Group[@name='$prefix-track']")
            val fill = art.need(".//Group[@name='$prefix-fill']")
            val valid = if (goal) "[COMPLICATION.GOAL_PROGRESS_TARGET_VALUE] > 0" else "[COMPLICATION.RANGED_VALUE_MAX] > [COMPLICATION.RANGED_VALUE_MIN] && [COMPLICATION.TEXT] != \"-\""
            val fraction =
                if (goal) {
                    "clamp([COMPLICATION.GOAL_PROGRESS_VALUE] / ($valid ? [COMPLICATION.GOAL_PROGRESS_TARGET_VALUE] : 1), 0, 1)"
                } else {
                    "clamp(([COMPLICATION.RANGED_VALUE_VALUE] - [COMPLICATION.RANGED_VALUE_MIN]) / ($valid ? [COMPLICATION.RANGED_VALUE_MAX] - [COMPLICATION.RANGED_VALUE_MIN] : 1), 0, 1)"
                }
            val start = if (id == "3") 220 else 95
            val end = if (id == "3") 500 else 175
            val angle = if (id == "3") "(220 + 280 * $fraction)" else "(175 - 80 * $fraction)"
            val bar = fill.need("Group[@name='$prefix-solid']/PartDraw/Arc")
            val stroke = bar.need("Stroke").attr("thickness")
            val radius = bar.attr("width").toDouble() / 2
            val gap = fixed(orbitIndicatorGap(radius, stroke.toDouble()), 4)
            val centerX = bar.attr("centerX").toDouble()
            val centerY = bar.attr("centerY").toDouble()

            // The ring mask must only clip the fill, never the number, title or icon.
            val ring =
                art.one("Group[@name='$prefix-ring']") ?: art.add("Group", "name" to "$prefix-ring", "x" to 0, "y" to 0, "width" to 512, "height" to 512).also {
                    art.insertBefore(it, fill)
                    it.appendChild(fill)
                }
            ring.one("Condition")?.remove()
            val condition = ring.add("Condition")
            condition.add("Expressions").add("Expression", "name" to "orbit_indicator").textContent = "$ORBIT_INDICATOR && $valid"
            val mask =
                condition
                    .add("Compare", "expression" to "orbit_indicator")
                    .add("PartDraw", "name" to "$prefix-indicator", "renderMode" to "MASK", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            val arc = bar.copy().set("startAngle" to start, "endAngle" to end, "direction" to "CLOCKWISE")
            mask.addIndicatorSegment(arc, "endAngle", "$angle - $gap", stroke)
            mask.addIndicatorSegment(arc, "startAngle", "$angle + $gap", stroke)
            val dot = mask.add("Ellipse", "x" to 0, "y" to 0, "width" to stroke, "height" to stroke)
            val offset = stroke.toDouble() / 2
            dot.add("Transform", "target" to "x", "value" to "${centerX - offset} + $radius * sin($angle * ${Math.PI / 180})")
            dot.add("Transform", "target" to "y", "value" to "${centerY - offset} - $radius * cos($angle * ${Math.PI / 180})")
            dot.add("Fill", "color" to "#FFFFFFFF")
            track.all("Transform[@target='alpha']").forEach(Element::remove)
            track.add("Transform", "target" to "alpha", "value" to "!$ORBIT_INDICATOR && $valid && $fraction < 1 ? 255 : 0")
            val remainder = track.need("PartDraw/Arc")
            if (id != "3") remainder.set("direction" to "CLOCKWISE", "startAngle" to start, "endAngle" to end)
            val trackEnd = remainder.one("Transform[@target='endAngle']") ?: remainder.add("Transform", "target" to "endAngle")
            val direction = if (id == "3") "+" else "-"
            trackEnd.set("value" to "clamp($angle $direction $gap * ($fraction > 0), $start, $end)")
            fill.need("Transform[@target='alpha']").set("value" to "$valid && ($ORBIT_INDICATOR || $fraction > 0) ? 255 : 0")
            for (part in fill.all(".//PartDraw/Arc")) {
                val rotation =
                    if (part.attr("startAngle").toInt() < 150) {
                        if (id == "3") {
                            -212
                        } else if (id == "4") {
                            -79
                        } else {
                            -75
                        }
                    } else {
                        0
                    }
                val full = if (id == "3") end else start
                // Keep the source arc drawable even before Wear OS resolves the live end angle.
                // An arc of zero length can be dropped when the watch face is first loaded.
                part.set("startAngle" to (if (id == "3") start else end) + rotation, "endAngle" to full + rotation)
                part.need("Transform[@target='endAngle']").set("value" to "($ORBIT_INDICATOR ? $full : $angle) + ($rotation)")
            }
            art.one("Group[@name='$prefix-marker']")?.remove()
        }
    }
}
