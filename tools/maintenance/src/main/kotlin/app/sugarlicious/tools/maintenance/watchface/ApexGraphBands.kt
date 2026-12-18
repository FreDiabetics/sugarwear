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
internal const val GRAPH_OUTLINE = "[REFERENCE.apexGraphOutline]"
internal const val GRAPH_USES_PALETTE = "($APEX_REFERENCE_COLORS || [CONFIGURATION.$APEX_COLOR_STYLE] == \"custom\" && [CONFIGURATION.amoledSage])"
private const val GRAPH_SURFACE = "[REFERENCE.apexGraphSurface]"
private const val BLACK = "#FF000000"
private const val WHITE = "#FFFFFFFF"
private const val GRAPH_CORNER_RADIUS = 19.0

internal fun configureApexGraphBands(face: Element, drawable: Path) {
    val graph = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']")
    val oldBase = graph.need(".//Group[@name='graph-cap-ink']")
    val oldRange = graph.need(".//Group[@name='graph-range-ink']")
    val x = GRAPH_PANEL_X
    val width = GRAPH_PANEL_WIDTH
    val y = GRAPH_PLOT_Y
    val height = GRAPH_PLOT_HEIGHT
    writeApexGraphPanel(drawable, face.need("Scene//Group[@name='background-web']/PartDraw/Ellipse[last()]"))
    val palette = apexGraphPalette(face)
    configureGraphPaint(face.need("Scene"), palette)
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
    oldBase.one("PartDraw")?.remove()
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
    val colors = listOf(RED, "#FFFFFFFF", YELLOW)
    for ((index, color) in colors.withIndex()) {
        val layer = bands.add("Group", "name" to "graph-band-$index", "x" to x, "y" to y, "width" to width, "height" to height)
        val mask = layer.add("PartDraw", "x" to 0, "y" to 0, "width" to width, "height" to height, "renderMode" to "MASK")
        mask.add("Rectangle", "x" to 0, "y" to 0, "width" to width, "height" to height).add("Fill", "color" to "#FFFFFFFF")
        fun addBandImage(parent: Element, ink: String) {
            parent.add("PartImage", "x" to 0, "y" to -index * height, "width" to width, "height" to colors.size * height, "tintColor" to ink)
                .add("Image", "resource" to "[COMPLICATION.MONOCHROMATIC_IMAGE]")
        }
        if (index == 1) {
            addBandImage(layer, WHITE)
        } else {
            val inkChoice = layer.add("Condition")
            val expressions = inkChoice.add("Expressions")
            for ((variant, inks) in palette.groupBy(ApexGraphColor::ink).entries.withIndex()) {
                val (ink, matches) = inks
                val name = "apex_graph_band_${index}_ink_$variant"
                expressions.add("Expression", "name" to name).textContent = matches.joinToString(" || ") { "(${it.selection})" }
                addBandImage(inkChoice.add("Compare", "expression" to name), ink)
            }
            addBandImage(inkChoice.add("Default"), color)
        }
    }
    for (legacy in listOf(oldBase, oldRange)) {
        legacy.one("Transform[@target='tintColor']")?.remove()
        legacy.set("tintColor" to "#FFFFFFFF")
    }
    configureApexGraphPopup(face, graph.need("Group[@name='native-graph-popup-tap']"), palette)
    val slot = origin.need("ancestor::ComplicationSlot")
    layerApexGraphBelowDialMarks(face, slot)
    configureGraphFrame(face.need("Scene"), slot, rasterBounds, palette)
}

private fun configureGraphFrame(scene: Element, slot: Element, bounds: Array<Pair<String, Int>>, palette: List<ApexGraphColor>) {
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
        if (isOutline) image.set("alpha" to APEX_OUTLINE_ALPHA)
        image.add("Transform", "target" to "tintColor", "value" to if (isOutline) GRAPH_OUTLINE else GRAPH_SURFACE)
        image.add("Image", "resource" to if (isOutline) "apex_graph_panel_outline" else "apex_graph_panel")
        if (!isOutline) {
            val textures = group.add("Group", "name" to "graph-panel-textures", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            textures.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
            textures.add("PartImage", *bounds, "renderMode" to "MASK").add("Image", "resource" to "apex_graph_panel")
            val choice = textures.add("Condition")
            val expressions = choice.add("Expressions")
            for (entry in palette.filter { it.texture != null }) {
                expressions.add("Expression", "name" to entry.id).textContent = entry.selection
                choice.add("Compare", "expression" to entry.id).add("PartImage", *bounds)
                    .add("Image", "resource" to "ultra_analog_metal_comp_${entry.texture}_small")
            }
        }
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

private data class ApexGraphColor(
    val id: String,
    val selection: String,
    val background: String,
    val ink: String,
    val outline: String,
    val texture: String? = null,
)

private fun apexGraphPalette(face: Element): List<ApexGraphColor> {
    val samples = apexRenderedColors()
    return listOf(APEX_SOLID_ACCENT, APEX_METALLIC_ACCENT).flatMap { id ->
        face.all("UserConfigurations/ColorConfiguration[@id='$id']/ColorOption").flatMap { option ->
            val name = option.attr("id")
            val colors = option.attr("colors").split(' ')
            val sage = name == "apex_salbei"
            val modes = when {
                id == APEX_METALLIC_ACCENT -> listOf("metallic" to APEX_METALLIC_STYLE)
                sage -> listOf("black" to APEX_BLACK_STYLE, "normal" to APEX_NORMAL_STYLE)
                "_solid_black_" in name -> listOf("black" to APEX_BLACK_STYLE)
                else -> listOf("normal" to APEX_NORMAL_STYLE)
            }
            modes.map { (mode, style) ->
                val texture = if (mode == "metallic" && !sage) name.substringAfterLast('_') else null
                val background = when (mode) {
                    "normal" -> colors[2]
                    "metallic" -> samples[name]?.get(3) ?: BLACK
                    else -> BLACK
                }
                val accent = if (mode == "normal") colors[1] else if (sage && mode == "black") colors[0] else colors[2]
                val swatch = if (mode == "normal") samples[name]?.first() ?: colors[0] else colors[0]
                val graphInk = when (swatch) {
                    "#FFFAFAFA", "#FFFFFFFF" -> "#FFB0B0B0"
                    else -> swatch
                }
                val selection = "$style && [CONFIGURATION.$id.0] == ${colors[0]} && [CONFIGURATION.$id.1] == ${colors[1]} && [CONFIGURATION.$id.3] == ${colors[3]}"
                ApexGraphColor(
                    "graph_${mode}_$name",
                    selection,
                    background,
                    readableApexInk(graphInk, background, 4.5),
                    readableApexInk(accent, background, 3.0),
                    texture,
                )
            }
        }
    } + ApexGraphColor(
        "graph_amoled_sage",
        "[CONFIGURATION.$APEX_COLOR_STYLE] == \"custom\" && [CONFIGURATION.amoledSage]",
        BLACK, "#FFE1ECE9", "#FFE1ECE9",
    )
}

private fun configureGraphPaint(scene: Element, palette: List<ApexGraphColor>) {
    scene.all("PartDraw[@name='apexGraphDots' or @name='apexGraphAccent']").forEach(Element::remove)
    val paints = mapOf<String, Pair<String, (ApexGraphColor) -> String>>(
        "apexGraphOutline" to (WHITE to ApexGraphColor::outline),
        "apexGraphSurface" to (BLACK to ApexGraphColor::background),
    )
    for ((name, paint) in paints) {
        val (fallback, select) = paint
        scene.one("PartDraw[@name='$name']")?.remove()
        val part = scene.add("PartDraw", "name" to name, "x" to 0, "y" to 0, "width" to 1, "height" to 1, "tintColor" to fallback)
        scene.insertBefore(part, scene.firstChild)
        val groups = palette.groupBy(select).filterKeys { it != fallback }
        val expression = groups.entries.toList().foldRight(fallback) { (color, matches), rest ->
            val predicate = matches.joinToString(" || ") { "(${it.selection})" }
            "($predicate) ? $color : ($rest)"
        }
        part.add("Transform", "target" to "tintColor", "value" to expression)
        part.add("Reference", "name" to name, "source" to "tintColor", "defaultValue" to fallback)
        part.add("Rectangle", "x" to 0, "y" to 0, "width" to 1, "height" to 1).add("Fill", "color" to "#01000000")
    }
}

private fun configureApexGraphPopup(face: Element, tap: Element, colors: List<ApexGraphColor>) {
    val launch = tap.need(".//PartDraw[Launch]").copy()
    launch.set("x" to GRAPH_PANEL_X, "y" to GRAPH_PANEL_Y, "width" to GRAPH_PANEL_WIDTH, "height" to GRAPH_PANEL_HEIGHT)
    launch.one("Rectangle")?.set("width" to GRAPH_PANEL_WIDTH, "height" to GRAPH_PANEL_HEIGHT)
    tap.all("Condition | PartDraw[Launch]").forEach(Element::remove)
    val insetScale = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='inset-complication']/Transform[@target='scaleX']").attr("value")
    val popupLayout = tap.add("Condition")
    popupLayout.add("Expressions").add("Expression", "name" to "apex_graph_popup_inset").textContent = "($insetScale) != 1"
    for (inset in listOf(true, false)) {
        val layout = if (inset) popupLayout.add("Compare", "expression" to "apex_graph_popup_inset") else popupLayout.add("Default")
        val palette = layout.add("Condition")
        val expressions = palette.add("Expressions")

        fun target(low: String, high: String, outline: String, background: String = BLACK, texture: String? = null): Element =
            launch.copy().apply {
                val url = "app://sugarwear.watchface-graph/apex?color=FFFFFFFF&low=${low.drop(1)}&high=${high.drop(1)}&outline=${outline.drop(1)}&background=${background.drop(1)}" +
                    (texture?.let { "&texture=$it" } ?: "")
                need("Launch").set("target" to if (inset) "$url&inset=1" else url)
            }

        for (color in colors) {
            expressions.add("Expression", "name" to color.id).textContent = color.selection
            palette.add("Compare", "expression" to color.id).appendChild(target(color.ink, color.ink, color.outline, color.background, color.texture))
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
