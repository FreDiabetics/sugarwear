package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

internal fun configureSugarWearHandSelection(face: Element, module: String, drawables: Path) {
    when (module) {
        "apex" -> {
            val styles = face.need("Scene//Group[@name='hand-variants']")
            styles.restoreStandardSecondsBranch("hand-style")
            styles.all(".//Group[@name='seconds-variants']").forEach { it.selectHands("seconds-color-") }
            styles.all(".//Group[@name='hand-style-3']").single().selectHands("orbit-custom-seconds-")
            styles.selectHands("hand-style-")
            restoreHandCenterArtwork(styles, "hand-style")
            styles.addNativeHandShadows(drawables)
            configureOriginalUltraHands(face, styles, module)
            configureHandCenters(face, styles, "hand-style", "handStyle", "secondStyle", "2")
        }
        "orbit" -> {
            face.need("Scene/Group[@name='original-metal-background']").selectParts("PartImage", "orbit_metal_")
            val hands = face.need("Scene/Group[@name='hands']")
            hands.restoreStandardSecondsBranch("hands")
            val colors = hands.all(".//Group[starts-with(@name,'seconds-') and not(starts-with(@name,'seconds-motion-'))]")
            colors.forEach { it.selectHands("seconds-motion-") }
            for (style in 0..3) hands.need(".//Group[@name='hands-$style']").selectHands("seconds-$style-")
            hands.selectHands("hands-")
            restoreHandCenterArtwork(hands, "hands")
            hands.addNativeHandShadows(drawables)
            configureOriginalUltraHands(face, hands, module)
            configureHandCenters(face, hands, "hands", "apexHands", "secondSweep", "3")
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

private fun restoreHandCenterArtwork(styles: Element, styleName: String) {
    val setThree = styles.need(".//Group[@name='$styleName-1']")
    setThree.restoreSharedSecondsArtwork()
    setThree.one("PartImage[@name='transparent-center-black']/Transform[@target='alpha']")?.remove()
    styles.need(".//Group[@name='$styleName-2']").restoreSetFourSecondsArtwork()
    styles
        .need(".//Group[@name='$styleName-3']")
        .all(".//SecondHand[not(ancestor::Group[@name='native-second-hand-shadow'])]")
        .forEach { it.set("resource" to MINIMAL_ANALOG_SECONDS) }
}

internal fun configureApexHandColors(scene: Element) {
    val handPaint = "($APEX_REFERENCE_COLORS || [CONFIGURATION.hourMinuteColor] == \"TRUE\")"
    val setTwo = "[CONFIGURATION.handStyle] == \"15\""
    val analog = "[CONFIGURATION.handStyle] == \"ultra_analog\" && $APEX_SOLID_STYLE"
    val ink = "$handPaint ? ($setTwo || ($analog) ? [REFERENCE.apexHandSetTwoInk] : [REFERENCE.apexEditorHandAccent]) : #FFFFFFFF"
    scene.setApexColorReference("apexHandInk", ink)
    // Resolve the hand colors before the clock reads the selected ink.
    val selectedInk = scene.need("PartDraw[@name='apexHandInk']")
    val base = scene.need("PartDraw[@name='apexEditorHandAccent']")
    scene.insertBefore(selectedInk, base.nextSibling)
    val choice = scene.need(".//Group[@name='hand-style-1']/$HAND_FILL_CONDITION")
    choice.need("Expressions/Expression").textContent = "$setTwo && $handPaint"
    val hands = scene.need(".//Group[@name='hand-variants']")
    // The original hands have separate face and inset images. A single filter would tint both.
    hands.all(".//Group[@name='hand-style-ultra_analog' or @name='hand-style-ultra_progress']/PartDraw[@blendMode='MODULATE']").forEach(Element::remove)
    val layers = ".//AnalogClock[not(ancestor::Group[contains(@name,'shadow')])]"
    for (hand in scene.all("$layers/HourHand | $layers/MinuteHand")) {
        val resource = hand.attr("resource")
        val tint =
            when {
                resource.endsWith("_metallic_fill") -> "[REFERENCE.apexHandSetTwoFill]"
                resource.startsWith("ultra_analog_") && resource.endsWith("_inset") -> "[REFERENCE.apexAnalogInset]"
                resource.endsWith("_inset") -> "[REFERENCE.apexHandInset]"
                hand.one("ancestor::Compare[@expression='metallic_hand_fill']") != null -> "[REFERENCE.apexHandSetTwoInk]"
                else -> "[REFERENCE.apexHandInk]"
            }
        hand.set("tintColor" to tint)
    }
    scene.setApexColorReference("apexAnalogInset", "$APEX_SOLID_STYLE ? [REFERENCE.apexHandSetTwoFill] : [REFERENCE.apexHandInset]")
    scene.insertBefore(scene.need("PartDraw[@name='apexAnalogInset']"), selectedInk.nextSibling)
    for (expression in hands.all(".//Expression[contains(text(),'[CONFIGURATION.secondStyle]')]")) {
        val selected = expression.textContent
        if (APEX_REFERENCE_COLORS !in selected && selected.contains("[CONFIGURATION.secondStyle] == \"1\"")) {
            expression.textContent = "($APEX_REFERENCE_COLORS && [CONFIGURATION.secondStyle] != \"2\") || ($APEX_AMOLED_STYLE && ($selected))"
        } else if (APEX_AMOLED_STYLE !in selected && (selected.contains("[CONFIGURATION.secondStyle] == \"0\"") || selected.contains("[CONFIGURATION.secondStyle] == \"3\""))) {
            expression.textContent = "$APEX_AMOLED_STYLE && ($selected)"
        }
    }
}

internal const val HAND_FILL_CONDITION = "Condition[Expressions/Expression[@name='metallic_hand_fill']]"

/** Keep each hand's pivot and apply the Samsung shadow offset in dial coordinates. */
private fun Element.addNativeHandShadows(drawables: Path) {
    val directClocks = all(".//Group[not(@name='native-hand-shadow' or @name='native-second-hand-shadow' or @name='balance-seconds')]/AnalogClock[HourHand and MinuteHand or SecondHand]")
    val clocks = directClocks.map { it to it } + all(".//Group/$HAND_FILL_CONDITION").map { it.need("Default/AnalogClock") to it }
    val generated = mutableSetOf<String>()
    for ((primary, visibleLayer) in clocks) {
        val style = visibleLayer.parentNode as Element
        val shadowName = if (primary.one("SecondHand") == null) "native-hand-shadow" else "native-second-hand-shadow"
        style.one("Group[@name='$shadowName']")?.remove()
        val shadow = style.add("Group", "name" to shadowName, "x" to 0, "y" to 0, "width" to primary.attr("width"), "height" to primary.attr("height"))
        shadow.add("Transform", "target" to "y", "value" to HAND_SHADOW_DROP)
        shadow.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        val clock = primary.copy()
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
