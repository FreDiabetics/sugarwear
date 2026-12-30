package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val PAINT_REFERENCE = "apexComplicationPaint_"
private const val MIN_SHARED_PAINT_LENGTH = 500
private const val MIN_SHARED_PAINT_USES = 2

internal fun shareApexComplicationPaint(face: Element) {
    // Keep the right-middle slot and the glucose ring inline. Samsung can render
    // the masked ring before a complication-local paint reference has resolved.
    for (slot in face.all("Scene/ComplicationSlot[not(@slotId='5')]")) {
        for (complication in slot.all("Complication")) {
            val shared =
                complication
                    .all(".//Transform[(@target='color' or @target='tintColor') and not(ancestor::PartDraw[@renderMode='MASK']) and not(ancestor::Group[@name='progress-fill-6'])]")
                    .filter { it.attr("value").length >= MIN_SHARED_PAINT_LENGTH }
                    .groupBy { it.attr("value") }
                    .filterValues { it.size >= MIN_SHARED_PAINT_USES }
            for ((index, entry) in shared.entries.withIndex()) {
                val (expression, consumers) = entry
                val name = "$PAINT_REFERENCE${slot.attr("slotId")}_${complication.attr("type")}_$index"
                complication.setApexColorReference(name, expression)
                consumers.forEach { it.set("value" to "[REFERENCE.$name]") }
            }
        }
    }
}

internal fun restoreApexComplicationPaint(face: Element) {
    // Restore the original stroke paint before rebuilding the palettes.
    val moved = "Scene//PartDraw[Transform[@target='tintColor'] and (Arc/Stroke[not(SweepGradient) and @color='#FFFFFFFF'] or Line/Stroke[@color='#FFFFFFFF'])]"
    for (part in face.all(moved)) {
        val children = part.children()
        val tint = children.first { it.tagName == "Transform" && it.attr("target") == "tintColor" }
        val shape = children.first { it.tagName == "Arc" || it.tagName == "Line" }
        val stroke = shape.children().first { it.tagName == "Stroke" }
        if (stroke.children().any { it.attr("target") == "color" }) continue
        stroke.set("color" to part.attr("tintColor"))
        stroke.appendChild(tint.set("target" to "color"))
        part.removeAttribute("tintColor")
        children.firstOrNull { it.tagName == "Variant" && it.attr("target") == "tintColor" }?.remove()
    }
    for (complication in face.all("Scene/ComplicationSlot/Complication[PartDraw[starts-with(@name,'$PAINT_REFERENCE')]]")) {
        val carriers = complication.all("PartDraw[starts-with(@name,'$PAINT_REFERENCE')]")
        val expressions = carriers.associate { "[REFERENCE.${it.attr("name")}]" to it.need("Transform[@target='tintColor']").attr("value") }
        for (transform in complication.all(".//Transform[contains(@value,'[REFERENCE.$PAINT_REFERENCE')]")) {
            val value = transform.attr("value")
            val reference = value.substringAfter("[REFERENCE.$PAINT_REFERENCE").substringBefore("]")
            val key = "[REFERENCE.$PAINT_REFERENCE$reference]"
            transform.set("value" to value.replace(key, expressions.getValue(key)))
        }
        carriers.forEach(Element::remove)
    }
}
