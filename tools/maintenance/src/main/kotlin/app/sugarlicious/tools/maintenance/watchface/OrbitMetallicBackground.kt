package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal fun configureOrbitMetallicBackground(face: Element) {
    val selectedGray = "[CONFIGURATION.metallicBackground.0] == #FF808080"
    val metallic = face.need("Scene/Group[@name='original-metal-background']/Condition/Compare")
    val color = metallic.need("PartDraw[@name='metallic-background-color']")
    color.removeAttribute("blendMode")
    color.need("Transform[@target='alpha']").set("value" to "$selectedGray ? 255 : 75")
    val fill = color.need("Ellipse/Fill")
    val tone = fill.one("Transform[@target='color']") ?: fill.add("Transform", "target" to "color")
    tone.set("value" to "$selectedGray ? #FF202020 : [CONFIGURATION.metallicBackground.0]")
    metallic.one("PartImage[@name='orbit_metal_10']")?.remove()
    if (metallic.one("PartImage[@name='$BRUSHED_METAL']") == null) metallic.addBrushedMetal()
}
