package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

private const val GRAPH_TAP_X = 141
private const val GRAPH_TAP_Y = 139
private const val GRAPH_TAP_WIDTH = 230
private const val GRAPH_TAP_HEIGHT = 89

internal fun configureOrbitGraphPanel(face: Element, drawable: Path) {
    val panel = face.need("Scene/Group[@name='dial']/Group[@name='upper-graph']/PartImage[@name='graph-panel']")
    face.all(".//PartDraw[@name='graph-rounded-corners']").forEach(Element::remove)

    // Both the provider and palette-aware launch use the same inset. The visible
    // panel shoulders can overlap the outer complication arcs.
    val tapBounds = arrayOf("x" to GRAPH_TAP_X, "y" to GRAPH_TAP_Y, "width" to GRAPH_TAP_WIDTH, "height" to GRAPH_TAP_HEIGHT)
    face.need("Scene/ComplicationSlot[Complication/Group[@name='graph-mode-only']]/BoundingBox").set(*tapBounds)
    for (target in face.all("Scene/Group[@name='native-graph-popup-tap']//PartDraw[Launch]")) {
        target.set(*tapBounds)
        target.need("Rectangle").set("width" to GRAPH_TAP_WIDTH, "height" to GRAPH_TAP_HEIGHT)
    }

    val width = panel.attr("width").toInt() * 2
    val height = panel.attr("height").toInt() * 2
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.color = Color.WHITE
        // The image bounds cut the circle horizontally, leaving both lower corners square.
        val diameter = width.toDouble()
        graphics.fill(Ellipse2D.Double(0.0, 0.0, diameter, diameter))
    } finally {
        graphics.dispose()
    }
    val resource = panel.need("Image").attr("resource")
    ImageIO.write(image, "png", drawable.resolve("$resource.png").toFile())
}
