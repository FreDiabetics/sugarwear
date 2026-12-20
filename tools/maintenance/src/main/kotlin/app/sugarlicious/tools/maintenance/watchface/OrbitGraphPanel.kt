package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

internal fun configureOrbitGraphPanel(face: Element, drawable: Path) {
    val panel = face.need("Scene/Group[@name='dial']/Group[@name='upper-graph']/PartImage[@name='graph-panel']")
    face.all(".//PartDraw[@name='graph-rounded-corners']").forEach(Element::remove)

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
