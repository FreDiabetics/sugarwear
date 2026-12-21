package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Arc2D
import java.awt.geom.Area
import java.awt.geom.Ellipse2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.sin

private const val ORBIT_PREVIEW_SIDE = 512
private const val ORBIT_PREVIEW_CENTER = ORBIT_PREVIEW_SIDE / 2

/** Fixed demonstration values, shared by the catalog and the Metallic editor option. */
internal fun generateOrbitEditorPreview(face: Element, drawable: Path) {
    val preview = BufferedImage(ORBIT_PREVIEW_SIDE, ORBIT_PREVIEW_SIDE, BufferedImage.TYPE_INT_ARGB)
    val graphics = preview.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        graphics.clip = Ellipse2D.Double(0.0, 0.0, ORBIT_PREVIEW_SIDE.toDouble(), ORBIT_PREVIEW_SIDE.toDouble())
        val base = face.need("Scene/Group[@name='original-metal-background']//PartDraw[@name='metallic-background-base']/Ellipse/Fill")
        graphics.color = Color(base.attr("color").takeLast(6).toInt(16))
        graphics.fillRect(0, 0, ORBIT_PREVIEW_SIDE, ORBIT_PREVIEW_SIDE)
        val brush = ImageIO.read(drawable.resolve("$BRUSHED_METAL.png").toFile())
        val light = ImageIO.read(drawable.resolve("$ULTRA_METALLIC_LIGHT.png").toFile())
        graphics.drawImage(brush, 0, 0, null)
        graphics.drawImage(light, 0, 0, null)
        graphics.drawOrbitDialSample(drawable, brush, light)
    } finally {
        graphics.dispose()
    }
    ImageIO.write(preview, "png", drawable.resolve("orbit_catalog_preview.png").toFile())

    val icon = BufferedImage(160, 160, BufferedImage.TYPE_INT_ARGB)
    val small = icon.createGraphics()
    try {
        small.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        small.drawImage(preview, 0, 0, icon.width, icon.height, null)
    } finally {
        small.dispose()
    }
    ImageIO.write(icon, "png", drawable.resolve("orbit_option_orbitdisplaymode_normal.png").toFile())
}

private fun Graphics2D.drawOrbitDialSample(
    drawable: Path,
    brush: BufferedImage,
    light: BufferedImage,
) {
    val accent = Color(0xFFFF5F0D.toInt())
    val track = Color(0x242424)
    val center = ORBIT_PREVIEW_CENTER
    color = Color.WHITE
    for (tick in 0 until 60) {
        val angle = Math.toRadians(tick * 6.0)
        val inside = if (tick % 5 == 0) 239 else 247
        stroke = BasicStroke(if (tick % 5 == 0) 4f else 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        drawLine(center + (sin(angle) * inside).toInt(), center - (cos(angle) * inside).toInt(), center + (sin(angle) * 251).toInt(), center - (cos(angle) * 251).toInt())
    }
    drawImage(ImageIO.read(drawable.resolve("hour_indices.png").toFile()), 0, 0, ORBIT_PREVIEW_SIDE, ORBIT_PREVIEW_SIDE, null)
    for ((start, progress) in listOf(17 to 45, 205 to 31, 294 to 23)) {
        stroke = BasicStroke(18f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        color = track
        drawArc(34, 34, 444, 444, start, 58)
        color = accent
        drawArc(34, 34, 444, 444, start, progress)
    }

    val graph = Area(Ellipse2D.Double(91.0, 91.0, 330.0, 330.0))
    graph.intersect(Area(Rectangle2D.Double(91.0, 91.0, 330.0, 153.0)))
    drawOrbitSurface(graph, ORBIT_GRAPH_SURFACE, brush, light, ORBIT_GRAPH_LIGHT_ALPHA)
    color = Color(0x535353)
    stroke = BasicStroke(2f)
    drawLine(133, 154, 379, 154)
    drawLine(133, 199, 379, 199)
    color = Color.WHITE
    for ((index, y) in listOf(165, 169, 171, 173, 174, 172, 173, 175, 177, 175, 176, 174, 173, 172, 171, 170).withIndex()) {
        fillOval(154 + index * 13, y, 7, 7)
    }

    val roundSlot = Ellipse2D.Double(67.0, 287.0, 162.0, 162.0)
    drawOrbitSurface(roundSlot, ORBIT_COMPLICATION_SURFACE, brush, light, ORBIT_COMPLICATION_LIGHT_ALPHA)
    color = Color(0x414141)
    stroke = BasicStroke(9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
    drawArc(80, 300, 136, 136, 137, 265)
    color = accent
    drawArc(80, 300, 136, 136, 144, 60)
    color = Color.WHITE
    orbitPreviewLabel("123", 148, 371, 44)
    orbitPreviewLabel("→", 148, 405, 24)

    val band = BasicStroke(40.96f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
    for (diameter in listOf(191.14, 289.0)) {
        val start = center - diameter / 2
        val arc = Arc2D.Double(start, start, diameter, diameter, 0.0, -90.0, Arc2D.OPEN)
        drawOrbitSurface(band.createStrokedShape(arc), ORBIT_CURVED_SURFACE, brush, light, ORBIT_CURVED_LIGHT_ALPHA, ORBIT_CURVED_BRUSH_ALPHA)
    }
    val weather = ImageIO.read(drawable.resolve("orbit_weather_google_ic_partly_cloudy_day_2.png").toFile())
    drawImage(weather, 314, 297, 23, 23, null)
    color = Color.WHITE
    orbitPreviewLabel("23°", 360, 317, 28)
    orbitPreviewLabel("11:00", 351, 372, 23)

    for ((hand, angle) in listOf("hour" to 304.0, "minute" to 48.0, "second" to 180.0)) {
        val previous = transform
        rotate(Math.toRadians(angle), center.toDouble(), center.toDouble())
        val image = ImageIO.read(drawable.resolve("orbit_custom_${hand}_4.png").toFile())
        drawImage(image, 0, 0, ORBIT_PREVIEW_SIDE, ORBIT_PREVIEW_SIDE, null)
        transform = previous
    }
}

private fun Graphics2D.drawOrbitSurface(
    shape: Shape,
    baseColor: String,
    brush: BufferedImage,
    light: BufferedImage,
    lightAlpha: Int,
    brushAlpha: Int = ORBIT_SURFACE_BRUSH_ALPHA,
) {
    val previousClip = clip
    val previousComposite = composite
    try {
        clip(shape)
        color = Color(baseColor.takeLast(6).toInt(16))
        fill(shape)
        composite = AlphaComposite.SrcOver.derive(brushAlpha / 255f)
        drawImage(brush, 0, 0, null)
        composite = AlphaComposite.SrcOver.derive(lightAlpha / 255f)
        drawImage(light, 0, 0, null)
    } finally {
        composite = previousComposite
        clip = previousClip
    }
}

private fun Graphics2D.orbitPreviewLabel(text: String, x: Int, y: Int, size: Int) {
    font = Font(Font.SANS_SERIF, Font.BOLD, size)
    drawString(text, x - fontMetrics.stringWidth(text) / 2, y)
}
