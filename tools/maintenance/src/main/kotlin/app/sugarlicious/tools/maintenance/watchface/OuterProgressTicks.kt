package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

internal const val ORBIT_SHORT_TICK = 10.0
internal const val ORBIT_LONG_TICK = 24.0
internal const val ORBIT_TICK_OUTLINE = 10.67
private const val INACTIVE_TICK_BRANCH = ") == 77 ? "
private val tickCoordinate = Regex("""(?:^|(?<= \? )|(?<= : ))-?\d+(?:\.\d+)?(?= : |\)?$)""")

internal fun alignOuterProgressTicks(face: Element, shortLength: Double) {
    val scene = face.need("Scene")
    for (quadrant in listOf("upper_left", "upper_right", "lower_right", "lower_left")) {
        val tickLines = "PartDraw/Line | Condition/Compare/PartDraw/Line | Condition/Default/PartDraw/Line"
        val groups = scene.all(".//Group[starts-with(@name,'outer-$quadrant-') and ($tickLines)]").toMutableList()
        if (quadrant == "upper_right") groups += scene.all(".//Group[@name='apex-uv-ticks']")
        if (groups.isEmpty()) continue

        val track =
            scene.one(".//Group[@name='outer-$quadrant-available-track']/PartDraw/Arc")
                ?: scene.one(".//Group[@name='outer-$quadrant-ticks']/PartDraw[@name='progress-track']/Arc")
                ?: scene.need(".//Group[@name='outer-$quadrant-indicator']//PartDraw[@name='full-progress-bar']/Arc")
        val centerX = track.attr("centerX").toDouble()
        val centerY = track.attr("centerY").toDouble()
        val radius = track.attr("width").toDouble() / 2
        for (line in groups.flatMap { it.all(tickLines) }) {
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
        if (INACTIVE_TICK_BRANCH !in value) return
        val condition = value.substringBeforeLast(INACTIVE_TICK_BRANCH)
        val positions = value.substringAfterLast(INACTIVE_TICK_BRANCH)
        val translated = tickCoordinate.replace(positions) { fixed(it.value.toDouble() + offset, 6) }
        transform.set("value" to "$condition$INACTIVE_TICK_BRANCH$translated")
    }
}

internal fun alignOrbitProgressTicks(face: Element) {
    alignOuterProgressTicks(face, ORBIT_SHORT_TICK)
    val labels = mutableMapOf<Element, MutableList<OrbitTick>>()
    for (group in face.all("Scene/ComplicationSlot/Complication//Group[starts-with(@name,'outer-') and contains(@name,'-ticks')]")) {
        val name = group.attr("name")
        group.one("Group[@name='orbit-tick-outlines']")?.remove()
        val firstMark = group.need("PartDraw[Line]")
        val outlines = group.add("Group", "name" to "orbit-tick-outlines", "width" to 512, "height" to 512, "x" to 0, "y" to 0)
        group.insertBefore(outlines, firstMark)
        outlines.add("Transform", "target" to "alpha", "value" to "[CONFIGURATION.orbitDisplayMode] == \"normal\" ? 255 : 0")
        val cgm = name.endsWith("-cgm-ticks")
        val art = group.need("ancestor::Complication")
        val goal = art.attr("type") == "GOAL_PROGRESS"
        val gate = group.need("ancestor::Compare").attr("expression")
        val visibleTicks = art.need(".//Expression[@name='$gate']").textContent
        val fraction =
            if (goal) {
                "([COMPLICATION.GOAL_PROGRESS_TARGET_VALUE] > 0 ? [COMPLICATION.GOAL_PROGRESS_VALUE] / [COMPLICATION.GOAL_PROGRESS_TARGET_VALUE] : 0)"
            } else {
                RANGE_FRACTION
            }
        val indexExpression =
            when {
                name.startsWith("outer-upper_left") -> "clamp(floor(abs([COMPLICATION.RANGED_VALUE_VALUE]) * 0.6), 0, 6)"
                name.startsWith("outer-upper_right") -> "clamp(floor(12 * $fraction + 0.5), 0, 12)"
                cgm -> "clamp(floor([COMPLICATION.RANGED_VALUE_VALUE] * 2), 0, 10)"
                else -> "floor(10 * $fraction)"
            }
        val active = art.shareTickIndex("orbitTickIndex_${gate}_${art.attr("type")}", indexExpression)
        val selectedIndex = when {
            name.startsWith("outer-upper_left") && cgm -> {
                val index = deltaThresholds.indices.toList().dropLast(1).foldRight("12") { i, next ->
                    "$ROUNDED_DELTA <= ${deltaTickRange(i).last} ? $i : ($next)"
                }
                art.shareTickIndex("orbitDeltaIndex", index)
            }
            name.startsWith("outer-upper_left") -> "(6 + ([COMPLICATION.RANGED_VALUE_VALUE] < 0 ? 0 - $active : $active))"
            else -> "($active - 1)"
        }
        for (marker in group.all("PartDraw[Line and not(contains(@name,'-local-gradient'))]")) {
            val id = marker.attr("name")
            val index = id.substringAfterLast('-').toInt()
            val overlay = group.one("PartDraw[@name='$id-local-gradient']")
            val delta = id.startsWith("delta-tick-")
            val position =
                when {
                    delta -> kotlin.math.abs(index - 6)
                    id.startsWith("age-") -> index
                    else -> index + 1
                }
            val signed = if (index < 6) "[COMPLICATION.RANGED_VALUE_VALUE] <= 0" else "[COMPLICATION.RANGED_VALUE_VALUE] >= 0"
            val selected =
                when {
                    delta && cgm -> deltaTickRange(index).deltaCondition()
                    delta && position != 0 -> "$signed && $active == $position"
                    else -> "$active == $position"
                }
            val nearby =
                if (delta && cgm) {
                    val low = deltaTickRange((index - 1).coerceAtLeast(0)).first
                    val high = deltaTickRange((index + 1).coerceAtMost(12)).last
                    (low..high).deltaCondition()
                } else if (delta) {
                    "($signed || $active == 0) && abs($active - $position) <= 1"
                } else {
                    "$active > 0 && abs($active - $position) <= 1"
                }
            val line = marker.need("Line")
            val angle = Math.toDegrees(atan2(line.attr("endX").toDouble() - 256, 256 - line.attr("endY").toDouble()))
            labels.getOrPut(art) { mutableListOf() }.add(OrbitTick(angle, visibleTicks, selected, nearby, selectedIndex))
            if (delta) {
                val value = if (cgm) ROUNDED_DELTA else "[COMPLICATION.RANGED_VALUE_VALUE]"
                val previous = if (index < 6) index + 1 else index - 1
                val threshold = if (cgm) deltaThresholds[previous].toString() else fixed((previous - 6) * 10.0 / 6, 6)
                val visible =
                    when {
                        index == 6 -> "true"
                        index < 6 -> "$value <= $threshold"
                        else -> "$value >= $threshold"
                    }
                val alpha = marker.need("Transform[@target='alpha']")
                val prior = alpha.attr("value")
                val next = "$visible ? 255 : 77"
                alpha.set("value" to next)
                for (paint in listOfNotNull(marker.one("Line/Stroke/Transform[@target='color']"), overlay?.one("Transform[@target='alpha']"))) {
                    paint.set("value" to paint.attr("value").replace(prior, next))
                }
            }
            for (tick in listOfNotNull(marker, overlay)) {
                val tickLine = tick.need("Line")
                tickLine.all("Transform[@target='endX' or @target='endY']").forEach(Element::remove)
                tickLine.setMovingLength(selected, nearby, ORBIT_SHORT_TICK, ORBIT_LONG_TICK)
                tickLine.need("Stroke").set("thickness" to "5.69")
            }
            val border = outlines.add("PartDraw", "width" to 512, "height" to 512, "x" to 0, "y" to 0)
            border.add("Transform", "target" to "alpha", "value" to "($selected) || ($nearby) ? 255 : 0")
            val outline = line.copy()
            border.appendChild(outline)
            val stroke = outline.need("Stroke")
            stroke.clear()
            stroke.set("cap" to "ROUND", "color" to "#FF000000", "thickness" to ORBIT_TICK_OUTLINE)
        }
    }
    for ((art, ticks) in labels) {
        positionOrbitLabels(art, ticks)
    }
}

private data class OrbitTick(val angle: Double, val visible: String, val selected: String, val nearby: String, val index: String)

// Measure from the inner edge of the black backing to the round end of the outline.
internal fun orbitTickInset(length: Double): Double = (length - ORBIT_SHORT_TICK / 2 + ORBIT_TICK_OUTLINE / 2 - ORBIT_FRAME_WIDTH / 2).coerceAtLeast(0.0)

private fun positionOrbitLabels(art: Element, ticks: List<OrbitTick>) {
    val caption = art.need(".//TextCircular")
    val text = caption.need("ancestor::PartText")
    val icon = art.need(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
    val position = icon.one("ancestor::Group[@name='step-icon-theme-ink']") ?: icon
    val layout = orbitTracks.first { it.slot == art.need("ancestor::ComplicationSlot").attr("slotId") }
    val dx = layout.iconX - 256
    val dy = layout.iconY - 256
    val iconAngle = Math.toDegrees(atan2(dx, -dy))
    val start = caption.attr("startAngle").toDouble()
    val end = caption.attr("endAngle").toDouble()
    val anchor = maxOf(start, end) - if (iconAngle < 0) 360 else 0
    val span = abs(end - start)
    val label = caption.need("Font/Template/Parameter").attr("expression")

    // Only the part of the arc occupied by the current value needs to move.
    val iconTicks = ticks.filter { abs(it.angle - iconAngle) <= 6 }

    val long = orbitTickInset(ORBIT_LONG_TICK)
    val medium = orbitTickInset((ORBIT_SHORT_TICK + ORBIT_LONG_TICK) / 2)
    fun move(element: Element, target: String, distance: Double) {
        val base = element.need("Transform[@target='$target']").attr("value").toDouble()
        val expression = iconTicks.groupBy { it.visible }.entries.fold(general(base)) { fallback, (visible, marks) ->
            val selected = marks.joinToString(" || ") { "(${it.selected})" }
            val nearby = marks.joinToString(" || ") { "(${it.nearby})" }
            val far = general(base - distance * long)
            val near = general(base - distance * medium)
            "($visible) ? ($selected ? $far : ($nearby ? $near : ${general(base)})) : $fallback"
        }
        element.one("Transform[@target='$target']")?.remove()
        element.add("Transform", "target" to target, "value" to expression)
    }
    move(position, "x", dx / hypot(dx, dy))
    move(position, "y", dy / hypot(dx, dy))

    // Each scale has evenly spaced marks. Calculate the angular distance from
    // the active mark to the end of the value, including its rounded outline.
    val inset = ticks.groupBy { it.visible }.entries.fold("0") { fallback, (visible, marks) ->
        val step = (marks.last().angle - marks.first().angle) / (marks.size - 1)
        val index = marks.first().index
        val distance = "${fixed(anchor - marks.first().angle - 2, 2)} - ${fixed(step, 3)} * $index"
        val limit = "textLength($label) * 5"
        "($visible) && $index >= 0 ? ($distance <= $limit ? ${general(long)} : ($distance <= $limit + ${fixed(step, 3)} ? ${general(medium)} : 0)) : $fallback"
    }
    val middle = "($anchor - clamp(textLength($label) * 4, 0, $span) / 2) * ${Math.PI / 180}"
    for ((axis, direction) in listOf("x" to "(0 - sin($middle))", "y" to "cos($middle)")) {
        text.one("Transform[@target='$axis']")?.remove()
        text.add("Transform", "target" to axis, "value" to "$direction * ($inset)")
    }
}
