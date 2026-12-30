package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Image
import java.awt.RadialGradientPaint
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
    val dialColors = apexDialColors()
    val graph = face.need("Scene/Group[@name='inset-graph-panel-backing']//PartImage[@name='graph-panel-backing']")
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
    val previews = apexPreviewOptions(configs)
    val mainInk = defaultPreviewInk(configs, APEX_AMOLED_ACCENT)
    val detail = defaultPreviewInk(configs, APEX_AMOLED_DETAIL)
    val detailRing = defaultPreviewInk(configs, APEX_AMOLED_DETAIL, 1)
    val accent = defaultPreviewInk(configs, APEX_AMOLED_ACCENT, 1)
    val renderedColors = apexRenderedColors()
    val solidColors = renderedColors[configs.need("ColorConfiguration[@id='$APEX_SOLID_ACCENT']").attr("defaultValue")]
    val solidDial = solidColors?.first()?.previewColor() ?: solidAccent
    val solidBacking = solidColors?.get(2)?.previewColor() ?: Color(0x465147)
    val blackDial = Color.BLACK
    writeApexPatternPreviews(drawable, image("ultra_analog_index_bg_01"))
    writeSecondsPreviews(drawable, image("ultra_analog_sec_vi"))
    val mode = configs.need("ListConfiguration[@id='$APEX_COLOR_STYLE']").attr("defaultValue")
    for ((resource, setting, id, previewSize) in previews) {
        val option =
            when (setting) {
                "indexStyle", "outerIndexRing" -> indexPreview(face, setting, id, ::image)
                APEX_COLOR_STYLE -> colorStylePreview(id, previewSize, ::image)
                else -> null
            }
        if (option != null) {
            ImageIO.write(option, "png", drawable.resolve("$resource.png").toFile())
            continue
        }
        val modeAccent =
            when (mode) {
                "black" -> blackAccent
                "normal" -> solidAccent
                "metallic" -> metallicAccent
                else -> null
            }
        val preview = BufferedImage(previewSize, previewSize, BufferedImage.TYPE_INT_ARGB)
        val palette =
            when (mode) {
                "black" -> APEX_BLACK_ACCENT
                "normal" -> APEX_SOLID_ACCENT
                "metallic" -> APEX_METALLIC_ACCENT
                else -> null
            }
        val dialInk = palette?.let { dialColors[configs.need("ColorConfiguration[@id='$it']").attr("defaultValue")] }
        val canvas = preview.createGraphics()
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            if (setting == APEX_HOUR_STYLE) {
                canvas.color = Color.BLACK
                canvas.fillOval(0, 0, previewSize, previewSize)
                canvas.drawHandOption(face, drawable, id, previewSize, previewIndexStrong, false)
                continue
            }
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
            val amoled = mode == "custom"
            canvas.drawGraphSample(graph, graphBacking, graphOutline.takeIf { amoled }, modeAccent)
            val dialTransform = canvas.transform
            val showOuter = configs.need("ListConfiguration[@id='outerIndexRing']").attr("defaultValue") != "off"
            if (!showOuter) {
                val scaleUp = face.need("Scene//Group[@name='dial-decoration']/Transform[@target='scaleX']").attr("value").toDouble()
                canvas.translate(DIAL_CENTER, DIAL_CENTER)
                canvas.scale(scaleUp, scaleUp)
                canvas.translate(-DIAL_CENTER, -DIAL_CENTER)
            }
            val odd = dialInk?.odd?.previewColor() ?: defaultPreviewInk(configs, APEX_AMOLED_INDEX, 1)
            val even = dialInk?.even?.previewColor() ?: defaultPreviewInk(configs, APEX_AMOLED_INDEX, 0)
            canvas.drawTintedIndices(image("ultra_analog_index_duo_num_01"), odd)
            canvas.drawTintedIndices(image("ultra_analog_index_duo_num_02"), even)
            val dots =
                dialInk?.minuteDot?.let { Color(it.drop(1).toLong(16).toInt(), true) }
                    ?: Color(0x61646A)
            canvas.drawTintedIndices(image("ultra_analog_index_num_dot"), dots)
            canvas.transform = dialTransform
            if (showOuter) {
                val neutral = Color(138, 141, 148)
                canvas.drawTintedIndices(image("original_outer_indices"), dialInk?.outerMinor?.let { Color(it.drop(1).toLong(16).toInt(), true) } ?: neutral)
                canvas.drawTintedIndices(image("original_outer_hour_markers"), dialInk?.outerHour?.previewColor() ?: neutral)
            }
            val foreground = dialInk?.edgeActive?.previewColor() ?: mainInk
            val track = dialInk?.edgeBase?.previewColor() ?: Color(accent.red, accent.green, accent.blue, 55)
            val barInk = if (amoled) defaultPreviewInk(configs, APEX_AMOLED_ACCENT, 2) else foreground
            val surface = if (mode == "normal") solidBacking else Color.BLACK
            val circleValue = dialInk?.circleValue?.previewColor() ?: detail
            val circleIcon = dialInk?.circleIcon?.previewColor() ?: detailRing
            val progressInk = if (amoled) defaultPreviewInk(configs, APEX_AMOLED_DETAIL, 2) else circleValue
            canvas.drawMiddleSamples(middleBackings, surface, circleValue, progressInk, circleIcon, setting == "referenceProgress" && id == "indicator", amoled)
            for (progress in configs.all("ListConfiguration[starts-with(@id,'outer_progress_')]")) {
                val key = progress.attr("id")
                val option = if (key == setting) id else progress.attr("defaultValue")
                val highlight = if (setting == "progressGradient" && id == "TRUE") Color.WHITE else null
                val dim = (setting.startsWith("outer_progress_") && key != setting) || setting == "referenceProgress"
                if (dim) canvas.composite = AlphaComposite.SrcOver.derive(0.35f)
                canvas.drawOuterPreview(face, key, option, barInk, foreground, showOuter, track, amoled, highlight)
                canvas.composite = AlphaComposite.SrcOver
            }
            val seconds = configs.need("ListConfiguration[@id='secondStyle']").attr("defaultValue")
            val secondInk =
                when (seconds) {
                    "0" -> Color.WHITE
                    "3" -> Color(255, 64, 64)
                    else -> modeAccent ?: accent
                }
            canvas.drawPreviewHands(face, drawable, defaultHands, seconds, secondInk, modeAccent ?: previewIndexStrong, mode == "metallic")
        } finally {
            canvas.dispose()
            ImageIO.write(preview, "png", drawable.resolve("$resource.png").toFile())
        }
    }
}

private fun colorStylePreview(id: String, previewSize: Int, image: (String) -> BufferedImage): BufferedImage {
    val source =
        when (id) {
            "black" -> "ultra_analog_editor_style_01"
            "normal" -> "ultra_analog_editor_style_02"
            "metallic" -> "ultra_analog_editor_style_03"
            else -> null
        }
    val preview = BufferedImage(previewSize, previewSize, BufferedImage.TYPE_INT_ARGB)
    val canvas = preview.createGraphics()
    try {
        if (source == null) {
            canvas.drawAmoledStyleRing(previewSize)
        } else {
            canvas.drawImage(image(source).getScaledInstance(previewSize, previewSize, Image.SCALE_AREA_AVERAGING), 0, 0, null)
        }
    } finally {
        canvas.dispose()
    }
    return preview
}

private fun apexPreviewOptions(configs: Element): List<ApexPreview> {
    val previews = mutableListOf(ApexPreview(CATALOG_PREVIEW, "catalog", "", CATALOG_SIZE))
    val written = mutableSetOf<String>()
    for (config in configs.all("ListConfiguration")) {
        val setting = config.attr("id")
        for (option in config.all("ListOption")) {
            val id = option.attr("id")
            val resource =
                if (setting == "secondStyle" && id == "2") {
                    "apex_option_backgroundpattern_0"
                } else {
                    "apex_option_${setting.lowercase()}_$id".lowercase()
                }
            option.set("icon" to resource)
            val original =
                setting == "secondStyle" ||
                    setting == "backgroundPattern" ||
                    (setting == "outerIndexRing" && id == "off")
            if (!original && written.add(resource)) previews += ApexPreview(resource, setting, id)
        }
    }
    return previews
}

private fun Graphics2D.drawAmoledStyleRing(size: Int) {
    val center = size / 2f
    val orange = Color(0xFF5F0D)
    setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    paint =
        RadialGradientPaint(
            center,
            center,
            center,
            floatArrayOf(0f, .72f, .82f, .9f, .98f, 1f),
            arrayOf(Color.BLACK, Color.BLACK, Color(0x341304), Color(0xA63E08), Color(0x341304), Color.BLACK),
        )
    fillOval(0, 0, size, size)
    color = orange
    stroke = BasicStroke(size / 32f)
    val inset = size * .05
    draw(Ellipse2D.Double(inset, inset, size - 2 * inset, size - 2 * inset))
}

private fun writeSecondsPreviews(drawable: Path, trail: BufferedImage) {
    val center = 64
    val top = 2
    val length = center - top
    // The visible quadrant of the 480px trail runs from 60px to its center.
    val maskCenter = trail.height / 2
    val maskStart = 60
    for (id in listOf("0", "1", "0_tick", "1_tick")) {
        val preview = BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB)
        val canvas = preview.createGraphics()
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            canvas.color = Color.BLACK
            canvas.fillOval(0, 0, 128, 128)
            val ink = if (id.startsWith("0")) Color.WHITE else Color(0xFF1111)
            if (!id.endsWith("_tick")) {
                val glow = Color(ink.red, ink.green, ink.blue, 0x5A)
                canvas.drawImage(
                    tintedPreviewImage(trail, glow),
                    top,
                    top,
                    center,
                    center,
                    maskStart,
                    maskStart,
                    maskCenter,
                    maskCenter,
                    null,
                )
            }
            canvas.color = ink
            canvas.fillRect(center - 2, top, 4, length)
        } finally {
            canvas.dispose()
        }
        ImageIO.write(preview, "png", drawable.resolve("apex_option_secondstyle_$id.png").toFile())
    }
}

private fun indexPreview(face: Element, setting: String, id: String, image: (String) -> BufferedImage): BufferedImage {
    val dial = BufferedImage(DIAL_SIZE, DIAL_SIZE, BufferedImage.TYPE_INT_ARGB)
    val canvas = dial.createGraphics()
    try {
        canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        canvas.color = Color.BLACK
        canvas.fillOval(0, 0, DIAL_SIZE, DIAL_SIZE)
        canvas.drawTintedIndices(image("original_outer_indices"), Color(255, 255, 255, 154))
        canvas.drawTintedIndices(image("original_outer_hour_markers"), Color.WHITE)
        if (setting == "indexStyle") {
            val decoration = face.need("Scene/Group[@name='inset-dial-decoration']")
            val scale =
                decoration
                    .need("Transform[@target='scaleX']")
                    .attr("value")
                    .substringAfter("? ")
                    .substringBefore(" :")
                    .toDouble()
            canvas.translate(DIAL_CENTER, DIAL_CENTER)
            canvas.scale(scale, scale)
            canvas.translate(-DIAL_CENTER, -DIAL_CENTER)
            if (id == "numbers_colored") {
                canvas.drawTintedIndices(image("ultra_analog_index_duo_num_01"), Color.WHITE)
                canvas.drawTintedIndices(image("ultra_analog_index_duo_num_02"), Color.WHITE)
                canvas.drawTintedIndices(image("ultra_analog_index_num_dot"), Color(255, 255, 255, 128))
            } else {
                canvas.color = Color.WHITE
                for (line in decoration.all(".//Group[@name='hour-lines']/PartDraw/Line")) {
                    canvas.stroke = roundedStroke(line.need("Stroke").attr("thickness").toFloat())
                    canvas.draw(Line2D.Double(line.attr("startX").toDouble(), line.attr("startY").toDouble(), line.attr("endX").toDouble(), line.attr("endY").toDouble()))
                }
                canvas.color = Color(255, 255, 255, 128)
                for (dot in decoration.all(".//Group[@name='minute-dots']/PartDraw/Ellipse")) {
                    canvas.fill(Ellipse2D.Double(dot.attr("x").toDouble(), dot.attr("y").toDouble(), dot.attr("width").toDouble(), dot.attr("height").toDouble()))
                }
            }
        }
    } finally {
        canvas.dispose()
    }
    val preview = BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB)
    val graphics = preview.createGraphics()
    try {
        graphics.drawImage(dial.getScaledInstance(128, 128, Image.SCALE_AREA_AVERAGING), 0, 0, null)
    } finally {
        graphics.dispose()
    }
    return preview
}

private fun writeApexPatternPreviews(drawable: Path, web: BufferedImage) {
    val circles = BufferedImage(web.width, web.height, BufferedImage.TYPE_INT_ARGB)
    val canvas = circles.createGraphics()
    try {
        canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        canvas.color = Color.WHITE
        canvas.stroke = BasicStroke(1.5f)
        for (radius in apexPatternRadii) {
            canvas.draw(Ellipse2D.Double(240 - radius, 240 - radius, radius * 2, radius * 2))
        }
    } finally {
        canvas.dispose()
    }
    for ((id, mask) in listOf("1" to web, "2" to circles)) {
        val preview = BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB)
        val graphics = preview.createGraphics()
        try {
            graphics.drawImage(mask.getScaledInstance(128, 128, Image.SCALE_AREA_AVERAGING), 0, 0, null)
        } finally {
            graphics.dispose()
        }
        ImageIO.write(preview, "png", drawable.resolve("apex_option_backgroundpattern_$id.png").toFile())
    }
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
            color = Color(titleInk.red, titleInk.green, titleInk.blue, APEX_OUTLINE_ALPHA)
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
                val trackInk = if (showOutlines) titleInk else ringInk
                color = Color(trackInk.red, trackInk.green, trackInk.blue, if (showOutlines) 55 else 112)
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
    val glyphs = previewLabel(label, size)
    val width = glyphs.getGlyphPosition(glyphs.numGlyphs).x
    fill(glyphs.getOutline((x - width / 2.0).toFloat(), baseline.toFloat()))
}

internal fun roundedStroke(width: Float): BasicStroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
