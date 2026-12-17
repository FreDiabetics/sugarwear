package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.ceil

private const val GRAPH_SCALE = 1.035
private const val GRAPH_ACCENT = "($ACCENT_ENABLED ? $EDITOR_ACCENT : [CONFIGURATION.materialAccent.0])"
private const val GRAPH_BUNT = "($APEX_NORMAL_STYLE && !($ACCENT_ENABLED))"

internal fun configureApexGraphBands(face: Element, drawable: Path) {
    val graph = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']")
    val oldBase = graph.need(".//Group[@name='graph-cap-ink']")
    val oldRange = graph.need(".//Group[@name='graph-range-ink']")
    val art = oldBase.need("PartImage")
    val x = art.attr("x").toInt()
    val y = art.attr("y").toInt()
    val width = art.attr("width").toInt()
    val height = art.attr("height").toInt()
    writeApexGraphPanel(drawable, width, height)
    val origin = graph.parentNode as Element
    origin.set(
        "pivotX" to (x + width / 2.0) / origin.attr("width").toDouble(),
        "pivotY" to (y + height / 2.0) / origin.attr("height").toDouble(),
        "scaleX" to GRAPH_SCALE,
        "scaleY" to GRAPH_SCALE,
    )
    val horizontalMargin = ceil(width * (GRAPH_SCALE - 1) / 2).toInt()
    val verticalMargin = ceil(height * (GRAPH_SCALE - 1) / 2).toInt()
    origin.need("ancestor::ComplicationSlot/BoundingBox").set(
        "x" to x - horizontalMargin,
        "y" to y - verticalMargin,
        "width" to width + 2 * horizontalMargin,
        "height" to height + 2 * verticalMargin,
    )
    val backing =
        origin.one("PartImage[@name='graph-panel-backing']") ?: origin
            .add(
                "PartImage",
                "name" to "graph-panel-backing",
                "x" to x,
                "y" to y,
                "width" to width,
                "height" to height,
                "tintColor" to "#FF000000",
            ).also {
                it.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
                it.add("Image", "resource" to "apex_graph_panel")
            }
    origin.insertBefore(backing, graph)
    val outline =
        origin.one("PartImage[@name='graph-panel-outline']") ?: origin.add(
            "PartImage",
            "name" to "graph-panel-outline",
            "x" to x,
            "y" to y,
            "width" to width,
            "height" to height,
            "alpha" to 77,
            "tintColor" to "#FFFFFFFF",
        )
    if (outline.one("Image") == null) {
        outline.add("Transform", "target" to "tintColor", "value" to APEX_OUTLINE_TINT)
        outline.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        outline.add("Image", "resource" to "apex_graph_panel_outline")
    }
    val choice =
        graph.one("Condition[Expressions/Expression[@name='apex_graph_bands']]") ?: graph.add("Condition").also {
            graph.insertBefore(it, oldBase)
            it.add("Expressions").add("Expression", "name" to "apex_graph_bands").textContent = "[COMPLICATION.TITLE] == \"ApexGraphBands\""
            it.add("Compare", "expression" to "apex_graph_bands")
            val legacy = it.add("Default").add("Group", "name" to "legacy-graph-image", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            legacy.appendChild(oldBase)
            legacy.appendChild(oldRange)
        }
    val bands = choice.need("Compare")
    bands.children().forEach { it.remove() }
    bands.appendChild(oldBase.need("PartDraw").copy())
    val colors = listOf(RED, "#FFFFFFFF", YELLOW)
    for ((index, color) in colors.withIndex()) {
        val layer = bands.add("Group", "name" to "graph-band-$index", "x" to x, "y" to y, "width" to width, "height" to height)
        val mask = layer.add("PartDraw", "x" to 0, "y" to 0, "width" to width, "height" to height, "renderMode" to "MASK")
        mask.add("Rectangle", "x" to 0, "y" to 0, "width" to width, "height" to height).add("Fill", "color" to "#FFFFFFFF")
        val image = layer.add("PartImage", "x" to 0, "y" to -index * height, "width" to width, "height" to colors.size * height, "tintColor" to color)
        if (color != "#FFFFFFFF") {
            image.add("Transform", "target" to "tintColor", "value" to "$GRAPH_BUNT ? $color : $GRAPH_ACCENT")
        }
        image.add("Image", "resource" to "[COMPLICATION.MONOCHROMATIC_IMAGE]")
    }
    for (legacy in listOf(oldBase, oldRange)) {
        legacy.one("Transform[@target='tintColor']")?.remove()
        legacy.set("tintColor" to "#FFFFFFFF")
    }
    configureApexGraphPopup(face, graph.need("Group[@name='native-graph-popup-tap']"))
}

private fun configureApexGraphPopup(face: Element, tap: Element) {
    val launch = tap.need(".//PartDraw[Launch]").copy()
    tap.all("Condition | PartDraw[Launch]").forEach(Element::remove)
    val insetScale = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='inset-complication']/Transform[@target='scaleX']").attr("value")
    val popupLayout = tap.add("Condition")
    popupLayout.add("Expressions").add("Expression", "name" to "apex_graph_popup_inset").textContent = "($insetScale) != 1"
    val paletteIds = listOf("normalAccent", APEX_SOLID_ACCENT, APEX_METALLIC_ACCENT, "materialAccent")
    val colors =
        paletteIds
            .flatMap { face.all("UserConfigurations/ColorConfiguration[@id='$it']/ColorOption[@id!='individual']") }
            .map { it.attr("colors").substringBefore(' ') }
            .distinct()
    for (inset in listOf(true, false)) {
        val layout = if (inset) popupLayout.add("Compare", "expression" to "apex_graph_popup_inset") else popupLayout.add("Default")
        val palette = layout.add("Condition")
        val expressions = palette.add("Expressions")

        fun target(low: String, high: String, outline: String): Element =
            launch.copy().apply {
                val url = "app://sugarwear.watchface-graph/apex?color=FFFFFFFF&low=${low.drop(1)}&high=${high.drop(1)}&outline=${outline.drop(1)}"
                need("Launch").set("target" to if (inset) "$url&inset=1" else url)
            }

        for ((index, color) in colors.withIndex()) {
            val name = "apex_graph_accent_$index"
            expressions.add("Expression", "name" to name).textContent = "!$GRAPH_BUNT && $GRAPH_ACCENT == $color"
            palette.add("Compare", "expression" to name).appendChild(target(color, color, color))
        }
        palette.add("Default").appendChild(target(RED, YELLOW, "#FFFFFFFF"))
    }
}

private fun writeApexGraphPanel(drawable: Path, width: Int, height: Int) {
    val outline =
        Path2D.Double().apply {
            // The curve follows the upper dial. The lower corners meet the straight edge tangentially.
            moveTo(330.0, 3.0)
            curveTo(224.0, 3.0, 104.0, 70.0, 53.0, 151.0)
            curveTo(37.0, 176.0, 50.0, 191.0, 76.0, 191.0)
            lineTo(584.0, 191.0)
            curveTo(610.0, 191.0, 623.0, 176.0, 607.0, 151.0)
            curveTo(556.0, 70.0, 436.0, 3.0, 330.0, 3.0)
            closePath()
        }
    for (name in listOf("apex_graph_panel", "apex_graph_panel_outline")) {
        val image = BufferedImage(width * 2, height * 2, BufferedImage.TYPE_INT_ARGB)
        val canvas = image.createGraphics()
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.scale(image.width / 660.0, image.height / 194.0)
            canvas.color = Color.WHITE
            if (name.endsWith("_outline")) {
                // The bitmap is displayed at half resolution.
                canvas.stroke = BasicStroke(APEX_OUTLINE_THICKNESS * 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                canvas.draw(outline)
            } else {
                canvas.fill(outline)
            }
        } finally {
            canvas.dispose()
        }
        ImageIO.write(image, "png", drawable.resolve("$name.png").toFile())
    }
}
