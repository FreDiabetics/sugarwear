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
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private const val DIAL_SIZE = 512
private const val DIAL_RADIUS = DIAL_SIZE / 2.0
private const val APEX_BRUSH_PITCH = 3.35
private const val APEX_REFLECTION_ANGLE = PI / 6
private const val ORBIT_BRUSH_PITCH = 3.2
private const val ORBIT_SHADOW_ALPHA = 145.0
private const val ORBIT_HIGHLIGHT_ALPHA = 6.0
private const val METAL_TILT_PROJECTION = "([ACCELEROMETER_X] + 0.5 * [ACCELEROMETER_Y])"

// Ease toward a 32-degree limit without an angular wrap or a jump near the flat position.
internal const val BRUSHED_METAL_TILT =
    "[ACCELEROMETER_IS_SUPPORTED] ? 32 * $METAL_TILT_PROJECTION / " +
        "sqrt(49 + $METAL_TILT_PROJECTION * $METAL_TILT_PROJECTION) : 0"
internal const val BRUSHED_METAL = "sugarwear_brushed_metal"

internal fun Element.addBrushedMetal(): Element {
    val texture =
        one("PartImage[@name='$BRUSHED_METAL']")
            ?: add("PartImage", "name" to BRUSHED_METAL, "x" to 0, "y" to 0, "width" to DIAL_SIZE, "height" to DIAL_SIZE)
                .also { it.add("Image", "resource" to BRUSHED_METAL) }
    texture.set("pivotX" to "0.5", "pivotY" to "0.5")
    val gyro = texture.one("Gyro") ?: texture.add("Gyro")
    gyro.set("angle" to BRUSHED_METAL_TILT)
    return texture
}

internal fun writeApexBrushedMetal(drawable: Path) = writeBrushedMetal(drawable, ::apexBrushedMetalOpacity)

internal fun writeOrbitBrushedMetal(drawable: Path) = writeBrushedMetal(drawable, ::orbitBrushedMetalOpacity)

private fun writeBrushedMetal(drawable: Path, opacity: (radius: Double, angle: Double) -> Double) {
    val texture = BufferedImage(DIAL_SIZE, DIAL_SIZE, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until DIAL_SIZE) {
        for (x in 0 until DIAL_SIZE) {
            val dx = x + 0.5 - DIAL_RADIUS
            val dy = y + 0.5 - DIAL_RADIUS
            val radius = hypot(dx, dy)
            val coverage = (DIAL_RADIUS - radius).coerceIn(0.0, 1.0)
            if (coverage == 0.0) continue

            val signedOpacity = opacity(radius, atan2(dy, dx))
            val alpha = (abs(signedOpacity) * coverage).roundToInt()
            val ink = if (signedOpacity > 0) 0xFFFFFF else 0
            texture.setRGB(x, y, (alpha shl 24) or ink)
        }
    }
    ImageIO.write(texture, "png", drawable.resolve("$BRUSHED_METAL.png").toFile())
}

private fun orbitBrushedMetalOpacity(radius: Double, angle: Double): Double {
    val relativeRadius = radius / DIAL_RADIUS
    val centerBlend = smoothFade(relativeRadius / 0.24)
    val edgeBlend = smoothFade((relativeRadius - 0.36) / 0.58)
    // The full cosine range keeps the opposed reflections continuous at the shoulders.
    val light = smoothFade(0.5 + 0.5 * cos(2 * angle))
    val shade = -ORBIT_SHADOW_ALPHA * (1.0 - light)
    val glint = ORBIT_HIGHLIGHT_ALPHA * light.pow(4)
    val phase = radius * (2 * PI / ORBIT_BRUSH_PITCH)
    val brushing = (sin(phase + 0.38 * sin(radius * 0.105)) + 0.23 * sin(phase * 1.61)) * (3 + 5 * edgeBlend)
    return (shade + glint + brushing) * centerBlend - ORBIT_SHADOW_ALPHA * 0.47 * (1.0 - centerBlend)
}

private fun apexBrushedMetalOpacity(radius: Double, angle: Double): Double {
    val relativeRadius = radius / DIAL_RADIUS
    val outerBand = smoothFade((relativeRadius - 0.39) / 0.56)
    val centerFade = smoothFade(relativeRadius / 0.29)
    // The source dial has three reflections, at 30, 150 and 270 degrees.
    val direction = 3 * (angle - APEX_REFLECTION_ANGLE)
    val reflectedLight = cos(direction)
    val specularCrest = (0.5 + 0.5 * cos(direction - PI / 15)).pow(7)
    val reflection = 12 * reflectedLight + 4 * specularCrest
    val phase = radius * (2 * PI / APEX_BRUSH_PITCH) + 0.36 * sin(radius * 0.083) + 0.14 * sin(radius * 0.027)
    val groove = sin(phase) + 0.21 * sin(phase * 1.67)
    val brushStrength = (2.4 + 1.5 * outerBand) * (0.67 + 0.33 * reflectedLight)
    return centerFade * (reflection + groove * brushStrength)
}

private fun smoothFade(value: Double): Double {
    val t = value.coerceIn(0.0, 1.0)
    return t * t * (3 - 2 * t)
}
