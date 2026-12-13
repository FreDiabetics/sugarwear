package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.hypot

internal fun centerOuterProgressTicks(face: Element) {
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
            val startX = line.attr("startX").toDouble()
            val startY = line.attr("startY").toDouble()
            val endX = line.attr("endX").toDouble()
            val endY = line.attr("endY").toDouble()
            val (dx, dy) = radialOffset(startX, startY, endX, endY, centerX, centerY, radius)
            val centeredStartX = fixed(startX + dx, 6)
            val centeredStartY = fixed(startY + dy, 6)
            val centeredEndX = fixed(endX + dx, 6)
            val centeredEndY = fixed(endY + dy, 6)

            // Orbit switches lengths at runtime, including a separate zero-Delta state.
            line.one("Transform[@target='startX']")?.let { inactiveX ->
                val targets = listOf("startX", "startY", "endX", "endY")
                val transforms = targets.map { line.one("Transform[@target='$it']") }
                val condition = inactiveX.attr("value").substringBeforeLast(INACTIVE_TICK_BRANCH)
                val short = transforms.zip(listOf(startX, startY, endX, endY)).map { (transform, fallback) ->
                    transform?.attr("value")?.substringAfterLast(INACTIVE_TICK_BRANCH)?.substringBefore(" : ")?.toDouble() ?: fallback
                }
                val (shortDx, shortDy) = radialOffset(short[0], short[1], short[2], short[3], centerX, centerY, radius)
                val centeredShort = listOf(short[0] + shortDx, short[1] + shortDy, short[2] + shortDx, short[3] + shortDy)
                val zeroBranches = transforms.map { transform ->
                    transform?.attr("value")?.substringAfterLast(INACTIVE_TICK_BRANCH)?.substringAfter(" : ")?.let(zeroTickBranch::matchEntire)
                }
                val zero = zeroBranches.zip(listOf(startX, startY, endX, endY)).map { (branch, fallback) ->
                    branch?.groupValues?.get(2)?.toDouble() ?: fallback
                }
                val (zeroDx, zeroDy) = radialOffset(zero[0], zero[1], zero[2], zero[3], centerX, centerY, radius)
                val centeredZero = listOf(zero[0] + zeroDx, zero[1] + zeroDy, zero[2] + zeroDx, zero[3] + zeroDy)
                val centeredActive = listOf(centeredStartX, centeredStartY, centeredEndX, centeredEndY)
                val zeroCondition = zeroBranches.firstNotNullOfOrNull { it?.groupValues?.get(1) }
                for ((index, target) in targets.withIndex()) {
                    val active = centeredActive[index]
                    val fallback = if (zeroCondition == null) active else "($zeroCondition ? ${fixed(centeredZero[index], 6)} : $active)"
                    val transform = transforms[index] ?: line.add("Transform", "target" to target)
                    transform.set("value" to "$condition$INACTIVE_TICK_BRANCH${fixed(centeredShort[index], 6)} : $fallback")
                }
            }
            line.set("startX" to centeredStartX, "startY" to centeredStartY, "endX" to centeredEndX, "endY" to centeredEndY)
        }
    }
}

private const val INACTIVE_TICK_BRANCH = ") == 77 ? "
private val zeroTickBranch = Regex("""\((.+) \? (-?\d+(?:\.\d+)?) : -?\d+(?:\.\d+)?\)""")

private fun radialOffset(
    startX: Double,
    startY: Double,
    endX: Double,
    endY: Double,
    centerX: Double,
    centerY: Double,
    radius: Double,
): Pair<Double, Double> {
    val radialX = (startX + endX) / 2 - centerX
    val radialY = (startY + endY) / 2 - centerY
    val currentRadius = hypot(radialX, radialY)
    if (abs(radius - currentRadius) < 0.000002) return 0.0 to 0.0
    val shift = radius / currentRadius - 1
    return radialX * shift to radialY * shift
}
