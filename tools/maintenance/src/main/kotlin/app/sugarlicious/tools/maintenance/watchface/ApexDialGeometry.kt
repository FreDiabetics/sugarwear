package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private const val DIAL_CENTER = 256.0
private const val NATIVE_MINUTE_RADIUS = 214.8
private const val HOUR_LINE_INNER_RADIUS = 201.0
private const val HOUR_LINE_OUTER_RADIUS = 229.0
private const val PROGRESS_RADIUS = 195.6978

// The original Ultra Analog progress track is about five pixels farther out on a 480px display.
private const val PROGRESS_OUTSET = 6.0

internal fun configureApexIndexGeometry(face: Element) {
    val scene = face.need("Scene")
    val outer = scene.need("Group[@name='fixed-outer-indices']")
    outer.one("PartDraw[@name='outer-hour-ticks']")?.remove()
    if (outer.one("PartImage[@name='outer-hour-markers']") == null) {
        outer.addDialImage("outer-hour-markers", "original_outer_hour_markers")
    }

    val dial = scene.need("Group[@name='inset-dial-decoration']/Group[@name='dial-decoration']")
    val insetScale = 0.91
    dial.set("pivotX" to 0.5, "pivotY" to 0.5)
    for (axis in listOf("scaleX", "scaleY")) {
        val scale =
            dial.one("Transform[@target='$axis']") ?: dial.add("Transform", "target" to axis).also {
                dial.insertBefore(it, dial.firstChild)
            }
        // Match the source with outer indices enabled, and keep the gap to the bars when they expand.
        scale.set("value" to (1 / insetScale))
    }

    val dots = dial.need("Group[@name='minute-dots']")
    for (dot in dots.all("PartDraw/Ellipse")) {
        val half = dot.attr("width").toDouble() / 2
        val x = dot.attr("x").toDouble() + half - DIAL_CENTER
        val y = dot.attr("y").toDouble() + half - DIAL_CENTER
        val step = PI / 30
        val angle = (atan2(x, -y) / step).roundToInt() * step
        dot.set("x" to fixed(DIAL_CENTER + sin(angle) * NATIVE_MINUTE_RADIUS - half, 6), "y" to fixed(DIAL_CENTER - cos(angle) * NATIVE_MINUTE_RADIUS - half, 6))
    }
    for (line in dial.all("Group[@name='hour-lines']//Line")) {
        for ((side, radius) in listOf("start" to HOUR_LINE_INNER_RADIUS, "end" to HOUR_LINE_OUTER_RADIUS)) {
            val x = line.attr("${side}X").toDouble() - DIAL_CENTER
            val y = line.attr("${side}Y").toDouble() - DIAL_CENTER
            val step = PI / 6
            val angle = (atan2(x, -y) / step).roundToInt() * step
            line.set("${side}X" to fixed(DIAL_CENTER + sin(angle) * radius, 6), "${side}Y" to fixed(DIAL_CENTER - cos(angle) * radius, 6))
        }
    }
}

private fun Element.addDialImage(name: String, image: String): Element =
    add("PartImage", "name" to name, "x" to 0, "y" to 0, "width" to 512, "height" to 512).apply {
        add("Image", "resource" to image)
    }

internal fun configureApexOuterProgressPlacement(face: Element) {
    val scene = face.need("Scene")
    val sections =
        scene.all(
            "ComplicationSlot[@slotId='1' or @slotId='3' or @slotId='10' or @slotId='11'] | Group[starts-with(@name,'inset-outer-')]",
        )
    for (section in sections) {
        val originalWidth = fixed(PROGRESS_RADIUS * 2, 4)
        if (section.one(".//Arc[@width='$originalWidth']") == null) continue
        for (curve in section.all(".//Arc | .//TextCircular")) {
            for (dimension in listOf("width", "height")) {
                curve.set(dimension to fixed(curve.attr(dimension).toDouble() + 2 * PROGRESS_OUTSET, 4))
            }
        }
        for (transform in section.all(".//Ellipse/Transform[@target='x' or @target='y']")) {
            val radius = fixed(PROGRESS_RADIUS, 4)
            val outward = fixed(PROGRESS_RADIUS + PROGRESS_OUTSET, 4)
            transform.set("value" to transform.attr("value").replace("$radius * ", "$outward * "))
        }
        for (icon in section.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]' or Image/@resource='[COMPLICATION.SMALL_IMAGE]']")) {
            val x = icon.attr("x").toDouble() + icon.attr("width").toDouble() / 2 - DIAL_CENTER
            val y = icon.attr("y").toDouble() + icon.attr("height").toDouble() / 2 - DIAL_CENTER
            val shift = PROGRESS_OUTSET / hypot(x, y)
            icon.set("x" to (icon.attr("x").toDouble() + x * shift).roundToInt(), "y" to (icon.attr("y").toDouble() + y * shift).roundToInt())
        }
        // Tick endpoints are moved the same distance by alignOuterProgressTicks, using the new track radius.
    }
}

internal const val APEX_OUTER_ICON_SIZE = 26
internal const val APEX_OUTER_LABEL_SIZE = 22

// Measured from the track centerline endpoint, including the rounded cap.
private const val APEX_CAPTION_GAP_DEGREES = 4

// Keep the tighter placement for insulin providers outside the IOB quadrant.
private const val APEX_INSULIN_ICON_GAP_DEGREES = 5.0

private data class ApexOuterLayout(
    val slot: String,
    val quadrant: String,
    val barRotation: Int,
    val iconGapDegrees: Double,
    val captionLimit: Int,
)

internal fun apexQuadrantRotation(quadrant: String): Int =
    if (quadrant == "upper_left" || quadrant == "lower_right") 3 else 0

// Measure from the fixed track, since the indicator can move away from either end.
// The gap is from the icon center to the track centerline, in degrees.
private val apexOuterLayouts =
    listOf(
        ApexOuterLayout("10", "upper_left", 3, 9.5, 360),
        ApexOuterLayout("1", "upper_right", 6, 7.5, 90),
        ApexOuterLayout("11", "lower_right", 5, 8.5, 180),
        ApexOuterLayout("3", "lower_left", 6, 9.5, 271),
    )

internal fun configureApexOuterLabelsAndAngles(face: Element) {
    val scene = face.need("Scene")
    val radius = PROGRESS_RADIUS + PROGRESS_OUTSET
    for (layout in apexOuterLayouts) {
        val slot = scene.need("ComplicationSlot[@slotId='${layout.slot}']")
        // Rotate the complete quadrant, including icon, text path and all progress styles.
        val inset = slot.all("Complication/Group[@name='inset-complication' or @name='apex-missing-label']")
        val tracks = scene.all("Group[starts-with(@name,'inset-outer-${layout.quadrant}-')]")
        for (group in inset + tracks) {
            group.set("angle" to apexQuadrantRotation(layout.quadrant))
        }
        val progress = "Group[starts-with(@name,'outer-${layout.quadrant}-') or @name='apex-uv-ticks']"
        for (group in slot.all(".//$progress") + scene.all("Group/$progress")) {
            group.set("angle" to layout.barRotation, "pivotX" to 0.5, "pivotY" to 0.5)
        }

        val track = slot.need(".//$progress/PartDraw[@name='full-progress-bar']/Arc")
        val trackStart = track.attr("startAngle").toInt() + layout.barRotation

        fun iconPosition(gap: Double): Pair<Int, Int> {
            val angle = Math.toRadians(trackStart - gap)
            val left = (DIAL_CENTER + radius * sin(angle) - APEX_OUTER_ICON_SIZE / 2.0).roundToInt()
            val top = (DIAL_CENTER - radius * cos(angle) - APEX_OUTER_ICON_SIZE / 2.0).roundToInt()
            return left to top
        }

        // Opposite bars have starts 180� apart. Use the same angular distance
        // from the start of the bar as the corresponding icon across the dial.
        val (iconLeft, iconTop) = iconPosition(layout.iconGapDegrees)
        val insulinGap = if (layout.slot == "3") apexOuterLayouts.first { it.slot == "1" }.iconGapDegrees else APEX_INSULIN_ICON_GAP_DEGREES
        val (insulinLeft, insulinTop) = iconPosition(insulinGap)
        val ageGap = apexOuterLayouts.first { it.slot == "11" }.iconGapDegrees
        val (_, deltaTop) = iconPosition(ageGap)
        for (icon in slot.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]' or Image/@resource='[COMPLICATION.SMALL_IMAGE]']")) {
            icon.all("Transform[@target='x' or @target='y']").forEach(Element::remove)
            icon.set("width" to APEX_OUTER_ICON_SIZE, "height" to APEX_OUTER_ICON_SIZE, "x" to iconLeft, "y" to iconTop)
            val ranged = icon.need("ancestor::Complication").attr("type") == "RANGED_VALUE"
            val fallback = if (layout.slot == "10") "($APEX_DELTA_TITLE ? $deltaTop : $iconTop)" else "$iconTop"
            if (ranged) {
                icon.add("Transform", "target" to "x", "value" to "$APEX_IOB_SOURCE ? $insulinLeft : $iconLeft")
                icon.add("Transform", "target" to "y", "value" to "$APEX_IOB_SOURCE ? $insulinTop : $fallback")
            } else if (layout.slot == "10") {
                icon.add("Transform", "target" to "y", "value" to fallback)
            }
        }
        val anchor = track.attr("endAngle").toInt() + layout.barRotation + APEX_CAPTION_GAP_DEGREES
        for (caption in slot.all(".//TextCircular")) {
            caption.all(".//Font").forEach { it.set("size" to APEX_OUTER_LABEL_SIZE) }
            if (caption.need("ancestor::Complication").attr("type") == "SHORT_TEXT") continue
            // On the lower half the text runs counterclockwise, so its end faces the track.
            if (caption.attr("direction") == "CLOCKWISE") {
                caption.set("startAngle" to anchor, "endAngle" to layout.captionLimit, "align" to "START")
            } else {
                caption.set("startAngle" to layout.captionLimit, "endAngle" to anchor, "align" to "END")
            }
        }
    }
}
