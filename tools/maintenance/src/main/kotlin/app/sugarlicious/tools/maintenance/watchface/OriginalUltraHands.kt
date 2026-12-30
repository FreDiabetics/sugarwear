package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

private const val HAND_CANVAS = 512
private const val HAND_CENTER = HAND_CANVAS / 2.0
private const val SAMSUNG_DIAL_SIZE = 360
private const val SAMSUNG_HAND_SHADOW_DROP = 4.0
internal const val HAND_SHADOW_DROP = SAMSUNG_HAND_SHADOW_DROP * HAND_CANVAS / SAMSUNG_DIAL_SIZE
internal const val ORIGINAL_APEX_HOUR_MINUTE = "original-apex-hour-minute"

internal enum class OriginalUltraHands(
    val id: String,
) {
    PROGRESS("ultra_progress"),
    ANALOG("ultra_analog"),
    ;

    fun resource(part: String) = "${id}_$part"
}

private enum class ClockHand(
    val tag: String,
) {
    HOUR("HourHand"),
    MINUTE("MinuteHand"),
    ;

    val asset: String
        get() = name.lowercase()
}

internal fun configureOriginalUltraHands(face: Element, styles: Element, module: String) {
    val apex = module == "apex"
    val configId = if (apex) "handStyle" else "apexHands"
    // The Ultra hour/minute sets share this branch and select their own seconds artwork.
    val sourceExpression = if (apex) "hand_style_0" else "hands_0"
    val selector = styles.need("Condition[Expressions/Expression[@name='$sourceExpression']]")
    val baseExpression = selector.need("Expressions/Expression[@name='$sourceExpression']")
    val sharedStyle = selector.need("Compare[@expression='$sourceExpression']/Group")
    val legacy = if (apex) sharedStyle.apexHourMinuteGroup() else sharedStyle.need("Group[@name='hour-minute-color']")
    val newChoices = OriginalUltraHands.entries.joinToString(" || ") { "[CONFIGURATION.$configId] == \"${it.id}\"" }
    val extension = " || ($newChoices)"
    if (!baseExpression.textContent.endsWith(extension)) baseExpression.textContent += extension
    legacy.handVisibility("!($newChoices)")

    val config = face.need("UserConfigurations/ListConfiguration[@id='$configId']")
    val ambient = face.need("Scene/Group[@name='ambient-native-clock']/Condition")
    val sourceClock = legacy.need("AnalogClock[HourHand and MinuteHand]")
    val anchor = legacy.nextSibling
    for (style in OriginalUltraHands.entries) {
        config.addOriginalHandOption(style, apex)
        val name = "${if (apex) "hand-style" else "hands"}-${style.id}"
        val previous = sharedStyle.one("Group[@name='$name']")
        val group = sharedStyle.addOriginalHours(name, style, apex, configId, sourceClock)
        if (previous == null) sharedStyle.insertBefore(group, anchor) else sharedStyle.replaceChild(group, previous)
        ambient.addAmbientHandOption(style, configId, sourceExpression)
    }
}

internal fun configureOriginalHandOptions(face: Element, module: String) {
    val setting = if (module == "apex") "handStyle" else "apexHands"
    val config = face.need("UserConfigurations/ListConfiguration[@id='$setting']")
    config.appendChild(config.need("ListOption[@id='balance']"))
    val scene = face.need("Scene")
    val prefix = if (module == "apex") "hand-style" else "hands"
    val blackHands = scene.need(".//Group[@name='$prefix-2']")
    blackHands.all(".//PartDraw[@blendMode='MODULATE']").forEach(Element::remove)
    for (hand in blackHands.all(".//HourHand | .//MinuteHand")) {
        if (hand.attr("resource").endsWith("_tblack")) hand.removeAttribute("tintColor")
    }
    val progress = scene.need(".//Group[@name='$prefix-ultra_progress']")
    progress.all("PartDraw[@blendMode='MODULATE']").forEach(Element::remove)
    for (hand in progress.all("Condition//HourHand | Condition//MinuteHand")) {
        hand.removeAttribute("tintColor")
    }
    val analog = scene.need(".//Group[@name='$prefix-ultra_analog']")
    analog.all("PartDraw[@blendMode='MODULATE']").forEach(Element::remove)
    val choice = scene.need(".//Group[@name='$prefix-1']//$HAND_FILL_CONDITION")
    val enabled =
        when (module) {
            "apex" -> APEX_REFERENCE_COLORS
            "orbit" -> "!($ORBIT_AMOLED)"
            else -> "[CONFIGURATION.hourMinuteColor] == \"TRUE\""
        }
    choice.need("Expressions/Expression").textContent = "[CONFIGURATION.$setting] == \"15\" && $enabled"
    if (module == "orbit") {
        for (hand in choice.all("Compare/AnalogClock/*[contains(@resource,'_metallic_fill')]")) {
            hand.set("tintColor" to ORBIT_ACCENT)
        }
    }
    // The original transparent PNG contains the translucent black interior.
    for (hand in choice.all("Default/AnalogClock/HourHand | Default/AnalogClock/MinuteHand")) {
        hand.removeAttribute("tintColor")
    }
}

private fun Element.apexHourMinuteGroup(): Element =
    one("Group[@name='$ORIGINAL_APEX_HOUR_MINUTE']") ?: run {
        val clock = need("AnalogClock[HourHand and MinuteHand]")
        val shadow = one("Group[@name='native-hand-shadow']")
        val wrapper = addHandGroup(ORIGINAL_APEX_HOUR_MINUTE)
        insertBefore(wrapper, shadow ?: clock)
        shadow?.let(wrapper::appendChild)
        wrapper.appendChild(clock)
        wrapper
    }

private fun Element.addHandGroup(name: String): Element =
    add("Group", "name" to name, "x" to 0, "y" to 0, "width" to HAND_CANVAS, "height" to HAND_CANVAS)

private fun Element.handVisibility(condition: String) {
    val transform = one("Transform[@target='alpha']") ?: add("Transform", "target" to "alpha").also { insertBefore(it, firstChild) }
    transform.set("value" to "$condition ? 255 : 0")
}

private fun Element.addOriginalHandOption(style: OriginalUltraHands, apex: Boolean) {
    if (one("ListOption[@id='${style.id}']") != null) return
    val label = "hand_style_${style.id}"
    val icon = if (apex) "apex_option_handstyle_${style.id}" else style.resource("preview")
    add("ListOption", "id" to style.id, "displayName" to label, "screenReaderText" to label, "icon" to icon)
}

private fun Element.addOriginalHours(
    name: String,
    style: OriginalUltraHands,
    apex: Boolean,
    configId: String,
    sourceClock: Element,
): Element {
    val group = addHandGroup(name)
    group.handVisibility("[CONFIGURATION.$configId] == \"${style.id}\"")
    for (part in ClockHand.entries) {
        group.addOriginalShadow(sourceClock, style, part)
        if (style == OriginalUltraHands.PROGRESS) {
            val metallic = if (apex) APEX_METALLIC_STYLE else "[CONFIGURATION.orbitDisplayMode] == \"normal\""
            group.addProgressHand(sourceClock, part, metallic)
        } else {
            group.addHandLayer(sourceClock, part, style.resource(part.asset))
            group.addHandLayer(sourceClock, part, style.resource("${part.asset}_inset"), "#FF000000")
        }
    }
    group.addHandPaint("renderMode", "MASK")
    return group
}

private fun Element.addProgressHand(sourceClock: Element, part: ClockHand, metallic: String) {
    val selector = add("Condition")
    val expression = "ultra_progress_${part.asset}_metallic"
    val asset = OriginalUltraHands.PROGRESS.resource(part.asset)
    selector.add("Expressions").add("Expression", "name" to expression).textContent = metallic
    selector.add("Compare", "expression" to expression).addHandLayer(sourceClock, part, "${asset}_metallic")
    selector.add("Default").addHandLayer(sourceClock, part, asset)
}

private fun Element.addHandPaint(mode: String, value: String): Element {
    val bounds = arrayOf("x" to 0, "y" to 0, "width" to HAND_CANVAS, "height" to HAND_CANVAS)
    return add("PartDraw", mode to value, *bounds).add("Rectangle", *bounds).add("Fill", "color" to "#FFFFFFFF")
}

private fun Element.addOriginalShadow(sourceClock: Element, style: OriginalUltraHands, part: ClockHand) {
    val shadow = addHandGroup("original-${part.asset}-shadow")
    // Samsung translates the shadow in dial coordinates while keeping its rotation pivot centered.
    shadow.add("Transform", "target" to "y", "value" to HAND_SHADOW_DROP)
    shadow.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    shadow.addHandLayer(sourceClock, part, style.resource("${part.asset}_shadow"))
}

private fun Element.addHandLayer(sourceClock: Element, part: ClockHand, resource: String, tint: String? = null) {
    val clock = add("AnalogClock", "x" to sourceClock.attr("x"), "y" to sourceClock.attr("y"), "width" to HAND_CANVAS, "height" to HAND_CANVAS)
    val hand = sourceClock.need(part.tag).copy().set("resource" to resource)
    if (tint == null) hand.removeAttribute("tintColor") else hand.set("tintColor" to tint)
    clock.appendChild(hand)
}

private fun Element.addAmbientHandOption(style: OriginalUltraHands, config: String, source: String) {
    val key = "ambient_hand_${style.id}"
    if (one("Compare[@expression='$key']") != null) return
    need("Expressions").add("Expression", "name" to key).textContent = "[CONFIGURATION.$config] == \"${style.id}\""
    val compare = need("Compare[@expression='$source']").copy().set("expression" to key)
    val clock = compare.need("AnalogClock")
    for (part in ClockHand.entries) {
        val hand = clock.need(part.tag)
        if (style == OriginalUltraHands.PROGRESS) {
            hand.set("resource" to style.resource("${part.asset}_metallic"))
            hand.removeAttribute("tintColor")
        } else {
            hand.set("resource" to style.resource(part.asset))
            val inset = hand.copy().set("resource" to style.resource("${part.asset}_inset"), "tintColor" to "#FF000000")
            clock.insertBefore(inset, hand.nextSibling)
        }
    }
    appendChild(compare)
}

internal fun Graphics2D.drawRotatedHand(image: BufferedImage, angle: Double, drop: Double = 0.0) {
    val original = transform
    translate(0.0, drop)
    rotate(Math.toRadians(angle), HAND_CENTER, HAND_CENTER)
    drawImage(image, 0, 0, HAND_CANVAS, HAND_CANVAS, null)
    transform = original
}

internal fun writeOriginalOrbitHandPreviews(drawables: Path) {
    for (style in OriginalUltraHands.entries) {
        val preview = BufferedImage(300, 300, BufferedImage.TYPE_INT_RGB)
        val graphic = preview.createGraphics()
        try {
            graphic.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            graphic.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val scale = preview.width.toDouble() / HAND_CANVAS
            graphic.scale(scale, scale)
            graphic.color = Color(0x42494B)
            graphic.fillRect(0, 0, HAND_CANVAS, HAND_CANVAS)
            graphic.drawOriginalHands(style, drawables, listOf(304.0, 48.0), metallic = true)
            graphic.drawImage(ImageIO.read(drawables.resolve("orbit_custom_hub_4.png").toFile()), 0, 0, null)
            graphic.drawRotatedHand(ImageIO.read(drawables.resolve("$MINIMAL_ANALOG_SECONDS.png").toFile()), 192.0)
            graphic.drawSecondsPreviewCap()
        } finally {
            graphic.dispose()
        }
        check(ImageIO.write(preview, "png", drawables.resolve("${style.resource("preview")}.png").toFile()))
    }
}

internal fun Graphics2D.drawSecondsPreviewCap() {
    val size = SECONDS_CAP_DIAMETER.toDouble()
    color = Color.BLACK
    fill(Ellipse2D.Double(HAND_CENTER - size / 2, HAND_CENTER - size / 2, size, size))
}

internal fun Graphics2D.drawOriginalHands(style: OriginalUltraHands, drawables: Path, angles: List<Double>, metallic: Boolean) {
    fun layer(part: ClockHand, suffix: String): BufferedImage = ImageIO.read(drawables.resolve("${style.resource(part.asset + suffix)}.png").toFile())

    for (part in ClockHand.entries) {
        val angle = angles[part.ordinal]
        drawRotatedHand(layer(part, "_shadow"), angle, drop = HAND_SHADOW_DROP)
        if (style == OriginalUltraHands.PROGRESS) {
            drawRotatedHand(layer(part, if (metallic) "_metallic" else ""), angle)
        } else {
            drawRotatedHand(layer(part, ""), angle)
            val inset = layer(part, "_inset")
            val paint = inset.createGraphics()
            try {
                paint.composite = java.awt.AlphaComposite.SrcIn
                paint.color = Color.BLACK
                paint.fillRect(0, 0, inset.width, inset.height)
            } finally {
                paint.dispose()
            }
            drawRotatedHand(inset, angle)
        }
    }
}
