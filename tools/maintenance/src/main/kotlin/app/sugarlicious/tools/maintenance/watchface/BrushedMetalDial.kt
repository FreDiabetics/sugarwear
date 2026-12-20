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
private const val APEX_BRUSH_PITCH = 4.55
private const val APEX_REFLECTION_ANGLE = -PI / 12
private const val APEX_MAX_SHADE_ALPHA = 40.0
private const val APEX_MAX_HIGHLIGHT_ALPHA = 88.0
private const val APEX_BRUSH_STRENGTH = 0.66
private const val ORBIT_BRUSH_PITCH = 3.2
private const val ORBIT_SHADOW_ALPHA = 157.0
internal const val BRUSHED_METAL_TILT =
    "[ACCELEROMETER_IS_SUPPORTED] ? clamp(1.7 * [ACCELEROMETER_ANGLE_X] + 0.8 * [ACCELEROMETER_ANGLE_Y], -90, 90) : 0"
private const val METAL_ACCEL_X = "[ACCELEROMETER_X]"
private const val METAL_ACCEL_Y = "[ACCELEROMETER_Y]"

// Opposing highlights repeat every 180 degrees, so the slope determines the rotation.
internal const val ORBIT_BRUSHED_METAL_TILT =
    "[ACCELEROMETER_IS_SUPPORTED] && abs($METAL_ACCEL_X) + abs($METAL_ACCEL_Y) > 0.35 ? " +
        "(abs($METAL_ACCEL_X) < 0.02 ? 90 : deg(atan(-$METAL_ACCEL_Y / $METAL_ACCEL_X))) : 0"
internal const val BRUSHED_METAL = "sugarwear_brushed_metal"

internal fun Element.addBrushedMetal(tilt: String = BRUSHED_METAL_TILT): Element {
    val texture =
        one("PartImage[@name='$BRUSHED_METAL']")
            ?: add("PartImage", "name" to BRUSHED_METAL, "x" to 0, "y" to 0, "width" to DIAL_SIZE, "height" to DIAL_SIZE)
                .also { it.add("Image", "resource" to BRUSHED_METAL) }
    texture.set("pivotX" to "0.5", "pivotY" to "0.5")
    val gyro = texture.one("Gyro") ?: texture.add("Gyro")
    gyro.set("angle" to tilt)
    return texture
}

internal fun writeApexBrushedMetal(drawable: Path) =
    writeBrushedMetal(drawable) { radius, angle -> apexBrushedMetalOpacity(radius, angle) * APEX_BRUSH_STRENGTH }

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
    // Broad opposing highlights show the base color. The darker sectors supply most of the contrast.
    val highlight = smoothFade((abs(cos(angle)) - 0.43) / 0.48)
    val shade = -ORBIT_SHADOW_ALPHA * (1.0 - highlight)
    val phase = radius * (2 * PI / ORBIT_BRUSH_PITCH)
    val brushing = (sin(phase + 0.38 * sin(radius * 0.105)) + 0.23 * sin(phase * 1.61)) * (6 + 6 * edgeBlend)
    return (shade + brushing) * centerBlend - ORBIT_SHADOW_ALPHA * 0.47 * (1.0 - centerBlend)
}

private fun apexBrushedMetalOpacity(radius: Double, angle: Double): Double {
    val relativeRadius = radius / DIAL_RADIUS
    val outerBand = smoothFade((relativeRadius - 0.39) / 0.56)
    val centerFade = smoothFade(relativeRadius / 0.29)
    val direction = angle - APEX_REFLECTION_ANGLE
    val broadReflection = cos(2 * direction)
    // Both sides catch the light. The narrower reflection adds sheen without washing over the dial.
    val shine = (35 * broadReflection.coerceAtLeast(0.0) + 22 * cos(direction).pow(8)) * (0.87 + 0.13 * outerBand)
    val shade = 16 * broadReflection.coerceAtMost(0.0)
    val phase = radius * (2 * PI / APEX_BRUSH_PITCH)
    val groove = sin(phase + 0.66 * sin(radius * 0.105)) + 0.27 * sin(phase * 1.57)
    val brushedSurface = groove * (11 + 15 * outerBand)
    return (centerFade * (shine + shade + brushedSurface)).coerceIn(-APEX_MAX_SHADE_ALPHA, APEX_MAX_HIGHLIGHT_ALPHA)
}

private fun smoothFade(value: Double): Double {
    val t = value.coerceIn(0.0, 1.0)
    return t * t * (3 - 2 * t)
}
