package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

private const val BALANCE = "balance"
private const val DIAL = 512
private const val HAND_WIDTH = 56
private const val HAND_HEIGHT = 480
private const val HAND_INK = "#FFC3ABAB"
private const val SECOND_INK = "#FFEE983D"

internal fun configureBalanceHands(face: Element, module: String, drawable: Path) {
    val aaps = module == "aapsv4"
    val setting = if (module == "orbit") "apexHands" else "handStyle"
    val configs =
        face.one("UserConfigurations") ?: face.add("UserConfigurations").also {
            face.insertBefore(it, face.need("Scene"))
        }
    val config =
        configs.one("ListConfiguration[@id='$setting']") ?: configs
            .add(
                "ListConfiguration",
                "id" to setting,
                "displayName" to "hand_style_label",
                "defaultValue" to "digital",
            ).apply {
                add("ListOption", "id" to "digital", "displayName" to "hand_style_digital")
            }
    if (config.one("ListOption[@id='$BALANCE']") == null) {
        config.add(
            "ListOption",
            "id" to BALANCE,
            "displayName" to "hand_style_balance",
            "screenReaderText" to "hand_style_balance",
            "icon" to "balance_preview",
        )
    }

    val scene = face.need("Scene")
    val active =
        when (module) {
            "apex" -> scene.need(".//Group[@name='hand-variants']/Condition")
            "orbit" -> scene.need("Group[@name='hands']/Condition")
            "aapsv4" ->
                scene.one("Condition[Expressions/Expression[@name='balance_hands']]")
                    ?: scene.add("Condition").apply { add("Expressions") }
            else -> error("Unknown watch face $module")
        }
    val seconds =
        when (module) {
            "apex" -> "[CONFIGURATION.secondStyle] != \"2\""
            "orbit" -> "[CONFIGURATION.secondSweep] != \"3\""
            else -> null
        }
    active.installBalanceBranch(setting, face.attr("width").toInt(), seconds, ambient = false)
    if (!aaps) {
        scene
            .need("Group[@name='ambient-native-clock']/Condition")
            .installBalanceBranch(setting, DIAL, null, ambient = true)
    }
    for (part in listOf("hr", "min", "sec")) {
        writeSoftHandShadow(drawable.resolve("base_hands_$part.png"), drawable.resolve("base_hands_${part}_shadow.png"))
    }
    writeBalancePreview(drawable)
}

private fun Element.installBalanceBranch(setting: String, size: Int, seconds: String?, ambient: Boolean) {
    val key = "balance_hands"
    val expressions = need("Expressions")
    expressions.one("Expression[@name='$key']")?.remove()
    expressions.add("Expression", "name" to key).textContent = "[CONFIGURATION.$setting] == \"$BALANCE\""
    one("Compare[@expression='$key']")?.remove()
    val branch = add("Compare", "expression" to key)
    one("Default")?.let { insertBefore(branch, it) }
    val width = (HAND_WIDTH * size / HAND_HEIGHT + 1) / 2 * 2
    val offset = (size - width) / 2
    val bounds = arrayOf("x" to 0, "y" to 0, "width" to size, "height" to size)
    val clock = branch.add("AnalogClock", *bounds)
    val parts = listOf("HourHand" to "hr", "MinuteHand" to "min", "SecondHand" to "sec")
    for ((tag, part) in parts) {
        if (ambient && tag == "SecondHand") continue
        val target =
            if (tag == "SecondHand") {
                val group = branch.add("Group", "name" to "balance-seconds", *bounds)
                if (seconds != null) group.add("Transform", "target" to "alpha", "value" to "$seconds ? 255 : 0")
                group.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
                group.add("AnalogClock", *bounds)
            } else {
                clock
            }
        for (shadow in listOf(true, false)) {
            if (ambient && shadow) continue
            val resource = "base_hands_$part" + if (shadow) "_shadow" else ""
            val hand =
                target.add(
                    tag,
                    "resource" to resource,
                    "x" to offset,
                    "y" to 0,
                    "width" to width,
                    "height" to size,
                    "pivotX" to "0.5",
                    "pivotY" to "0.5",
                )
            if (shadow) {
                hand.set("y" to size / 90, "tintColor" to "#FF000000")
                hand.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
            } else {
                hand.set("tintColor" to if (tag == "SecondHand") SECOND_INK else HAND_INK)
            }
            if (tag == "SecondHand") {
                hand.add("Sweep", "frequency" to if (seconds == null) "15" else "SYNC_TO_DEVICE")
            }
        }
    }
}

private fun writeBalancePreview(drawable: Path) {
    val previewSize = 400
    val preview = BufferedImage(previewSize, previewSize, BufferedImage.TYPE_INT_ARGB)
    val graphics = preview.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        val scale = previewSize.toDouble() / HAND_HEIGHT
        graphics.scale(scale, scale)
        graphics.color = Color(0x392020)
        graphics.fillOval(0, 0, HAND_HEIGHT, HAND_HEIGHT)
        val center = HAND_HEIGHT / 2.0
        for ((part, angle) in listOf("hr" to 304.0, "min" to 48.0, "sec" to 192.0)) {
            val image = ImageIO.read(drawable.resolve("base_hands_$part.png").toFile())
            val paint = image.createGraphics()
            paint.composite = AlphaComposite.SrcIn
            paint.color = Color.decode((if (part == "sec") SECOND_INK else HAND_INK).takeLast(6).let { "#$it" })
            paint.fillRect(0, 0, image.width, image.height)
            paint.dispose()
            val original = graphics.transform
            graphics.rotate(Math.toRadians(angle), center, center)
            graphics.drawImage(image, (HAND_HEIGHT - HAND_WIDTH) / 2, 0, null)
            graphics.transform = original
        }
    } finally {
        graphics.dispose()
    }
    ImageIO.write(preview, "png", drawable.resolve("balance_preview.png").toFile())
}
