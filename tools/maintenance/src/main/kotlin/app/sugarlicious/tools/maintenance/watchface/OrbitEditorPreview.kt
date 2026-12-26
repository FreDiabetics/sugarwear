package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.sin

private const val ORBIT_PREVIEW_SIDE = 512
private const val ORBIT_PREVIEW_CENTER = ORBIT_PREVIEW_SIDE / 2

internal fun generateOrbitEditorPreview(face: Element, drawable: Path) {
    val configs = face.need("UserConfigurations")
    val options = configs.all("ListConfiguration")
    val defaults = options.associate { it.attr("id") to it.attr("defaultValue").removeSuffix("_tick") }
    val defaultDial = "orbit_option_orbitdisplaymode_${defaults.getValue("orbitDisplayMode")}"
    val previews = mutableMapOf("orbit_catalog_preview" to defaults)
    for (setting in options) {
        val key = setting.attr("id")
        for (option in setting.all("ListOption")) {
            // A still preview shows the same hand for sweep and tick motion.
            val value = option.attr("id").removeSuffix("_tick")
            val resource =
                if (value == defaults.getValue(key)) {
                    defaultDial
                } else {
                    "orbit_option_${key.lowercase()}_$value"
                }
            option.set("icon" to resource)
            previews.putIfAbsent(resource, defaults + (key to value))
        }
    }
    val metallicDial = ImageIO.read(drawable.resolve("$ORBIT_STOCK_GRAY.png").toFile())
    val light = ImageIO.read(drawable.resolve("$ULTRA_METALLIC_LIGHT.png").toFile())
    val indices = ImageIO.read(drawable.resolve("hour_indices.png").toFile())
    val graph = ImageIO.read(drawable.resolve("orbit_graph_panel.png").toFile())
    for ((resource, values) in previews) {
        val metallic = values.getValue("orbitDisplayMode") == "normal"
        val accent = if (metallic) defaultPreviewInk(configs, "normalAccent") else defaultPreviewInk(configs, "primary", 2)
        val ink = if (metallic) Color.WHITE else defaultPreviewInk(configs, "primary")
        val bar = if (metallic) accent else defaultPreviewInk(configs, "secondary", 2)
        val seconds = values.getValue("secondSweep")
        val secondsInk =
            when (seconds) {
                "0" -> Color.WHITE
                "2" -> Color(0xFF4040)
                else -> if (metallic) accent else defaultPreviewInk(configs, "tertiary", 1)
            }
        val size = if (resource == "orbit_catalog_preview") PREVIEW_CATALOG_SIZE else PREVIEW_OPTION_SIZE
        val preview = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val graphics = preview.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            val scale = size.toDouble() / ORBIT_PREVIEW_SIDE
            graphics.scale(scale, scale)
            graphics.clip = Ellipse2D.Double(0.0, 0.0, 512.0, 512.0)
            graphics.color = Color.BLACK
            graphics.fillRect(0, 0, 512, 512)
            if (metallic) {
                graphics.drawImage(metallicDial, 0, 0, 512, 512, null)
                graphics.composite = AlphaComposite.SrcOver.derive(ORBIT_DIAL_LIGHT_ALPHA / 255f)
                graphics.drawImage(light, 0, 0, 512, 512, null)
                graphics.composite = AlphaComposite.SrcOver
            }
            val indexInk = if (values.getValue("dialInk") == "0") accent else ink
            graphics.drawOrbitDialSample(indices, graph, indexInk, ink, accent, metallic)
            for ((key, option) in values) {
                if (key.startsWith("outer_progress_")) {
                    graphics.drawOuterPreview(face, key, option, bar, ink)
                }
            }
            graphics.drawPreviewHands(face, drawable, values.getValue("apexHands"), seconds, secondsInk, accent, metallic)
        } finally {
            graphics.dispose()
        }
        ImageIO.write(preview, "png", drawable.resolve("$resource.png").toFile())
    }
}

private fun Graphics2D.drawOrbitDialSample(
    indices: BufferedImage,
    graph: BufferedImage,
    indexInk: Color,
    ink: Color,
    accent: Color,
    metallic: Boolean,
) {
    val center = ORBIT_PREVIEW_CENTER
    color = indexInk
    for (tick in 0 until 60) {
        val angle = Math.toRadians(tick * 6.0)
        val inside = if (tick % 5 == 0) 239 else 247
        stroke = roundedStroke(if (tick % 5 == 0) 4f else 2f)
        draw(Line2D.Double(center + sin(angle) * inside, center - cos(angle) * inside, center + sin(angle) * 251, center - cos(angle) * 251))
    }
    drawImage(tintedPreviewImage(indices, indexInk), 0, 0, 512, 512, null)
    drawImage(tintedPreviewImage(graph, Color.BLACK), 91, 91, 330, 143, null)
    drawPreviewHistory(135.0, 135.0, 242.0, 83.0, accent, accent, if (metallic) Color.WHITE else ink)

    color = Color.BLACK
    fill(Ellipse2D.Double(67.0, 287.0, 162.0, 162.0))
    color = Color(0x292929)
    stroke = roundedStroke(13.6533f)
    draw(Arc2D.Double(80.87, 300.87, 134.26, 134.26, -130.0, -280.0, Arc2D.OPEN))
    color = accent
    draw(Arc2D.Double(80.87, 300.87, 134.26, 134.26, -130.0, -100.0, Arc2D.OPEN))
    color = ink
    drawCenteredSample(sampleGlucose, 148.0, 374.0, 44)
    color = accent
    drawPreviewTrend(148.0, 419.0, 18.0)

    color = Color.BLACK
    stroke = BasicStroke(40.96f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
    for (diameter in listOf(191.14, 289.0)) {
        val start = center - diameter / 2
        draw(Arc2D.Double(start, start, diameter, diameter, 0.0, -90.0, Arc2D.OPEN))
    }
    color = ink
    val original = transform
    rotate(Math.toRadians(-32.0), 336.0, 307.0)
    drawCenteredSample("$sampleDelta $sampleAge", 336.0, 316.0, 25)
    transform = original
    rotate(Math.toRadians(-44.0), 361.0, 355.0)
    drawCenteredSample("11:00", 361.0, 364.0, 27)
    transform = original
}
