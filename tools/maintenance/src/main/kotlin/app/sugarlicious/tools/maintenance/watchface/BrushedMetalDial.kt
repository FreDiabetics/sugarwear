package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private const val DIAL_SIZE = 512
private const val DIAL_RADIUS = DIAL_SIZE / 2.0
private const val BRUSH_PITCH = 3.8
internal const val BRUSHED_METAL = "sugarwear_brushed_metal"

internal fun Element.addBrushedMetal(): Element =
    add("PartImage", "name" to BRUSHED_METAL, "x" to 0, "y" to 0, "width" to DIAL_SIZE, "height" to DIAL_SIZE).also {
        it.add("Image", "resource" to BRUSHED_METAL)
    }

internal fun writeBrushedMetal(drawable: Path) {
    val texture = BufferedImage(DIAL_SIZE, DIAL_SIZE, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until DIAL_SIZE) {
        for (x in 0 until DIAL_SIZE) {
            val dx = x + 0.5 - DIAL_RADIUS
            val dy = y + 0.5 - DIAL_RADIUS
            val radius = hypot(dx, dy)
            val coverage = (DIAL_RADIUS - radius).coerceIn(0.0, 1.0)
            if (coverage == 0.0) continue

            val outerBand = smoothFade((radius / DIAL_RADIUS - 0.51) / 0.42)
            val centerFade = smoothFade(radius / (DIAL_RADIUS * 0.37))
            val angle = atan2(dy, dx)
            val reflection = cos(2 * (angle - PI * 0.18))
            val phase = radius * (2 * PI / BRUSH_PITCH)
            // Uneven spacing and opposite light and dark edges give the disk its brushed finish.
            val groove = sin(phase + 0.64 * sin(radius * 0.11)) + 0.34 * sin(phase * 0.69)
            val signedOpacity =
                centerFade * (
                    groove * (4 + 11 * outerBand) * (0.83 + reflection * 0.17) +
                        reflection * (4 + 5 * outerBand)
                )
            val alpha = (abs(signedOpacity) * coverage).roundToInt()
            val ink = if (signedOpacity > 0) 0xFFFFFF else 0
            texture.setRGB(x, y, (alpha shl 24) or ink)
        }
    }
    ImageIO.write(texture, "png", drawable.resolve("$BRUSHED_METAL.png").toFile())
}

private fun smoothFade(value: Double): Double {
    val t = value.coerceIn(0.0, 1.0)
    return t * t * (3 - 2 * t)
}
