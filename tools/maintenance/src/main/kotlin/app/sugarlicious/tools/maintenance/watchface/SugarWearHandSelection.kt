package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.exp
import kotlin.math.roundToInt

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
            writeApexSolidHandContours(drawables)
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
            configureVigilHandShadows(hands, drawables)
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
    val analog = "[CONFIGURATION.handStyle] == \"ultra_analog\""
    val transparent = "[CONFIGURATION.handStyle] == \"1\""
    val progress = "[CONFIGURATION.handStyle] == \"ultra_progress\""
    val solidBlack = "$APEX_NORMAL_STYLE && !($analog || $transparent)"
    val ink =
        "$solidBlack ? #FF000000 : ($progress ? #FFFFFFFF : " +
            "($handPaint ? ($setTwo || ($analog && $APEX_SOLID_STYLE) ? [REFERENCE.apexHandSetTwoInk] : [REFERENCE.apexEditorHandAccent]) : #FFFFFFFF))"
    scene.setApexColorReference("apexHandInk", ink)
    // Resolve the hand colors before the clock reads the selected ink.
    val selectedInk = scene.need("PartDraw[@name='apexHandInk']")
    val base = scene.need("PartDraw[@name='apexEditorHandAccent']")
    scene.insertBefore(selectedInk, base.nextSibling)
    val choice = scene.need(".//Group[@name='hand-style-1']/$HAND_FILL_CONDITION")
    choice.need("Expressions/Expression").textContent = "$setTwo && $APEX_REFERENCE_COLORS"
    val layers = ".//AnalogClock[not(ancestor::Group[contains(@name,'shadow') or @name='ambient-native-clock' or @name='apex-solid-contour'])]"
    for (hand in scene.all("$layers/HourHand | $layers/MinuteHand")) {
        val resource = hand.attr("resource")
        if (resource.endsWith("_tblack") ||
            resource.startsWith("ultra_progress_") &&
            resource.endsWith("_metallic") ||
            hand.one("ancestor::Default[parent::$HAND_FILL_CONDITION]") != null
        ) {
            hand.removeAttribute("tintColor")
            continue
        }
        if (resource.endsWith("_shadow")) {
            hand.set("tintColor" to "#FF000000")
            continue
        }
        val tint =
            when {
                resource.endsWith("_metallic_fill") -> "[REFERENCE.apexHandSetTwoFill]"
                resource.startsWith("ultra_analog_") && resource.endsWith("_inset") -> "[REFERENCE.apexAnalogInset]"
                resource.startsWith("ultra_analog_") -> "[REFERENCE.apexUltraAnalogInk]"
                resource.endsWith("_inset") -> "[REFERENCE.apexHandInset]"
                hand.one("ancestor::Compare[@expression='metallic_hand_fill']") != null -> "[REFERENCE.apexHandSetTwoInk]"
                else -> "[REFERENCE.apexHandInk]"
            }
        hand.set("tintColor" to tint)
    }
    scene.insertBefore(scene.need("PartDraw[@name='apexUltraAnalogInk']"), selectedInk.nextSibling)
    scene.insertBefore(scene.need("PartDraw[@name='apexAnalogInset']"), selectedInk.nextSibling)
    for (name in listOf("apexTransparentHandInk", "apexActiveAnalogInk", "apexActiveAnalogInset")) {
        scene.one("PartDraw[@name='$name']")?.remove()
    }
    scene.configureApexSolidHandContours()
}

internal fun Element.configureApexAmbientHandInks(clock: Element) {
    val analog = "[CONFIGURATION.handStyle] == \"ultra_analog\""
    val face = "$APEX_NORMAL_STYLE ? [REFERENCE.apexAnalogInset] : [REFERENCE.apexUltraAnalogInk]"
    val inset = "$APEX_NORMAL_STYLE ? [REFERENCE.apexUltraAnalogInk] : [REFERENCE.apexAnalogInset]"
    setApexColorReference("apexAmbientHandInk", "$APEX_METALLIC_STYLE ? #FFFFFFFF : ($analog ? ($face) : ($APEX_NORMAL_STYLE ? #FFFFFFFF : [REFERENCE.apexHandInk]))")
    setApexColorReference("apexAmbientInsetInk", "$APEX_METALLIC_STYLE ? #FFFFFFFF : ($inset)")
    for (name in listOf("apexAmbientHandInk", "apexAmbientInsetInk")) {
        insertBefore(need("PartDraw[@name='$name']"), clock)
    }
}

internal fun Element.configureApexSolidSetTwoAmbient() {
    val selector = need("Group[@name='ambient-native-clock']/Condition")
    val key = "ambient_solid_hand_set_two"
    val expressions = selector.need("Expressions")
    expressions.one("Expression[@name='$key']")?.remove()
    selector.one("Compare[@expression='$key']")?.remove()
    val original = selector.need("Compare[@expression='hand_style_1']")
    val selected = expressions.add("Expression", "name" to key)
    selected.textContent = "[CONFIGURATION.handStyle] == \"15\" && $APEX_NORMAL_STYLE"
    val branch = original.copy().set("expression" to key)
    selector.insertBefore(branch, original)
    val clock = branch.need("AnalogClock")
    for (hand in clock.all("HourHand | MinuteHand")) {
        hand.set("tintColor" to "#FFFFFFFF")
        val inset = hand.copy().set("resource" to "${hand.attr("resource")}_metallic_fill", "tintColor" to "#FF000000")
        clock.insertBefore(inset, hand.nextSibling)
    }
}

internal const val HAND_FILL_CONDITION = "Condition[Expressions/Expression[@name='metallic_hand_fill']]"

/** Keep each hand's pivot and apply the Samsung shadow offset in dial coordinates. */
private fun Element.addNativeHandShadows(drawables: Path) {
    val directClocks = all(".//Group[not(@name='native-hand-shadow' or @name='native-second-hand-shadow' or @name='apex-solid-contour' or @name='balance-seconds' or starts-with(@name,'balance-seconds-'))]/AnalogClock[HourHand and MinuteHand or SecondHand]")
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

internal fun configureVigilHandShadows(hands: Element, drawables: Path) {
    hands.all(".//AnalogClock[HourHand[@tintColor='#A0000000'] or SecondHand[@tintColor='#A0000000']]").forEach(Element::remove)
    hands.all(".//Group[@name='native-hand-shadow' or @name='native-second-hand-shadow']").forEach(Element::remove)
    val generated = mutableSetOf<String>()
    for (clock in hands.all(".//AnalogClock")) {
        val parent = clock.parentNode as Element
        val name = if (clock.one("SecondHand") == null) "native-hand-shadow" else "native-second-hand-shadow"
        val shadow = parent.add("Group", "name" to name, "x" to 0, "y" to 0, "width" to 450, "height" to 450)
        parent.insertBefore(shadow, clock)
        shadow.add("Transform", "target" to "y", "value" to 5)
        shadow.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        val copy = clock.copy()
        for (hand in copy.all("HourHand | MinuteHand | SecondHand")) {
            val resource = hand.attr("resource")
            if (generated.add(resource)) writeSoftHandShadow(drawables.resolve("$resource.png"), drawables.resolve("${resource}_shadow.png"))
            hand.set("resource" to "${resource}_shadow", "tintColor" to "#FF000000")
        }
        shadow.appendChild(copy)
    }
}

internal fun writeSoftHandShadow(source: Path, destination: Path) {
    val hand = ImageIO.read(source.toFile())
    val width = hand.width
    val height = hand.height
    val pixels = hand.getRGB(0, 0, width, height, null, 0, width)
    val horizontal = DoubleArray(pixels.size)
    val shadow = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    // Sample the hand's own alpha, using Ultra Analog's peak opacity. Narrow
    // shafts need a tighter falloff than the broad sections near the tip.
    val scale = height / 512.0

    fun kernel(sigma: Double): DoubleArray {
        val radius = (sigma * 2.5).roundToInt()
        val weights =
            DoubleArray(radius * 2 + 1) { index ->
                val distance = (index - radius) / sigma
                exp(-0.5 * distance * distance)
            }
        val total = weights.sum()
        return DoubleArray(weights.size) { weights[it] / total }
    }
    val narrow = kernel(1.45 * scale)
    val broad = kernel(3.6 * scale)
    for (y in 0 until height) {
        val row = y * width
        val span = (0 until width).count { pixels[row + it] ushr 24 > 32 }
        if (span == 0) continue
        val weights = if (span <= 14 * scale) narrow else broad
        for (x in 0 until width) {
            for (i in weights.indices) {
                val column = x + i - weights.size / 2
                if (column in 0 until width) horizontal[row + x] += weights[i] * (pixels[row + column] ushr 24)
            }
        }
    }
    for (y in 0 until height) {
        for (x in 0 until width) {
            var alpha = 0.0
            for (i in narrow.indices) {
                val row = y + i - narrow.size / 2
                if (row in 0 until height) alpha += narrow[i] * horizontal[row * width + x]
            }
            shadow.setRGB(x, y, (alpha * 46 / 255).roundToInt() shl 24)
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
