package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val ORBIT_DIAL_SIZE = 512
private const val ORBIT_METALLIC_MODE = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
private const val ORBIT_BODY_SWATCH = "[CONFIGURATION.metallicBackground.0]"
internal const val ORBIT_STOCK_GRAY = "ultra_metal_bg_10"

internal const val ORBIT_DIAL_LIGHT_ALPHA = 90

internal val originalMetallicDials =
    mapOf(
        "74" to "02",
        "70" to "03",
        "7" to "05",
        "72" to "06",
        "18" to "06",
        "26" to "07",
        "58" to "08",
        "34" to "07",
        "36" to "09",
        "39" to "01",
        "40" to "01",
        "sage" to "07",
        "brown" to "04",
        "taupe" to "05",
        "bunt" to "10",
    )
internal val customMetallicSwatches = setOf("7", "18", "26", "34", "40", "sage")

internal fun configureOrbitMetallicBackground(face: Element) {
    val metallic = face.need("Scene/Group[@name='original-metal-background']/Condition/Compare")
    val swatches = face.all("UserConfigurations/ColorConfiguration[@id='metallicBackground']/ColorOption")
    metallic.children().forEach(Element::remove)
    val dial = metallic.add("Condition")
    val colors = dial.add("Expressions")
    for (option in swatches) {
        val id = option.attr("id")
        val original = originalMetallicDials[id] ?: continue
        val selection = "orbit_metallic_dial_$id"
        val swatch = option.attr("colors").substringBefore(" ")
        colors.add("Expression", "name" to selection).textContent = "$ORBIT_BODY_SWATCH == $swatch"
        val selected = dial.add("Compare", "expression" to selection)
        selected.addOrbitStockDial("ultra_metal_bg_$original")
        if (id in customMetallicSwatches) {
            selected
                .add("PartDraw", "name" to "metallic-dial-color", "blendMode" to "COLOR", *surfaceBounds)
                .add("Ellipse", *surfaceBounds)
                .add("Fill", "color" to swatch)
        }
    }
    dial.add("Default").addOrbitStockDial(ORBIT_STOCK_GRAY)
    metallic
        .addUltraMetallicLight(0, 0, ORBIT_DIAL_SIZE, ORBIT_DIAL_LIGHT_ALPHA)
        .add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    configureOrbitBlackInsets(face.need("Scene"))
}

private fun Element.addOrbitStockDial(resource: String) {
    add("PartImage", "name" to "metallic-dial-texture", *surfaceBounds).add("Image", "resource" to resource)
}

private fun configureOrbitBlackInsets(scene: Element) {
    scene.all(".//Group[@name='metallic-graph-light' or @name='metallic-complication-light']").forEach(Element::remove)
    val slots = scene.all("ComplicationSlot[@slotId='3' or @slotId='4' or @slotId='5']")
    for (complication in slots.flatMap { it.all("Complication[@type!='EMPTY']") }) {
        val paint = complication.need("*[1]").need(".//Ellipse/Fill | .//Arc/Stroke")
        val customColor = paint.attr("color")
        if (customColor == "#FF000000") continue
        val transform = paint.one("Transform[@target='color']") ?: paint.add("Transform", "target" to "color")
        transform.set("value" to "$ORBIT_METALLIC_MODE ? #FF000000 : $customColor")
    }
}

private val surfaceBounds = arrayOf("x" to 0, "y" to 0, "width" to ORBIT_DIAL_SIZE, "height" to ORBIT_DIAL_SIZE)
