package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val UV_TEXT = "[COMPLICATION.TEXT]"
private const val UV_TEXT_LENGTH = "textLength($UV_TEXT)"
private const val UV_TEXT_END = "subText($UV_TEXT, clamp($UV_TEXT_LENGTH - 1, 0, $UV_TEXT_LENGTH), $UV_TEXT_LENGTH)"

// Samsung supplies a localized level as text, no title and a maximum of 10.
internal const val APEX_UV_SOURCE =
    "[COMPLICATION.TITLE] == \"UV-Index\" || [COMPLICATION.TITLE] == \"UV index\" || [COMPLICATION.TITLE] == \"UV\" || " +
        "([COMPLICATION.RANGED_VALUE_MIN] == 0 && ([COMPLICATION.RANGED_VALUE_MAX] == 11 || [COMPLICATION.RANGED_VALUE_MAX] == 12 || " +
        "([COMPLICATION.RANGED_VALUE_MAX] == 10 && [COMPLICATION.TITLE] == \"\" && $UV_TEXT_LENGTH > 2 && $UV_TEXT_END != \"U\")))"

internal fun configureApexUvTicks(face: Element) {
    val content = face.need("Scene/ComplicationSlot[@slotId='1']/Complication[@type='RANGED_VALUE']").complicationArtwork()
    if (content.one("Group[@name='apex-uv-ticks']") != null) return
    val regular = content.need("Group[@name='outer-upper_right-ticks']")
    val visible = regular.need("Transform[@target='alpha']")
    val prior = visible.attr("value")
    visible.set("value" to "($APEX_UV_SOURCE) ? 0 : ($prior)")

    val uv = regular.copy().set("name" to "apex-uv-ticks")
    uv.need("Transform[@target='alpha']").set("value" to "($APEX_UV_SOURCE) ? ($prior) : 0")
    uv.need("PartDraw[@name='progress-track']").remove()
    uv.all("PartDraw[contains(@name,'-local-gradient')]").forEach { it.remove() }
    val ticks = uv.all("PartDraw[Line]")
    for ((clockwiseIndex, tick) in ticks.withIndex()) {
        // Ultra Analog reads from low UV on the right toward high UV nearer the top.
        val index = ticks.lastIndex - clockwiseIndex
        val bandBoundary = index in setOf(0, 3, 5, 7, 9)
        val value = "[COMPLICATION.RANGED_VALUE_VALUE]"
        val selected = "clamp(floor(9 * $value / [COMPLICATION.RANGED_VALUE_MAX] + 0.5), 0, 9) == $index"
        tick.need("Transform[@target='alpha']").set("value" to "$selected ? 255 : 152")
        val line = tick.need("Line")
        line.setTickLength(if (bandBoundary) 15.0 else 10.24)
        val stroke = line.need("Stroke")
        stroke.one("Transform[@target='color']")?.remove()
        val hue =
            when (index) {
                in 0..2 -> GREEN
                3, 4 -> YELLOW
                5, 6 -> ORANGE
                7, 8 -> RED
                else -> PINK
            }
        stroke.add("Transform", "target" to "color", "value" to "$APEX_NORMAL_STYLE ? $hue : [CONFIGURATION.materialAccent.0]")
    }
    content.insertBefore(uv, regular.nextSibling)
}
