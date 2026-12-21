package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

internal fun configureSugarWearHandSelection(face: Element, module: String, drawables: Path) {
    when (module) {
        "apex" -> {
            val styles = face.need("Scene//Group[@name='hand-variants']")
            styles.all(".//Group[@name='seconds-variants']").forEach { it.selectHands("seconds-color-") }
            styles.all(".//Group[@name='hand-style-3']").single().selectHands("orbit-custom-seconds-")
            styles.selectHands("hand-style-")
            styles.need(".//Group[@name='hand-style-1']").configureSetThreeSecondsArtwork("handStyle", drawables)
            styles.addNativeHandShadows(drawables)
            configureOriginalUltraHands(face, styles, module)
            face.configureTransparentHandCenter("hand-style", "handStyle", "secondStyle", "2")
        }
        "orbit" -> {
            face.need("Scene/Group[@name='original-metal-background']").selectParts("PartImage", "orbit_metal_")
            val hands = face.need("Scene/Group[@name='hands']")
            val colors = hands.all(".//Group[starts-with(@name,'seconds-') and not(starts-with(@name,'seconds-motion-'))]")
            colors.forEach { it.selectHands("seconds-motion-") }
            for (style in 0..3) hands.need(".//Group[@name='hands-$style']").selectHands("seconds-$style-")
            hands.selectHands("hands-")
            hands.need(".//Group[@name='hands-1']").configureSetThreeSecondsArtwork("apexHands", drawables)
            hands.addNativeHandShadows(drawables)
            configureOriginalUltraHands(face, hands, module)
            face.configureTransparentHandCenter("hands", "apexHands", "secondSweep", "3")
            writeOriginalOrbitHandPreviews(drawables)
        }
        "vigil" -> {
            val hands = face.need("Scene//Group[@name='vigil-native-hands']")
            hands.need(".//Group[@name='vigil-orbit-hands']").selectHands("orbit-custom-seconds-")
            hands.selectHands("vigil-transparent-hands", "vigil-orbit-hands")
        }
        else -> error("Unknown SugarWear face: $module")
    }
}

private fun Element.configureTransparentHandCenter(styleName: String, handSetting: String, secondsSetting: String, secondsOff: String) {
    val active = need("Scene//Group[@name='$styleName-1']")
    val expression = styleName.replace('-', '_') + "_1"
    val ambient = need("Scene/Group[@name='ambient-native-clock']/Condition/Compare[@expression='$expression']")
    // The transparent artwork is also used by Hand Set 2. This setting only changes Hand Set 3.
    val otherHandSet = "[CONFIGURATION.$handSetting] != \"1\""
    val secondsDisabled = "[CONFIGURATION.$secondsSetting] == \"$secondsOff\""
    for (layer in listOf(active, ambient)) {
        val center = layer.need("PartImage[@name='transparent-center-black']")
        val gate =
            center.one("Transform[@target='alpha']")
                ?: center.add("Transform", "target" to "alpha").also { center.insertBefore(it, center.firstChild) }
        gate.set("value" to "($otherHandSet || $secondsDisabled) ? 255 : 0")
    }
    active
        .need("PartDraw[@name='transparent-second-hand-black-dot']/Transform[@target='alpha']")
        .set("value" to "($otherHandSet && [CONFIGURATION.$secondsSetting] != \"$secondsOff\") ? 255 : 0")
}

internal fun configureApexHandSetTwoFill(face: Element) {
    val scene = face.need("Scene")
    val tint =
        "$APEX_METALLIC_STYLE ? [CONFIGURATION.$APEX_METALLIC_ACCENT.0] : " +
            "($APEX_BLACK_STYLE ? [CONFIGURATION.$APEX_BLACK_ACCENT.0] : " +
            "($APEX_NORMAL_STYLE ? [REFERENCE.apexSolidSurface] : [CONFIGURATION.$APEX_AMOLED_ACCENT.2]))"
    scene.setApexColorReference("apexHandSetTwoFill", tint)
    val solidSurface = scene.need("PartDraw[@name='apexSolidSurface']")
    val fillColor = scene.need("PartDraw[@name='apexHandSetTwoFill']")
    if (solidSurface.nextSibling != fillColor) scene.insertBefore(fillColor, solidSurface.nextSibling)
    val clock = scene.need(".//Group[@name='hand-style-1']/$HAND_FILL_CONDITION/Compare/AnalogClock")
    for (tag in listOf("HourHand", "MinuteHand")) {
        clock.need("$tag[contains(@resource,'_metallic_fill')]").set("tintColor" to "[REFERENCE.apexHandSetTwoFill]")
    }
}

private const val HAND_SHADOW_OFFSET_X = 4
private const val HAND_SHADOW_OFFSET_Y = 8

internal const val HAND_FILL_CONDITION = "Condition[Expressions/Expression[@name='metallic_hand_fill']]"

/** Offset the selected hands' shadows in screen coordinates to keep the light direction fixed. */
private fun Element.addNativeHandShadows(drawables: Path) {
    val directClocks = all(".//Group[not(@name='native-hand-shadow' or @name='native-second-hand-shadow')]/AnalogClock[HourHand and MinuteHand or SecondHand]")
    val clocks = directClocks.map { it to it } + all(".//Group/$HAND_FILL_CONDITION").map { it.need("Default/AnalogClock") to it }
    val generated = mutableSetOf<String>()
    for ((primary, visibleLayer) in clocks) {
        val style = visibleLayer.parentNode as Element
        val shadowName = if (primary.one("SecondHand") == null) "native-hand-shadow" else "native-second-hand-shadow"
        style.one("Group[@name='$shadowName']")?.remove()
        val shadow = style.add("Group", "name" to shadowName, "x" to 0, "y" to 0, "width" to primary.attr("width"), "height" to primary.attr("height"))
        shadow.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        val clock =
            primary.copy().set(
                "x" to (primary.attr("x").toInt() + HAND_SHADOW_OFFSET_X),
                "y" to (primary.attr("y").toInt() + HAND_SHADOW_OFFSET_Y),
            )
        clock.all("HourHand | MinuteHand | SecondHand").forEach { hand ->
            val resource = hand.attr("resource")
            val shadowResource = "${resource}_shadow"
            if (generated.add(resource)) writeSoftHandShadow(drawables.resolve("$resource.png"), drawables.resolve("$shadowResource.png"))
            hand.set("resource" to shadowResource, "tintColor" to "#FF000000")
        }
        shadow.appendChild(clock)
        style.insertBefore(shadow, visibleLayer)
    }
}

private fun writeSoftHandShadow(source: Path, destination: Path) {
    val hand = ImageIO.read(source.toFile())
    val width = hand.width
    val height = hand.height
    val kernel = intArrayOf(1, 8, 28, 56, 70, 56, 28, 8, 1)
    val radius = kernel.size / 2
    val horizontal = IntArray(width * height)
    for (y in 0 until height) {
        for (x in 0 until width) {
            horizontal[y * width + x] =
                kernel.indices.sumOf { i ->
                    val column = x + i - radius
                    if (column in 0 until width) kernel[i] * (hand.getRGB(column, y) ushr 24) else 0
                }
        }
    }
    val shadow = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val alpha =
                kernel.indices.sumOf { i ->
                    val row = y + i - radius
                    if (row in 0 until height) kernel[i] * horizontal[row * width + x] else 0
                }
            shadow.setRGB(x, y, (alpha * 85 / (256 * 256 * 100)) shl 24)
        }
    }
    check(ImageIO.write(shadow, "png", destination.toFile()))
}

/** Each caller supplies contiguous siblings with mutually exclusive configuration expressions. */
private fun Element.selectHands(vararg prefixes: String) = selectParts("Group", *prefixes)

private fun Element.selectParts(tag: String, vararg prefixes: String) {
    val siblings = children()
    val parts = siblings.filter { part -> part.tagName == tag && prefixes.any { part.attr("name").startsWith(it) } }
    if (parts.isEmpty()) return // Already generated.
    val first = siblings.indexOf(parts.first())
    require(siblings.subList(first, first + parts.size) == parts)
    val condition = ownerDocument.createElement("Condition")
    insertBefore(condition, parts.first())
    val expressions = condition.add("Expressions")
    for (part in parts) {
        val gate = part.need("Transform[@target='alpha']")
        val value = gate.attr("value")
        require(value.startsWith('(') || value.startsWith('!') || value.startsWith("[CONFIGURATION.")) { value }
        require(value.endsWith(" ? 255 : 0") && "[CONFIGURATION." in value && part.one("Variant[@target='alpha']") == null) { value }
        val name = part.attr("name").replace('-', '_')
        expressions.add("Expression", "name" to name).textContent = value.removeSuffix(" ? 255 : 0")
        gate.remove()
        condition.add("Compare", "expression" to name).appendChild(part)
    }
}
