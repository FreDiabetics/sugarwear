package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.nio.file.Path
import javax.imageio.ImageIO

internal const val HAND_SET_FOUR_SECOND_HAND = "second_hand_tblack"
internal const val HAND_SET_FOUR_OPEN_CENTER = "second_hand_tblack_open_center"
private const val CENTER_RING_RADIUS = 10
private const val BASE_INK = 0xB3
private const val BASE_RGB = 0xB3B3B3

internal fun Element.restoreSharedSecondsArtwork() {
    for (selection in all(".//Condition[Expressions/Expression[@name='seconds_open_center']]")) {
        val original = selection.need("Default/Group/AnalogClock")
        selection.parentNode.replaceChild(original, selection)
    }
}

internal fun Element.configureSetFourSecondsArtwork(drawables: Path) {
    all(".//Group[not(@name='native-second-hand-shadow')]/AnalogClock/SecondHand[@resource='$HAND_SET_FOUR_SECOND_HAND']")
        .forEach { it.set("resource" to HAND_SET_FOUR_OPEN_CENTER) }

    val image = ImageIO.read(drawables.resolve("$HAND_SET_FOUR_SECOND_HAND.png").toFile())
    val centerX = (image.width - 1) / 2.0
    val centerY = (image.height - 1) / 2.0
    for (y in image.height / 2 - CENTER_RING_RADIUS until image.height / 2 + CENTER_RING_RADIUS) {
        for (x in image.width / 2 - CENTER_RING_RADIUS until image.width / 2 + CENTER_RING_RADIUS) {
            val dx = x - centerX
            val dy = y - centerY
            if (dx * dx + dy * dy > CENTER_RING_RADIUS * CENTER_RING_RADIUS) continue

            // The dark annulus is baked into the original seconds hand. Unmix it from the gray ink.
            val ink = image.getRGB(x, y)
            val luminance = (ink ushr 16) and 255
            if (luminance >= BASE_INK) continue
            val alpha = ((ink ushr 24) * luminance + BASE_INK / 2) / BASE_INK
            image.setRGB(x, y, (alpha shl 24) or BASE_RGB)
        }
    }
    check(ImageIO.write(image, "png", drawables.resolve("$HAND_SET_FOUR_OPEN_CENTER.png").toFile()))
}
