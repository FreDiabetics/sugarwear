package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val ORBIT_METALLIC_BASE = "#FF2A2A2A"
private const val ORBIT_METALLIC_TINT_ALPHA = 144
private const val ORBIT_COLORED_BRUSH_ALPHA = 147
private const val ORBIT_DIAL_SIZE = 512
private const val ORBIT_METALLIC_MODE = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
private const val ORBIT_BODY_SWATCH = "[CONFIGURATION.metallicBackground.0]"
private const val ORBIT_NEUTRAL_METALLIC = "$ORBIT_BODY_SWATCH == #FF808080"
private const val ORBIT_GRAPH_TINT_ALPHA = 20
private const val ORBIT_COMPLICATION_TINT_ALPHA = 72
internal const val ORBIT_GRAPH_LIGHT_ALPHA = 175
internal const val ORBIT_COMPLICATION_LIGHT_ALPHA = 225
internal const val ORBIT_GRAPH_SURFACE = "#FF121212"
internal const val ORBIT_COMPLICATION_SURFACE = "#FF191919"
internal const val ORBIT_SURFACE_BRUSH_ALPHA = 104

internal fun configureOrbitMetallicBackground(face: Element) {
    val metallic = face.need("Scene/Group[@name='original-metal-background']/Condition/Compare")
    val color = metallic.need("PartDraw[@name='metallic-background-color']")
    color.removeAttribute("blendMode")
    color.need("Transform[@target='alpha']").set("value" to "$ORBIT_NEUTRAL_METALLIC ? 0 : $ORBIT_METALLIC_TINT_ALPHA")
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
    light.set("value" to "$ORBIT_NEUTRAL_METALLIC ? 255 : $ORBIT_COLORED_BRUSH_ALPHA")
    metallic.one("PartImage[@name='$ULTRA_METALLIC_LIGHT']")?.remove()
    metallic.addUltraMetallicLight(0, 0, ORBIT_DIAL_SIZE)
    configureOrbitMetallicSurfaces(face.need("Scene"))
}

private fun configureOrbitMetallicSurfaces(scene: Element) {
    val graph = scene.need("Group[@name='dial']/Group[@name='upper-graph']")
    val panel = graph.need("PartImage[@name='graph-panel']")
    val graphLight = graph.addOrbitMetallicSurface("metallic-graph-light")
    val mask = graphLight.add("PartImage", "renderMode" to "MASK", *panel.orbitBounds())
    mask.appendChild(panel.need("Image").copy())
    graphLight.addOrbitSurfaceFinish(ORBIT_GRAPH_SURFACE, ORBIT_GRAPH_TINT_ALPHA, ORBIT_GRAPH_LIGHT_ALPHA)

    val slots = scene.all("ComplicationSlot[@slotId='3' or @slotId='4' or @slotId='5']")
    for (complication in slots.flatMap { it.all("Complication[@type!='EMPTY']") }) {
        val backing = complication.need("*[1]")
        val shape = if (backing.tagName == "Group") backing.need("PartDraw") else backing
        val artwork = shape.need("Ellipse | Arc")
        val light = complication.addOrbitMetallicSurface("metallic-complication-light")
        val clip = light.add("PartDraw", "renderMode" to "MASK", *shape.orbitBounds())
        clip.appendChild(artwork.copy())
        light.addOrbitSurfaceFinish(ORBIT_COMPLICATION_SURFACE, ORBIT_COMPLICATION_TINT_ALPHA, ORBIT_COMPLICATION_LIGHT_ALPHA)
        complication.insertBefore(light, backing.nextSibling)
    }
}

private fun Element.orbitBounds() = listOf("x", "y", "width", "height").map { it to attr(it) }.toTypedArray()

private fun Element.addOrbitMetallicSurface(name: String): Element {
    one("Group[@name='$name']")?.remove()
    val bounds = arrayOf("x" to 0, "y" to 0, "width" to ORBIT_DIAL_SIZE, "height" to ORBIT_DIAL_SIZE)
    return add("Group", "name" to name, *bounds).apply {
        add("Transform", "target" to "alpha", "value" to "$ORBIT_METALLIC_MODE ? 255 : 0")
        add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    }
}

private fun Element.addOrbitSurfaceFinish(color: String, tintAlpha: Int, lightAlpha: Int) {
    val bounds = arrayOf("x" to 0, "y" to 0, "width" to ORBIT_DIAL_SIZE, "height" to ORBIT_DIAL_SIZE)
    add("PartDraw", *bounds).add("Rectangle", *bounds).add("Fill", "color" to color)
    val tint = add("PartDraw", "name" to "metallic-surface-tint", *bounds)
    tint.add("Transform", "target" to "alpha", "value" to "$ORBIT_NEUTRAL_METALLIC ? 0 : $tintAlpha")
    tint.add("Rectangle", *bounds).add("Fill", "color" to ORBIT_BODY_SWATCH)
    addBrushedMetal().set("alpha" to ORBIT_SURFACE_BRUSH_ALPHA)
    addUltraMetallicLight(0, 0, ORBIT_DIAL_SIZE, lightAlpha)
}
