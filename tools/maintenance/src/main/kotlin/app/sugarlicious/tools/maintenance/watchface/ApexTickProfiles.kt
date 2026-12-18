package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.hypot

internal const val APEX_SHORT_TICK = 10.24
private const val BASE_LONG_TICK = 16.896
private const val LONG_TICK = BASE_LONG_TICK + 0.8
private const val DELTA_FILL_EXTENSION = 1.5
private const val DELTA_CENTER = 6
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
                        deltaTickLength(position)
                    }
                    name == "outer-upper_right-ticks" ->
                        when (position) {
                            9 -> LONG_TICK
                            8 -> (APEX_SHORT_TICK + LONG_TICK) / 2
                            else -> APEX_SHORT_TICK
                        }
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

private fun deltaTickLength(position: Int): Double {
    val distance = abs(position - DELTA_CENTER)
    return APEX_SHORT_TICK + DELTA_FILL_EXTENSION + (distance - 1).coerceAtLeast(0) * (BASE_LONG_TICK - APEX_SHORT_TICK) / (DELTA_CENTER - 1)
}

private fun configureDeltaCenter(group: Element, tick: Element, overlay: Element?, rounded: Boolean) {
    val value = "[COMPLICATION.RANGED_VALUE_VALUE]"
    val delta = if (rounded) "clamp(floor($value + 0.5), -10, 10)" else value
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
