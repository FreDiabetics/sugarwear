package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val PROVIDER_PALETTE = "apex_provider_palette"
private const val PROVIDER_PROGRESS_COLORS = "apex_provider_progress_colors"
private const val WHITE = "#FFFFFFFF"
private const val BUNT_UNDERLAY_PREFIX = "apex-bunt-underlay-"
private const val BUNT_EMPTY_TRACK_PREFIX = "apex-bunt-empty-track-"

private val underlayNames =
    mapOf(
        "10" to listOf("outer-upper_left-available-track", "outer-upper_left-delta-scale"),
        "11" to listOf("outer-lower_right-available-track", "outer-lower_right-age-scale"),
    )

internal fun configureApexProviderPalette(scene: Element) {
    val underlays = prepareBuntUnderlays(scene)
    for (choice in scene.all("ComplicationSlot//Condition[Expressions/Expression[@name='$APEX_PALETTE_EXPRESSION']]")) {
        val artwork = choice.need("Compare[@expression='$APEX_PALETTE_EXPRESSION']/Group").copy()
        artwork.set("name" to "apex-provider-palette")
        val expressions = choice.need("Expressions")
        val expression = expressions.one("Expression[@name='$PROVIDER_PALETTE']") ?: expressions.add("Expression", "name" to PROVIDER_PALETTE)
        expression.textContent = APEX_NATIVE_PALETTE
        val type = choice.need("ancestor::Complication").attr("type")
        val slotId = choice.need("ancestor::ComplicationSlot").attr("slotId")
        val semanticInk = normalColor(slotId, type, WHITE, nativeGlucose = true)
        val valueInk =
            if (slotId == "6" && type == "RANGED_VALUE") {
                normalColor(slotId, type, WHITE, nativeGlucose = true, glucoseTargetInk = WHITE)
            } else {
                semanticInk
            }
        val textInk = "$APEX_DELTA_TITLE ? ${apexUvTones.first()} : ($valueInk)"
        val iconInk = "$APEX_DELTA_TITLE ? ${apexUvTones.last()} : ($semanticInk)"
        for (font in artwork.all(".//Font[@color]")) {
            font.useNeutralPaint("color", WHITE)
            val dateTitle = slotId == "4" && font.one(".//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]") != null
            val ink = if (dateTitle) "($APEX_WEEKDAY_TITLE) ? $RED : ($semanticInk)" else textInk
            font.setApexPaint("color", "true", ink)
        }
        for (image in artwork.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
            image.removeAttribute("tintColor")
            image.one("Transform[@target='tintColor']")?.remove()
            if (image.one("ancestor::Compare[@expression='apex_weather_provider_icon']") == null) {
                image.setApexPaint("tintColor", "($iconInk) != $WHITE", iconInk)
            }
        }
        artwork.addProviderUnderlays(underlays[slotId].orEmpty())
        val ramp =
            when (type) {
                "RANGED_VALUE" -> "RANGED_VALUE"
                "GOAL_PROGRESS" -> "GOAL_PROGRESS"
                else -> null
            }
        for (draw in artwork.all(".//PartDraw[not(contains(@name,'-local-gradient')) and not(@renderMode='MASK')]")) {
            val name = draw.attr("name")
            val active =
                name in setOf("filled-progress", "full-progress-bar", "delta-zero-highlight") ||
                    (name.isEmpty() && draw.one("ancestor::Group[starts-with(@name,'progress-solid-') or starts-with(@name,'progress-gradient-')]") != null) ||
                    name.startsWith("tick-")
            val strokes = draw.all("Arc/Stroke[not(SweepGradient)] | Line/Stroke[not(SweepGradient)]")
            if (strokes.isEmpty()) continue

            val outline = name == "apex-inner-outline"
            val uvTick = name.startsWith("tick-") && draw.one("ancestor::Group[@name='apex-uv-ticks']") != null
            val deltaTick = name.startsWith("delta-tick-") && type == "RANGED_VALUE"
            val buntInk =
                when {
                    uvTick -> apexUvColor(9 - name.substringAfterLast('-').toInt())
                    deltaTick -> {
                        val ink = deltaTickTones[name.substringAfterLast('-').toInt()]
                        "$APEX_DELTA_TITLE ? $ink : ($semanticInk)"
                    }
                    else -> semanticInk
                }
            for (stroke in strokes) {
                val color = if (active || outline) WHITE else "#FF606060"
                stroke.useNeutralPaint("color", color)
                if (active) stroke.setApexPaint("color", "true", semanticInk)
                if (!outline && (!active || uvTick || deltaTick)) {
                    // Inactive tracks and ticks retain their configured opacity and share the provider hue.
                    stroke.setApexPaint("color", APEX_NATIVE_PALETTE, buntInk)
                }
            }
            if (slotId == "10" && type == "RANGED_VALUE" && name == "progress-track") {
                draw.useDeltaTrackGradient()
            }
            if (ramp != null && !outline) draw.useProviderRamp(ramp, if (active) null else APEX_NATIVE_PALETTE)
        }
        val native = choice.add("Compare", "expression" to PROVIDER_PALETTE)
        native.appendChild(artwork)
        choice.insertBefore(native, choice.need("Compare[@expression='$APEX_PALETTE_EXPRESSION']"))
    }
}

private fun prepareBuntUnderlays(scene: Element): Map<String, List<Element>> =
    underlayNames.mapValues { (slot, names) ->
        val empty = scene.need("ComplicationSlot[@slotId='$slot']/Complication[@type='EMPTY']")
        empty.all("Group[starts-with(@name,'$BUNT_EMPTY_TRACK_PREFIX')]").forEach(Element::remove)
        names.map { name ->
            val wrapper = scene.need("Group[@name='inset-$name']")
            wrapper.setBuntTrackAlpha(showInBunt = false)

            // With no provider the gauge still needs a subdued backdrop at its original radius.
            val noData = wrapper.copy().set("name" to "$BUNT_EMPTY_TRACK_PREFIX$name")
            noData.setBuntTrackAlpha(showInBunt = true)
            val track = noData.need("Group[@name='$name']").set("name" to "$BUNT_EMPTY_TRACK_PREFIX$name-art")
            if (name.endsWith("-available-track")) {
                val setting = "[CONFIGURATION.outer_progress_${name.removePrefix("outer-").removeSuffix("-available-track")}]"
                track.need("Transform[@target='alpha']").set("value" to "$setting == \"indicator\" || $setting == \"ticks\" ? 255 : 0")
            }
            for (stroke in noData.all(".//Stroke[@color]")) stroke.useNeutralPaint("color", stroke.attr("color"))
            empty.appendChild(noData)

            wrapper.need("Group[@name='$name']")
        }
    }

private fun Element.setBuntTrackAlpha(showInBunt: Boolean) {
    val transform =
        one("Transform[@target='alpha']") ?: add("Transform", "target" to "alpha").also {
            insertBefore(it, firstChild)
        }
    val condition = if (showInBunt) APEX_NATIVE_PALETTE else "!($APEX_NATIVE_PALETTE)"
    transform.set("value" to "$condition ? 255 : 0")
}

private fun Element.addProviderUnderlays(underlays: List<Element>) {
    val anchor = children().firstOrNull { it.tagName !in setOf("Variant", "Transform") }
    for (underlay in underlays) {
        val copy = underlay.copy().set("name" to "$BUNT_UNDERLAY_PREFIX${underlay.attr("name")}")
        val alpha = copy.need("Transform[@target='alpha']")
        val enabled = alpha.attr("value")
        alpha.set("value" to "$APEX_NATIVE_PALETTE ? ($enabled) : 0")
        insertBefore(copy, anchor)
    }
}

private fun Element.useNeutralPaint(attribute: String, color: String) {
    set(attribute to color)
    one("Transform[@target='$attribute']")?.remove()
}

private val deltaTickTones =
    (0..12).map { index ->
        when (kotlin.math.abs(index - 6)) {
            0, 1 -> apexUvTones.first()
            2, 3 -> apexUvTones[2]
            4, 5 -> apexUvTones[6]
            else -> apexUvTones.last()
        }
    }

private fun Element.useDeltaTrackGradient() {
    val parent = parentNode as Element
    val selection = parent.add("Condition")
    parent.insertBefore(selection, this)
    val condition = "$APEX_DELTA_TITLE && [CONFIGURATION.outer_progress_upper_left] == \"ticks\""
    selection.add("Expressions").add("Expression", "name" to "apex_delta_track").textContent = condition
    val track = copy()
    val arc = track.need("Arc")
    val stroke = arc.need("Stroke")
    stroke.one("Transform[@target='color']")?.remove()
    val tones = deltaTickTones
    stroke.set("color" to WHITE).add(
        "SweepGradient",
        "centerX" to arc.attr("centerX"),
        "centerY" to arc.attr("centerY"),
        "startAngle" to arc.attr("startAngle"),
        "endAngle" to arc.attr("endAngle"),
        "colors" to tones.joinToString(" "),
        "positions" to tones.indices.joinToString(" ") { general(it.toDouble() / tones.lastIndex) },
    )
    selection.add("Compare", "expression" to "apex_delta_track").appendChild(track)
    selection.add("Default").appendChild(this)
}

private fun Element.useProviderRamp(type: String, condition: String?) {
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
    // These provider ramps carry the old solid colors. In Bunt, use the face's
    // own ink for these values, leaving unrelated complication ramps intact.
    val overrides =
        "$APEX_DELTA_TITLE || $GLUCOSE_STATUS || [COMPLICATION.TITLE] == \"Alter\" || " +
            "[COMPLICATION.TITLE] == \"IOB\" || [COMPLICATION.TITLE] == \"COB\""
    val available = "$colors != \"\" && !($overrides)"
    selection.add("Expressions").add("Expression", "name" to PROVIDER_PROGRESS_COLORS).textContent =
        if (condition == null) available else "$condition && ($available)"
    selection.add("Compare", "expression" to PROVIDER_PROGRESS_COLORS).appendChild(ramp)
    selection.add("Default").appendChild(this)
}
