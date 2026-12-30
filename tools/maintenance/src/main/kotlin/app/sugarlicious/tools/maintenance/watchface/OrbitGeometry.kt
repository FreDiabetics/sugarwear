package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// The Ultra Performance preview is 480 px across. Orbit uses a 512-unit canvas.
internal const val ORBIT_MINUTE_INDICES = "orbit_minute_indices"

internal fun configureOrbitGeometry(face: Element) {
    val scene = face.need("Scene")
    val dial = scene.need("Group[@name='dial']")
    val markers = dial.need("Group[@name='minute-markers']")
    markers.children().filter { it.tagName != "Variant" }.forEach(Element::remove)
    markers
        .add("PartImage", "x" to 0, "y" to 0, "width" to 512, "height" to 512, "tintColor" to "[REFERENCE.orbitMinuteInk]")
        .add("Image", "resource" to ORBIT_MINUTE_INDICES)

    configureOrbitDate(dial.need("Group[@name='indices']/Group[@name='date-capsule']"))

    val disc = dial.need("Group[@name='center-disc']")
    val panel = dial.need("Group[@name='upper-graph']/PartImage[@name='graph-panel']")
    val baseline = panel.attr("y").toInt() + panel.attr("height").toInt()
    dial.insertBefore(disc, panel.parentNode)
    disc.all("PartDraw[@name='center-backing'] | PartImage[@name='center-backing']").forEach(Element::remove)
    // A butt-ended 180° stroke with a radius equal to half its thickness
    // fills the lower half-disc up to the straight edge of the graph.
    val radius = 67
    val backing = disc.add("PartDraw", "name" to "center-backing", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
    backing
        .add(
            "Arc",
            "centerX" to 256,
            "centerY" to baseline,
            "width" to radius,
            "height" to radius,
            "startAngle" to 90,
            "endAngle" to 270,
            "direction" to "CLOCKWISE",
        ).add("Stroke", "cap" to "BUTT", "thickness" to radius, "color" to "#FFFFFFFF")
    disc.insertBefore(backing, disc.need("Group[@name='center-disc-graph']"))
    configureOrbitOuterGeometry(scene)
    configureOrbitLowerGeometry(scene)
}

internal fun Element.restoreOrbitGlucoseInk() {
    val slot = one("ComplicationSlot[@slotId='3']") ?: return
    for (white in slot.all(".//*[@name='ambient-glucose-ink']")) {
        white.need("preceding-sibling::*[1]/Variant[@target='alpha']").remove()
        white.remove()
    }
}

internal fun configureOrbitAmbient(scene: Element) {
    scene.restoreOrbitGlucoseInk()
    // The low-power renderer needs the final color on each visible layer.
    scene.all(".//PartImage[@name='$ULTRA_METALLIC_LIGHT']/Variant[@target='angle']").forEach(Element::remove)

    val graph = scene.need("ComplicationSlot[@slotId='18']")
    val glucose = scene.need("ComplicationSlot[@slotId='3']")
    val palette = "PartDraw[@name='orbitPrimary0' or @name='orbitPrimary1' or @name='orbitPrimary2' or @name='orbitCircleTrack']"
    scene.all("$palette/Variant[@target='tintColor']").forEach(Element::remove)
    val inks = scene.all("PartDraw[Reference and not(starts-with(@name,'orbitPrimary') or @name='orbitInsetSurface' or @name='orbitCircleTrack')]")
    for (ink in inks) ink.ambientWhite()
    scene.need("PartDraw[@name='orbitInsetSurface']").ambientWhite("#FF000000")
    for (image in graph.all(".//PartImage[not(@renderMode='MASK' or @name='graph-target-range')]")) {
        image.ambientWhite()
    }
    for (ink in graph.all(".//Group[@name='normal-graph-guide-ink']")) ink.ambientWhite()
    val foreground =
        glucose.all(
            ".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]'] | " +
                ".//Group[@name='round-solid' or @name='round-gradient' or @name='round-goal-solid' or @name='round-goal-gradient']/PartDraw[Arc/Stroke and not(Arc/Stroke/SweepGradient)]",
        )
    for (part in foreground) {
        part.one("Variant[@target='tintColor']")?.remove()
        val white = part.copy().set("name" to "ambient-glucose-ink", "alpha" to 0, "tintColor" to "#FFFFFFFF")
        white.one("Transform[@target='tintColor']")?.remove()
        white.one("Arc/Stroke")?.set("color" to "#FFFFFFFF")
        white.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 255)
        part.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        part.parentNode.insertBefore(white, part.nextSibling)
    }
    for (gradient in glucose.all(".//PartDraw[Arc/Stroke/SweepGradient]")) {
        gradient.one("Variant[@target='tintColor']")?.remove()
        val fade = gradient.one("Variant[@target='alpha']") ?: gradient.add("Variant", "mode" to "AMBIENT", "target" to "alpha")
        fade.set("value" to 0)
    }

    val dial = scene.need("Group[@name='dial']")
    for (indices in dial.all("Group[@name='indices' or @name='minute-markers']")) {
        indices.ambientDim()
    }
    // The offload renderer can draw the backing before it resolves the foreground.
    val backings =
        glucose.all(".//PartDraw[Ellipse and not(@renderMode='MASK')]") +
            dial.all("Group[@name='indices']/Group[@name='date-capsule']/PartDraw[RoundRectangle]")
    for (backing in backings) {
        val fade = backing.one("Variant[@target='alpha']") ?: backing.add("Variant", "mode" to "AMBIENT", "target" to "alpha")
        fade.set("value" to 0)
    }
    scene.one("PartDraw[@name='orbitAmbientProgress']")?.remove()
    scene.configureAmbientLayers(graph, glucose)
}

private fun configureOrbitDate(date: Element) {
    date.need("PartDraw/RoundRectangle").set("x" to 431, "y" to 234, "width" to 50, "height" to 44, "cornerRadiusX" to 5, "cornerRadiusY" to 5)
    date.all("PartText | Condition").forEach(Element::remove)
    // The original uses a separate 25 × 33 image for each digit, including the leading zero.
    for ((place, offset) in listOf("tens" to 433, "ones" to 454)) {
        val condition = date.add("Condition")
        val expressions = condition.add("Expressions")
        val digits = if (place == "tens") 0..3 else 0..9
        val day = if (place == "tens") "floor([DAY] / 10)" else "([DAY] - 10 * floor([DAY] / 10))"
        for (digit in digits) {
            val name = "date_${place}_$digit"
            expressions.add("Expression", "name" to name).textContent = "$day == $digit"
            val image =
                condition
                    .add("Compare", "expression" to name)
                    .add("PartImage", "x" to offset, "y" to 239, "width" to 25, "height" to 34, "tintColor" to "#FFFFFFFF")
            image.add("Transform", "target" to "tintColor", "value" to "[CONFIGURATION.orbitDisplayMode] == \"normal\" ? #FFFFFFFF : [REFERENCE.orbitTertiary0]")
            image.add("Image", "resource" to "orbit_date_$digit")
        }
    }
}

internal data class OrbitTrack(
    val slot: String,
    val axis: Double,
    val rotation: Double,
    private val sourceX: Int,
    private val sourceY: Int,
    private val sourceLimit: Int,
) {
    private val radians = Math.toRadians(rotation)
    val iconX = 256 + (sourceX - 256) * cos(radians) - (sourceY - 256) * sin(radians)
    val iconY = 256 + (sourceX - 256) * sin(radians) + (sourceY - 256) * cos(radians)
    val captionLimit = sourceLimit + rotation
}

private const val ORBIT_TRACK_RADIUS = 221.865
internal const val ORBIT_FRAME_WIDTH = 24.034

// The two quarter rings share straight cuts at x=242 and y=247 on the 480 px dial.
internal const val ORBIT_CURVE_LEFT = 258
internal const val ORBIT_CURVE_TOP = 263
internal const val ORBIT_CURVE_WIDTH = 37.333
internal const val ORBIT_OUTER_CURVE = ORBIT_GRAPH_PANEL_DIAMETER - ORBIT_CURVE_WIDTH

internal val orbitTracks =
    listOf(
        OrbitTrack("10", 315.0, 2.5, 71, 203, 298),
        OrbitTrack("7", 45.0, -2.5, 325, 76, 32),
        OrbitTrack("11", 135.0, 0.5, 441, 309, 119),
    )

private fun configureOrbitOuterGeometry(scene: Element) {
    val frames = scene.need("PartDraw[@name='metallic-outer-progress-frames']")
    for ((index, layout) in orbitTracks.withIndex()) {
        val slot = scene.need("ComplicationSlot[@slotId='${layout.slot}']")
        val track = slot.need(".//PartDraw[@name='full-progress-bar']/Arc")
        val start = track.attr("startAngle")
        val end = track.attr("endAngle")
        val center = (start.toDouble() + end.toDouble()) / 2
        val shift = layout.axis - center
        val diameter = general(ORBIT_TRACK_RADIUS * 2)
        val external = scene.all("Group[contains(@name,'-available-track')]//Arc[@startAngle='$start']")
        val arcs = slot.all(".//Arc") + external + frames.all("Arc")[index]
        if (shift != 0.0) rotateOrbitTrack(slot, arcs, center, shift)
        for (arc in arcs) {
            arc.set("width" to diameter, "height" to diameter)
        }
        val frame = frames.all("Arc")[index].need("Stroke")
        frame.set("thickness" to ORBIT_FRAME_WIDTH)
        // Preserve the inner touch boundary while including the outer edge of the relocated frame.
        val bounds = slot.need("BoundingArc")
        val inner = bounds.attr("width").toDouble() / 2 - bounds.attr("thickness").toDouble()
        val outer = ORBIT_TRACK_RADIUS + frame.attr("thickness").toDouble() / 2
        bounds.set("width" to general(outer * 2), "height" to general(outer * 2), "thickness" to general(outer - inner))
        val key = listOf("upper_left", "upper_right", "lower_right")[index]
        val paint = frame.one("Transform[@target='color']") ?: frame.add("Transform", "target" to "color")
        paint.set("value" to "[CONFIGURATION.outer_progress_$key] == \"indicator\" ? #00000000 : #FF000000")
        for (position in slot.all(".//Ellipse/Transform[@target='x' or @target='y']")) {
            val expression =
                position.attr("value").replace(Regex("""(256 [+-] )\d+(?:\.\d+)? \*""")) {
                    "${it.groupValues[1]}$ORBIT_TRACK_RADIUS *"
                }
            position.set("value" to expression)
        }
        val left = layout.iconX - 13
        val top = layout.iconY - 13
        for (icon in slot.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
            val wrapper = icon.one("ancestor::Group[@name='step-icon-theme-ink']")
            if (wrapper != null) {
                // Keep the entire moving icon inside the tint mask.
                val padding = 7
                val side = 26 + padding * 2
                wrapper.set("x" to (left - padding).roundToInt(), "y" to (top - padding).roundToInt(), "width" to side, "height" to side)
                wrapper.all("PartDraw | PartDraw/Rectangle").forEach { it.set("width" to side, "height" to side) }
                icon.set("x" to padding, "y" to padding)
            } else {
                icon.set("x" to left.roundToInt(), "y" to top.roundToInt())
            }
            icon.set("width" to 26, "height" to 26, "angle" to 0)
            val position = wrapper ?: icon
            val halfSide = position.attr("width").toDouble() / 2
            for ((axis, value) in listOf("x" to layout.iconX, "y" to layout.iconY)) {
                val transform = position.one("Transform[@target='$axis']") ?: position.add("Transform", "target" to axis)
                transform.set("value" to fixed(value - halfSide, 6))
            }
        }
        for (caption in slot.all(".//TextCircular")) {
            caption.set("width" to 391, "height" to 391, "ellipsis" to "FALSE")
            caption.need("Font").set("size" to 23)
            val text = caption.need("ancestor::PartText")
            text.one("Transform[@target='angle']")?.remove()
            val anchor = track.attr("endAngle").toDouble() + 2
            if (caption.attr("direction") == "CLOCKWISE") {
                caption.set("startAngle" to layout.captionLimit, "endAngle" to anchor, "align" to "END")
            } else {
                caption.set("startAngle" to anchor, "endAngle" to layout.captionLimit, "align" to "START")
            }
        }
    }
}

// Rotate the full scale, including the angular constants used by the live
// progress, indicator and gradient expressions. Leave fractions and lengths intact.
private fun rotateOrbitTrack(slot: Element, arcs: List<Element>, center: Double, shift: Double) {
    val first = arcs.first().attr("startAngle").toDouble()
    val last = arcs.first().attr("endAngle").toDouble()
    val angles = mutableSetOf(first, center, last, first + OUTER_SEGMENT_GAP, last - OUTER_SEGMENT_GAP)
    val radians = Math.toRadians(shift)
    val lines = slot.all(".//Group[contains(@name,'-ticks')]/PartDraw/Line")
    for (line in lines) {
        val x = line.attr("endX").toDouble() - 256
        val y = line.attr("endY").toDouble() - 256
        val angle = Math.toDegrees(atan2(x, -y))
        angles.add(fixed(if (angle < 0) angle + 360 else angle, 3).toDouble())
        for (endpoint in listOf("start", "end")) {
            val dx = line.attr("${endpoint}X").toDouble() - 256
            val dy = line.attr("${endpoint}Y").toDouble() - 256
            line.set(
                "${endpoint}X" to fixed(256 + dx * cos(radians) - dy * sin(radians), 6),
                "${endpoint}Y" to fixed(256 + dx * sin(radians) + dy * cos(radians), 6),
            )
        }
    }
    for (arc in arcs + slot.all("BoundingArc | .//SweepGradient")) {
        for (key in listOf("startAngle", "endAngle")) {
            arc.set(key to general(arc.attr(key).toDouble() + shift))
        }
    }
    val numbers = Regex("""(?<![.\d])\d+(?:\.\d+)?(?![.\d])""")
    for (transform in slot.all(".//Arc/Transform | .//Ellipse/Transform | .//PartDraw/Transform[@target='alpha'] | .//Stroke/Transform[@target='color']")) {
        val adjusted =
            numbers.replace(transform.attr("value")) { match ->
                val number = match.value.toDouble()
                if (number in angles) general(number + shift) else match.value
            }
        transform.set("value" to adjusted)
    }
}

private fun configureOrbitLowerGeometry(scene: Element) {
    val circle = scene.need("ComplicationSlot[@slotId='3']")
    // 149 px backing and 55..68 px ring radii, measured on the 480 px screen.
    circle.need("BoundingOval").set("x" to 66, "y" to 286, "width" to 160, "height" to 160)
    circle.all(".//Ellipse[@width='162' or @width='166' or @width='160']").forEach { it.set("x" to 66, "y" to 286, "width" to 160, "height" to 160) }
    for (arc in circle.all(".//Arc")) {
        arc.set("centerX" to 146, "centerY" to 366, "width" to 131.2, "height" to 131.2)
        arc.need("Stroke").set("thickness" to "13.87")
        val layer = arc.parentNode as Element
        if (layer.hasAttribute("pivotX")) {
            layer.set("pivotX" to 146.0 / 512, "pivotY" to 366.0 / 512)
        }
    }
    val glucose =
        circle
            .need("Complication[@type='RANGED_VALUE']//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']/Transform[@target='width']")
            .attr("value")
            .substringBefore(" ? ")
    for (part in circle.all(".//PartText")) {
        val width = part.attr("width").toInt()
        part.set("x" to 146 - width / 2)
        val font = part.need(".//Font")
        val title = part.one(".//Parameter[@expression='[COMPLICATION.TITLE]']") != null
        font.set("size" to if (title) 22 else 36)
        if (part.need("ancestor::Complication").attr("type") == "RANGED_VALUE") {
            part.set("y" to if (title) 366 else 324)
            if (title) {
                part.need("Transform[@target='alpha']").set("value" to "$glucose || [COMPLICATION.TITLE] == \"Signalverlust\" ? 0 : 255")
            } else {
                val single = "($glucose || [COMPLICATION.TITLE] == \"\")"
                part.set("height" to 64)
                part.need("Text").set("isAutoSize" to "FALSE", "maxLines" to 1)
                font.set("size" to 49)
                for ((key, value) in mapOf("x" to "90 : 100", "y" to "334 : 317", "width" to "112 : 92")) {
                    part.need("Transform[@target='$key']").set("value" to "$single ? $value")
                }
                val size = font.one("Transform[@target='size']") ?: font.add("Transform", "target" to "size")
                size.set("value" to "$single ? (textLength([COMPLICATION.TEXT]) > 3 ? 36 : 49) : 36")
            }
        }
    }
    for (image in circle.all(".//PartImage")) {
        val size = image.attr("width").toInt()
        when (size) {
            162, 166, 160 -> image.set("x" to 66, "y" to 286, "width" to 160, "height" to 160)
            91 -> image.set("x" to 101, "y" to 321)
            25 -> image.set("x" to 134, "y" to 311)
            26, 30, 34 -> {
                image.set("x" to 129, "y" to 403, "width" to 34, "height" to 34)
                for ((key, value) in mapOf("x" to 109, "y" to 383, "width" to 74, "height" to 74)) {
                    val transform = image.one("Transform[@target='$key']") ?: continue
                    transform.set("value" to "${transform.attr("value").substringBefore(" ? ")} ? $value : ${image.attr(key)}")
                }
            }
        }
    }
    for (id in listOf("4", "5")) {
        val slot = scene.need("ComplicationSlot[@slotId='$id']")
        val outer = id == "4"
        val diameter = if (outer) ORBIT_OUTER_CURVE else 192.0
        val radius = diameter / 2
        val thickness = ORBIT_CURVE_WIDTH
        val size = if (outer) 23 else 22
        val font = if (outer) 25 else 24
        val start = if (outer) 150 else 144
        val iconAngle = if (outer) 158 else 156
        slot.need("BoundingArc").set("width" to diameter + thickness, "height" to diameter + thickness, "thickness" to thickness)
        for (arc in slot.all(".//Arc")) {
            arc.set("width" to diameter, "height" to diameter)
            val backing = arc.need("Stroke").attr("cap") == "BUTT"
            arc.need("Stroke").set("thickness" to if (backing) thickness else 17.07)
            if (backing) {
                arc.set("startAngle" to 90, "endAngle" to 180)
                val draw = arc.need("ancestor::PartDraw")
                val parent = draw.need("..")
                val group =
                    if (parent.tagName == "Group") {
                        parent
                    } else {
                        val wrapper = parent.add("Group", "name" to "curved-image-backing", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
                        parent.insertBefore(wrapper, draw)
                        wrapper.appendChild(draw)
                        wrapper
                    }
                group.one("PartDraw[@name='curved-edge-mask']")?.remove()
                val mask = group.add("PartDraw", "name" to "curved-edge-mask", "renderMode" to "MASK", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
                mask
                    .add("Rectangle", "x" to ORBIT_CURVE_LEFT, "y" to ORBIT_CURVE_TOP, "width" to 512 - ORBIT_CURVE_LEFT, "height" to 512 - ORBIT_CURVE_TOP)
                    .add("Fill", "color" to "#FFFFFFFF")
            }
        }
        for (caption in slot.all(".//TextCircular")) {
            caption.set("width" to diameter, "height" to diameter, "endAngle" to 94)
            caption.need("Font").set("size" to font)
            if (caption.attr("align") == "START") caption.set("startAngle" to start)
            if (caption.attr("align") == "CENTER") caption.set("startAngle" to 176)
        }
        for (image in slot.all(".//PartImage")) {
            val icon = image.attr("name") == "curved-complication-icon"
            val angle = if (icon) iconAngle else 135
            val radians = Math.toRadians(angle.toDouble())
            val width = if (icon) size else 32
            image.set(
                "width" to width,
                "height" to width,
                "angle" to angle - 180,
                "x" to (256 + radius * sin(radians) - width / 2.0).roundToInt(),
                "y" to (256 - radius * cos(radians) - width / 2.0).roundToInt(),
            )
        }
        val centered = slot.need(".//Group[@name='centered-curved-complication-content']/Transform[@target='angle']")
        val length = "(textLength([COMPLICATION.TEXT]) + ([COMPLICATION.TITLE] != null && textLength([COMPLICATION.TITLE]) > 0 ? 1 + textLength([COMPLICATION.TITLE]) : 0))"
        val advance = fixed(Math.toDegrees(font * 0.5 / radius), 2)
        centered.set("value" to "${135 - (start + iconAngle) / 2.0} + clamp($length * $advance, 0, ${start - 94}) / 2")
    }
}
