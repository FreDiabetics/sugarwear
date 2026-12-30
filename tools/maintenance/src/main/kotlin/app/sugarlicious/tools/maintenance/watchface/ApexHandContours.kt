package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.roundToInt

private const val CONTOUR = "apex-solid-contour"
private val contourHands = listOf("ultra_analog_hour", "ultra_analog_minute", "hour_hand_tblack", "minute_hand_tblack")

// Keep the original silhouette and pivot. Only the outer three pixels form
// the black contour, leaving the original face and inset visible.
internal fun writeApexSolidHandContours(drawables: Path) {
    for (resource in contourHands) {
        val source = ImageIO.read(drawables.resolve("$resource.png").toFile())
        if (resource.endsWith("_tblack")) {
            writeSolidAmbientHand(source, drawables.resolve("${resource}_solid_aod.png"))
        }
        val image = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        val bounds = 0 until source.width
        val rows = 0 until source.height
        for (y in rows) {
            for (x in bounds) {
                val alpha = source.getRGB(x, y) ushr 24
                if (alpha == 0) continue
                var core = alpha
                for (dy in -3..3) {
                    for (dx in -3..3) {
                        if (dx * dx + dy * dy > 9) continue
                        val neighbor = if (x + dx in bounds && y + dy in rows) source.getRGB(x + dx, y + dy) ushr 24 else 0
                        core = minOf(core, neighbor)
                    }
                }
                image.setRGB(x, y, (alpha - core) shl 24)
            }
        }
        check(ImageIO.write(image, "png", drawables.resolve("apex_solid_$resource.png").toFile()))
    }
}

private fun writeSolidAmbientHand(source: BufferedImage, destination: Path) {
    val image = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until source.height) {
        for (x in 0 until source.width) {
            val pixel = source.getRGB(x, y)
            // Map the original black body and #B3B3B3 line to white and black.
            val ink = (255 * (1.0 - (pixel and 0xff) / 179.0)).roundToInt().coerceIn(0, 255)
            image.setRGB(x, y, (pixel and 0xff000000.toInt()) or (ink * 0x010101))
        }
    }
    check(ImageIO.write(image, "png", destination.toFile()))
}

internal fun Element.configureApexSolidSetFourAmbient() {
    val selector = need("Group[@name='ambient-native-clock']/Condition")
    val key = "ambient_solid_hand_set_four"
    val expressions = selector.need("Expressions")
    expressions.one("Expression[@name='$key']")?.remove()
    selector.one("Compare[@expression='$key']")?.remove()
    val original = selector.need("Compare[@expression='hand_style_2']")
    val selected = expressions.add("Expression", "name" to key)
    selected.textContent = "[CONFIGURATION.handStyle] == \"2\" && $APEX_NORMAL_STYLE"
    val branch = original.copy().set("expression" to key)
    selector.insertBefore(branch, original)
    branch.one("Group[@name='$CONTOUR']")?.remove()
    val clock = branch.need("AnalogClock")
    clock.all("Variant[@target='alpha']").forEach(Element::remove)
    for (hand in clock.all("HourHand | MinuteHand")) {
        hand.removeAttribute("tintColor")
        hand.set("resource" to "${hand.attr("resource")}_solid_aod")
    }
}

internal fun Element.configureApexSolidHandContours() {
    all(".//Group[@name='$CONTOUR']").forEach(Element::remove)
    val styles = ".//Group[@name='hand-style-2' or @name='hand-style-ultra_analog']"
    val ambient = "Group[@name='ambient-native-clock']/Condition/Compare[@expression='hand_style_2' or @expression='ambient_hand_ultra_analog']"
    for (style in all("$styles | $ambient")) {
        val clocks = style.all("AnalogClock[HourHand or MinuteHand]")
        val anchor = clocks.last()
        val group = style.add("Group", "name" to CONTOUR, "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        style.insertBefore(group, anchor.nextSibling)
        group.add("Transform", "target" to "alpha", "value" to "$APEX_NORMAL_STYLE ? 255 : 0")
        if (style.attr("expression") == "ambient_hand_ultra_analog") {
            group.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        }
        val clock = anchor.copy()
        clock.all("HourHand | MinuteHand").forEach(Element::remove)
        for (hand in style.all("AnalogClock/HourHand | AnalogClock/MinuteHand")) {
            val resource = hand.attr("resource")
            if (resource in contourHands) {
                clock.insertBefore(hand.copy().set("resource" to "apex_solid_$resource", "tintColor" to "#FFFFFFFF"), clock.one("Variant"))
            }
        }
        group.appendChild(clock)
    }
}
