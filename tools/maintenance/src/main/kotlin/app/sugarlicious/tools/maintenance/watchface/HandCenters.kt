package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val ACTIVE_HUB = "hand-hub-below-seconds"
private const val STATIC_HUB = "hand-hub-without-seconds"
private const val BLACK_CAP = "transparent-second-hand-black-dot"
private const val ULTRA_HUB = "ultra-styles-hand-hub"
private const val CUSTOM_CENTER = "PartImage[Image[@resource='orbit_custom_hub_4']]"
private const val HAND_CENTER_BOUNDS = 512

internal fun configureHandCenters(
    face: Element,
    styles: Element,
    styleName: String,
    handSetting: String,
    secondsSetting: String,
    secondsOff: String,
) {
    val ambient = face.need("Scene/Group[@name='ambient-native-clock']/Condition")
    val expression = styleName.replace('-', '_')
    val standard = ambient.all("Compare[@expression='${expression}_0']/*[self::PartDraw or self::PartImage]")
    val custom = ambient.need("Compare[@expression='${expression}_3']/$CUSTOM_CENTER")
    val ultra = OriginalUltraHands.entries.joinToString(" || ") { "[CONFIGURATION.$handSetting] == \"${it.id}\"" }
    val withSeconds = "[CONFIGURATION.$secondsSetting] != \"$secondsOff\""
    val withoutSeconds = "[CONFIGURATION.$secondsSetting] == \"$secondsOff\""

    val shared = styles.need(".//Group[@name='$styleName-0']")
    shared.one("Group[@name='ultra-progress-hand-hub']")?.remove()
    shared.keepHubBelowSeconds("(!($ultra) && $withSeconds)")
    shared.addHub(STATIC_HUB, "(!($ultra) && $withoutSeconds)", standard)
    shared.addBlackCap("(!($ultra) && $withSeconds)")
    shared.addHub(ULTRA_HUB, ultra, listOf(custom))

    val transparent = styles.need(".//Group[@name='$styleName-1']")
    transparent.keepHubBelowSeconds(withSeconds)
    transparent.addHub(STATIC_HUB, withoutSeconds, standard)
    transparent.addBlackCap(withSeconds)

    val dark = styles.need(".//Group[@name='$styleName-2']")
    dark.one("PartImage[@name='transparent-center-black']")?.remove()
    dark.keepHubBelowSeconds(withSeconds)
    dark.addHub(STATIC_HUB, withoutSeconds, standard)
    dark.one("PartDraw[@name='$BLACK_CAP']")?.remove()

    for (name in listOf("${expression}_1", "${expression}_2")) {
        ambient.need("Compare[@expression='$name']").replaceAmbientHub(standard)
    }
    for (style in OriginalUltraHands.entries) {
        ambient.need("Compare[@expression='ambient_hand_${style.id}']").replaceAmbientHub(listOf(custom))
    }
}

private fun Element.keepHubBelowSeconds(visible: String) {
    val existing = one("Group[@name='$ACTIVE_HUB']")
    if (existing != null) {
        existing.need("Transform[@target='alpha']").set("value" to "$visible ? 255 : 0")
        return
    }
    val parts = all("PartImage[starts-with(@name,'transparent-center-')]")
    if (parts.isEmpty()) return
    val group = addHub(ACTIVE_HUB, visible, emptyList())
    insertBefore(group, parts.first())
    parts.forEach(group::appendChild)
}

private fun Element.addHub(name: String, visible: String, artwork: List<Element>): Element {
    one("Group[@name='$name']")?.remove()
    val group = add("Group", "name" to name, "x" to 0, "y" to 0, "width" to HAND_CENTER_BOUNDS, "height" to HAND_CENTER_BOUNDS)
    group.add("Transform", "target" to "alpha", "value" to "$visible ? 255 : 0")
    artwork.forEach { group.appendChild(it.copy()) }
    return group
}

private fun Element.addBlackCap(visible: String) {
    one("PartDraw[@name='$BLACK_CAP']")?.remove()
    add("PartDraw", "name" to BLACK_CAP, "x" to 0, "y" to 0, "width" to HAND_CENTER_BOUNDS, "height" to HAND_CENTER_BOUNDS).apply {
        add("Transform", "target" to "alpha", "value" to "$visible ? 255 : 0")
        add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        add("Ellipse", "x" to 251, "y" to 251, "width" to 10, "height" to 10).add("Fill", "color" to "#FF000000")
    }
}

private fun Element.replaceAmbientHub(artwork: List<Element>) {
    all("PartDraw | PartImage").forEach(Element::remove)
    artwork.forEach { appendChild(it.copy()) }
}
