package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val ACTIVE_HUB = "hand-hub-below-seconds"
private const val STATIC_HUB = "hand-hub-without-seconds"
private const val BLACK_CAP = "transparent-second-hand-black-dot"
private const val ULTRA_HUB = "ultra-styles-hand-hub"
private const val CUSTOM_CENTER = "PartImage[Image[@resource='orbit_custom_hub_4']]"
private const val HAND_CENTER_BOUNDS = 512
private const val STATIC_HUB_DIAMETER = 24
private const val STATIC_CAP_DIAMETER = 14
private const val FOURTH_HAND_OUTLINE = "#FFB3B3B3"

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
    val standardCenter = ambient.need("Compare[@expression='${expression}_0']")
    if (styleName == "hand-style") {
        val hub = standardCenter.need("PartDraw[@name='ambient-center-hub']")
        hub.need("Ellipse[Fill[@color='#FFFFFFFF']]").resizeCenteredCap(STATIC_HUB_DIAMETER)
        hub.need("Ellipse[Fill[@color='#FF000000']]").resizeCenteredCap(STATIC_CAP_DIAMETER)
    } else {
        standardCenter.need("PartImage[@name='transparent-center-white']").resizeCenteredCap(STATIC_HUB_DIAMETER)
        standardCenter.need("PartImage[@name='transparent-center-black']").resizeCenteredCap(STATIC_CAP_DIAMETER)
    }
    val standard = standardCenter.all("PartDraw | PartImage")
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
    dark.one("PartDraw[@name='$BLACK_CAP']")?.remove()
    val activeFourthHub = dark.need("Group[@name='$ACTIVE_HUB']")
    activeFourthHub.all("PartDraw | PartImage").forEach(Element::remove)
    val grayHub = activeFourthHub.add("PartDraw", "name" to "hand-set-four-hub", "x" to 0, "y" to 0, "width" to HAND_CENTER_BOUNDS, "height" to HAND_CENTER_BOUNDS)
    grayHub.addCenteredCap(STATIC_HUB_DIAMETER, FOURTH_HAND_OUTLINE)
    val staticFourthHub = grayHub.copy().apply { addCenteredCap(STATIC_CAP_DIAMETER, "#FF000000") }
    dark.addHub(STATIC_HUB, withoutSeconds, listOf(staticFourthHub))

    ambient.need("Compare[@expression='${expression}_1']").replaceAmbientHub(standard)
    ambient.need("Compare[@expression='${expression}_2']").replaceAmbientHub(listOf(staticFourthHub))
    for (style in OriginalUltraHands.entries) {
        ambient.need("Compare[@expression='ambient_hand_${style.id}']").replaceAmbientHub(listOf(custom))
    }
}

private fun Element.resizeCenteredCap(diameter: Int) {
    val start = (HAND_CENTER_BOUNDS - diameter) / 2
    set("x" to start, "y" to start, "width" to diameter, "height" to diameter)
}

private fun Element.addCenteredCap(diameter: Int, color: String) {
    add("Ellipse").apply {
        resizeCenteredCap(diameter)
        add("Fill", "color" to color)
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
        addCenteredCap(10, "#FF000000")
    }
}

private fun Element.replaceAmbientHub(artwork: List<Element>) {
    all("PartDraw | PartImage").forEach(Element::remove)
    artwork.forEach { appendChild(it.copy()) }
}
