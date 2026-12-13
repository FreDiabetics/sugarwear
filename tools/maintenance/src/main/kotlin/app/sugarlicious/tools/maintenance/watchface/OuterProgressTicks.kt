package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.hypot

private const val ORBIT_SHORT_TICK = 10.0
private const val INACTIVE_TICK_BRANCH = ") == 77 ? "
private val tickCoordinate = Regex("""(?:^|(?<= \? )|(?<= : ))-?\d+(?:\.\d+)?(?= : |\)?$)""")

internal fun alignOuterProgressTicks(face: Element, shortLength: Double) {
    val scene = face.need("Scene")
    for (quadrant in listOf("upper_left", "upper_right", "lower_right", "lower_left")) {
        val groups = scene.all(".//Group[starts-with(@name,'outer-$quadrant-') and PartDraw/Line]").toMutableList()
        if (quadrant == "upper_right") groups += scene.all(".//Group[@name='apex-uv-ticks']")
        if (groups.isEmpty()) continue

        val track =
            scene.one(".//Group[@name='outer-$quadrant-available-track']/PartDraw/Arc")
                ?: scene.need(".//Group[@name='outer-$quadrant-ticks']/PartDraw[@name='progress-track']/Arc")
        val centerX = track.attr("centerX").toDouble()
        val centerY = track.attr("centerY").toDouble()
        val radius = track.attr("width").toDouble() / 2
        for (line in groups.flatMap { it.all("PartDraw/Line") }) {
            val endX = line.attr("endX").toDouble()
            val endY = line.attr("endY").toDouble()
            val dx = line.attr("startX").toDouble() - endX
            val dy = line.attr("startY").toDouble() - endY

            // Place the midpoint of a short tick on the track, then translate every length
            // by the same amount so the outer endpoint stays fixed when a tick grows.
            val halfShort = shortLength / (2 * hypot(dx, dy))
            val radialX = endX + dx * halfShort - centerX
            val radialY = endY + dy * halfShort - centerY
            val currentRadius = hypot(radialX, radialY)
            if (abs(radius - currentRadius) < 0.000002) continue
            val shift = radius / currentRadius - 1
            line.translateTickAxis("X", radialX * shift)
            line.translateTickAxis("Y", radialY * shift)
        }
    }
}

private fun Element.translateTickAxis(axis: String, offset: Double) {
    val start = "start$axis"
    val end = "end$axis"
    set(start to fixed(attr(start).toDouble() + offset, 6), end to fixed(attr(end).toDouble() + offset, 6))

    // Orbit also has conditional short starts and a separate zero-Delta start.
    one("Transform[@target='$start']")?.let { transform ->
        val value = transform.attr("value")
        val condition = value.substringBeforeLast(INACTIVE_TICK_BRANCH)
        val positions = value.substringAfterLast(INACTIVE_TICK_BRANCH)
        val translated = tickCoordinate.replace(positions) { fixed(it.value.toDouble() + offset, 6) }
        transform.set("value" to "$condition$INACTIVE_TICK_BRANCH$translated")
    }
}

internal fun alignOrbitProgressTicks(face: Element) = alignOuterProgressTicks(face, ORBIT_SHORT_TICK)
