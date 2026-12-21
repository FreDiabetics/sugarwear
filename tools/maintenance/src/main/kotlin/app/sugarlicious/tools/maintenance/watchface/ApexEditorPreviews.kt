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
private const val CATALOG_SIZE = 480
private const val CATALOG_PREVIEW = "apex_catalog_preview"
private const val DIAL_SIZE = 512
private const val DIAL_CENTER = 256.0
private const val APEX_HOUR_STYLE = "handStyle"
private val previewAccent = Color(255, 156, 102)
private val previewIndexStrong = Color(0xFF5F0D)
private val progressAngles =
    mapOf(
        "outer_progress_upper_left" to 280.0,
        "outer_progress_upper_right" to 15.0,
        "outer_progress_lower_left" to 195.0,
        "outer_progress_lower_right" to 100.0,
    )

private data class ApexPreview(
    val resource: String,
    val setting: String,
    val id: String,
    val size: Int = THUMBNAIL_SIZE,
)

internal fun generateApexOptionPreviews(face: Element, drawable: Path) {
    val configs = face.need("UserConfigurations")
    val defaultHands = configs.need("ListConfiguration[@id='$APEX_HOUR_STYLE']").attr("defaultValue")
    val hourLines = face.all("Scene//Group[@name='hour-lines']//Line")
    val minuteDots = face.need("Scene//Group[@name='minute-dots']")
    val graph = face.need("Scene/Group[@name='inset-graph-panel-backing']/PartImage")
    val middleBackings = face.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
    val images = mutableMapOf<String, BufferedImage>()

    fun image(name: String): BufferedImage = images.getOrPut(name) { ImageIO.read(drawable.resolve("$name.png").toFile()) }

    val graphBacking = tintedPreviewImage(image("apex_graph_panel"), Color.BLACK)
    val graphOutline = image("apex_graph_panel_outline")
    val metallicChoice = configs.need("ColorConfiguration[@id='$APEX_METALLIC_ACCENT']").attr("defaultValue")
    val metallicTexture = face.one("Scene//PartImage[@name='apex_dial_$metallicChoice']/Image")
    val metallicPreview =
        metallicTexture?.let { image(it.attr("resource")) }
            ?: renderMetallicPreview(face.need("Scene//PartDraw[@name='apex_dial_$metallicChoice']/Ellipse/Fill/SweepGradient"))
    val solidAccent = defaultPreviewInk(configs, APEX_SOLID_ACCENT)
    val blackAccent = defaultPreviewInk(configs, APEX_BLACK_ACCENT)
    val metallicAccent = defaultPreviewInk(configs, APEX_METALLIC_ACCENT)
    val previews = apexPreviewOptions(configs, defaultHands)
    val renderedColors = apexRenderedColors()
    val solidColors = renderedColors[configs.need("ColorConfiguration[@id='$APEX_SOLID_ACCENT']").attr("defaultValue")]
    val solidDial = solidColors?.first()?.previewColor() ?: solidAccent
    val solidBacking = solidColors?.get(2)?.previewColor() ?: Color(0x465147)
    val solidIndex = solidColors?.get(1)?.previewColor() ?: Color.WHITE
    val blackDial = renderedColors[configs.need("ColorConfiguration[@id='$APEX_BLACK_ACCENT']").attr("defaultValue")]?.first()?.previewColor() ?: Color(0x162520)
    for ((resource, setting, id, previewSize) in previews) {
        val mode = if (setting == APEX_COLOR_STYLE) id else configs.need("ListConfiguration[@id='$APEX_COLOR_STYLE']").attr("defaultValue")
        val modeAccent =
            when (mode) {
                "black" -> blackAccent
                "normal" -> solidAccent
                "metallic" -> metallicAccent
                else -> null
            }
        val preview = BufferedImage(previewSize, previewSize, BufferedImage.TYPE_INT_ARGB)
        val coloredHours = setting == "indexStyle" && id in setOf("numbers_colored", "lines_colored")
        val lineHours = setting == "indexStyle" && id in setOf("1", "lines_colored")
        val hourInk =
            when {
                coloredHours -> previewIndexStrong
                mode == "normal" -> solidIndex
                else -> Color.WHITE
            }
        val canvas = preview.createGraphics()
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            val scale = previewSize.toDouble() / DIAL_SIZE
            canvas.scale(scale, scale)
            val dial = Ellipse2D.Double(0.0, 0.0, DIAL_SIZE.toDouble(), DIAL_SIZE.toDouble())
            canvas.clip(dial)
            canvas.color =
                when (mode) {
                    "normal" -> solidDial
                    "black" -> blackDial
                    else -> Color(14, 15, 17)
                }
            canvas.fill(dial)
            if (mode == "metallic") canvas.drawImage(metallicPreview, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
            if (setting == "backgroundPattern" && id != "0") {
                val pattern = if (id == "1") "background-web" else "background-target"
                canvas.drawBackgroundSample(face.need("Scene//Group[@name='$pattern']/PartDraw"))
            }
            canvas.drawGraphSample(graph, graphBacking, graphOutline, modeAccent)
            if (lineHours) {
                canvas.color = hourInk
                canvas.stroke = roundedStroke(7f)
                for (line in hourLines) {
                    canvas.draw(Line2D.Double(line.attr("startX").toDouble(), line.attr("startY").toDouble(), line.attr("endX").toDouble(), line.attr("endY").toDouble()))
                }
            } else {
                val numerals = image("hour_indices")
                if (hourInk != Color.WHITE) {
                    canvas.drawTintedIndices(numerals, hourInk)
                } else {
                    canvas.drawImage(numerals, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
                }
            }
            val dotPath = if (lineHours) "PartDraw/Ellipse" else "PartDraw[not(@name)]/Ellipse"
            canvas.color = Color(APEX_MINUTE_DOT_TINT.takeLast(6).toInt(16))
            for (dot in minuteDots.all(dotPath)) {
                canvas.fill(Ellipse2D.Double(dot.attr("x").toDouble(), dot.attr("y").toDouble(), dot.attr("width").toDouble(), dot.attr("height").toDouble()))
            }
            if (setting == "outerIndexRing" && id != "off") {
                val ink = if (id == "colored") previewIndexStrong else Color(0x8A8D94)
                canvas.drawTintedIndices(image("original_outer_indices"), ink)
            }
            val foreground = if (mode == "normal") solidIndex else modeAccent ?: Color.WHITE
            canvas.drawMiddleSamples(middleBackings, if (mode == "normal") solidBacking else Color.BLACK, foreground, mode)
            canvas.drawColorStyleSample(foreground, modeAccent, progressAngles[setting])
            progressAngles[setting]?.let { angle -> canvas.drawProgressSample(id, angle) }
            val hands = if (setting == APEX_HOUR_STYLE) id else defaultHands
            val original = OriginalUltraHands.entries.firstOrNull { it.id == hands }
            if (original != null) {
                canvas.drawOriginalHands(original, drawable)
            } else {
                val style = face.need("Scene//Group[@name='hand-style-$hands']")
                val hourMinute = style.one("Group[@name='$ORIGINAL_APEX_HOUR_MINUTE']") ?: style
                val clock = hourMinute.need("AnalogClock[HourHand and MinuteHand] | $HAND_FILL_CONDITION/Default/AnalogClock")
                canvas.drawRotatedHand(image(clock.need("HourHand").attr("resource")), 304.0)
                canvas.drawRotatedHand(image(clock.need("MinuteHand").attr("resource")), 48.0)
            }
            val secondsEnabled = setting != "secondStyle" || id != "2"
            if (secondsEnabled) {
                canvas.color =
                    when (id.takeIf { setting == "secondStyle" }) {
                        "0" -> Color.WHITE
                        "3" -> Color(255, 64, 64)
                        else -> previewAccent
                    }
                canvas.stroke = roundedStroke(5f)
                canvas.drawRadialLine(158.0, 0.0, 213.0)
            }
            if (hands == "3" || original != null) {
                canvas.drawImage(image("orbit_custom_hub_4"), 0, 0, null)
            } else if (!secondsEnabled) {
                val hub = face.need("Scene/Group[@name='ambient-native-clock']/Condition/Compare[@expression='hand_style_0']/PartDraw[@name='ambient-center-hub']")
                for (dot in hub.all("Ellipse")) {
                    canvas.color =
                        Color(
                            dot
                                .need("Fill")
                                .attr("color")
                                .takeLast(6)
                                .toInt(16),
                        )
                    canvas.fill(
                        Ellipse2D.Double(
                            dot.attr("x").toDouble(),
                            dot.attr("y").toDouble(),
                            dot.attr("width").toDouble(),
                            dot.attr("height").toDouble(),
                        ),
                    )
                }
            } else if (hands != "2") {
                canvas.color = Color.BLACK
                canvas.fill(Ellipse2D.Double(251.0, 251.0, 10.0, 10.0))
            }
        } finally {
            canvas.dispose()
        }
        ImageIO.write(preview, "png", drawable.resolve("$resource.png").toFile())
    }
}

private fun apexPreviewOptions(configs: Element, defaultHands: String): List<ApexPreview> {
    val previews = mutableListOf(ApexPreview(CATALOG_PREVIEW, "catalog", "", CATALOG_SIZE))
    val written = mutableSetOf<String>()
    for (config in configs.all("ListConfiguration")) {
        val setting = config.attr("id")
        val shared = "apex_option_default_dial"
        val options =
            config
                .all("ListOption")
                .map { option ->
                    option to "apex_option_${setting.lowercase()}_${option.attr("id")}"
                }.filter { (option, individual) -> option.attr("icon", individual) in setOf(individual, shared) }
        for ((option, individual) in options) {
            val id = option.attr("id")
            val isDefaultDial =
                when (setting) {
                    "backgroundPattern", "indexStyle" -> id == "0"
                    "outerIndexRing" -> id == "off"
                    APEX_HOUR_STYLE -> id == defaultHands
                    "secondStyle", APEX_COLOR_STYLE -> id == config.attr("defaultValue")
                    else -> false
                }
            val resource = if (isDefaultDial) shared else individual
            option.set("icon" to resource)
            if (written.add(resource)) previews += ApexPreview(resource, setting, id)
        }
    }
    return previews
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
    return option.attr("colors").substringBefore(' ').previewColor()
}

private fun String.previewColor(): Color = Color(takeLast(6).toInt(16))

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
    surface: Color,
    accent: Color,
    mode: String,
) {
    for ((index, backing) in backings.withIndex()) {
        val x = backing.attr("x").toDouble()
        val y = backing.attr("y").toDouble()
        val size = backing.attr("width").toDouble()
        val centerX = x + size / 2
        val centerY = y + size / 2
        color = surface
        fill(Ellipse2D.Double(x, y, size, size))
        val inset = APEX_OUTLINE_DIAMETER_INSET / 2.0
        val outlineSize = size - 2 * inset
        color = Color(accent.red, accent.green, accent.blue, APEX_OUTLINE_ALPHA)
        stroke = roundedStroke(APEX_OUTLINE_THICKNESS.toFloat())
        draw(Ellipse2D.Double(x + inset, y + inset, outlineSize, outlineSize))
        color = Color.WHITE
        when (index) {
            0 -> {
                drawCenteredSample("MON", centerX, centerY - 5, 23)
                drawCenteredSample("20", centerX, centerY + 27, 30)
            }
            1 -> {
                val weatherInk =
                    when (mode) {
                        "metallic" -> previewAccent
                        "black" -> accent
                        else -> Color.WHITE
                    }
                drawWeatherSample(centerX, centerY - 15, weatherInk)
                color = Color.WHITE
                drawCenteredSample("23°", centerX, centerY + 29, 30)
            }
            2 -> {
                val ring = size - 24
                stroke = roundedStroke(6f)
                color = Color(255, 255, 255, 62)
                draw(Arc2D.Double(x + 12, y + 12, ring, ring, -36.0, 252.0, Arc2D.OPEN))
                color = Color.WHITE
                draw(Arc2D.Double(x + 12, y + 12, ring, ring, 135.0, 81.0, Arc2D.OPEN))
                drawCenteredSample("123", centerX, centerY + 4, 33)
                stroke = roundedStroke(3.5f)
                draw(Line2D.Double(centerX - 10, centerY + 27, centerX + 9, centerY + 27))
                draw(Line2D.Double(centerX + 1, centerY + 20, centerX + 9, centerY + 27))
                draw(Line2D.Double(centerX + 1, centerY + 34, centerX + 9, centerY + 27))
            }
        }
    }
}

private fun Graphics2D.drawCenteredSample(label: String, x: Double, baseline: Double, size: Int) {
    font = Font(Font.SANS_SERIF, Font.BOLD, size)
    drawString(label, (x - fontMetrics.stringWidth(label) / 2.0).toFloat(), baseline.toFloat())
}

private fun Graphics2D.drawWeatherSample(x: Double, y: Double, ink: Color) {
    color = ink
    stroke = roundedStroke(2.5f)
    draw(Ellipse2D.Double(x + 1, y - 11, 17.0, 17.0))
    for (angle in listOf(0.0, 60.0, 120.0, 180.0)) {
        val radians = Math.toRadians(angle)
        val centerX = x + 9.5
        val centerY = y - 2.5
        draw(Line2D.Double(centerX + 11 * cos(radians), centerY - 11 * sin(radians), centerX + 14 * cos(radians), centerY - 14 * sin(radians)))
    }
    fill(Ellipse2D.Double(x - 15, y - 3, 18.0, 17.0))
    fill(Ellipse2D.Double(x - 8, y - 10, 22.0, 23.0))
    fillRoundRect((x - 11).toInt(), (y + 3).toInt(), 31, 11, 10, 10)
}

private fun Graphics2D.drawColorStyleSample(foreground: Color, accent: Color?, excludedAngle: Double?) {
    val normal = listOf(Color(0xFEBA18), Color(0x14DC6F), Color(0x42B9E1), Color(0xFF4137))
    val labels = listOf("+5", "15g", "1.2U", "2m")
    stroke = roundedStroke(12f)
    for ((index, angle) in progressAngles.values.withIndex()) {
        if (angle != excludedAngle) {
            color = accent?.let { foreground } ?: normal[index]
            draw(Arc2D.Double(61.0, 61.0, 390.0, 390.0, 90 - angle, -35.0, Arc2D.OPEN))
        }
        val labelAngle = Math.toRadians(angle + 46)
        color = foreground
        drawCenteredSample(labels[index], DIAL_CENTER + 188 * sin(labelAngle), DIAL_CENTER - 188 * cos(labelAngle) + 7, 21)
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
