package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val REFERENCE_DIAL_CONDITION = "($APEX_REFERENCE_COLORS && !($APEX_SOLID_OR_METALLIC_BUNT))"
internal const val APEX_REFERENCE_DIAL = "[REFERENCE.apexReferencePaintMode] == #FFFFFFFF"
internal const val APEX_OUTER_REFERENCE_INK = "[REFERENCE.apexOuterReferenceInk]"
private const val INNER_VALUE_INK = "#FFFAFAFA"
private const val INNER_ICON_INK = "[REFERENCE.apexInnerReferenceIcon]"
private const val INNER_TREND_INK = "(($APEX_METALLIC_STYLE || $APEX_BLACK_STYLE) && !($APEX_METALLIC_SAGE) && !$APEX_GLUCOSE_RANGE ? $APEX_REFERENCE_ICON : $INNER_VALUE_INK)"
private const val WHILE_OTHER_PROVIDER = "($APEX_REFERENCE_DIAL && !($GLUCOSE_STATUS))"
private const val OUTER_SLOT = "ComplicationSlot[@slotId='1' or @slotId='3' or @slotId='10' or @slotId='11']"

// Ultra tints a #373737 track with the middle swatch. On black this is equivalent to 55/255 opacity.
internal const val APEX_OUTER_TRACK_ALPHA = "($APEX_REFERENCE_DIAL ? 255 : ($APEX_AMOLED_STYLE ? 55 : 77))"
private const val INNER_SLOT = "ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']"
private const val NON_PROVIDER = "not(ancestor::Group[@name='apex-provider-palette'])"
private const val SOLID_PAINT = "not(SweepGradient) and not(ancestor::PartDraw[@renderMode='MASK' or @name='apex-inner-outline' or contains(@name,'-local-gradient')])"

internal fun configureApexReferenceModePaint(scene: Element) {
    scene.setApexColorReference("apexReferencePaintMode", "$REFERENCE_DIAL_CONDITION ? #FFFFFFFF : #FF000000")

    // The outer scale follows the dial foreground. The inner readouts sit on their own dark or saturated backings.
    for (slot in scene.all("$OUTER_SLOT | $INNER_SLOT")) {
        val inner = slot.attr("slotId") in setOf("4", "5", "6")
        configureApexAmoledPaint(slot, inner)
        val ink = if (inner) "[REFERENCE.apexInnerReferenceValue]" else APEX_OUTER_REFERENCE_INK
        val icons = if (inner) INNER_ICON_INK else ink
        slot.all(".//Font[$NON_PROVIDER]").forEach { it.applyReferenceModeInk("color", ink) }
        for (stroke in slot.all(".//Stroke[$NON_PROVIDER and $SOLID_PAINT]")) {
            val track = stroke.one("ancestor::PartDraw[starts-with(@name,'remainder-') or starts-with(@name,'remaining-') or @name='zero-track']")
            val paint = if (track != null && !inner) "[REFERENCE.apexOuterTrackInk]" else ink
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
            val ink = "($APEX_REFERENCE_DIAL ? $INNER_ICON_INK : [REFERENCE.apexAmoledDetailAccent])"
            element.set(attribute to "[REFERENCE.apexAmoledDetailAccent]")
            element.need("Transform[@target='$attribute']").set("value" to ink)
        }
    }

    val scales = "Group[contains(@name,'-available-track') or contains(@name,'-delta-scale') or contains(@name,'-age-scale') or @name='battery-graph']"
    scene
        .all(".//$scales//Stroke[not(ancestor::ComplicationSlot) and $SOLID_PAINT]")
        .forEach { it.applyReferenceModeInk("color", APEX_OUTER_REFERENCE_INK) }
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
    for (outline in slot.all("$normal//PartDraw[@name='apex-inner-outline']")) {
        val alpha = outline.need("Transform[@target='alpha']")
        alpha.set("value" to "$APEX_AMOLED_STYLE ? 55 : ($APEX_METALLIC_STYLE ? 0 : $APEX_OUTLINE_ALPHA)")
    }
}

internal fun clearApexReferenceModePaint(scene: Element) {
    val carriers = "PartDraw[@name='apexReferencePaintMode' or @name='apexMinorReferenceInk']"
    scene.all(carriers).forEach(Element::remove)
    for (alpha in scene.all(".//PartDraw/Transform[@target='alpha' and contains(@value,'$APEX_REFERENCE_DIAL ? 255 :')]")) {
        alpha.set("value" to alpha.attr("value").replace(APEX_OUTER_TRACK_ALPHA, "77").replace("($APEX_REFERENCE_DIAL ? 255 : 77)", "77"))
    }
    for (transform in scene.all(".//Transform[@target='color' or @target='tintColor']")) {
        val value = transform.attr("value")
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
