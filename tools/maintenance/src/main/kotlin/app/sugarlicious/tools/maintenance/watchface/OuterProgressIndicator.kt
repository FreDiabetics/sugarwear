package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

// The gap style spaces the centers of its two rounded ends by seven degrees.
internal const val OUTER_SEGMENT_GAP = 7

internal fun configureOuterProgressIndicators(face: Element) {
    val scene = face.need("Scene")
    for (group in scene.all("ComplicationSlot//Group[starts-with(@name,'outer-') and contains(@name,'-indicator')]")) {
        val bar = group.need(".//PartDraw[@name='full-progress-bar']/Arc")
        val diameter = bar.need("Stroke | WeightedStroke").attr("thickness")
        val dot = group.need("PartDraw[contains(@name,'value-indicator')]/Ellipse")
        dot.one("Stroke")?.let { outline ->
            val oldOffset = general(dot.attr("width").toDouble() / 2)
            val offset = general(diameter.toDouble() / 2)
            dot.set("width" to diameter, "height" to diameter)
            for (position in dot.all("Transform")) {
                position.set("value" to position.attr("value").replace(" - $oldOffset", " - $offset"))
            }
            val fill = dot.add("Fill", "color" to outline.attr("color"))
            outline.one("Transform[@target='color']")?.let(fill::appendChild)
            outline.remove()
        }

        // Keep the original sweep and provider colors continuous across both visible segments.
        group.one("PartDraw[@renderMode='MASK']")?.remove()
        val mask = group.add("PartDraw", "renderMode" to "MASK", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        val position = dot.indicatorAngle()
        mask.addIndicatorSegment(bar, "endAngle", "($position) - $OUTER_SEGMENT_GAP", diameter)
        mask.addIndicatorSegment(bar, "startAngle", "($position) + $OUTER_SEGMENT_GAP", diameter)
        val center = dot.copy()
        center.need("Fill").remove()
        center.add("Fill", "color" to "#FFFFFFFF")
        mask.appendChild(center)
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

private fun Element.addIndicatorSegment(bar: Element, target: String, boundary: String, diameter: String) {
    val start = bar.attr("startAngle")
    val end = bar.attr("endAngle")
    val arc = add("Arc")
    for ((name, value) in bar.attrs()) arc.set(name to value)
    arc.add("Transform", "target" to target, "value" to "clamp($boundary, $start, $end)")
    val visible = if (target == "endAngle") "$boundary > $start" else "$boundary < $end"
    val stroke = arc.add("Stroke", "cap" to "ROUND", "thickness" to diameter, "color" to "#FFFFFFFF")
    stroke.add("Transform", "target" to "color", "value" to "$visible ? #FFFFFFFF : #00000000")
}
