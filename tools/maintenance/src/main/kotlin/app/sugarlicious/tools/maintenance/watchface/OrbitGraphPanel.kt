package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.sin

internal const val ORBIT_GRAPH_PANEL_DIAMETER = 322
internal const val ORBIT_GRAPH_GRID = "orbit_graph_grid"

// Ultra Performance renders its white grid at about 20% opacity.
internal const val ORBIT_GRAPH_GRID_ALPHA = 26
internal const val ORBIT_TARGET_NORMAL = "#FF313131"
internal const val ORBIT_TARGET_CUSTOM = "#FF3E3E3E"
private const val ORBIT_GRAPH_PANEL_HEIGHT = ORBIT_GRAPH_PANEL_DIAMETER / 2
private const val GRAPH_TAP_X = 141
private const val GRAPH_TAP_Y = 139
private const val GRAPH_TAP_WIDTH = 230
private const val GRAPH_TAP_HEIGHT = 89

internal fun configureOrbitGraphPanel(face: Element, drawable: Path) {
    val scene = face.need("Scene")
    val dial = scene.need("Group[@name='dial']")
    val panel = dial.need("Group[@name='upper-graph']/PartImage[@name='graph-panel']")
    val slot = scene.need("ComplicationSlot[@slotId='18']")
    val panelWidth = ORBIT_GRAPH_PANEL_DIAMETER
    val previousHeight = panel.attr("height").toInt()
    val previousTop = panel.attr("y").toInt()
    val panelTop = 93
    for (chart in slot.all(".//PartImage[Image[starts-with(@resource,'[COMPLICATION.')]]")) {
        // Keep each atlas image on its existing row when resizing the visible plot.
        val rows = chart.attr("height").toInt() / previousHeight
        val row = (previousTop - chart.attr("y").toInt()) / previousHeight
        chart.set("x" to 95, "width" to panelWidth, "height" to rows * ORBIT_GRAPH_PANEL_HEIGHT, "y" to panelTop - row * ORBIT_GRAPH_PANEL_HEIGHT)
    }
    panel.set("x" to 95, "y" to panelTop, "width" to panelWidth, "height" to ORBIT_GRAPH_PANEL_HEIGHT)
    // The background and grid share one layer. The provider and its clipping mask live in slot 18.
    val graph = panel.need("..")
    graph.need("Variant[@mode='AMBIENT' and @target='alpha']").set("value" to 0)
    panel.one("Variant[@mode='AMBIENT' and @target='tintColor']")?.remove()
    graph.one("PartImage[@name='graph-grid']")?.remove()
    val grid = graph.add("PartImage", "name" to "graph-grid", "alpha" to ORBIT_GRAPH_GRID_ALPHA)
    for (key in listOf("x", "y", "width", "height")) grid.set(key to panel.attr(key))
    grid.add("Image", "resource" to ORBIT_GRAPH_GRID)
    for (target in slot.all(".//PartImage[@name='graph-target-range']")) {
        val normal = target.need("ancestor::Compare").attr("expression") == "orbit_layered_normal"
        target.set("tintColor" to if (normal) ORBIT_TARGET_NORMAL else ORBIT_TARGET_CUSTOM)
    }
    slot.alignGraphPanel(panel)
    if (dial.nextSibling != slot) scene.insertBefore(slot, dial.nextSibling)
    face.all(".//PartDraw[@name='graph-rounded-corners']").forEach(Element::remove)

    // Keep the explicit launch inside the surrounding complication arcs.
    val tapBounds = arrayOf("x" to GRAPH_TAP_X, "y" to GRAPH_TAP_Y, "width" to GRAPH_TAP_WIDTH, "height" to GRAPH_TAP_HEIGHT)
    for (target in face.all("Scene/Group[@name='native-graph-popup-tap']//PartDraw[Launch]")) {
        target.set(*tapBounds)
        target.need("Rectangle").set("width" to GRAPH_TAP_WIDTH, "height" to GRAPH_TAP_HEIGHT)
    }

    val width = panelWidth * 2
    val height = ORBIT_GRAPH_PANEL_HEIGHT * 2
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.color = Color.WHITE
        // End the semicircle at the baseline. The last row stays solid across both square corners.
        graphics.fill(Ellipse2D.Double(0.0, 0.0, width.toDouble(), height * 2.0))
        graphics.fillRect(0, height - 1, width, 1)
    } finally {
        graphics.dispose()
    }
    val resource = panel.need("Image").attr("resource")
    ImageIO.write(image, "png", drawable.resolve("$resource.png").toFile())
    writeOrbitGraphGrid(drawable, image)
}

private fun writeOrbitGraphGrid(drawable: Path, panel: BufferedImage) {
    // The Samsung asset has a 152 px radius and its baseline sits two pixels
    // above the bottom. Keep the original inner grid at its native scale.
    fun artwork(name: String) =
        checkNotNull(OrbitGraphResource::class.java.getResourceAsStream("/orbit/ultra_performance_arch_$name.png"))
            .use { ImageIO.read(it) }
    val lines = artwork("line")
    val solid = artwork("solid")
    val grid = BufferedImage(panel.width, panel.height, BufferedImage.TYPE_INT_ARGB)
    val graphics = grid.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        val radius = panel.width / 2.0
        val scale = radius / 151.0
        graphics.translate(radius, radius)
        graphics.scale(scale, scale)
        // The original alternating fills have about 11% opacity against 20%
        // for the lines. Apply the same ratio before halving the whole grid.
        graphics.composite = AlphaComposite.SrcOver.derive(0.55f)
        graphics.drawImage(solid, -152, -150, null)
        graphics.color = Color.WHITE
        graphics.stroke = BasicStroke(12.8f)
        // Continue the filled rows at the same 25.6 px interval.
        for (ring in listOf(17.6, 43.2, 120.0, 145.6)) {
            graphics.draw(Ellipse2D.Double(-ring, -ring, 2 * ring, 2 * ring))
        }
        graphics.composite = AlphaComposite.SrcOver
        graphics.drawImage(lines, -152, -150, null)
        graphics.stroke = BasicStroke(1.25f)
        // Continue the grid inside the former cutout and beyond the original outer row.
        for (ring in listOf(11.2, 24.0, 36.8, 49.6, 126.4, 139.2, 152.0)) {
            graphics.draw(Ellipse2D.Double(-ring, -ring, 2 * ring, 2 * ring))
        }
        for (index in -14..14) {
            val angle = Math.toRadians(index * 6.15)
            val x = sin(angle)
            val y = -cos(angle)
            graphics.draw(Line2D.Double(11.2 * x, 11.2 * y, 62.4 * x, 62.4 * y))
            graphics.draw(Line2D.Double(113.6 * x, 113.6 * y, 152 * x, 152 * y))
        }
        graphics.transform = java.awt.geom.AffineTransform()
        graphics.composite = AlphaComposite.DstIn
        graphics.drawImage(panel, 0, 0, null)
    } finally {
        graphics.dispose()
    }
    ImageIO.write(grid, "png", drawable.resolve("$ORBIT_GRAPH_GRID.png").toFile())
}

private object OrbitGraphResource
