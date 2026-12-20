package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val PROVIDER_PALETTE = "apex_provider_palette"
private const val PROVIDER_PROGRESS_COLORS = "apex_provider_progress_colors"
private const val WHITE = "#FFFFFFFF"

internal fun configureApexProviderPalette(scene: Element) {
    for (choice in scene.all("ComplicationSlot//Condition[Expressions/Expression[@name='$APEX_PALETTE_EXPRESSION']]")) {
        val artwork = choice.need("Compare[@expression='$APEX_PALETTE_EXPRESSION']/Group").copy()
        artwork.set("name" to "apex-provider-palette")
        val expressions = choice.need("Expressions")
        val expression = expressions.one("Expression[@name='$PROVIDER_PALETTE']") ?: expressions.add("Expression", "name" to PROVIDER_PALETTE)
        expression.textContent = APEX_NATIVE_PALETTE
        for (font in artwork.all(".//Font[@color]")) font.useNeutralPaint("color", WHITE)
        for (image in artwork.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
            image.removeAttribute("tintColor")
            image.one("Transform[@target='tintColor']")?.remove()
        }
        val type = choice.need("ancestor::Complication").attr("type")
        val ramp =
            when (type) {
                "RANGED_VALUE" -> "RANGED_VALUE"
                "GOAL_PROGRESS" -> "GOAL_PROGRESS"
                else -> null
            }
        for (draw in artwork.all(".//PartDraw[not(contains(@name,'-local-gradient')) and not(@renderMode='MASK')]")) {
            val name = draw.attr("name")
            val active =
                name in setOf("filled-progress", "full-progress-bar", "value-indicator", "cgm-value-indicator", "delta-zero-highlight") ||
                    (name.isEmpty() && draw.one("ancestor::Group[starts-with(@name,'progress-solid-') or starts-with(@name,'progress-gradient-')]") != null) ||
                    name.startsWith("tick-")
            val strokes = draw.all("Arc/Stroke[not(SweepGradient)] | Line/Stroke[not(SweepGradient)]")
            for (stroke in strokes) {
                val color = if (active || name == "apex-inner-outline") WHITE else "#FF606060"
                stroke.useNeutralPaint("color", color)
            }
            if (ramp != null && active && strokes.isNotEmpty()) draw.useProviderRamp(ramp)
        }
        val native = choice.add("Compare", "expression" to PROVIDER_PALETTE)
        native.appendChild(artwork)
        choice.insertBefore(native, choice.need("Compare[@expression='$APEX_PALETTE_EXPRESSION']"))
    }
}

private fun Element.useNeutralPaint(attribute: String, color: String) {
    set(attribute to color)
    one("Transform[@target='$attribute']")?.remove()
}

private fun Element.useProviderRamp(type: String) {
    val colors = "[COMPLICATION.${type}_COLORS]"
    val ramp = copy()
    for (stroke in ramp.all("Arc/Stroke[not(SweepGradient)] | Line/Stroke[not(SweepGradient)]")) {
        val shape = stroke.parentNode as Element
        shape.add(
            "WeightedStroke",
            "colors" to colors,
            "thickness" to stroke.attr("thickness", "1"),
            "cap" to stroke.attr("cap", "BUTT"),
            "interpolate" to "[COMPLICATION.${type}_COLORS_INTERPOLATE]",
        )
        stroke.remove()
    }
    val parent = parentNode as Element
    val selection = parent.add("Condition")
    parent.insertBefore(selection, this)
    selection.add("Expressions").add("Expression", "name" to PROVIDER_PROGRESS_COLORS).textContent = "$colors != \"\""
    selection.add("Compare", "expression" to PROVIDER_PROGRESS_COLORS).appendChild(ramp)
    selection.add("Default").appendChild(this)
}
