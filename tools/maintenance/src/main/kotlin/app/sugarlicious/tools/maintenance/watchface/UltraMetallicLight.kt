package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val ULTRA_METALLIC_LIGHT = "sugarwear_ultra_metallic_light"

private const val OUTPUT_SIZE = 512
private const val COMPOSITION_SCALE = 3.0
private const val LAYER_CENTER = 1000.0
private const val LAYER_VERTICAL_SCALE = 0.7
private const val ELLIPSE_RADIUS = 768.0
private const val GRADIENT_RADIUS = 774.0
private const val GRADIENT_CENTER_ALPHA = 0.78

private data class Glint(
    val positionX: Double,
    val sizeX: Double,
    val sizeY: Double,
    val opacity: Double,
)

private class Reflection(
    angleDegrees: Double,
    val opacity: Double,
    val xDirection: Double = 1.0,
) {
    private val angle = Math.toRadians(angleDegrees)
    val cosine = cos(angle)
    val sine = sin(angle)
}

// Positions in the Ultra Progress still composition, with each layer anchor applied.
private val glints =
    listOf(
        Glint(304.0, .28, .54611, .06),
        Glint(304.0, .61, .53311, .05),
        Glint(224.0, .69, .44311, .04),
        Glint(124.0, 1.07906, .40011, .03),
        Glint(770.624 - 768 * .48, .48, .45511, .05),
        Glint(1032 - 768 * 1.44, 1.44, .42611, .10),
        Glint(972 - 768 * .48, .48, .28111, .05),
    )

private val reflections =
    listOf(
        Reflection(90.0, .25),
        Reflection(90.0, .25, -1.0),
        Reflection(18.0, .20),
        Reflection(0.0, .17),
        Reflection(-18.0, .20),
        Reflection(18.0, .20, -1.0),
        Reflection(0.0, .173, -1.0),
        Reflection(-18.0, .20, -1.0),
    )

/** Render the vector lighting separately from the dial so WFF can move it with the sensor. */
internal fun writeUltraMetallicLight(drawable: Path) {
    val image = BufferedImage(OUTPUT_SIZE, OUTPUT_SIZE, BufferedImage.TYPE_INT_ARGB)
    val center = OUTPUT_SIZE / 2.0
    for (y in 0 until OUTPUT_SIZE) {
        for (x in 0 until OUTPUT_SIZE) {
            val dx = x + 0.5 - center
            val dy = y + 0.5 - center
            val coverage = (center - hypot(dx, dy)).coerceIn(0.0, 1.0)
            if (coverage == 0.0) continue
            val alpha = (metallicLightAlpha(dx * COMPOSITION_SCALE, dy * COMPOSITION_SCALE) * coverage * 255).roundToInt()
            if (alpha > 0) image.setRGB(x, y, (alpha shl 24) or 0xFFFFFF)
        }
    }
    check(ImageIO.write(image, "png", drawable.resolve("$ULTRA_METALLIC_LIGHT.png").toFile()))
}

private fun metallicLightAlpha(x: Double, y: Double): Double {
    var dialTransmission = 1.0
    for (reflection in reflections) {
        val localX = (x * reflection.cosine + y * reflection.sine) * reflection.xDirection + LAYER_CENTER
        val localY = (-x * reflection.sine + y * reflection.cosine) / LAYER_VERTICAL_SCALE
        var layerTransmission = 1.0
        for (glint in glints) {
            val distance = hypot((localX - glint.positionX) / glint.sizeX, localY / glint.sizeY)
            if (distance > ELLIPSE_RADIUS) continue
            val alpha = (1 - distance / GRADIENT_RADIUS) * GRADIENT_CENTER_ALPHA * glint.opacity
            layerTransmission *= 1 - alpha
        }
        dialTransmission *= 1 - (1 - layerTransmission) * reflection.opacity
    }
    return 1 - dialTransmission
}

internal fun Element.addUltraMetallicLight(x: Int, y: Int, size: Int, alpha: Int = 255): Element =
    add("PartImage", "name" to ULTRA_METALLIC_LIGHT, "x" to x, "y" to y, "width" to size, "height" to size, "alpha" to alpha).apply {
        set("pivotX" to "0.5", "pivotY" to "0.5")
        add("Image", "resource" to ULTRA_METALLIC_LIGHT)
        add("Gyro", "angle" to BRUSHED_METAL_TILT)
    }
