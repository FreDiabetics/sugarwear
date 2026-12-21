package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val ORBIT_METALLIC_BASE = "#FF2A2A2A"
private const val ORBIT_METALLIC_TINT_ALPHA = 144
private const val ORBIT_COLORED_BRUSH_ALPHA = 147

internal fun configureOrbitMetallicBackground(face: Element) {
    val selectedGray = "[CONFIGURATION.metallicBackground.0] == #FF808080"
    val metallic = face.need("Scene/Group[@name='original-metal-background']/Condition/Compare")
    val color = metallic.need("PartDraw[@name='metallic-background-color']")
    color.removeAttribute("blendMode")
    color.need("Transform[@target='alpha']").set("value" to "$selectedGray ? 0 : $ORBIT_METALLIC_TINT_ALPHA")
    color.need("Ellipse/Fill").one("Transform[@target='color']")?.remove()
    if (metallic.one("PartDraw[@name='metallic-background-base']") == null) {
        val bounds = listOf("x", "y", "width", "height").map { it to color.attr(it) }.toTypedArray()
        val base = metallic.add("PartDraw", "name" to "metallic-background-base", *bounds)
        base.add("Ellipse", *bounds).add("Fill", "color" to ORBIT_METALLIC_BASE)
        metallic.insertBefore(base, color)
    }
    metallic.need("PartDraw[@name='metallic-background-base']/Ellipse/Fill").set("color" to ORBIT_METALLIC_BASE)
    metallic.one("PartImage[@name='orbit_metal_10']")?.remove()
    val brush = metallic.addBrushedMetal()
    val light = brush.one("Transform[@target='alpha']") ?: brush.add("Transform", "target" to "alpha")
    light.set("value" to "$selectedGray ? 255 : $ORBIT_COLORED_BRUSH_ALPHA")
}
