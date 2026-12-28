package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.hypot

internal const val APEX_SHORT_TICK = 10.24
private const val BASE_LONG_TICK = 16.896
private const val LONG_TICK = BASE_LONG_TICK + 0.8
private const val MOVING_LONG_TICK = BASE_LONG_TICK + 1.5
internal const val ROUNDED_DELTA = "clamp(floor([COMPLICATION.RANGED_VALUE_VALUE] + 0.5), -10, 10)"
internal val deltaThresholds = listOf(-10, -9, -7, -5, -4, -1, 0, 1, 4, 5, 7, 9, 10)
private const val DELTA_CENTER = 6
private const val CGM_VALUE_AVAILABLE =
    "[COMPLICATION.TEXT] != \"-\" && [COMPLICATION.TEXT] != \"—\" && " +
        "[COMPLICATION.RANGED_VALUE_VALUE] <= [COMPLICATION.RANGED_VALUE_MAX]"
private const val DELTA_ZERO_HIGHLIGHT = "delta-zero-highlight"
private const val GRADIENT_SUFFIX = "-local-gradient"

internal fun configureApexTickProfiles(face: Element) {
    val groups = face.all("Scene/ComplicationSlot//Group[starts-with(@name,'outer-') and PartDraw/Line]")
    for (group in groups) {
        val name = group.attr("name")
        for (tick in group.all("PartDraw[Line and @name!='$DELTA_ZERO_HIGHLIGHT' and not(contains(@name,'$GRADIENT_SUFFIX'))]")) {
            val id = tick.attr("name")
            val position = id.substringAfterLast('-').toInt()
            val overlay = group.one("PartDraw[@name='$id$GRADIENT_SUFFIX']")
            val length =
                when {
                    id.startsWith("delta-tick-") -> {
                        if (position == DELTA_CENTER) configureDeltaCenter(group, tick, overlay, name.endsWith("-cgm-ticks"))
                        APEX_SHORT_TICK
                    }
                    name == "outer-upper_right-ticks" || name == "outer-lower_left-ticks" -> APEX_SHORT_TICK
                    id.startsWith("age-tick-") && name.endsWith("-cgm-ticks") -> APEX_SHORT_TICK
                    id.startsWith("age-tick-") && position % 2 == 0 -> LONG_TICK
                    else -> continue
                }
            tick.need("Line").setTickLength(length)
            overlay?.need("Line")?.setTickLength(length)
        }
    }
    val inactiveDelta = face.need("Scene//Group[@name='outer-upper_left-delta-scale']")
    for (tick in inactiveDelta.all("PartDraw[Line]")) {
        tick.need("Line").setTickLength(APEX_SHORT_TICK)
    }
}

// Each tick stays selected until the next threshold away from zero lights up.
internal fun deltaTickRange(index: Int): IntRange {
    val lower = if (index in 1 until DELTA_CENTER) deltaThresholds[index - 1] + 1 else deltaThresholds[index]
    val upper = if (index in DELTA_CENTER + 1 until deltaThresholds.lastIndex) deltaThresholds[index + 1] - 1 else deltaThresholds[index]
    return lower..upper
}

internal fun IntRange.deltaCondition(): String =
    if (first == last) "$ROUNDED_DELTA == $first" else "$ROUNDED_DELTA >= $first && $ROUNDED_DELTA <= $last"

internal fun configureMovingProgressTicks(face: Element) {
    configureMovingDeltaTicks(face)
    configureMovingOuterTicks(face)
    val ageGroups =
        face.all(
            "Scene/ComplicationSlot[@slotId='11']/Complication[@type='RANGED_VALUE']//Group[" +
                "@name='outer-lower_right-cgm-ticks' or @name='apex-bunt-underlay-outer-lower_right-age-scale']",
        )
    val activeTick = "clamp(floor([COMPLICATION.RANGED_VALUE_VALUE] * 2), 0, 10)"
    for (group in ageGroups) {
        for (marker in group.all(".//PartDraw[Line]")) {
            val position =
                marker
                    .attr("name")
                    .removeSuffix(GRADIENT_SUFFIX)
                    .substringAfterLast('-')
                    .toInt()
            val nearby = "$activeTick == ${position + 1}"
            marker.need("Line").setMovingLength("$activeTick == $position", nearby, enabled = CGM_VALUE_AVAILABLE)
        }
    }
}

private fun configureMovingOuterTicks(face: Element) {
    // Rebuild these after the paint references so repeated generation preserves layer order.
    face.all("Scene/ComplicationSlot/Complication/PartDraw[starts-with(@name,'apexTickIndex_')]").forEach(Element::remove)
    val groups =
        face.all(
            "Scene/ComplicationSlot//Group[@name='outer-upper_right-ticks' or " +
                "@name='outer-lower_left-ticks' or @name='apex-uv-ticks']",
        )
    for (group in groups) {
        val uv = group.attr("name") == "apex-uv-ticks"
        val complication = group.need("ancestor::Complication")
        val goal = complication.attr("type") == "GOAL_PROGRESS"
        val fraction =
            if (goal) {
                "([COMPLICATION.GOAL_PROGRESS_TARGET_VALUE] > 0 ? [COMPLICATION.GOAL_PROGRESS_VALUE] / [COMPLICATION.GOAL_PROGRESS_TARGET_VALUE] : 0)"
            } else {
                RANGE_FRACTION
            }
        // The ten ordinary marks light up at the midpoints of the ten equal segments.
        val indexExpression = if (uv) APEX_UV_INDEX else "clamp(floor(10 * $fraction + 0.5), 0, 10)"
        val slot = group.need("ancestor::ComplicationSlot").attr("slotId")
        val name = "apexTickIndex_${slot}_${complication.attr("type")}_${if (uv) "uv" else "progress"}"
        val active = complication.shareTickIndex(name, indexExpression)
        for (marker in group.all(".//PartDraw[Line]")) {
            val index =
                marker
                    .attr("name")
                    .removeSuffix(GRADIENT_SUFFIX)
                    .substringAfterLast('-')
                    .toInt()
            val position = if (uv) 9 - index else index + 1
            if (uv) marker.need("Transform[@target='alpha']").set("value" to "$active == $position ? 255 : 152")
            val nearby = "abs($active - $position) <= 1"
            val adjacent = if (uv) nearby else "$active > 0 && $nearby"
            marker.need("Line").setMovingLength("$active == $position", adjacent)
        }
    }
}

// All marks in a complication use the same integer index. Publish it once, before the artwork.
internal fun Element.shareTickIndex(name: String, expression: String): String {
    val carrier = one("PartDraw[@name='$name']") ?: add("PartDraw", "name" to name, "x" to 0, "y" to 0, "width" to 1, "height" to 1, "alpha" to 0).also {
        insertBefore(it, firstChild)
        it.add("Transform", "target" to "alpha")
        it.add("Reference", "name" to name, "source" to "alpha", "defaultValue" to 0)
        it.add("Rectangle", "x" to 0, "y" to 0, "width" to 1, "height" to 1).add("Fill", "color" to "#00000000")
    }
    carrier.need("Transform[@target='alpha']").set("value" to expression)
    return "[REFERENCE.$name]"
}

private fun configureMovingDeltaTicks(face: Element) {
    val groups =
        face.all(
            "Scene/ComplicationSlot[@slotId='10']/Complication[@type='RANGED_VALUE']//Group[" +
                "@name='outer-upper_left-cgm-ticks' or @name='apex-bunt-underlay-outer-upper_left-delta-scale']",
        )
    for (group in groups) {
        for (marker in group.all(".//PartDraw[Line]")) {
            val name = marker.attr("name").removeSuffix(GRADIENT_SUFFIX)
            val index = if (name == DELTA_ZERO_HIGHLIGHT) DELTA_CENTER else name.substringAfterLast('-').toInt()
            if (group.attr("name") == "outer-upper_left-cgm-ticks" && index != DELTA_CENTER) {
                val direction = if (index < DELTA_CENTER) "<=" else ">="
                val previous = if (index < DELTA_CENTER) index + 1 else index - 1
                val threshold = "$ROUNDED_DELTA $direction ${deltaThresholds[index]} ? 255 : 0"
                val highlight = "$ROUNDED_DELTA $direction ${deltaThresholds[previous]} ? 255 : 0"
                val alpha = marker.need("Transform[@target='alpha']")
                alpha.set("value" to alpha.attr("value").replace(threshold, highlight))
            }
            val selected = deltaTickRange(index).deltaCondition()
            val previous = deltaTickRange((index - 1).coerceAtLeast(0))
            val next = deltaTickRange((index + 1).coerceAtMost(deltaThresholds.lastIndex))
            val nearby = when (index) {
                0, deltaThresholds.lastIndex -> "false"
                DELTA_CENTER - 1 -> "$ROUNDED_DELTA == 0 || (${previous.deltaCondition()})"
                DELTA_CENTER + 1 -> "$ROUNDED_DELTA == 0 || (${next.deltaCondition()})"
                DELTA_CENTER -> (previous.first..next.last).deltaCondition()
                else -> if (index < DELTA_CENTER) previous.deltaCondition() else next.deltaCondition()
            }
            marker.need("Line").setMovingLength(selected, nearby, enabled = CGM_VALUE_AVAILABLE)
        }
    }
}

internal fun Element.setMovingLength(
    selected: String,
    nearby: String,
    shortLength: Double = APEX_SHORT_TICK,
    longLength: Double = MOVING_LONG_TICK,
    enabled: String? = null,
) {
    all("Transform[@target='startX' or @target='startY']").forEach(Element::remove)
    setTickLength(shortLength)
    for (axis in listOf("X", "Y")) {
        val start = attr("start$axis")
        val end = attr("end$axis").toDouble()
        val direction = (start.toDouble() - end) / shortLength
        val long = fixed(end + direction * longLength, 6)
        val medium = fixed(end + direction * ((shortLength + longLength) / 2), 6)
        val length = "($selected) ? $long : (($nearby) ? $medium : $start)"
        val expression = if (enabled == null) length else "($enabled) ? ($length) : $start"
        add("Transform", "target" to "start$axis", "value" to expression)
    }
}

private fun configureDeltaCenter(group: Element, tick: Element, overlay: Element?, rounded: Boolean) {
    val value = "[COMPLICATION.RANGED_VALUE_VALUE]"
    val delta = if (rounded) ROUNDED_DELTA else value
    val zero =
        group.one("PartDraw[@name='$DELTA_ZERO_HIGHLIGHT']") ?: tick.copy().set("name" to DELTA_ZERO_HIGHLIGHT).also {
            group.insertBefore(it, tick)
        }
    val zeroOverlay =
        overlay?.let {
            val name = DELTA_ZERO_HIGHLIGHT + GRADIENT_SUFFIX
            group.one("PartDraw[@name='$name']") ?: it.copy().set("name" to name).also { copy -> group.insertBefore(copy, tick) }
        }
    zero.need("Line").setTickLength(APEX_SHORT_TICK)
    zeroOverlay?.need("Line")?.setTickLength(APEX_SHORT_TICK)
    setTickVisibility(zero, zeroOverlay, "$delta == 0 ? 255 : 0")
    setTickVisibility(tick, overlay, "$delta != 0 ? 255 : 0")
}

private fun setTickVisibility(tick: Element, overlay: Element?, visibility: String) {
    val alpha = tick.need("Transform[@target='alpha']")
    val previous = alpha.attr("value")
    alpha.set("value" to visibility)
    for (transform in listOfNotNull(tick.one("Line/Stroke/Transform[@target='color']"), overlay?.one("Transform[@target='alpha']"))) {
        transform.set("value" to transform.attr("value").replace(previous, visibility))
    }
}

// Keep the outer endpoint and angle so the longer lines only grow toward the center.
internal fun Element.setTickLength(length: Double) {
    val endX = attr("endX").toDouble()
    val endY = attr("endY").toDouble()
    val dx = attr("startX").toDouble() - endX
    val dy = attr("startY").toDouble() - endY
    val currentLength = hypot(dx, dy)
    if (abs(length - currentLength) < 0.000002) return
    val scale = length / currentLength
    set("startX" to fixed(endX + dx * scale, 6), "startY" to fixed(endY + dy * scale, 6))
}
