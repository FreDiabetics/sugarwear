package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val APEX_INDEX_AREAS = "indexColorAreas"
internal const val APEX_MINUTE_DOT_TINT = "#FF404040"
private const val INDEX_SELECTION = "[CONFIGURATION.$APEX_INDEX_AREAS]"
private const val LARGE_COLOR = "[CONFIGURATION.indexInk.2]"
private const val OUTER_COLOR = "[CONFIGURATION.indexInk.1]"
private const val CUSTOM_LARGE = "$APEX_METALLIC_STYLE && ($INDEX_SELECTION == \"large\" || $INDEX_SELECTION == \"both\")"
private const val CUSTOM_OUTER = "$APEX_METALLIC_STYLE && ($INDEX_SELECTION == \"outer\" || $INDEX_SELECTION == \"both\")"

private fun accentIndexInk(color: String) = "($ACCENT_ENABLED && $color != #FFFFFFFF ? $EDITOR_ACCENT : $color)"

internal fun configureApexIndexColors(face: Element) {
    val settings = face.need("UserConfigurations")
    val palette = settings.need("ColorConfiguration[@id='indexInk']")
    for (option in palette.all("ColorOption")) {
        val colors = option.attr("colors").split(' ').toMutableList()
        val strong = colors[2]
        val lighter = lighterApexIndexInk(strong.substring(3).toInt(16))
        colors[1] = strong.take(3) + lighter.toString(16).padStart(6, '0').uppercase()
        option.set("colors" to colors.joinToString(" "))
    }
    if (settings.one("ListConfiguration[@id='$APEX_INDEX_AREAS']") == null) {
        val areas = settings.add("ListConfiguration", "id" to APEX_INDEX_AREAS, "displayName" to "apex_index_areas", "defaultValue" to "both")
        settings.insertBefore(areas, palette)
        for (value in listOf("plain", "large", "outer", "both")) {
            areas.add("ListOption", "id" to value, "displayName" to "apex_index_areas_$value")
        }
    }

    val scene = face.need("Scene")
    val decoration = scene.need("Group[@name='inset-dial-decoration']")
    val large =
        decoration.all(".//PartImage[@name='numeric-dial' or @name='numeric-dial-background'] | .//Group[@name='hour-lines']") +
            scene.all("Group[@name='inset-dial-background']//PartImage[@name='numeric-dial-background']")
    val largeInk = accentIndexInk(LARGE_COLOR)
    val outerInk = accentIndexInk(OUTER_COLOR)
    val normalAccent = "$APEX_REFERENCE_COLORS && $ACCENT_ENABLED"
    for (part in large) part.setApexIndexTint("tintColor", "#FFFFFFFF", "$APEX_REFERENCE_COLORS && !($APEX_INDIVIDUAL_COLORS) ? $APEX_REFERENCE_INDEX : ($CUSTOM_LARGE ? $largeInk : #FFFFFFFF)")

    val outer = scene.need("Group[@name='fixed-outer-indices']")
    outer.setApexIndexTint("tintColor", "#FF8A8D94", "$normalAccent ? $EDITOR_ACCENT : ($CUSTOM_OUTER ? $outerInk : #FF8A8D94)")
    for (font in scene.all("Group[@name='compass-indices']//Font")) {
        font.setApexIndexTint("color", "#FFFFFFFF", "$normalAccent ? $EDITOR_ACCENT : ($CUSTOM_OUTER ? $outerInk : #FFFFFFFF)")
    }

    val dots = decoration.need(".//Group[@name='minute-dots']")
    val blackAccent = "[CONFIGURATION.$APEX_SOLID_ACCENT.0] == #FFE1ECE9 ? #FFE1ECE9 : [CONFIGURATION.$APEX_SOLID_ACCENT.2]"
    val amoledAccent = "[CONFIGURATION.amoledSage] ? #FFE1ECE9 : $APEX_MINUTE_DOT_TINT"
    val minuteInk = "$APEX_BLACK_STYLE ? ($blackAccent) : ($APEX_REFERENCE_COLORS ? $APEX_REFERENCE_INDEX : ($amoledAccent))"
    dots.setApexIndexTint("tintColor", APEX_MINUTE_DOT_TINT, minuteInk)
}

internal fun lighterApexIndexInk(rgb: Int): Int {
    fun lighterChannel(shift: Int): Int {
        val value = (rgb ushr shift) and 255
        return value + (255 - value + 2) / 3
    }
    return (lighterChannel(16) shl 16) or (lighterChannel(8) shl 8) or lighterChannel(0)
}

private fun Element.setApexIndexTint(attribute: String, base: String, expression: String) {
    set(attribute to base)
    val transform = one("Transform[@target='$attribute']") ?: add("Transform", "target" to attribute).also { insertBefore(it, firstChild) }
    transform.set("value" to expression)
}
