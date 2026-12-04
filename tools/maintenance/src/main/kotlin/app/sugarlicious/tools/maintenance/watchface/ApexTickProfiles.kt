package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.hypot

private const val SHORT_TICK = 10.24
private const val LONG_TICK = 16.896 + 0.8
private const val DELTA_CENTER = 6
private const val GRADIENT_SUFFIX = "-local-gradient"

internal fun configureApexTickProfiles(face: Element) {
    val groups = face.all("Scene/ComplicationSlot//Group[starts-with(@name,'outer-') and PartDraw/Line and not(ancestor::Compare[@expression='$APEX_PALETTE_EXPRESSION'])]")
    for (group in groups) {
        val name = group.attr("name")
        for (tick in group.all("PartDraw[Line and not(contains(@name,'$GRADIENT_SUFFIX'))]")) {
            val id = tick.attr("name")
            val position = id.substringAfterLast('-').toInt()
            val overlay = group.need("PartDraw[@name='$id$GRADIENT_SUFFIX']")
            val length =
                when {
                    id.startsWith("delta-tick-") -> {
                        if (position == DELTA_CENTER) configureDeltaZero(tick, overlay, name.endsWith("-cgm-ticks"))
                        deltaTickLength(position)
                    }
                    name == "outer-upper_right-ticks" ->
                        when (position) {
                            9 -> LONG_TICK
                            8 -> (SHORT_TICK + LONG_TICK) / 2
                            else -> SHORT_TICK
                        }
                    id.startsWith("age-tick-") && position % 2 == 0 -> LONG_TICK
                    else -> continue
                }
            tick.need("Line").setTickLength(length)
            overlay.need("Line").setTickLength(length)
        }
    }
    val inactiveDelta = face.need("Scene//Group[@name='outer-upper_left-delta-scale']")
    for (tick in inactiveDelta.all("PartDraw[Line]")) {
        tick.need("Line").setTickLength(deltaTickLength(tick.attr("name").substringAfterLast('-').toInt()))
    }
}

private fun deltaTickLength(position: Int): Double {
    val distance = abs(position - DELTA_CENTER)
    return SHORT_TICK + (distance - 1).coerceAtLeast(0) * (LONG_TICK - SHORT_TICK) / (DELTA_CENTER - 1)
}

private fun configureDeltaZero(tick: Element, overlay: Element, rounded: Boolean) {
    val value = "[COMPLICATION.RANGED_VALUE_VALUE]"
    val delta = if (rounded) "clamp(floor($value + 0.5), -10, 10)" else value
    val alpha = tick.need("Transform[@target='alpha']")
    val previous = alpha.attr("value")
    // The SugarWear delta already has a separately painted inactive scale.
    val inactiveAlpha = if (rounded) 0 else 77
    val next = "$delta == 0 ? 255 : $inactiveAlpha"
    alpha.set("value" to next)
    for (transform in listOf(tick.need("Line/Stroke/Transform[@target='color']"), overlay.need("Transform[@target='alpha']"))) {
        transform.set("value" to transform.attr("value").replace(previous, next))
    }
}

// Keep the outer endpoint and angle so the longer lines only grow toward the center.
internal fun Element.setTickLength(length: Double) {
    val endX = attr("endX").toDouble()
    val endY = attr("endY").toDouble()
    val dx = attr("startX").toDouble() - endX
    val dy = attr("startY").toDouble() - endY
    val scale = length / hypot(dx, dy)
    set("startX" to fixed(endX + dx * scale, 6), "startY" to fixed(endY + dy * scale, 6))
}
