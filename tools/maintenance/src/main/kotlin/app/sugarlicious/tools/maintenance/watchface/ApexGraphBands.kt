package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Area
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.asin
import kotlin.math.sqrt

private const val GRAPH_PANEL_X = 87
private const val GRAPH_PANEL_Y = 79
private const val GRAPH_PANEL_WIDTH = 338
private const val GRAPH_PANEL_HEIGHT = 104
private const val GRAPH_PLOT_Y = 88
private const val GRAPH_PLOT_HEIGHT = 89
private const val GRAPH_PATTERN_OUTSET = 7
private const val GRAPH_RASTER_PADDING = 2
private const val GRAPH_CORNER_RADIUS = 19.0
private const val GRAPH_ACCENT = "($ACCENT_ENABLED ? $EDITOR_ACCENT : [CONFIGURATION.materialAccent.0])"
private const val GRAPH_BUNT = "($APEX_NORMAL_STYLE && !($ACCENT_ENABLED))"

internal fun configureApexGraphBands(face: Element, drawable: Path) {
    val graph = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']")
    val oldBase = graph.need(".//Group[@name='graph-cap-ink']")
    val oldRange = graph.need(".//Group[@name='graph-range-ink']")
    val x = GRAPH_PANEL_X
    val width = GRAPH_PANEL_WIDTH
    val y = GRAPH_PLOT_Y
    val height = GRAPH_PLOT_HEIGHT
    writeApexGraphPanel(drawable, face.need("Scene//Group[@name='background-web']/PartDraw/Ellipse[last()]"))
    val origin = graph.parentNode as Element
    listOf("pivotX", "pivotY", "scaleX", "scaleY").forEach(origin::removeAttribute)
    val panelBounds = arrayOf("x" to x, "y" to GRAPH_PANEL_Y, "width" to width, "height" to GRAPH_PANEL_HEIGHT)
    origin.need("ancestor::ComplicationSlot/BoundingBox").set(
        *panelBounds,
    )
    val rasterBounds =
        arrayOf(
            "x" to x - GRAPH_RASTER_PADDING,
            "y" to GRAPH_PANEL_Y - GRAPH_RASTER_PADDING,
            "width" to width + 2 * GRAPH_RASTER_PADDING,
            "height" to GRAPH_PANEL_HEIGHT + 2 * GRAPH_RASTER_PADDING,
        )
    graph.need("PartImage[@name='graph-panel-mask']").set(*rasterBounds)
    oldBase.need("PartImage").set("x" to x, "y" to y, "width" to width, "height" to height)
    oldRange.need("PartImage").set("x" to x, "y" to y, "width" to width, "height" to height)
    val plotBacking = oldBase.need("PartDraw").set("x" to x, "y" to y, "width" to width, "height" to height)
    plotBacking.need("Rectangle").set("width" to width, "height" to height)
    origin.all("PartImage[@name='graph-panel-backing' or @name='graph-panel-outline']").forEach(Element::remove)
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
    val slot = origin.need("ancestor::ComplicationSlot")
    layerApexGraphBelowDialMarks(face, slot)
    configureGraphFrame(face.need("Scene"), slot, rasterBounds)
}

private fun configureGraphFrame(scene: Element, slot: Element, bounds: Array<Pair<String, Int>>) {
    val inset = slot.need("Complication[@type='LONG_TEXT']/Group[@name='inset-complication']")
    val artwork = scene.need("Group[@name='inset-dial-decoration']")
    for (isOutline in listOf(false, true)) {
        val name = if (isOutline) "graph-panel-outline" else "graph-panel-backing"
        val groupName = "inset-$name"
        scene.one("Group[@name='$groupName']")?.remove()
        val group = scene.add("Group", *inset.attrs().map { it.key to it.value }.toTypedArray()).set("name" to groupName)
        scene.insertBefore(group, if (isOutline) artwork else slot)
        inset.all("Transform").forEach { group.appendChild(it.copy()) }
        val image = group.add("PartImage", "name" to name, *bounds, "tintColor" to if (isOutline) "#FFFFFFFF" else "#FF000000")
        image.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        if (isOutline) {
            image.set("alpha" to APEX_OUTLINE_ALPHA)
            image.add("Transform", "target" to "tintColor", "value" to APEX_OUTLINE_TINT)
        }
        image.add("Image", "resource" to if (isOutline) "apex_graph_panel_outline" else "apex_graph_panel")
    }
}

private fun layerApexGraphBelowDialMarks(face: Element, slot: Element) {
    val scene = face.need("Scene")
    val dial = scene.need("Group[@name='inset-dial-decoration']")
    val foreground = dial.need("Group[@name='dial-decoration']")
    if (scene.one("Group[@name='inset-dial-background']") == null) {
        val backdrop = scene.add("Group", *dial.attrs().map { it.key to it.value }.toTypedArray())
        backdrop.set("name" to "inset-dial-background")
        scene.insertBefore(backdrop, dial)
        dial.all("Transform").forEach { backdrop.appendChild(it.copy()) }
        val inner =
            backdrop
                .add("Group", *foreground.attrs().map { it.key to it.value }.toTypedArray())
                .set("name" to "dial-background")
        foreground.all("Variant").forEach { inner.appendChild(it.copy()) }
        foreground
            .all(
                "PartImage[@name='numeric-dial-background'] | PartDraw[@name='remove-baked-minute-dots' or @name='apex-pattern-accent-fill' or starts-with(@name,'apex-metallic-dial-')] | Group[@name='background-web' or @name='background-target']",
            ).forEach { inner.appendChild(it) }
    }
    scene.insertBefore(slot, dial)
}

private fun configureApexGraphPopup(face: Element, tap: Element) {
    val launch = tap.need(".//PartDraw[Launch]").copy()
    launch.set("x" to GRAPH_PANEL_X, "y" to GRAPH_PANEL_Y, "width" to GRAPH_PANEL_WIDTH, "height" to GRAPH_PANEL_HEIGHT)
    launch.one("Rectangle")?.set("width" to GRAPH_PANEL_WIDTH, "height" to GRAPH_PANEL_HEIGHT)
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

private fun writeApexGraphPanel(drawable: Path, pattern: Element) {
    val bottom = GRAPH_PANEL_HEIGHT.toDouble()
    val diameter = pattern.attr("width").toDouble() + 2 * GRAPH_PATTERN_OUTSET
    val radius = diameter / 2
    val left = pattern.attr("x").toDouble() - GRAPH_PATTERN_OUTSET - GRAPH_PANEL_X
    val top = pattern.attr("y").toDouble() - GRAPH_PATTERN_OUTSET - GRAPH_PANEL_Y
    val corner = GRAPH_CORNER_RADIUS
    // The corner circles touch both the dial arc and the horizontal bottom edge.
    val cornerCenterY = bottom - corner
    val centerOffsetY = top + radius - cornerCenterY
    val centerDistance = radius - corner
    val offsetX = sqrt(centerDistance * centerDistance - centerOffsetY * centerOffsetY)
    val rightCenterX = left + radius + offsetX
    val leftCenterX = left + radius - offsetX
    val tangentAngle = Math.toDegrees(asin(centerOffsetY / centerDistance))
    val cornerDiameter = corner * 2
    val cornerTop = cornerCenterY - corner
    val outline =
        Path2D.Double().apply {
            append(Arc2D.Double(left, top, diameter, diameter, 180 - tangentAngle, 2 * tangentAngle - 180, Arc2D.OPEN), false)
            append(Arc2D.Double(rightCenterX - corner, cornerTop, cornerDiameter, cornerDiameter, tangentAngle, -90 - tangentAngle, Arc2D.OPEN), true)
            lineTo(leftCenterX, bottom)
            append(Arc2D.Double(leftCenterX - corner, cornerTop, cornerDiameter, cornerDiameter, -90.0, -90 - tangentAngle, Arc2D.OPEN), true)
            closePath()
        }
    for (name in listOf("apex_graph_panel", "apex_graph_panel_outline")) {
        val image = BufferedImage((GRAPH_PANEL_WIDTH + 2 * GRAPH_RASTER_PADDING) * 2, (GRAPH_PANEL_HEIGHT + 2 * GRAPH_RASTER_PADDING) * 2, BufferedImage.TYPE_INT_ARGB)
        val canvas = image.createGraphics()
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.scale(2.0, 2.0)
            canvas.translate(GRAPH_RASTER_PADDING, GRAPH_RASTER_PADDING)
            canvas.color = Color.WHITE
            if (name.endsWith("_outline")) {
                val ring = Area(BasicStroke(APEX_OUTLINE_THICKNESS * 2f).createStrokedShape(outline))
                ring.intersect(Area(outline))
                canvas.fill(ring)
            } else {
                canvas.fill(outline)
            }
        } finally {
            canvas.dispose()
        }
        ImageIO.write(image, "png", drawable.resolve("$name.png").toFile())
    }
}
