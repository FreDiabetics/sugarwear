package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val GRADIENT_ENABLED = "[CONFIGURATION.progressGradient] == \"TRUE\""
private const val ORBIT_METALLIC_MODE = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
private const val ORBIT_NORMAL_GRADIENT_ENABLED = "([CONFIGURATION.orbitDisplayMode] != \"normal\" && $GRADIENT_ENABLED)"
private const val OVERLAY_SUFFIX = "-local-gradient"

private const val HIGHLIGHT_ALPHA = 178

private data class ShadeStop(
    val position: Double,
    val alpha: Int,
) {
    fun argb(): String = formatShade(alpha)
}

private val forwardStops =
    listOf(
        ShadeStop(0.0, 0),
        ShadeStop(1.0, HIGHLIGHT_ALPHA),
    )

private enum class SweepProfile {
    FORWARD,
    REVERSE,
    MIRRORED,
    ;

    fun stops(): List<ShadeStop> =
        when (this) {
            FORWARD -> forwardStops
            REVERSE -> forwardStops.asReversed().map { it.copy(position = 1 - it.position) }
            MIRRORED ->
                forwardStops.asReversed().dropLast(1).map { it.copy(position = (1 - it.position) / 2) } +
                    forwardStops.map { it.copy(position = (1 + it.position) / 2) }
        }
}

/** Rebuilds the SugarWear overlays from the actual solid progress geometry. */
internal fun configureSugarWearProgressGradients(root: Element) {
    val orbitModes = root.one("UserConfigurations/ListConfiguration[@id='orbitDisplayMode']") != null
    val gradientEnabled = if (orbitModes) ORBIT_NORMAL_GRADIENT_ENABLED else GRADIENT_ENABLED
    val contents = root.all("Scene/ComplicationSlot/Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']")
    for (complication in contents) {
        val content = complication.complicationArtwork()
        content.all("Group[starts-with(@name,'outer-')]").forEach { configureOuterProgress(it, gradientEnabled, orbitModes) }
        val gradients =
            content.all("Group/Group").filter {
                it.attr("name").matches(Regex("progress-gradient-[456]|(inner-[45]|round(-goal)?)-gradient"))
            }
        for (gradient in gradients) {
            val name = gradient.attr("name")
            val solidName = name.replace("gradient", "solid")
            val solid = (gradient.parentNode as Element).need("Group[@name='$solidName']")
            val copy = solid.copy().set("name" to name)
            copy.need("Transform[@target='alpha']").set("value" to "$gradientEnabled ? 255 : 0")
            val fill = copy.need("PartDraw")
            val arc = fill.need("Arc")
            if (orbitModes) arc.one("Stroke/Transform[@target='color']")?.remove()
            val clockwise = arc.attr("direction") != "COUNTER_CLOCKWISE"
            val track = content.need("PartDraw/Arc | Group[contains(@name,'-track')]/PartDraw/Arc")
            // Put the entire painted sweep within one turn, with room for both native round caps.
            val offset = minOf(track.attr("startAngle").toDouble(), track.attr("endAngle").toDouble()) - capPadding(arc) - 1
            val overlay = arcOverlay(fill, if (clockwise) SweepProfile.FORWARD else SweepProfile.REVERSE, offset, track)
            copy.appendChild(overlay)
            gradient.parentNode.replaceChild(copy, gradient)
        }
    }
    root.one("Scene//Group[@name='battery-graph']")?.let { configureBatteryProgress(it, gradientEnabled) }
}

private fun configureOuterProgress(group: Element, gradientEnabled: String, orbitModes: Boolean) {
    group.all("PartDraw[contains(@name,'$OVERLAY_SUFFIX')]").forEach { it.remove() }
    val groupName = group.attr("name")
    val delta = groupName.startsWith("outer-upper_left-cgm-")
    val ticks = group.all("PartDraw[Line]")
    if (groupName.endsWith("-ticks") && ticks.isNotEmpty()) {
        val indicatorName = groupName.removeSuffix("-ticks") + "-indicator"
        val arc = (group.parentNode as Element).need("Group[@name='$indicatorName']/PartDraw[@name='full-progress-bar']/Arc")
        val barColor = arc.need("Stroke").attr("color")
        for (tick in ticks) {
            val line = tick.need("Line")
            val start = arc.attr("startAngle").toDouble()
            val end = arc.attr("endAngle").toDouble()
            val dx = line.attr("endX").toDouble() - arc.attr("centerX").toDouble()
            val dy = arc.attr("centerY").toDouble() - line.attr("endY").toDouble()
            val angle = (Math.toDegrees(atan2(dx, dy)) + 360) % 360
            val position = ((angle - start) / (end - start)).coerceIn(0.0, 1.0)
            val filled = "(${alphaOf(tick)}) == 255"
            val activeGradient = "$gradientEnabled && $filled"
            val stroke = line.need("Stroke")
            stroke.one("Transform[@target='color']")?.remove()
            val overlay = tick.copy().set("name" to tick.attr("name") + OVERLAY_SUFFIX)
            val color =
                if (orbitModes) {
                    "$ORBIT_METALLIC_MODE ? [CONFIGURATION.normalAccent.0] : ($filled ? [REFERENCE.orbitSecondary2] : [REFERENCE.orbitSecondary0])"
                } else {
                    "$activeGradient ? $barColor : ${stroke.attr("color")}"
                }
            stroke.add("Transform", "target" to "color", "value" to color)
            overlay.need("Line/Stroke").set("color" to tickShade(if (delta) abs(2 * position - 1) else position))
            // Some slots draw their compact, inactive Delta ticks with alpha 77 at zero.
            overlay.restrictTo(activeGradient, "255")
            group.insertBefore(overlay, tick.nextSibling)
        }
    }

    val base = group.one("PartDraw[@name='filled-progress' or @name='full-progress-bar']") ?: return
    val profile = if (delta) SweepProfile.MIRRORED else SweepProfile.FORWARD
    val overlay = arcOverlay(base, profile)
    overlay.restrictTo(gradientEnabled, alphaOf(base))
    group.insertBefore(overlay, base.nextSibling)
}

private fun configureBatteryProgress(battery: Element, gradientEnabled: String) {
    battery.all("PartDraw[contains(@name,'$OVERLAY_SUFFIX')]").forEach { it.remove() }
    val fill =
        battery.one("Group[@name='battery-progress-fill']") ?: run {
            val base = battery.need("PartDraw[Arc/Transform[@target='endAngle']]")
            val group =
                battery.add(
                    "Group",
                    "name" to "battery-progress-fill",
                    "x" to 0,
                    "y" to 0,
                    "width" to battery.attr("width"),
                    "height" to battery.attr("height"),
                    "alpha" to base.attr("alpha"),
                )
            battery.insertBefore(group, base)
            base.removeAttribute("alpha")
            group.appendChild(base)
            group
        }
    fill.all("PartDraw[contains(@name,'$OVERLAY_SUFFIX')]").forEach { it.remove() }
    val overlay = arcOverlay(fill.need("PartDraw"), SweepProfile.FORWARD, track = battery.need("PartDraw/Arc")).set("name" to "battery-fill$OVERLAY_SUFFIX")
    overlay.restrictTo("$gradientEnabled && [BATTERY_PERCENT] > 0", "255")
    fill.appendChild(overlay)
}

private fun arcOverlay(
    base: Element,
    profile: SweepProfile,
    rotation: Double = 0.0,
    track: Element = base.need("Arc"),
): Element {
    val overlay = base.copy().set("name" to base.attr("name", "progress-fill") + OVERLAY_SUFFIX)
    val arc = overlay.need("Arc")
    if (rotation != 0.0) {
        // Rotate around the source arc's exact center. Rounding the center to a new box shifts the ring.
        overlay.set(
            "angle" to general(rotation),
            "pivotX" to arc.attr("centerX").toDouble() / overlay.attr("width").toDouble(),
            "pivotY" to arc.attr("centerY").toDouble() / overlay.attr("height").toDouble(),
        )
        for (angle in listOf("startAngle", "endAngle")) {
            arc.set(angle to general(arc.attr(angle).toDouble() - rotation))
            arc.one("Transform[@target='$angle']")?.let { it.set("value" to "(${it.attr("value")}) - ${general(rotation)}") }
        }
    }
    // The full track fixes the colors. Only the painted arc responds to the value.
    val start = track.attr("startAngle").toDouble() - rotation
    val end = track.attr("endAngle").toDouble() - rotation
    val low = minOf(start, end)
    val high = maxOf(start, end)
    val padding = capPadding(arc)
    val span = high - low
    val ramp = profile.stops()
    // Keep each cap inside the shader domain without moving the gradient on the track.
    val stops =
        listOf(ramp.first().copy(position = 0.0)) +
            ramp.map { it.copy(position = (padding + it.position * span) / (span + 2 * padding)) } +
            ramp.last().copy(position = 1.0)
    val stroke = arc.need("Stroke")
    stroke.one("Transform[@target='color']")?.remove()
    stroke.set("color" to "#FFFFFFFF").add(
        "SweepGradient",
        "centerX" to arc.attr("centerX"),
        "centerY" to arc.attr("centerY"),
        "startAngle" to general(low - padding),
        "endAngle" to general(high + padding),
        "colors" to stops.joinToString(" ") { it.argb() },
        "positions" to stops.joinToString(" ") { general(it.position) },
    )
    return overlay
}

private fun capPadding(arc: Element): Int {
    val capRadiusOverArcRadius = arc.need("Stroke").attr("thickness").toDouble() / arc.attr("width").toDouble()
    return ceil(Math.toDegrees(asin(capRadiusOverArcRadius))).toInt() + 1
}

private fun alphaOf(part: Element): String =
    part.one("Transform[@target='alpha']")?.attr("value") ?: part.attr("alpha", "255")

private fun Element.restrictTo(condition: String, visibleAlpha: String) {
    val transform =
        one("Transform[@target='alpha']")
            ?: ownerDocument.createElement("Transform").set("target" to "alpha").also { insertBefore(it, firstChild) }
    transform.set("value" to "($condition) ? ($visibleAlpha) : 0")
}

private fun tickShade(position: Double): String = formatShade((HIGHLIGHT_ALPHA * position).roundToInt())

private fun formatShade(alpha: Int): String = "#%02XFFFFFF".format(Locale.ROOT, alpha)
