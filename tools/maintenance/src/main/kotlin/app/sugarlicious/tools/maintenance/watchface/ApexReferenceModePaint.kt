package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val APEX_REFERENCE_DIAL =
    "($APEX_BLACK_STYLE || $APEX_NORMAL_STYLE || " +
        "($APEX_METALLIC_STYLE && [CONFIGURATION.$APEX_METALLIC_ACCENT.0] != $METALLIC_BUNT_SWATCH))"
internal const val APEX_OUTER_REFERENCE_INK = "[REFERENCE.apexOuterReferenceInk]"
internal const val APEX_SOLID_SAGE = "($APEX_NORMAL_STYLE && [CONFIGURATION.$APEX_SOLID_ACCENT.0] == #FFE1ECE9)"
internal const val APEX_SOLID_WHITE = "($APEX_NORMAL_STYLE && [CONFIGURATION.$APEX_SOLID_ACCENT.0] == #FFF5F7F6)"
private const val INNER_ICON_INK = "[REFERENCE.apexInnerReferenceIcon]"
private const val INNER_TREND_INK = "($APEX_NORMAL_STYLE ? #FFFAFAFA : $INNER_ICON_INK)"
private const val WHILE_OTHER_PROVIDER = "($APEX_REFERENCE_DIAL && !($GLUCOSE_STATUS))"
private const val OUTER_SLOT = "ComplicationSlot[@slotId='1' or @slotId='3' or @slotId='10' or @slotId='11']"

// Ultra tints a #373737 track with the middle swatch. On black this is equivalent to 55/255 opacity.
internal const val APEX_OUTER_TRACK_ALPHA = "($APEX_REFERENCE_DIAL ? 255 : ($APEX_AMOLED_STYLE ? 55 : 77))"
private const val INNER_SLOT = "ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']"
private const val NON_PROVIDER = "not(ancestor::Group[@name='apex-provider-palette'])"
private const val SOLID_PAINT = "not(SweepGradient) and not(ancestor::PartDraw[@renderMode='MASK' or @name='apex-inner-outline' or contains(@name,'-local-gradient')])"

internal fun configureApexReferenceModePaint(scene: Element) {
    // The outer scale follows the dial foreground. The inner readouts sit on their own dark or saturated backings.
    for (slot in scene.all("$OUTER_SLOT | $INNER_SLOT")) {
        val inner = slot.attr("slotId") in setOf("4", "5", "6")
        configureApexAmoledPaint(slot, inner)
        val ink = if (inner) "[REFERENCE.apexInnerReferenceValue]" else APEX_OUTER_REFERENCE_INK
        val icons = if (inner) "(($APEX_SOLID_WHITE || $APEX_SOLID_SAGE) ? #FFFFFFFF : $INNER_ICON_INK)" else ink
        slot.all(".//Font[$NON_PROVIDER]").forEach { it.applyReferenceModeInk("color", ink) }
        for (stroke in slot.all(".//Stroke[$NON_PROVIDER and $SOLID_PAINT]")) {
            val track = stroke.one("ancestor::PartDraw[starts-with(@name,'remainder-') or starts-with(@name,'remaining-') or @name='zero-track']")
            val glucoseRing =
                slot.attr("slotId") == "6" &&
                    stroke.one("ancestor::Group[@name='glucose-ring' or @name='progress-gap-6' or @name='progress-fill-6']") != null
            val paint =
                when {
                    glucoseRing -> INNER_TREND_INK
                    track != null && !inner -> "[REFERENCE.apexOuterTrackInk]"
                    else -> ink
                }
            stroke.applyReferenceModeInk("color", paint)
            if (track != null && !inner) {
                val alpha = track.need("Transform[@target='alpha']")
                alpha.set("value" to alpha.attr("value").replace(" ? 77 : 0", " ? $APEX_OUTER_TRACK_ALPHA : 0"))
            }
        }
        for (icon in slot.all(".//PartImage[$NON_PROVIDER and (@tintColor or Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]')]")) {
            val bottomRangedIcon =
                slot.attr("slotId") == "6" &&
                    icon.one("ancestor::Complication[@type='RANGED_VALUE']") != null &&
                    icon.one("Image[@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']") != null
            if (bottomRangedIcon) {
                icon.applyReferenceModeInk("tintColor", INNER_TREND_INK)
            } else {
                icon.applyReferenceModeInk("tintColor", icons)
            }
        }
    }

    // The short text icons and titles use the second color of the inner palette.
    for (shortText in scene.all("$INNER_SLOT/Complication[@type='SHORT_TEXT']")) {
        val titles = shortText.all(".//Font[$NON_PROVIDER and .//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]]")
        val icons = shortText.all(".//PartImage[$NON_PROVIDER and Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
        for (element in titles + icons) {
            val attribute = if (element.tagName == "Font") "color" else "tintColor"
            val ink = "($APEX_NORMAL_STYLE ? #FFFAFAFA : ($APEX_REFERENCE_DIAL ? $INNER_ICON_INK : [REFERENCE.apexAmoledDetailAccent]))"
            element.set(attribute to "[REFERENCE.apexAmoledDetailAccent]")
            element.need("Transform[@target='$attribute']").set("value" to "($APEX_SOLID_WHITE || $APEX_SOLID_SAGE) ? #FFFFFFFF : ($ink)")
        }
    }

    val scales = "Group[contains(@name,'-available-track') or contains(@name,'-delta-scale') or contains(@name,'-age-scale') or @name='battery-graph']"
    scene
        .all(".//$scales//Stroke[not(ancestor::ComplicationSlot) and $SOLID_PAINT]")
        .forEach { it.applyReferenceModeInk("color", APEX_OUTER_REFERENCE_INK) }
}

internal fun keepApexReadoutsVisible(scene: Element) {
    // Keep the icon layout in both modes. The old text-only layout would overlap the icons.
    scene.all("ComplicationSlot").forEach { it.ambientDim() }
    val inner = scene.all("$INNER_SLOT")
    for (slot in inner) {
        slot
            .all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']/Variant[@mode='AMBIENT' and @target='alpha']")
            .forEach(Element::remove)
    }
    val bottom = scene.need("ComplicationSlot[@slotId='6']")
    bottom
        .all(".//Condition[Compare/Group[@name='inner-bottom-title-ambient']] | .//PartText[@alpha='0' and Variant[@mode='AMBIENT' and @target='alpha' and @value='255']]")
        .forEach(Element::remove)
    bottom.all(".//PartText/Variant[@mode='AMBIENT' and @target='alpha' and @value='0']").forEach(Element::remove)
    scene
        .all(".//Group[contains(@name,'-delta-scale') or contains(@name,'-age-scale') or contains(@name,'-available-track')]/Variant[@mode='AMBIENT' and @target='alpha']")
        .forEach(Element::remove)
}

// Multicolor weather artwork can retain its original pixels even with a white tint.
internal fun configureWhiteApexWeatherIcons(scene: Element) {
    val weather = "$INNER_SLOT/Complication[@type='SHORT_TEXT']//Group[@name='apex-normal-palette']//Condition[Expressions/Expression[@name='apex_weather_provider_icon']]"
    for (condition in scene.all(weather)) {
        val icon = condition.need("Default/PartImage")
        val parent = condition.parentNode as Element
        val selection = parent.add("Condition")
        parent.insertBefore(selection, condition)
        val predicate = condition.need("Expressions/Expression[@name='apex_weather_provider_icon']").textContent
        selection.add("Expressions").add("Expression", "name" to "white_weather_icon").textContent =
            "($APEX_SOLID_WHITE || $APEX_SOLID_SAGE) && ($predicate)"
        val width = icon.attr("width")
        val height = icon.attr("height")
        val group =
            selection
                .add("Compare", "expression" to "white_weather_icon")
                .add("Group", "name" to "white-weather-mask", "x" to icon.attr("x"), "y" to icon.attr("y"), "width" to width, "height" to height)
        val bounds = arrayOf("x" to 0, "y" to 0, "width" to width, "height" to height)
        group.add("PartDraw", *bounds).add("Rectangle", *bounds).add("Fill", "color" to "#FFFFFFFF")
        group.add("PartImage", *bounds, "renderMode" to "MASK").add("Image", "resource" to "[COMPLICATION.MONOCHROMATIC_IMAGE]")
        selection.add("Default").appendChild(condition)
    }
}

private fun configureApexAmoledPaint(slot: Element, inner: Boolean) {
    val palette = if (inner) "apexAmoledDetailInk" else "apexComplicationInk"

    fun tone(role: Int) = "[REFERENCE.$palette$role]"
    val normal = ".//Group[@name='apex-normal-palette']"
    for (font in slot.all("$normal//Font[.//Parameter]")) {
        val title = font.one(".//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]") != null
        val short = font.one("ancestor::Complication[@type='SHORT_TEXT']") != null
        val role =
            when {
                inner && title -> 1
                !inner && short -> 2
                else -> 0
            }
        font.setApexPaint("color", APEX_AMOLED_STYLE, tone(role))
    }
    for (icon in slot.all("$normal//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
        val short = icon.one("ancestor::Complication[@type='SHORT_TEXT']") != null
        val role =
            if (inner) {
                1
            } else if (short) {
                2
            } else {
                0
            }
        icon.setApexPaint("tintColor", APEX_AMOLED_STYLE, tone(role))
    }
    for (stroke in slot.all("$normal//Stroke[$SOLID_PAINT]")) {
        val track = stroke.one("ancestor::PartDraw[starts-with(@name,'remainder-') or starts-with(@name,'remaining-') or @name='zero-track' or @alpha='55'] | ancestor::Group[starts-with(@name,'progress-gap-')]")
        stroke.setApexPaint("color", APEX_AMOLED_STYLE, tone(if (track != null) 1 else 2))
    }
    for (draw in slot.all("$normal//PartDraw[contains(@name,'-local-gradient') and .//SweepGradient]")) {
        val sweep = draw.need(".//SweepGradient")
        // The base arc uses the strong color. The light color fades to transparent across it.
        sweep.set("colors" to sweep.attr("colors").replace("#B2FFFFFF", "#FFFFFFFF"))
        val tint = draw.one("Transform[@target='tintColor']") ?: draw.add("Transform", "target" to "tintColor").also { draw.insertBefore(it, draw.firstChild) }
        tint.set("value" to "$APEX_AMOLED_STYLE ? ${tone(0)} : #B2FFFFFF")
    }
}

internal fun clearApexReferenceModePaint(scene: Element) {
    val old = "($APEX_REFERENCE_COLORS && !($APEX_NATIVE_PALETTE))"
    scene.rewriteAttributes { it.replace("[REFERENCE.apexReferencePaintMode] == #FFFFFFFF", APEX_REFERENCE_DIAL).replace(old, APEX_REFERENCE_DIAL) }
    scene.all(".//Group[@name='$OUTER_UNDERLAY' or @name='$AMOLED_UNDERLAY']").forEach(Element::remove)
    scene.all(".//Transform[@target='thickness' and (contains(@value,'$APEX_AMOLED_STYLE') or contains(@value,'$APEX_COLORED_RING'))]").forEach(Element::remove)
    scene.all(".//Group[contains(@name,'-ticks')]//PartDraw/Line/Transform[@target='startX' or @target='startY']").forEach(Element::remove)
    val carriers = "PartDraw[@name='apexReferencePaintMode' or @name='apexMinorReferenceInk']"
    scene.all(carriers).forEach(Element::remove)
    for (alpha in scene.all(".//PartDraw/Transform[@target='alpha' and contains(@value,'$APEX_REFERENCE_DIAL ? 255 :')]")) {
        alpha.set("value" to alpha.attr("value").replace(APEX_OUTER_TRACK_ALPHA, "77").replace("($APEX_REFERENCE_DIAL ? 255 : 77)", "77"))
    }
    for (transform in scene.all(".//Transform[@target='color' or @target='tintColor']")) {
        val active = "$APEX_NORMAL_STYLE ? #FFFAFAFA : ("
        val expression = transform.attr("value").replace(" && [REFERENCE.apexAmbientProgress] == 0", "")
        val value = if (expression.startsWith(active)) expression.removePrefix(active).removeSuffix(")") else expression
        if (!value.hasReferenceModeInk()) continue
        val prior = value.substringAfter(" : (").dropLast(1)
        val paint = transform.parentNode as Element
        if (prior == paint.attr(transform.attr("target")).ifBlank { "#FFFFFFFF" }) {
            transform.remove()
        } else {
            transform.set("value" to prior)
        }
    }
}

private fun String.hasReferenceModeInk(): Boolean =
    startsWith("$APEX_REFERENCE_DIAL ? ") ||
        startsWith("$WHILE_OTHER_PROVIDER ? ") ||
        startsWith("($APEX_REFERENCE_DIAL || ($APEX_METALLIC_SAGE)) ? ")

private fun Element.applyReferenceModeInk(attribute: String, ink: String) {
    val existing = one("Transform[@target='$attribute']")
    val prior = existing?.attr("value")?.ifBlank { attr(attribute) } ?: attr(attribute)
    if (prior.hasReferenceModeInk()) return
    val condition = if (prior.startsWith("($GLUCOSE_STATUS) ? ")) WHILE_OTHER_PROVIDER else APEX_REFERENCE_DIAL
    val transform = existing ?: add("Transform", "target" to attribute).also { insertBefore(it, firstChild) }
    transform.set("value" to "$condition ? $ink : (${prior.ifBlank { "#FFFFFFFF" }})")
}

private const val OUTER_UNDERLAY = "apex-outer-underlay"
private const val TICK_RAIL = "apex-tick-rail"
private const val AMOLED_UNDERLAY = "apex-amoled-underlay"
private const val OUTER_TRACK_COLOR = "[REFERENCE.apexOuterTrackInk]"
private const val OUTER_TICK_WIDTH = 6.08
private const val SAGE_TICK_WIDTH = 6.4
private const val AMOLED_TICK_WIDTH = 6.2519

private data class TrackPaint(
    val ink: String,
    val alpha: String,
)

// Ultra Analog's multicolor dial uses provider-specific base colors instead of a common dial ink.
private fun providerTrackPaint(slotId: String, type: String): TrackPaint {
    val title = "[COMPLICATION.TITLE]"
    val steps = "$title == \"Schritte\" || $title == \"Steps\""
    val battery = "$title == \"Akku\" || $title == \"Battery\""
    val sources = mutableListOf(steps to "#FF064222", battery to "#FF09181D")
    if (slotId == "1" && type == "GOAL_PROGRESS") sources += "true" to "#FF064222"
    if (slotId == "1" && type == "RANGED_VALUE") {
        val untitled = "$title == \"\" && [COMPLICATION.RANGED_VALUE_MIN] == 0"
        sources += APEX_UV_SOURCE to "#FF282949"
        sources += "$untitled && [COMPLICATION.RANGED_VALUE_MAX] > 100" to "#FF064222"
        sources += "$untitled && [COMPLICATION.RANGED_VALUE_MAX] == 100" to "#FF09181D"
    }
    val fallback = normalColor(slotId, type, "#FF606060", nativeGlucose = true)
    val ink = sources.foldRight(fallback) { (test, color), other -> "($test) ? $color : ($other)" }
    val known = sources.joinToString(" || ") { "(${it.first})" }
    return TrackPaint(ink, "($known) ? 255 : 77")
}

// Reuse the full indicator arc, including its rounded ends, outside the foreground mask.
private fun Element.addAmoledUnderlay(track: Element) {
    val layer = (parentNode as Element).add("Group", *attrs().map { it.key to it.value }.toTypedArray())
    layer.set("name" to AMOLED_UNDERLAY)
    parentNode.insertBefore(layer, this)
    for (transform in all("Transform | Variant")) {
        layer.appendChild(transform.copy())
    }
    val draw = layer.add("PartDraw", "x" to 0, "y" to 0, "width" to 512, "height" to 512, "alpha" to 255)
    draw.add("Transform", "target" to "alpha", "value" to "$APEX_AMOLED_STYLE ? 255 : 0")
    val arc = draw.add("Arc", *track.attrs().map { it.key to it.value }.toTypedArray())
    val stroke = track.need("Stroke | WeightedStroke")
    arc.add("Stroke", "cap" to stroke.attr("cap"), "thickness" to stroke.attr("thickness"), "color" to "#FF000000")
}

// Each visible scale owns its backing. An indicator mask must only cut the foreground, not the backing.
internal fun configureApexOuterUnderlays(scene: Element) {
    val slots = scene.all(OUTER_SLOT)
    scene.all("Group[starts-with(@name,'$TICK_RAIL-')]").forEach(Element::remove)
    for (slot in slots) {
        scene.addApexTickRail(slot)
        for (complication in slot.all("Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']")) {
            val provider = complication.need(".//Group[@name='apex-provider-palette']")
            val paint = providerTrackPaint(slot.attr("slotId"), complication.attr("type"))
            for (draw in provider.all("Group[contains(@name,'-gap')]/Condition/Default/PartDraw[starts-with(@name,'remainder-')]")) {
                val alpha = draw.need("Transform[@target='alpha']")
                alpha.set("value" to alpha.attr("value").replace(" ? 77 : 0", " ? (${paint.alpha}) : 0"))
                val color = draw.need("Arc/Stroke/Transform[@target='color']")
                color.set("value" to "$APEX_NATIVE_PALETTE ? (${paint.ink}) : #FF606060")
            }
        }
        for (group in slot.all(".//Group[starts-with(@name,'outer-') or @name='apex-uv-ticks']")) {
            group.configureOuterUnderlay(slot.attr("slotId"))
        }
        val sageTicks = slot.all(".//Group[contains(@name,'-ticks')]//PartDraw/Line/Stroke").toSet()
        val sageWidth = "$APEX_COLORED_RING ? ${fixed(SAGE_TICK_WIDTH / APEX_INSET_SCALE, 6)} : $SAGE_TICK_WIDTH"
        for (stroke in slot.all(".//Line/Stroke | .//Line/WeightedStroke")) {
            stroke.set("thickness" to OUTER_TICK_WIDTH)
            val width = "$APEX_AMOLED_STYLE ? $AMOLED_TICK_WIDTH : $OUTER_TICK_WIDTH"
            stroke.add("Transform", "target" to "thickness", "value" to if (stroke in sageTicks) sageWidth else width)
        }
    }
}

private fun Element.configureOuterUnderlay(slotId: String) {
    val group = this
    val name = group.attr("name")
    val indicator = name.endsWith("-indicator")
    val ticks = name.endsWith("-ticks")
    val gap = name.endsWith("-gap")
    if (!indicator && !ticks && !gap) return
    val provider = group.one("ancestor::Group[@name='apex-provider-palette']") != null
    val cgm = name.endsWith("-cgm-ticks")
    if (ticks && provider && cgm) {
        group.configureSageTicks()
        return
    }
    // Samsung's UV scale displays the entire spectrum, including when a single mark grows.
    if (name == "apex-uv-ticks") {
        for (tick in group.all(".//PartDraw[Line]")) {
            val alpha = tick.need("Transform[@target='alpha']")
            val selected = alpha.attr("value").substringBefore(" ? 255")
            alpha.set("value" to "$APEX_AMOLED_STYLE ? ($selected ? 255 : 0) : 255")
        }
    }
    val track =
        if (indicator) {
            group.need(".//PartDraw[@name='full-progress-bar']/Arc")
        } else {
            val bar = if (name == "apex-uv-ticks") "outer-upper_right-indicator" else name.substringBeforeLast("-") + "-indicator"
            group.need("../Group[@name='$bar']//PartDraw[@name='full-progress-bar']/Arc")
        }
    if (group.one("ancestor::Group[@name='apex-normal-palette']") != null) group.addAmoledUnderlay(track)
    if (gap) return
    val layer = group.copy().set("name" to OUTER_UNDERLAY)
    layer.all("*[not(self::Transform or self::Variant)]").forEach(Element::remove)
    group.parentNode.insertBefore(layer, group)
    val paint =
        if (provider) {
            providerTrackPaint(slotId, group.need("ancestor::Complication").attr("type"))
        } else {
            TrackPaint(OUTER_TRACK_COLOR, APEX_OUTER_TRACK_ALPHA)
        }

    fun Element.addBackingStroke(thickness: String) {
        val stroke = add("Stroke", "cap" to "ROUND", "thickness" to thickness, "color" to OUTER_TRACK_COLOR)
        if (provider) {
            stroke.set("color" to "#FF606060")
            stroke.add("Transform", "target" to "color", "value" to paint.ink)
        }
    }

    val backing = layer.add("PartDraw", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
    // Keep the rail below the opacity of the unfilled marks.
    val alpha =
        when {
            indicator -> "$APEX_METALLIC_MULTICOLOR ? (${paint.alpha}) : 0"
            else -> "$APEX_AMOLED_STYLE ? 55 : 0"
        }
    backing.add("Transform", "target" to "alpha", "value" to alpha)
    val arc = backing.add("Arc", *track.attrs().map { it.key to it.value }.toTypedArray())
    arc.addBackingStroke(track.need("Stroke | WeightedStroke").attr("thickness"))
    if (ticks && !provider) {
        arc.need("Stroke").add("Transform", "target" to "color", "value" to "$APEX_BLACK_STYLE ? #FF000000 : $OUTER_TRACK_COLOR")
    }
    if (ticks) {
        val marks = layer.add("Group", "name" to "apex-track-marks", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        // The solid palettes store the sampled on-screen RGB, including the original transparency.
        marks.add("Transform", "target" to "alpha", "value" to 0)
        val source = if (provider) "Condition/Default/PartDraw" else "PartDraw"
        for (line in group.all("$source[not(contains(@name,'-gradient')) and @name!='delta-zero-highlight']/Line")) {
            val mark = marks.add("PartDraw", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            val shape = line.copy()
            shape.all("Stroke | WeightedStroke").forEach(Element::remove)
            shape.addBackingStroke(OUTER_TICK_WIDTH.toString())
            if (!provider) {
                shape.need("Stroke").add("Transform", "target" to "color", "value" to "[REFERENCE.apexInactiveTick]")
            }
            mark.appendChild(shape)
        }
        group.configureSageTicks()
    }
}

// Each quadrant has one continuous rail, including when a CGM provider
// supplies the ticks or the slot is empty. Follow the actual indicator arc.
private fun Element.addApexTickRail(slot: Element) {
    val inset = slot.need("Complication[@type='RANGED_VALUE']/Group[@name='inset-complication']")
    val indicator = inset.need(".//Group[@name='apex-normal-palette']/Group[starts-with(@name,'outer-') and contains(@name,'-indicator')]")
    val quadrant = indicator.attr("name").removePrefix("outer-").removeSuffix("-indicator")
    val rail = add("Group", *inset.attrs().map { it.key to it.value }.toTypedArray())
    rail.set("name" to "$TICK_RAIL-$quadrant")
    insertBefore(rail, slot)
    inset.all("Transform[@target='scaleX' or @target='scaleY']").forEach { rail.appendChild(it.copy()) }
    val enabled = "[CONFIGURATION.outer_progress_$quadrant] == \"ticks\""
    rail.add("Transform", "target" to "alpha", "value" to "$enabled ? 255 : 0")
    val draw =
        rail.add(
            "PartDraw",
            "x" to 0,
            "y" to 0,
            "width" to 512,
            "height" to 512,
            "angle" to indicator.attr("angle"),
            "pivotX" to 0.5,
            "pivotY" to 0.5,
            "alpha" to 38,
        )
    draw.add("Transform", "target" to "alpha", "value" to 77)
    val arc = indicator.need(".//PartDraw[@name='full-progress-bar']/Arc").copy()
    arc.children().forEach(Element::remove)
    val stroke = indicator.need(".//PartDraw[@name='full-progress-bar']/Arc/Stroke")
    arc.add("Stroke", "cap" to "ROUND", "thickness" to stroke.attr("thickness"), "color" to APEX_OUTER_REFERENCE_INK)
    draw.appendChild(arc)
}
