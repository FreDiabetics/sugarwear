package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.nio.file.Path
import javax.imageio.ImageIO

private const val TRANSPARENT_SECOND_HAND = "second_hand_transparent"
internal const val OPEN_CENTER_SECOND_HAND = "second_hand_transparent_open_center"
private const val SECONDS_CENTER_EXPRESSION = "seconds_open_center"
internal const val SECONDS_CENTER_CONDITION = "Condition[Expressions/Expression[@name='$SECONDS_CENTER_EXPRESSION']]"
private const val CENTER_DISK_RADIUS = 6

/** The two hand styles share the seconds artwork. Only style 1 shows the underlying hub. */
internal fun Element.configureSetThreeSecondsArtwork(handSetting: String, drawables: Path) {
    val clocks =
        all(
            ".//Group[not(@name='native-second-hand-shadow' or ancestor::$SECONDS_CENTER_CONDITION)]/" +
                "AnalogClock[SecondHand[@resource='$TRANSPARENT_SECOND_HAND']]",
        )
    for (clock in clocks) {
        val style = clock.parentNode as Element
        style.one("Group[@name='native-second-hand-shadow']")?.remove()
        val selection = style.add("Condition")
        style.insertBefore(selection, clock)
        selection.add("Expressions").add("Expression", "name" to SECONDS_CENTER_EXPRESSION).textContent =
            "[CONFIGURATION.$handSetting] == \"1\""

        val openCenter = clock.copy()
        openCenter.need("SecondHand").set("resource" to OPEN_CENTER_SECOND_HAND)
        selection.add("Compare", "expression" to SECONDS_CENTER_EXPRESSION).appendSecondsClock("set-three-seconds-open-center", openCenter)
        selection.add("Default").appendSecondsClock("shared-seconds-original-center", clock)
    }
    writeOpenCenterArtwork(drawables)
}

private fun Element.appendSecondsClock(name: String, clock: Element) {
    add("Group", "name" to name, "x" to 0, "y" to 0, "width" to clock.attr("width"), "height" to clock.attr("height")).appendChild(clock)
}

private fun writeOpenCenterArtwork(drawables: Path) {
    val image = ImageIO.read(drawables.resolve("$TRANSPARENT_SECOND_HAND.png").toFile())
    val centerX = (image.width - 1) / 2.0
    val centerY = (image.height - 1) / 2.0
    for (y in image.height / 2 - CENTER_DISK_RADIUS until image.height / 2 + CENTER_DISK_RADIUS) {
        for (x in image.width / 2 - CENTER_DISK_RADIUS until image.width / 2 + CENTER_DISK_RADIUS) {
            val dx = x - centerX
            val dy = y - centerY
            if (dx * dx + dy * dy > CENTER_DISK_RADIUS * CENTER_DISK_RADIUS) continue

            // The dark disk is baked into the white bitmap. Convert its antialiased edge
            // to alpha so the rim and the rotating hand retain their original outline.
            val ink = image.getRGB(x, y)
            val luminance = (ink ushr 16) and 255
            val alpha = ((ink ushr 24) * luminance + 127) / 255
            image.setRGB(x, y, (alpha shl 24) or 0xFFFFFF)
        }
    }
    check(ImageIO.write(image, "png", drawables.resolve("$OPEN_CENTER_SECOND_HAND.png").toFile()))
}
