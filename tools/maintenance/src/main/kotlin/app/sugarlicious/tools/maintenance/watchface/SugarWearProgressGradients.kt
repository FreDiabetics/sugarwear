package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val GRADIENT_ENABLED = "[CONFIGURATION.progressGradient] == \"TRUE\""
private const val APEX_GRADIENT_ENABLED = "$APEX_AMOLED_STYLE && $GRADIENT_ENABLED"
private const val LEGACY_APEX_GRADIENT = "($APEX_BLACK_STYLE || $APEX_AMOLED_STYLE) && ($GRADIENT_ENABLED || [CONFIGURATION.progressGradient] == \"indicatorGradient\")"
private const val ORBIT_METALLIC_MODE = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
private const val OVERLAY_SUFFIX = "-local-gradient"
private const val METALLIC_SUFFIX = "-metallic-gradient"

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
    val gradientEnabled = if (root.one("UserConfigurations/ListConfiguration[@id='$APEX_COLOR_STYLE']") != null) "($APEX_GRADIENT_ENABLED)" else GRADIENT_ENABLED
    val contents = root.all("Scene/ComplicationSlot/Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']")
    for (complication in contents) {
        val content = complication.complicationArtwork()
        content.all(".//Group[starts-with(@name,'outer-')]").forEach { configureOuterProgress(it, gradientEnabled, orbitModes) }
        val gradients =
            content.all("Group/Group").filter {
                it.attr("name").matches(Regex("progress-gradient-[456]|(inner-[45]|round(-goal)?)-gradient"))
            }
        for (gradient in gradients) {
            val name = gradient.attr("name")
            val solidName = name.replace("gradient", "solid")
            val solid = (gradient.parentNode as Element).need("Group[@name='$solidName']")
            solid.need("Transform[@target='alpha']").set("value" to "$gradientEnabled ? 0 : 255")
            val copy = solid.copy().set("name" to name)
            copy.need("Transform[@target='alpha']").set("value" to "$gradientEnabled ? 255 : 0")
            val fill = copy.need("PartDraw")
            val arc = fill.need("Arc")
            val clockwise = arc.attr("direction") != "COUNTER_CLOCKWISE"
            val track = content.need("PartDraw/Arc | Group[contains(@name,'-track')]/PartDraw/Arc")
            // Put the entire painted sweep within one turn, with room for both native round caps.
            val offset = minOf(track.attr("startAngle").toDouble(), track.attr("endAngle").toDouble()) - capPadding(arc) - 1
            val profile = if (clockwise) SweepProfile.FORWARD else SweepProfile.REVERSE
            arcOverlays(fill, profile, orbitModes, rotation = offset, track = track).forEach(copy::appendChild)
            gradient.parentNode.replaceChild(copy, gradient)
        }
    }
    root.one("Scene//Group[@name='battery-graph']")?.let { configureBatteryProgress(it, gradientEnabled, orbitModes) }
}

internal fun configureApexGradientModes(face: Element) {
    val settings = face.need("UserConfigurations")
    val gradient = settings.need("ListConfiguration[@id='progressGradient']")
    val shape =
        settings.one("ListConfiguration[@id='referenceProgress']") ?: gradient.copy().also {
            it.set("id" to "referenceProgress", "defaultValue" to "FALSE")
            settings.insertBefore(it, gradient)
        }
    shape.all("ListOption[@id='TRUE' or @id='indicatorGradient']").forEach(Element::remove)
    gradient.set("displayName" to "progress_gradient", "screenReaderText" to "progress_gradient", "defaultValue" to "TRUE")
    gradient.all("ListOption[@id='indicator' or @id='indicatorGradient']").forEach(Element::remove)
    for ((id, label) in listOf("FALSE" to "option_off", "TRUE" to "option_on")) {
        gradient.need("ListOption[@id='$id']").set("displayName" to label, "screenReaderText" to label)
    }
    for (preset in settings.all("Flavors/Flavor/Configuration[@id='progressGradient']")) {
        val selected = preset.attr("optionId")
        if (selected == "indicator" || selected == "indicatorGradient") {
            val flavor = preset.parentNode as Element
            val option = flavor.one("Configuration[@id='referenceProgress']") ?: flavor.add("Configuration", "id" to "referenceProgress")
            option.set("optionId" to "indicator")
            preset.set("optionId" to if (selected == "indicatorGradient") "TRUE" else "FALSE")
        }
    }
    val combined = "$APEX_AMOLED_STYLE && ($GRADIENT_ENABLED || [CONFIGURATION.progressGradient] == \"indicatorGradient\")"

    fun gate(value: String): String {
        val current = value.replace(LEGACY_APEX_GRADIENT, APEX_GRADIENT_ENABLED).replace(combined, APEX_GRADIENT_ENABLED)
        return if (APEX_GRADIENT_ENABLED in current) current else current.replace(GRADIENT_ENABLED, "($APEX_GRADIENT_ENABLED)")
    }
    val scene = face.need("Scene")
    scene.rewriteAttributes(::gate)
    scene.all(".//Expression").forEach { it.textContent = gate(it.textContent) }
}

private fun configureOuterProgress(group: Element, gradientEnabled: String, orbitModes: Boolean) {
    group.removeProgressOverlays()
    val groupName = group.attr("name")
    val delta = groupName.startsWith("outer-upper_left-cgm-")
    val ticks = group.all("PartDraw[Line]")
    // Orbit's marks use one opaque color. Only continuous bars retain the local gradient.
    if (!orbitModes && groupName.endsWith("-ticks") && ticks.isNotEmpty()) {
        val indicatorName = groupName.removeSuffix("-ticks") + "-indicator"
        val arcPath = "Group[@name='$indicatorName']/PartDraw[@name='full-progress-bar']/Arc"
        val arc = group.one("../$arcPath") ?: group.need("ancestor::Complication[1]//$arcPath")
        val barColor = arc.need("Stroke").attr("color")
        for (tick in ticks) {
            val line = tick.need("Line")
            val start = arc.attr("startAngle").toDouble()
            val end = arc.attr("endAngle").toDouble()
            val dx = line.attr("endX").toDouble() - arc.attr("centerX").toDouble()
            val dy = arc.attr("centerY").toDouble() - line.attr("endY").toDouble()
            val angle = (Math.toDegrees(atan2(dx, dy)) + 360) % 360
            val position = ((angle - start) / (end - start)).coerceIn(0.0, 1.0)
            val stroke = line.need("Stroke")
            // The final tick profile displays the full scale. Its stroke still carries
            // the active range, which must survive a second pass through the editor.
            val previous = stroke.one("Transform[@target='color']")?.attr("value").orEmpty()
            val prefix = "$gradientEnabled && ("
            val filled =
                if (prefix in previous && ") == 255 ? " in previous) {
                    previous.substringAfter(prefix).substringBefore(") == 255 ? ")
                } else {
                    alphaOf(tick)
                }
            val activeGradient = "$gradientEnabled && ($filled) == 255"
            stroke.one("Transform[@target='color']")?.remove()
            val overlay = tick.copy().set("name" to tick.attr("name") + OVERLAY_SUFFIX)
            val color = "$activeGradient ? $barColor : ${stroke.attr("color")}"
            stroke.add("Transform", "target" to "color", "value" to color)
            val shadePosition = if (delta) abs(2 * position - 1) else position
            val shade = tickShade(shadePosition)
            overlay.need("Line/Stroke").set("color" to shade)
            // Some slots draw their compact, inactive Delta ticks with alpha 77 at zero.
            overlay.restrictTo(activeGradient, "255")
            group.insertBefore(overlay, tick.nextSibling)
        }
    }

    val base = group.one("PartDraw[@name='filled-progress' or @name='full-progress-bar']") ?: return
    val profile = if (delta) SweepProfile.MIRRORED else SweepProfile.FORWARD
    val next = base.nextSibling
    arcOverlays(base, profile, orbitModes, gradientEnabled, alphaOf(base)).forEach { group.insertBefore(it, next) }
}

private fun configureBatteryProgress(battery: Element, gradientEnabled: String, orbitModes: Boolean) {
    battery.removeProgressOverlays()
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
    fill.removeProgressOverlays()
    val base = fill.need("PartDraw")
    val condition = "$gradientEnabled && [BATTERY_PERCENT] > 0"
    arcOverlays(base, SweepProfile.FORWARD, orbitModes, condition, track = battery.need("PartDraw/Arc"), name = "battery-fill").forEach(fill::appendChild)
}

private fun Element.removeProgressOverlays() {
    all("PartDraw[contains(@name,'$OVERLAY_SUFFIX') or contains(@name,'$METALLIC_SUFFIX')]").forEach { it.remove() }
}

private fun arcOverlays(
    base: Element,
    profile: SweepProfile,
    orbitModes: Boolean,
    condition: String? = null,
    visibleAlpha: String = "255",
    rotation: Double = 0.0,
    track: Element = base.need("Arc"),
    name: String = base.attr("name", "progress-fill"),
): List<Element> {
    val standard = arcOverlay(base, profile, rotation, track, name + OVERLAY_SUFFIX)
    if (!orbitModes) {
        if (condition != null) standard.restrictTo(condition, visibleAlpha)
        return listOf(standard)
    }
    val metallic = arcOverlay(base, profile, rotation, track, name + METALLIC_SUFFIX, invertShades = true)
    val metallicMode = "($ORBIT_METALLIC_MODE)"
    val prefix = condition?.let { "($it) && " }.orEmpty()
    standard.restrictTo("$prefix!$metallicMode", visibleAlpha)
    metallic.restrictTo("$prefix$metallicMode", visibleAlpha)
    return listOf(standard, metallic)
}

private fun arcOverlay(
    base: Element,
    profile: SweepProfile,
    rotation: Double,
    track: Element,
    name: String,
    invertShades: Boolean = false,
): Element {
    val overlay = base.copy().set("name" to name)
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
    val ramp = profile.stops().map { if (invertShades) it.copy(alpha = HIGHLIGHT_ALPHA - it.alpha) else it }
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

internal fun reverseApexNormalProgress(artwork: Element) {
    fun reverse(argb: String) = formatShade(HIGHLIGHT_ALPHA - argb.substring(1, 3).toInt(16))

    for (overlay in artwork.all(".//PartDraw[contains(@name,'$OVERLAY_SUFFIX')]")) {
        overlay.one("Arc/Stroke/SweepGradient")?.let { sweep ->
            sweep.set("colors" to sweep.attr("colors").split(' ').joinToString(" ", transform = ::reverse))
        }
        overlay.one("Line/Stroke")?.let { stroke -> stroke.set("color" to reverse(stroke.attr("color"))) }
    }
}
