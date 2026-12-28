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
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val GRAPH_PANEL_X = 87
internal const val GRAPH_PANEL_Y = 79
internal const val GRAPH_PANEL_WIDTH = 338
internal const val GRAPH_PANEL_HEIGHT = 104

// The Delta and age arcs sit inside the corners of the wider graph artwork.
private const val GRAPH_TAP_X = 185
private const val GRAPH_TAP_Y = 139
private const val GRAPH_TAP_WIDTH = 142
private const val GRAPH_TAP_HEIGHT = 42
private const val GRAPH_PLOT_Y = 88
private const val GRAPH_PLOT_HEIGHT = 89
internal const val GRAPH_ARC_RADIUS = 177.0
private const val GRAPH_RASTER_PADDING = 2
private const val GRAPH_METALLIC_TEXTURE_SIZE = 392
internal const val GRAPH_OUTLINE = "[REFERENCE.apexGraphOutline]"
internal const val GRAPH_USES_PALETTE = APEX_REFERENCE_COLORS
private const val GRAPH_SURFACE = "[REFERENCE.apexGraphSurface]"
private const val GRAPH_OUT_OF_RANGE = "[REFERENCE.apexGraphRangeInk]"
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
    writeApexGraphPanel(drawable)
    writeApexSageMetallicInsets(drawable)
    val palette = apexGraphPalette(face)
    palette.mapNotNull { it.texture }.distinct().forEach { writeApexGraphMetal(drawable, it) }
    configureGraphPaint(face.need("Scene"), palette)
    val origin = graph.parentNode as Element
    listOf("pivotX", "pivotY", "scaleX", "scaleY").forEach(origin::removeAttribute)
    val rasterBounds =
        arrayOf(
            "x" to x - GRAPH_RASTER_PADDING,
            "y" to GRAPH_PANEL_Y - GRAPH_RASTER_PADDING,
            "width" to width + 2 * GRAPH_RASTER_PADDING,
            "height" to GRAPH_PANEL_HEIGHT + 2 * GRAPH_RASTER_PADDING,
        )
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
        val image = layer.add("PartImage", "x" to 0, "y" to -index * height, "width" to width, "height" to colors.size * height, "tintColor" to color)
        if (index != 1) {
            image.add("Transform", "target" to "tintColor", "value" to "$GRAPH_OUT_OF_RANGE == #00000000 ? $color : $GRAPH_OUT_OF_RANGE")
        }
        image.add("Image", "resource" to "[COMPLICATION.MONOCHROMATIC_IMAGE]")
    }
    for (legacy in listOf(oldBase, oldRange)) {
        legacy.one("Transform[@target='tintColor']")?.remove()
        legacy.set("tintColor" to "#FFFFFFFF")
    }
    configureApexGraphPopup(face, graph.need("Group[@name='native-graph-popup-tap']"), palette)
    val slot = origin.need("ancestor::ComplicationSlot")
    layerApexGraphBelowDialMarks(face, slot)
    val scene = face.need("Scene")
    configureGraphFrame(scene, slot, rasterBounds, palette)
    val panel = scene.need("Group[@name='inset-graph-panel-backing']/PartImage[@name='graph-panel-backing']")
    slot.alignGraphPanel(panel)
}

private fun configureGraphFrame(scene: Element, slot: Element, bounds: Array<Pair<String, Int>>, palette: List<ApexGraphColor>) {
    val inset = slot.need("Complication[@type='LONG_TEXT']/Group[@name='inset-complication']")
    for (isOutline in listOf(false, true)) {
        val name = if (isOutline) "graph-panel-outline" else "graph-panel-backing"
        val groupName = "inset-$name"
        scene.one("Group[@name='$groupName']")?.remove()
        val group = scene.add("Group", *inset.attrs().map { it.key to it.value }.toTypedArray()).set("name" to groupName)
        scene.insertBefore(group, slot)
        inset.all("Transform").forEach { group.appendChild(it.copy()) }
        val image = group.add("PartImage", "name" to name, *bounds, "tintColor" to if (isOutline) "#FFFFFFFF" else "#FF000000")
        image.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        if (isOutline) {
            image.set("alpha" to APEX_OUTLINE_ALPHA)
            image.add("Transform", "target" to "alpha", "value" to "$APEX_METALLIC_STYLE ? 0 : $APEX_OUTLINE_ALPHA")
        }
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
                val option = choice.add("Compare", "expression" to entry.id)
                val texture = option.addMaskedMetallicTexture()
                texture.add("Image", "resource" to "apex_graph_metal_${entry.texture?.substringAfterLast('_')}")
                texture.addApexMetallicRotation(entry.id.removePrefix("graph_metallic_"), inset = true)
            }
        }
    }
}

private fun Element.addMaskedMetallicTexture(): Element {
    // Crop a full circle with the fixed panel mask. The opaque radius exceeds the panel's diagonal radius.
    val x = GRAPH_PANEL_X + (GRAPH_PANEL_WIDTH - GRAPH_METALLIC_TEXTURE_SIZE) / 2
    val y = GRAPH_PANEL_Y + (GRAPH_PANEL_HEIGHT - GRAPH_METALLIC_TEXTURE_SIZE) / 2
    return add("PartImage", "x" to x, "y" to y, "width" to GRAPH_METALLIC_TEXTURE_SIZE, "height" to GRAPH_METALLIC_TEXTURE_SIZE)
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
                "PartDraw[@name='apex-pattern-accent-fill' or starts-with(@name,'apex-metallic-dial-')] | Group[@name='background-web' or @name='background-target']",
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
    val usesCgmRangeColors: Boolean = false,
)

private fun apexGraphPalette(face: Element): List<ApexGraphColor> {
    val samples = apexRenderedColors()
    val palettes = apexModePalettes()
    val modes =
        mapOf(
            APEX_SOLID_ACCENT to ("normal" to APEX_NORMAL_STYLE),
            APEX_BLACK_ACCENT to ("black" to APEX_BLACK_STYLE),
            APEX_METALLIC_ACCENT to ("metallic" to APEX_METALLIC_STYLE),
        )
    return modes.flatMap { (id, modeConfig) ->
        val (mode, style) = modeConfig
        palettes.getValue(id).map { option ->
            val name = option.id
            val colors = option.inks
            val bunt = name in setOf(APEX_DEFAULT_METALLIC, APEX_SOLID_BUNT_ID)
            val sage = name == "apex_salbei"
            val texture = if (mode == "metallic") apexMetallicInsetTexture(name) else null
            val background =
                when (mode) {
                    "normal" -> samples[name]?.get(3) ?: colors[2]
                    "metallic" -> {
                        val number = apexMetallicTexture(name.substringAfterLast('_'))
                        samples["ultra_analog_metallic_$number"]?.get(3) ?: BLACK
                    }
                    else -> BLACK
                }
            val accent =
                if (mode == "normal") {
                    colors[1]
                } else if (sage && mode == "black") {
                    colors[0]
                } else {
                    colors[2]
                }
            val swatch = if (mode == "normal") samples[name]?.first() ?: colors[0] else colors[0]
            val graphInk =
                when (swatch) {
                    "#FFFAFAFA", "#FFFFFFFF" -> "#FFB0B0B0"
                    else -> swatch
                }
            val selection = "$style && ${option.selectedBy(id)}"
            ApexGraphColor(
                "graph_${mode}_$name",
                selection,
                background,
                readableApexInk(graphInk, background, 4.5),
                if (bunt) WHITE else readableApexInk(accent, background, 3.0),
                texture,
                bunt,
            )
        }
    } +
        face.all("UserConfigurations/ColorConfiguration[@id='$APEX_AMOLED_ACCENT']/ColorOption").map { option ->
            val id = option.attr("id")
            val tones = option.attr("colors").split(' ')
            val selection =
                tones.withIndex().joinToString(" && ") { (index, color) ->
                    "[CONFIGURATION.$APEX_AMOLED_ACCENT.$index] == $color"
                }
            val ink = tones.first()
            ApexGraphColor(
                id = "graph_amoled_$id",
                selection = "$APEX_AMOLED_STYLE && $selection",
                background = BLACK,
                ink = ink,
                outline = tones[1],
            )
        }
}

private fun configureGraphPaint(scene: Element, palette: List<ApexGraphColor>) {
    scene.all("PartDraw[@name='apexGraphDots' or @name='apexGraphAccent']").forEach(Element::remove)
    val paints =
        mapOf<String, Pair<String, (ApexGraphColor) -> String>>(
            "apexGraphOutline" to (WHITE to ApexGraphColor::outline),
            "apexGraphSurface" to (BLACK to ApexGraphColor::background),
            "apexGraphRangeInk" to ("#00000000" to ApexGraphColor::ink),
        )
    for ((name, paint) in paints) {
        val (fallback, select) = paint
        scene.one("PartDraw[@name='$name']")?.remove()
        val part = scene.add("PartDraw", "name" to name, "x" to 0, "y" to 0, "width" to 1, "height" to 1, "tintColor" to fallback)
        scene.insertBefore(part, scene.firstChild)
        val eligible = if (name == "apexGraphRangeInk") palette.filterNot { it.usesCgmRangeColors } else palette
        val groups = eligible.groupBy(select).filterKeys { it != fallback }
        val expression =
            groups.entries.toList().foldRight(fallback) { (color, matches), rest ->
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
    launch.set("x" to GRAPH_TAP_X, "y" to GRAPH_TAP_Y, "width" to GRAPH_TAP_WIDTH, "height" to GRAPH_TAP_HEIGHT)
    launch.one("Rectangle")?.set("width" to GRAPH_TAP_WIDTH, "height" to GRAPH_TAP_HEIGHT)
    tap.all("Condition | PartDraw[Launch]").forEach(Element::remove)
    val insetScale = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='inset-complication']/Transform[@target='scaleX']").attr("value")
    val popupLayout = tap.add("Condition")
    popupLayout.add("Expressions").add("Expression", "name" to "apex_graph_popup_inset").textContent = "($insetScale) != 1"
    for (inset in listOf(true, false)) {
        val layout = if (inset) popupLayout.add("Compare", "expression" to "apex_graph_popup_inset") else popupLayout.add("Default")
        val palette = layout.add("Condition")
        val expressions = palette.add("Expressions")

        fun target(low: String, high: String, color: ApexGraphColor? = null): Element =
            launch.copy().apply {
                val url =
                    buildString {
                        append("app://sugarwear.watchface-graph/apex?color=FFFFFFFF&low=${low.drop(1)}&high=${high.drop(1)}")
                        append("&outline=${(color?.outline ?: WHITE).drop(1)}&background=${(color?.background ?: BLACK).drop(1)}")
                        color?.texture?.let { append("&texture=${it.substringAfterLast('_')}") }
                        if (inset) append("&inset=1")
                    }
                need("Launch").set("target" to url)
            }

        for (color in colors) {
            expressions.add("Expression", "name" to color.id).textContent = color.selection
            val low = if (color.usesCgmRangeColors) RED else color.ink
            val high = if (color.usesCgmRangeColors) YELLOW else color.ink
            palette.add("Compare", "expression" to color.id).appendChild(target(low, high, color))
        }
        palette.add("Default").appendChild(target(RED, YELLOW))
    }
}

// Preserve each source texel at the center of its corresponding 5 × 5 cell. The watchface and
// the popup use this same field. Only the corners outside the source disc need a radial extension.
private fun writeApexGraphMetal(drawable: Path, texture: String) {
    val source = ImageIO.read(drawable.resolve("${texture}_small.png").toFile())
    val size = source.width
    val center = (size - 1) / 2.0
    val radius = center - 3.0
    val field = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until size) {
        for (x in 0 until size) {
            val pixel = source.getRGB(x, y)
            if (pixel ushr 24 == 255) {
                field.setRGB(x, y, pixel)
                continue
            }
            val scale = radius / kotlin.math.hypot(x - center, y - center)
            val sx = (center + (x - center) * scale).roundToInt()
            val sy = (center + (y - center) * scale).roundToInt()
            field.setRGB(x, y, source.getRGB(sx, sy))
        }
    }
    val output = BufferedImage(size * 5, size * 5, BufferedImage.TYPE_INT_RGB)
    val canvas = output.createGraphics()
    try {
        canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        canvas.drawImage(field, 0, 0, output.width, output.height, null)
    } finally {
        canvas.dispose()
    }
    val key = texture.substringAfterLast('_')
    ImageIO.write(output, "png", drawable.resolve("apex_graph_metal_$key.png").toFile())
}

private fun writeApexGraphPanel(drawable: Path) {
    val bottom = GRAPH_PANEL_HEIGHT.toDouble()
    val radius = GRAPH_ARC_RADIUS
    val diameter = 2 * radius
    val left = 256 - radius - GRAPH_PANEL_X
    val top = 256 - radius - GRAPH_PANEL_Y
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
                val ring = Area(BasicStroke(APEX_OUTLINE_THICKNESS.toFloat() * 2f).createStrokedShape(outline))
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
