package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal fun configureOrbitMetallicBackground(face: Element) {
    val selectedGray = "[CONFIGURATION.metallicBackground.0] == #FF808080"
    val metallic = face.need("Scene/Group[@name='original-metal-background']/Condition/Compare")
    val color = metallic.need("PartDraw[@name='metallic-background-color']")
    val reflection = metallic.need("PartImage[@name='orbit_metal_10']")

    color.removeAttribute("blendMode")
    color.need("Transform[@target='alpha']").set("value" to "$selectedGray ? 0 : 75")
    metallic.insertBefore(color, reflection)

    // The existing gray finish is the full texture. Color options use a separate base so the highlights do not darken it.
    reflection.set("blendMode" to "SCREEN")
    val alpha = reflection.one("Transform[@target='alpha']") ?: reflection.add("Transform", "target" to "alpha")
    alpha.set("value" to "$selectedGray ? 255 : 96")
}
