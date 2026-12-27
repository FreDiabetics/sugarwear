package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val REFERENCE_DIAL_CONDITION = "($APEX_REFERENCE_COLORS && !($APEX_SOLID_OR_METALLIC_BUNT))"
internal const val APEX_REFERENCE_DIAL = "[REFERENCE.apexReferencePaintMode] == #FFFFFFFF"
internal const val APEX_OUTER_REFERENCE_INK = "[REFERENCE.apexOuterReferenceInk]"
internal const val APEX_MINOR_INDEX_INK = "[REFERENCE.apexMinorReferenceInk]"
private const val INNER_VALUE_INK = "#FFFAFAFA"
private const val INNER_ICON_INK = "[REFERENCE.apexInnerReferenceIcon]"
private const val INNER_TREND_INK = "(($APEX_METALLIC_STYLE || $APEX_BLACK_STYLE) && !($APEX_METALLIC_SAGE) && !$APEX_GLUCOSE_RANGE ? $APEX_REFERENCE_ICON : $INNER_VALUE_INK)"
private const val WHILE_OTHER_PROVIDER = "($APEX_REFERENCE_DIAL && !($GLUCOSE_STATUS))"
private const val OUTER_SLOT = "ComplicationSlot[@slotId='1' or @slotId='3' or @slotId='10' or @slotId='11']"
private const val INNER_SLOT = "ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']"
private const val NON_PROVIDER = "not(ancestor::Group[@name='apex-provider-palette'])"
private const val SOLID_PAINT = "not(SweepGradient) and not(ancestor::PartDraw[@renderMode='MASK' or @name='apex-inner-outline' or contains(@name,'-local-gradient')])"

internal fun configureApexReferenceModePaint(scene: Element) {
    scene.setApexColorReference("apexReferencePaintMode", "$REFERENCE_DIAL_CONDITION ? #FFFFFFFF : #FF000000")
    scene.setApexColorReference("apexOuterReferenceInk", "$APEX_BLACK_STYLE ? $EDITOR_ACCENT : $APEX_REFERENCE_INDEX")
    scene.setApexColorReference("apexMinorReferenceInk", "$APEX_BLACK_STYLE ? $APEX_REFERENCE_ICON : $APEX_REFERENCE_INDEX")
    scene.setApexColorReference("apexInnerReferenceIcon", "($APEX_METALLIC_STYLE || $APEX_BLACK_STYLE) ? $APEX_REFERENCE_ICON : $INNER_VALUE_INK")

    // The outer scale follows the dial foreground. The inner readouts sit on their own dark or saturated backings.
    for (slot in scene.all("$OUTER_SLOT | $INNER_SLOT")) {
        val inner = slot.attr("slotId") in setOf("4", "5", "6")
        val ink = if (inner) INNER_VALUE_INK else APEX_OUTER_REFERENCE_INK
        val icons = if (inner) INNER_ICON_INK else ink
        slot.all(".//Font[$NON_PROVIDER] | .//Stroke[$NON_PROVIDER and $SOLID_PAINT]").forEach { it.applyReferenceModeInk("color", ink) }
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

    // Bunt selects its own provider artwork. All other middle short-text fields use the same detail swatch.
    for (shortText in scene.all("$INNER_SLOT/Complication[@type='SHORT_TEXT']")) {
        val titles = shortText.all(".//Font[$NON_PROVIDER and .//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]]")
        val icons = shortText.all(".//PartImage[$NON_PROVIDER and Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
        for (element in titles + icons) {
            val attribute = if (element.tagName == "Font") "color" else "tintColor"
            val ink = "[REFERENCE.apexAmoledDetailAccent]"
            element.set(attribute to ink)
            element.need("Transform[@target='$attribute']").set("value" to ink)
        }
    }

    val scales = "Group[contains(@name,'-available-track') or contains(@name,'-delta-scale') or contains(@name,'-age-scale') or @name='battery-graph']"
    scene
        .all(".//$scales//Stroke[not(ancestor::ComplicationSlot) and $SOLID_PAINT]")
        .forEach { it.applyReferenceModeInk("color", APEX_OUTER_REFERENCE_INK) }

    scene
        .all(".//Group[@name='minute-dots']")
        .forEach { it.applyReferenceModeInk("tintColor", APEX_MINOR_INDEX_INK) }
    scene
        .all(".//Group[@name='background-web' or @name='background-target']")
        .forEach { it.applyReferenceModeInk("tintColor", APEX_OUTER_REFERENCE_INK) }
}

internal fun clearApexReferenceModePaint(scene: Element) {
    val carriers = "PartDraw[@name='apexReferencePaintMode' or @name='apexOuterReferenceInk' or @name='apexMinorReferenceInk' or @name='apexInnerReferenceIcon']"
    scene.all(carriers).forEach(Element::remove)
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
