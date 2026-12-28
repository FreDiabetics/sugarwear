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
import kotlin.math.roundToInt

private const val THUMBNAIL_SIZE = PREVIEW_OPTION_SIZE
private const val CATALOG_SIZE = PREVIEW_CATALOG_SIZE
private const val CATALOG_PREVIEW = "apex_catalog_preview"
private const val DIAL_SIZE = 512
private const val DIAL_CENTER = 256.0
private const val APEX_HOUR_STYLE = "handStyle"
private val previewIndexStrong = Color(0xFF5F0D)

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
    val mainInk = defaultPreviewInk(configs, APEX_AMOLED_ACCENT)
    val detail = defaultPreviewInk(configs, APEX_AMOLED_DETAIL)
    val detailRing = defaultPreviewInk(configs, APEX_AMOLED_DETAIL, 1)
    val accent = defaultPreviewInk(configs, APEX_AMOLED_ACCENT, 1)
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
                    else -> Color.BLACK
                }
            canvas.fill(dial)
            if (mode == "metallic") canvas.drawImage(metallicPreview, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
            if (setting == "backgroundPattern" && id != "0") {
                val beforePattern = canvas.transform
                canvas.translate(DIAL_CENTER, DIAL_CENTER)
                canvas.scale(APEX_PATTERN_SCALE, APEX_PATTERN_SCALE)
                canvas.translate(-DIAL_CENTER, -DIAL_CENTER)
                if (id == "1") {
                    val resource = face.need("Scene//Group[@name='background-web']/PartImage/Image").attr("resource")
                    canvas.drawImage(tintedPreviewImage(image(resource), Color(APEX_PATTERN_ALPHA, APEX_PATTERN_ALPHA, APEX_PATTERN_ALPHA)), 0, 0, DIAL_SIZE, DIAL_SIZE, null)
                } else {
                    canvas.drawBackgroundSample(face.need("Scene//Group[@name='background-target']/PartDraw"))
                }
                canvas.transform = beforePattern
            }
            val showOutlines = mode != "metallic"
            canvas.drawGraphSample(graph, graphBacking, graphOutline.takeIf { showOutlines }, modeAccent)
            val dialTransform = canvas.transform
            val showOuter = (setting == "outerIndexRing" && id != "off") || setting == APEX_OUTER_BRIGHTNESS
            if (!showOuter) {
                val scaleUp = face.need("Scene//Group[@name='dial-decoration']/Transform[@target='scaleX']").attr("value").toDouble()
                canvas.translate(DIAL_CENTER, DIAL_CENTER)
                canvas.scale(scaleUp, scaleUp)
                canvas.translate(-DIAL_CENTER, -DIAL_CENTER)
            }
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
            canvas.transform = dialTransform
            if (showOuter) {
                val alpha = if (setting == APEX_OUTER_BRIGHTNESS) id.toInt() * 255 / 100 else 255
                val ink = if (id == "colored") previewIndexStrong else Color(138, 141, 148, alpha)
                canvas.drawTintedIndices(image("original_outer_indices"), ink)
                canvas.drawTintedIndices(image("original_outer_hour_markers"), ink)
            }
            val foreground = if (mode == "normal") solidIndex else modeAccent ?: mainInk
            val secondary = modeAccent ?: detailRing
            canvas.drawMiddleSamples(middleBackings, if (mode == "normal") solidBacking else Color.BLACK, foreground, secondary, modeAccent ?: detail, setting == "progressGradient" && id.startsWith("indicator"), showOutlines)
            for (progress in configs.all("ListConfiguration[starts-with(@id,'outer_progress_')]")) {
                val key = progress.attr("id")
                val option = if (key == setting) id else progress.attr("defaultValue")
                canvas.drawOuterPreview(face, key, option, foreground, foreground, showOuter)
            }
            val hands = if (setting == APEX_HOUR_STYLE) id else defaultHands
            val seconds = if (setting == "secondStyle") id else configs.need("ListConfiguration[@id='secondStyle']").attr("defaultValue")
            val secondInk =
                when (seconds) {
                    "0" -> Color.WHITE
                    "3" -> Color(255, 64, 64)
                    else -> modeAccent ?: accent
                }
            canvas.drawPreviewHands(face, drawable, hands, seconds, secondInk, modeAccent ?: previewIndexStrong, mode == "metallic")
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
        for (option in config.all("ListOption")) {
            val individual = "apex_option_${setting.lowercase()}_${option.attr("id")}".lowercase()
            val id = option.attr("id")
            val isDefaultDial =
                when (setting) {
                    "backgroundPattern", "indexStyle" -> id == "0"
                    "outerIndexRing" -> id == "off"
                    APEX_HOUR_STYLE -> id == defaultHands
                    "secondStyle", APEX_COLOR_STYLE -> id == config.attr("defaultValue")
                    else -> setting.startsWith("outer_progress_") && id == config.attr("defaultValue")
                }
            val resource =
                when {
                    setting == "outerIndexBrightness" && id == "0" -> shared
                    setting == "outerIndexBrightness" && id == "100" -> "apex_option_outerindexring_fixed"
                    isDefaultDial -> shared
                    else -> individual
                }
            option.set("icon" to resource)
            if (written.add(resource)) previews += ApexPreview(resource, setting, id)
        }
    }
    return previews
}

private fun Graphics2D.drawTintedIndices(source: BufferedImage, ink: Color) {
    drawImage(tintedPreviewImage(source, ink), 0, 0, DIAL_SIZE, DIAL_SIZE, null)
}

internal fun tintedPreviewImage(source: BufferedImage, ink: Color): BufferedImage {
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

internal fun defaultPreviewInk(configs: Element, id: String, role: Int = 0): Color {
    val palette = configs.need("ColorConfiguration[@id='$id']")
    val option = palette.need("ColorOption[@id='${palette.attr("defaultValue")}']")
    return option.attr("colors").split(' ')[role].previewColor()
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
    outline: BufferedImage?,
    accent: Color?,
) {
    val x = graph.attr("x").toInt()
    val y = graph.attr("y").toInt()
    val width = graph.attr("width").toInt()
    val height = graph.attr("height").toInt()
    drawImage(backing, x, y, width, height, null)
    drawPreviewHistory(
        x + width * .13,
        y + height * .23,
        width * .74,
        height * .66,
        accent ?: Color(0xFEBA18),
        accent ?: Color(0xFF4137),
        Color.WHITE,
    )
    if (outline != null) {
        val edge = accent ?: Color.WHITE
        drawImage(tintedPreviewImage(outline, Color(edge.red, edge.green, edge.blue, APEX_OUTLINE_ALPHA)), x, y, width, height, null)
    }
}

private fun Graphics2D.drawMiddleSamples(
    backings: List<Element>,
    surface: Color,
    accent: Color,
    ringInk: Color,
    titleInk: Color,
    indicator: Boolean,
    showOutlines: Boolean,
) {
    for ((index, backing) in backings.withIndex()) {
        val x = backing.attr("x").toDouble()
        val y = backing.attr("y").toDouble()
        val size = backing.attr("width").toDouble()
        val centerX = x + size / 2
        val centerY = y + size / 2
        color = surface
        fill(Ellipse2D.Double(x, y, size, size))
        if (showOutlines) {
            val inset = APEX_OUTLINE_DIAMETER_INSET / 2.0
            val outlineSize = size - 2 * inset
            color = Color(accent.red, accent.green, accent.blue, APEX_OUTLINE_ALPHA)
            stroke = roundedStroke(APEX_OUTLINE_THICKNESS.toFloat())
            draw(Ellipse2D.Double(x + inset, y + inset, outlineSize, outlineSize))
        }
        when (index) {
            0, 1 -> {
                color = titleInk
                drawCenteredSample(if (index == 0) "MON" else sampleAge, centerX, centerY - 5, 28)
                color = accent
                drawCenteredSample(if (index == 0) "28" else sampleDelta, centerX, centerY + 30, 36)
            }
            2 -> {
                val ring = APEX_BOTTOM_RING.diameter
                val left = centerX - ring / 2
                val top = centerY - ring / 2
                stroke = roundedStroke(APEX_BOTTOM_RING.stroke.toFloat())
                color = Color(ringInk.red, ringInk.green, ringInk.blue, 77)
                if (!indicator) draw(Arc2D.Double(left, top, ring, ring, -249.0, -161.0, Arc2D.OPEN))
                color = ringInk
                if (indicator) {
                    draw(Arc2D.Double(left, top, ring, ring, -130.0, -100.0 + GLUCOSE_INDICATOR_GAP, Arc2D.OPEN))
                    draw(Arc2D.Double(left, top, ring, ring, -230.0 - GLUCOSE_INDICATOR_GAP, -180.0 + GLUCOSE_INDICATOR_GAP, Arc2D.OPEN))
                    val angle = Math.toRadians(320.0)
                    val dot = APEX_BOTTOM_RING.stroke
                    fill(Ellipse2D.Double(centerX + ring / 2 * kotlin.math.sin(angle) - dot / 2, centerY - ring / 2 * kotlin.math.cos(angle) - dot / 2, dot, dot))
                } else {
                    draw(Arc2D.Double(left, top, ring, ring, -130.0, -100.0, Arc2D.OPEN))
                }
                color = titleInk
                drawCenteredSample(sampleGlucose, centerX, centerY + 14, 45)
                color = ringInk
                drawPreviewTrend(centerX, centerY + APEX_TREND_OFFSET, 26.0)
            }
        }
    }
}

internal fun Graphics2D.drawCenteredSample(label: String, x: Double, baseline: Double, size: Int) {
    font = Font(Font.SANS_SERIF, Font.BOLD, size)
    drawString(label, (x - fontMetrics.stringWidth(label) / 2.0).toFloat(), baseline.toFloat())
}

private fun Graphics2D.drawBackgroundSample(pattern: Element) {
    color = Color(APEX_PATTERN_ALPHA, APEX_PATTERN_ALPHA, APEX_PATTERN_ALPHA)
    stroke = roundedStroke(1.5f)
    for (shape in pattern.children()) {
        if (shape.tagName == "Ellipse") {
            draw(Ellipse2D.Double(shape.attr("x").toDouble(), shape.attr("y").toDouble(), shape.attr("width").toDouble(), shape.attr("height").toDouble()))
        } else {
            draw(Line2D.Double(shape.attr("startX").toDouble(), shape.attr("startY").toDouble(), shape.attr("endX").toDouble(), shape.attr("endY").toDouble()))
        }
    }
}

internal fun roundedStroke(width: Float): BasicStroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
