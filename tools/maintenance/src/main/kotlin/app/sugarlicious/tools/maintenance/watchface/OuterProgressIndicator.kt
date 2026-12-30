package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

// The gap style spaces the centers of its two rounded ends by seven degrees.
internal const val OUTER_SEGMENT_GAP = 7

// The indicator has its own rounded ends. Leave only a narrow space around the dot.
internal const val OUTER_INDICATOR_GAP = 6

internal fun configureOuterProgressIndicators(face: Element) {
    val scene = face.need("Scene")
    val apex = face.one("UserConfigurations/ListConfiguration[@id='$APEX_COLOR_STYLE']") != null
    for (group in scene.all("ComplicationSlot//Group[starts-with(@name,'outer-') and contains(@name,'-indicator')]")) {
        val bar = group.need(".//PartDraw[@name='full-progress-bar']/Arc")
        val diameter = bar.need("Stroke | WeightedStroke").attr("thickness")
        val mask = group.need("PartDraw[contains(@name,'value-indicator')]")
        val dot = mask.need("Ellipse")
        val offset = general(diameter.toDouble() / 2)
        for ((axis, dimension) in listOf("x" to "width", "y" to "height")) {
            if (dot.attr(dimension) == diameter) continue
            val oldOffset = general(dot.attr(dimension).toDouble() / 2)
            dot.set(dimension to diameter)
            val position = dot.need("Transform[@target='$axis']")
            position.set("value" to position.attr("value").replace(" - $oldOffset", " - $offset"))
        }

        // Reveal the same painted arc at the dot and on both sides, including the gradient.
        group.one("PartDraw[@renderMode='MASK' and not(@name)]")?.remove()
        mask.set("renderMode" to "MASK")
        mask.all("Arc").forEach(Element::remove)
        dot.one("Stroke | Fill")?.remove()
        dot.add("Fill", "color" to "#FFFFFFFF")
        val position = dot.indicatorAngle()
        mask.addIndicatorSegment(bar, "endAngle", "($position) - $OUTER_INDICATOR_GAP", diameter, apex)
        mask.addIndicatorSegment(bar, "startAngle", "($position) + $OUTER_INDICATOR_GAP", diameter, apex)
        mask.appendChild(dot)
    }

    if (apex) {
        // Only individual marks are visible in tick mode, including Bunt and empty slots.
        val ticks = ".//Group[contains(@name,'-ticks')]"
        scene.all("$ticks/Condition[Compare/PartDraw[@name='progress-track']]").forEach(Element::remove)
        scene.all("$ticks/PartDraw[@name='progress-track']").forEach(Element::remove)
        for (track in scene.all(".//Group[contains(@name,'-available-track') and not(starts-with(@name,'inset-'))]")) {
            val name = track.attr("name")
            val alpha = track.need("Transform[@target='alpha']")
            if (name.endsWith("-available-track-art")) {
                val position = name.substringAfter("outer-").substringBefore("-available-track")
                alpha.set("value" to "[CONFIGURATION.outer_progress_$position] == \"indicator\" ? 255 : 0")
            } else if (!name.contains("-empty-track-")) {
                alpha.set("value" to "0")
            }
        }
        return
    }

    // The full-length fallback track would otherwise show through the two gaps.
    for (alpha in scene.all(".//Group[contains(@name,'-available-track') and not(contains(@name,'-empty-track-'))]/Transform[@target='alpha']")) {
        alpha.set("value" to alpha.attr("value").replace(Regex("""\[CONFIGURATION\.outer_progress_\w+] == "indicator" \|\| """), ""))
    }
}

private fun Element.indicatorAngle(): String {
    // Both coordinate transforms use the same angle, including the alternate age scale.
    val x = need("Transform[@target='x']").attr("value")
    val angles =
        x.split("sin(").drop(1).map { branch ->
            val angle = branch.substringBefore(" * ${Math.PI / 180}")
            // Some value providers wrap the entire radians expression in parentheses.
            val extra = angle.count { it == '(' } - angle.count { it == ')' }
            angle.drop(extra)
        }
    return if (angles.size == 1) angles.single() else "${x.substringBefore(" ? ")} ? ${angles.first()} : ${angles.last()}"
}

internal fun Element.addIndicatorSegment(bar: Element, target: String, boundary: String, diameter: String, clipEmpty: Boolean = false) {
    val start = bar.attr("startAngle")
    val end = bar.attr("endAngle")
    val arc = add("Arc")
    for ((name, value) in bar.attrs()) arc.set(name to value)
    arc.add("Transform", "target" to target, "value" to "clamp($boundary, $start, $end)")
    val visible = if (target == "endAngle") "$boundary > $start" else "$boundary < $end"
    arc.addIndicatorCap(diameter, visible, clipEmpty)
}

internal fun Element.addIndicatorCap(diameter: String, visible: String, clipEmpty: Boolean = true) {
    // A clamped empty arc can still leave a round cap in a mask. Keep it outside the drawing area.
    if (clipEmpty) add("Transform", "target" to "centerX", "value" to "$visible ? ${attr("centerX")} : -${attr("width")}")
    val stroke = add("Stroke", "cap" to "ROUND", "thickness" to diameter, "color" to "#FFFFFFFF")
    stroke.add("Transform", "target" to "color", "value" to "$visible ? #FFFFFFFF : #00000000")
}
