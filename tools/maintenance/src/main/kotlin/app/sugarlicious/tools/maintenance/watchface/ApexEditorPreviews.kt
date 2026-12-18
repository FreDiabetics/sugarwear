package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val THUMBNAIL_SIZE = 160
private const val DIAL_SIZE = 512
private const val DIAL_CENTER = 256.0
private const val APEX_HOUR_STYLE = "handStyle"
private val previewAccent = Color(255, 156, 102)
private val previewIndexStrong = Color(0xFF5F0D)
private val previewIndexLight = Color(lighterApexIndexInk(previewIndexStrong.rgb))
private val progressAngles =
    mapOf(
        "outer_progress_upper_left" to 280.0,
        "outer_progress_upper_right" to 15.0,
        "outer_progress_lower_left" to 195.0,
        "outer_progress_lower_right" to 100.0,
    )

internal fun generateApexOptionPreviews(face: Element, drawable: Path) {
    val configs = face.need("UserConfigurations")
    val defaultHands = configs.need("ListConfiguration[@id='$APEX_HOUR_STYLE']").attr("defaultValue")
    val hourLines = face.all("Scene//Group[@name='hour-lines']//Line")
    val minuteDots = face.need("Scene//Group[@name='minute-dots']")
    val graph = face.need("Scene/Group[@name='inset-graph-panel-backing']/PartImage")
    val middleBackings = face.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
    val images = mutableMapOf<String, BufferedImage>()
    val written = mutableSetOf<String>()

    fun image(name: String): BufferedImage = images.getOrPut(name) { ImageIO.read(drawable.resolve("$name.png").toFile()) }

    val graphBacking = tintedPreviewImage(image("apex_graph_panel"), Color.BLACK)
    val graphOutline = image("apex_graph_panel_outline")
    val metallicChoice = configs.need("ColorConfiguration[@id='$APEX_METALLIC_ACCENT']").attr("defaultValue")
    val metallicTexture = face.one("Scene//PartImage[@name='apex_dial_$metallicChoice']/Image")
    val metallicPreview = metallicTexture?.let { image(it.attr("resource")) }
        ?: renderMetallicPreview(face.need("Scene//PartDraw[@name='apex_dial_$metallicChoice']/Ellipse/Fill/SweepGradient"))
    val solidAccent = defaultPreviewInk(configs, APEX_SOLID_ACCENT)
    val blackAccent = defaultPreviewInk(configs, APEX_BLACK_ACCENT)
    val metallicAccent = defaultPreviewInk(configs, APEX_METALLIC_ACCENT)
    for (config in configs.all("ListConfiguration")) {
        val setting = config.attr("id")
        val shared = "apex_option_default_dial"
        val options =
            config
                .all("ListOption")
                .map { option ->
                    option to "apex_option_${setting.lowercase()}_${option.attr("id")}"
                }.filter { (option, individual) ->
                    // The authored compass thumbnail keeps the same lettering on every platform.
                    val authoredCompass = setting == "outerIndexRing" && option.attr("id") == "compass"
                    !authoredCompass && option.attr("icon", individual) in setOf(individual, shared)
                }
        for ((option, individual) in options) {
            val id = option.attr("id")
            val isDefaultDial =
                when (setting) {
                    "backgroundPattern", "indexStyle" -> id == "0"
                    "outerIndexRing" -> id == "off"
                    APEX_HOUR_STYLE -> id == defaultHands
                    "secondStyle" -> id == "2"
                    else -> false
                }
            val resource = if (isDefaultDial) shared else individual
            option.set("icon" to resource)
            if (!written.add(resource)) continue
            val mode = if (setting == APEX_COLOR_STYLE) id else "custom"
            val modeAccent =
                when (mode) {
                    "black" -> blackAccent
                    "normal" -> solidAccent
                    "metallic" -> metallicAccent
                    else -> null
                }
            val preview = BufferedImage(THUMBNAIL_SIZE, THUMBNAIL_SIZE, BufferedImage.TYPE_INT_ARGB)
            val coloredOuterIndices = setting == APEX_INDEX_AREAS && id in setOf("outer", "both")
            val canvas = preview.createGraphics()
            try {
                canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                val scale = THUMBNAIL_SIZE.toDouble() / DIAL_SIZE
                canvas.scale(scale, scale)
                val dial = Ellipse2D.Double(0.0, 0.0, DIAL_SIZE.toDouble(), DIAL_SIZE.toDouble())
                canvas.clip(dial)
                canvas.color = Color(14, 15, 17)
                canvas.fill(dial)
                if (mode == "metallic") canvas.drawImage(metallicPreview, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
                if (setting == "backgroundPattern" && id != "0") {
                    val pattern = if (id == "1") "background-web" else "background-target"
                    canvas.drawBackgroundSample(face.need("Scene//Group[@name='$pattern']/PartDraw"))
                }
                canvas.drawGraphSample(graph, graphBacking, graphOutline, modeAccent)
                if (setting == "indexStyle" && id == "1") {
                    canvas.color = Color.WHITE
                    canvas.stroke = roundedStroke(7f)
                    for (line in hourLines) {
                        canvas.draw(Line2D.Double(line.attr("startX").toDouble(), line.attr("startY").toDouble(), line.attr("endX").toDouble(), line.attr("endY").toDouble()))
                    }
                } else {
                    val numerals = image("hour_indices")
                    if (setting == APEX_INDEX_AREAS && id in setOf("large", "both")) {
                        canvas.drawTintedIndices(numerals, previewIndexStrong)
                    } else {
                        canvas.drawImage(numerals, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
                    }
                }
                val dotPath = if (setting == "indexStyle" && id == "1") "PartDraw/Ellipse" else "PartDraw[not(@name)]/Ellipse"
                canvas.color = Color(APEX_MINUTE_DOT_TINT.takeLast(6).toInt(16))
                for (dot in minuteDots.all(dotPath)) {
                    canvas.fill(Ellipse2D.Double(dot.attr("x").toDouble(), dot.attr("y").toDouble(), dot.attr("width").toDouble(), dot.attr("height").toDouble()))
                }
                if (setting == "outerIndexRing" && id != "off") {
                    canvas.drawImage(image("original_outer_indices"), 0, 0, DIAL_SIZE, DIAL_SIZE, null)
                }
                if (setting == APEX_INDEX_AREAS) {
                    val ink = if (coloredOuterIndices) previewIndexLight else Color(0x8A8D94)
                    canvas.drawTintedIndices(image("original_outer_indices"), ink)
                }
                canvas.drawMiddleSamples(middleBackings, modeAccent ?: Color.WHITE)
                if (setting == APEX_COLOR_STYLE) canvas.drawColorStyleSample(modeAccent)
                progressAngles[setting]?.let { angle -> canvas.drawProgressSample(id, angle) }
                val hands = if (setting == APEX_HOUR_STYLE) id else defaultHands
                val style = face.need("Scene//Group[@name='hand-style-$hands']")
                val clock = style.need("AnalogClock[HourHand and MinuteHand] | $HAND_FILL_CONDITION/Default/AnalogClock")
                canvas.drawRotatedHand(image(clock.need("HourHand").attr("resource")), 304.0)
                canvas.drawRotatedHand(image(clock.need("MinuteHand").attr("resource")), 48.0)
                if (setting == "secondStyle" && id != "2") {
                    canvas.color =
                        when (id) {
                            "0" -> Color.WHITE
                            "3" -> Color(255, 64, 64)
                            else -> previewAccent
                        }
                    canvas.stroke = roundedStroke(5f)
                    canvas.drawRadialLine(158.0, 0.0, 213.0)
                }
            } finally {
                canvas.dispose()
            }
            ImageIO.write(preview, "png", drawable.resolve("$resource.png").toFile())
        }
    }
}

private fun Graphics2D.drawTintedIndices(source: BufferedImage, ink: Color) {
    drawImage(tintedPreviewImage(source, ink), 0, 0, DIAL_SIZE, DIAL_SIZE, null)
}

private fun tintedPreviewImage(source: BufferedImage, ink: Color): BufferedImage {
    val tinted = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
    val mask = tinted.createGraphics()
    try {
        mask.drawImage(source, 0, 0, null)
        mask.composite = AlphaComposite.SrcIn
        mask.color = ink
        mask.fillRect(0, 0, tinted.width, tinted.height)
    } finally {
        mask.dispose()
    }
    return tinted
}

private fun defaultPreviewInk(configs: Element, id: String): Color {
    val palette = configs.need("ColorConfiguration[@id='$id']")
    val option = palette.need("ColorOption[@id='${palette.attr("defaultValue")}']")
    return Color.decode("#${option.attr("colors").substringBefore(' ').takeLast(6)}")
}

private fun renderMetallicPreview(gradient: Element): BufferedImage {
    val colors = gradient.attr("colors").split(' ').map { Color.decode("#${it.takeLast(6)}") }
    val positions = gradient.attr("positions").split(' ').map(String::toDouble)
    val image = BufferedImage(THUMBNAIL_SIZE, THUMBNAIL_SIZE, BufferedImage.TYPE_INT_RGB)
    val midpoint = (THUMBNAIL_SIZE - 1) / 2.0
    for (y in 0 until THUMBNAIL_SIZE) {
        for (x in 0 until THUMBNAIL_SIZE) {
            val position = (atan2(y - midpoint, x - midpoint) / (2 * Math.PI) + 1) % 1
            val end = positions.indexOfFirst { it > position }
            val start = end - 1
            val fraction = (position - positions[start]) / (positions[end] - positions[start])
            val from = colors[start]
            val to = colors[end]

            fun channel(
                lower: Int,
                upper: Int,
            ) = (lower + (upper - lower) * fraction).roundToInt()
            image.setRGB(x, y, Color(channel(from.red, to.red), channel(from.green, to.green), channel(from.blue, to.blue)).rgb)
        }
    }
    return image
}

private fun Graphics2D.drawGraphSample(
    graph: Element,
    backing: BufferedImage,
    outline: BufferedImage,
    accent: Color?,
) {
    val x = graph.attr("x").toInt()
    val y = graph.attr("y").toInt()
    val width = graph.attr("width").toInt()
    val height = graph.attr("height").toInt()
    drawImage(backing, x, y, width, height, null)
    stroke = roundedStroke(2f)
    val high = accent ?: Color(0xFEBA18)
    val low = accent ?: Color(0xFF4137)
    for ((line, ink) in listOf(.49 to high, .8 to low)) {
        color = ink
        val at = y + height * line
        draw(Line2D.Double(x + width * .23, at, x + width * .77, at))
    }
    for ((index, point) in listOf(.44, .67, .62, .60, .64, .70, .69, .66, .64, .65, .71).withIndex()) {
        val at = x + width * (.25 + index * .05)
        color = if (index == 0) high else Color.WHITE
        fill(Ellipse2D.Double(at - 2, y + height * point - 2, 4.0, 4.0))
    }
    val edge = accent ?: Color.WHITE
    drawImage(tintedPreviewImage(outline, Color(edge.red, edge.green, edge.blue, APEX_OUTLINE_ALPHA)), x, y, width, height, null)
}

private fun Graphics2D.drawMiddleSamples(
    backings: List<Element>,
    accent: Color,
) {
    val labels = listOf("17", "5°", "112")
    font = Font(Font.SANS_SERIF, Font.BOLD, 30)
    for ((backing, label) in backings.zip(labels)) {
        val x = backing.attr("x").toDouble()
        val y = backing.attr("y").toDouble()
        val size = backing.attr("width").toDouble()
        color = Color.BLACK
        fill(Ellipse2D.Double(x, y, size, size))
        val inset = APEX_OUTLINE_DIAMETER_INSET / 2.0
        val outlineSize = size - 2 * inset
        color = Color(accent.red, accent.green, accent.blue, APEX_OUTLINE_ALPHA)
        stroke = roundedStroke(APEX_OUTLINE_THICKNESS.toFloat())
        draw(Ellipse2D.Double(x + inset, y + inset, outlineSize, outlineSize))
        color = accent
        val metrics = fontMetrics
        drawString(label, (x + (size - metrics.stringWidth(label)) / 2).toFloat(), (y + (size + metrics.ascent - metrics.descent) / 2).toFloat())
    }
}

private fun Graphics2D.drawRotatedHand(image: BufferedImage, angle: Double) {
    val original = transform
    rotate(Math.toRadians(angle), DIAL_CENTER, DIAL_CENTER)
    drawImage(image, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
    transform = original
}

private fun Graphics2D.drawColorStyleSample(accent: Color?) {
    val normal = listOf(Color(0xFEBA18), Color(0x14DC6F), Color(0x42B9E1), Color(0xFF4137))
    stroke = roundedStroke(12f)
    for ((index, angle) in progressAngles.values.withIndex()) {
        color = accent ?: normal[index]
        draw(Arc2D.Double(61.0, 61.0, 390.0, 390.0, 90 - angle, -47.0, Arc2D.OPEN))
    }
}

private fun Graphics2D.drawBackgroundSample(pattern: Element) {
    color = Color(174, 178, 186)
    stroke = roundedStroke(2f)
    for (shape in pattern.children()) {
        if (shape.tagName == "Ellipse") {
            draw(Ellipse2D.Double(shape.attr("x").toDouble(), shape.attr("y").toDouble(), shape.attr("width").toDouble(), shape.attr("height").toDouble()))
        } else {
            draw(Line2D.Double(shape.attr("startX").toDouble(), shape.attr("startY").toDouble(), shape.attr("endX").toDouble(), shape.attr("endY").toDouble()))
        }
    }
}

private fun Graphics2D.drawProgressSample(id: String, angle: Double) {
    color = previewAccent
    val radius = 198.0
    if (id == "ticks") {
        stroke = roundedStroke(5f)
        for (index in 0..9) {
            val length =
                when (index) {
                    9 -> 18.0
                    8 -> 14.0
                    else -> 10.0
                }
            drawRadialLine(angle + index * 5, radius - length, radius)
        }
        return
    }
    stroke = roundedStroke(13f)

    fun arc(start: Double, sweep: Double) {
        draw(Arc2D.Double(DIAL_CENTER - radius, DIAL_CENTER - radius, radius * 2, radius * 2, 90 - start, -sweep, Arc2D.OPEN))
    }
    arc(angle, 28.0)
    color = Color(105, 73, 62)
    if (id == "gap") {
        arc(angle + 35, 13.0)
    } else {
        arc(angle + 28, 20.0)
        color = previewAccent
        stroke = roundedStroke(18f)
        drawRadialLine(angle + 28, radius, radius)
    }
}

private fun Graphics2D.drawRadialLine(angle: Double, inner: Double, outer: Double) {
    val radians = Math.toRadians(angle)
    val sin = sin(radians)
    val cos = cos(radians)
    draw(Line2D.Double(DIAL_CENTER + inner * sin, DIAL_CENTER - inner * cos, DIAL_CENTER + outer * sin, DIAL_CENTER - outer * cos))
}

private fun roundedStroke(width: Float): BasicStroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
