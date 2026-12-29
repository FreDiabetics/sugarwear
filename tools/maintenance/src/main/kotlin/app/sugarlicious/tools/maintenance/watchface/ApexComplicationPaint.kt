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
    // Restore the original stroke paint before rebuilding the glucose palettes.
    val ring = "Scene/ComplicationSlot[@slotId='6']//Group[@name='progress-fill-6' or @name='progress-gap-6']"
    for (part in face.all("$ring//PartDraw[Variant[@target='tintColor'] and Arc/Stroke[not(SweepGradient)]]")) {
        val tint = part.one("Transform[@target='tintColor']") ?: continue
        val stroke = part.need("Arc/Stroke")
        stroke.set("color" to part.attr("tintColor"))
        stroke.appendChild(tint.set("target" to "color"))
        part.removeAttribute("tintColor")
        part.need("Variant[@target='tintColor']").remove()
    }
    for (complication in face.all("Scene/ComplicationSlot/Complication[PartDraw[starts-with(@name,'$PAINT_REFERENCE')]]")) {
        val carriers = complication.all("PartDraw[starts-with(@name,'$PAINT_REFERENCE')]")
        val expressions = carriers.associate { "[REFERENCE.${it.attr("name")}]" to it.need("Transform[@target='tintColor']").attr("value") }
        for (transform in complication.all(".//Transform[starts-with(@value,'[REFERENCE.$PAINT_REFERENCE')]")) {
            transform.set("value" to expressions.getValue(transform.attr("value")))
        }
        carriers.forEach(Element::remove)
    }
}
