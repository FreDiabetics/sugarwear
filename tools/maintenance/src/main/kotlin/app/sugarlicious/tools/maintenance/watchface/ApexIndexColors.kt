package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val APEX_INDEX_AREAS = "indexColorAreas"
private const val INDEX_SELECTION = "[CONFIGURATION.$APEX_INDEX_AREAS]"
private const val LARGE_COLOR = "[CONFIGURATION.indexInk.2]"
private const val OUTER_COLOR = "[CONFIGURATION.indexInk.1]"
private const val CUSTOM_LARGE = "!($APEX_NORMAL_STYLE) && ($INDEX_SELECTION == \"large\" || $INDEX_SELECTION == \"both\")"
private const val CUSTOM_OUTER = "!($APEX_NORMAL_STYLE) && ($INDEX_SELECTION == \"outer\" || $INDEX_SELECTION == \"both\")"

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
    val large = decoration.all(".//PartImage[@name='numeric-dial' or @name='numeric-dial-background'] | .//Group[@name='hour-lines']")
    for (part in large) part.setApexIndexTint("tintColor", "#FFFFFFFF", "$CUSTOM_LARGE ? $LARGE_COLOR : #FFFFFFFF")

    val outer = scene.need("Group[@name='fixed-outer-indices']")
    outer.setApexIndexTint("tintColor", "#FF8A8D94", "$CUSTOM_OUTER ? $OUTER_COLOR : #FF8A8D94")
    for (font in scene.all("Group[@name='compass-indices']//Font")) {
        font.setApexIndexTint("color", "#FFFFFFFF", "$CUSTOM_OUTER ? $OUTER_COLOR : #FFFFFFFF")
    }

    val dots = decoration.need(".//Group[@name='minute-dots']")
    dots.setApexIndexTint("tintColor", "#FF61646A", "$CUSTOM_OUTER ? $OUTER_COLOR : #FF61646A")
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
