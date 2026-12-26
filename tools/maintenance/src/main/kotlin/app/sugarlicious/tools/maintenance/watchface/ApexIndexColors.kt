package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.roundToInt

internal const val APEX_MINUTE_DOT_TINT = "#FF404040"
internal const val APEX_OUTER_BRIGHTNESS = "outerIndexBrightness"
private const val OUTER_RING = "[CONFIGURATION.outerIndexRing]"
private const val OUTER_PLAIN = "$OUTER_RING == \"fixed\""
private const val OUTER_COLORED = "$OUTER_RING == \"colored\""
internal const val OUTER_VISIBLE = "($OUTER_PLAIN || $OUTER_COLORED)"
private const val HOURS = "[CONFIGURATION.indexStyle]"
private const val HOUR_NUMBERS_PLAIN = "$HOURS == \"0\""
private const val HOUR_LINES_PLAIN = "$HOURS == \"1\""
internal const val APEX_HOUR_NUMBERS = "($HOUR_NUMBERS_PLAIN || $HOURS == \"numbers_colored\")"
internal const val APEX_HOUR_LINES = "($HOUR_LINES_PLAIN || $HOURS == \"lines_colored\")"
private const val HOUR_COLORED = "($HOURS == \"numbers_colored\" || $HOURS == \"lines_colored\")"

private fun indexInk(role: Int): String =
    "($APEX_AMOLED_STYLE ? [CONFIGURATION.$APEX_AMOLED_INDEX.$role] : ($APEX_NATIVE_PALETTE ? #FFFFFFFF : ($APEX_BLACK_STYLE ? $EDITOR_ACCENT : $APEX_REFERENCE_INDEX)))"

internal fun configureApexIndexColors(face: Element) {
    val settings = face.need("UserConfigurations")
    val removed = setOf("indexColorAreas", "individualComplicationColors")
    settings.all("*[@id] | Flavors/Flavor/Configuration[@id]").filter { it.attr("id") in removed }.forEach(Element::remove)

    val outerSettings = settings.need("ListConfiguration[@id='outerIndexRing']")
    outerSettings.one("ListOption[@id='compass']")?.remove()
    val fixed = outerSettings.need("ListOption[@id='fixed']").set("displayName" to "outer_index_ring_static", "screenReaderText" to "outer_index_ring_static")
    val colored = outerSettings.one("ListOption[@id='colored']") ?: outerSettings.add("ListOption", "id" to "colored", "displayName" to "outer_index_ring_colored")
    outerSettings.insertBefore(colored, fixed.nextSibling)
    val brightness =
        settings.one("ListConfiguration[@id='$APEX_OUTER_BRIGHTNESS']") ?: settings.add(
            "ListConfiguration",
            "id" to APEX_OUTER_BRIGHTNESS,
            "displayName" to "outer_index_brightness",
            "defaultValue" to "100",
        )
    val levels = 0..100 step 10
    for (level in levels) {
        if (brightness.one("ListOption[@id='$level']") == null) {
            brightness.add("ListOption", "id" to level, "displayName" to "outer_index_brightness_$level")
        }
    }
    val opacity =
        levels.toList().dropLast(1).foldRight("255") { level, rest ->
            "[CONFIGURATION.$APEX_OUTER_BRIGHTNESS] == \"$level\" ? ${((255 * level / 100.0).roundToInt())} : ($rest)"
        }
    val hours = settings.need("ListConfiguration[@id='indexStyle']")
    for ((id, label) in listOf("0" to "index_numeric", "numbers_colored" to "index_numeric_colored", "1" to "index_lines", "lines_colored" to "index_lines_colored")) {
        val option = hours.one("ListOption[@id='$id']") ?: hours.add("ListOption", "id" to id)
        option.set("displayName" to label, "screenReaderText" to label)
        hours.appendChild(option)
    }

    val scene = face.need("Scene")
    scene.one("Group[@name='compass-indices']")?.remove()

    fun update(value: String): String {
        var result = value.replace("$OUTER_PLAIN || $OUTER_RING == \"compass\"", "$OUTER_PLAIN || $OUTER_COLORED")
        if (APEX_HOUR_NUMBERS !in result) result = result.replace(HOUR_NUMBERS_PLAIN, APEX_HOUR_NUMBERS)
        if (APEX_HOUR_LINES !in result) result = result.replace(HOUR_LINES_PLAIN, APEX_HOUR_LINES)
        return result
    }
    scene.rewriteAttributes(::update)
    scene.all(".//Expression").forEach { it.textContent = update(it.textContent) }

    val decoration = scene.need("Group[@name='inset-dial-decoration']")
    val large =
        decoration.all(".//PartImage[@name='numeric-dial' or @name='numeric-dial-background'] | .//Group[@name='hour-lines']") +
            scene.all("Group[@name='inset-dial-background']//PartImage[@name='numeric-dial-background']")
    for (part in large) part.setIndexTint("#FFFFFFFF", "$HOUR_COLORED ? ${indexInk(2)} : #FFFFFFFF")

    val dots = decoration.need(".//Group[@name='minute-dots']")
    val minuteInk = "$APEX_NATIVE_PALETTE ? $APEX_MINUTE_DOT_TINT : ($APEX_BLACK_STYLE ? $APEX_BLACK_SURFACE : ($APEX_REFERENCE_COLORS ? $APEX_REFERENCE_INDEX : ($APEX_AMOLED_SAGE ? #FFE1ECE9 : $APEX_MINUTE_DOT_TINT)))"
    dots.setIndexTint(APEX_MINUTE_DOT_TINT, minuteInk)

    val outer = scene.need("Group[@name='fixed-outer-indices']")
    outer.need("Transform[@target='alpha']").set("value" to "$OUTER_VISIBLE ? ($opacity) : 0")
    val plainInk = "$APEX_SOLID_OR_METALLIC_BUNT ? #FFFAFAFA : #FF8A8D94"
    outer.setIndexTint("#FF8A8D94", "$OUTER_COLORED ? ${indexInk(1)} : ($plainInk)")
    for (image in outer.all("PartImage")) {
        val referenceAlpha = if (image.attr("name") == "outer-hour-markers") APEX_OUTER_HOUR_ALPHA else APEX_OUTER_MINOR_ALPHA
        val transform =
            image.one("Transform[@target='alpha']") ?: image.add("Transform", "target" to "alpha").also {
                image.insertBefore(it, image.firstChild)
            }
        transform.set("value" to "$APEX_SOLID_OR_METALLIC_BUNT ? $referenceAlpha : 255")
    }
}

private fun Element.setIndexTint(base: String, expression: String) {
    set("tintColor" to base)
    val transform = one("Transform[@target='tintColor']") ?: add("Transform", "target" to "tintColor").also { insertBefore(it, firstChild) }
    transform.set("value" to expression)
}
