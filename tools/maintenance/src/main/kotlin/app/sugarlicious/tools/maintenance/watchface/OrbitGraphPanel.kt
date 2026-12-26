package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

private const val ORBIT_GRAPH_PANEL_HEIGHT = 143
private const val GRAPH_TAP_X = 141
private const val GRAPH_TAP_Y = 139
private const val GRAPH_TAP_WIDTH = 230
private const val GRAPH_TAP_HEIGHT = 89

internal fun configureOrbitGraphPanel(face: Element, drawable: Path) {
    val scene = face.need("Scene")
    val dial = scene.need("Group[@name='dial']")
    val panel = dial.need("Group[@name='upper-graph']/PartImage[@name='graph-panel']")
    val slot = scene.need("ComplicationSlot[@slotId='18']")
    val panelWidth = panel.attr("width").toInt()
    val previousHeight = panel.attr("height").toInt()
    val panelTop = panel.attr("y").toInt()
    for (chart in slot.all(".//PartImage[Image[starts-with(@resource,'[COMPLICATION.')]]")) {
        // Keep each atlas image on its existing row when resizing the visible plot.
        val rows = chart.attr("height").toInt() / previousHeight
        val row = (panelTop - chart.attr("y").toInt()) / previousHeight
        chart.set("height" to rows * ORBIT_GRAPH_PANEL_HEIGHT, "y" to panelTop - row * ORBIT_GRAPH_PANEL_HEIGHT)
    }
    panel.set("height" to ORBIT_GRAPH_PANEL_HEIGHT)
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
        // The image bounds end the curved shoulders at the existing baseline.
        val shoulderOutset = width / 55.0
        graphics.fill(Ellipse2D.Double(-shoulderOutset, 0.0, width + 2 * shoulderOutset, height * 2.12))
    } finally {
        graphics.dispose()
    }
    val resource = panel.need("Image").attr("resource")
    ImageIO.write(image, "png", drawable.resolve("$resource.png").toFile())
}
