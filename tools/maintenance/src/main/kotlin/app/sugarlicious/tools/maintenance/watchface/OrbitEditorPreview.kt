package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

private const val ORBIT_PREVIEW_SIDE = 512
private const val ORBIT_PREVIEW_CENTER = ORBIT_PREVIEW_SIDE / 2

internal fun generateOrbitEditorPreview(face: Element, drawable: Path) {
    val configs = face.need("UserConfigurations")
    val options = configs.all("ListConfiguration")
    val defaults = options.associate { it.attr("id") to it.attr("defaultValue").removeSuffix("_tick") }
    val defaultDial = "orbit_option_orbitdisplaymode_${defaults.getValue("orbitDisplayMode")}"
    val previews = mutableMapOf("orbit_catalog_preview" to defaults)
    for (setting in options) {
        val key = setting.attr("id")
        for (option in setting.all("ListOption")) {
            val value = option.attr("id")
            if (key == "secondSweep") {
                option.set("icon" to "orbit_option_secondsweep_$value")
                continue
            }
            val resource =
                if (key in listOf("orbitDisplayMode", "progressGradient") && value == defaults.getValue(key)) {
                    defaultDial
                } else {
                    "orbit_option_${key.lowercase()}_${value.lowercase()}"
                }
            option.set("icon" to resource)
            previews.putIfAbsent(resource, defaults + (key to value))
        }
    }
    val metallicDial = ImageIO.read(drawable.resolve("$ORBIT_STOCK_GRAY.png").toFile())
    val light = ImageIO.read(drawable.resolve("$ULTRA_METALLIC_LIGHT.png").toFile())
    val indices = ImageIO.read(drawable.resolve("hour_indices.png").toFile())
    val minuteMarks = ImageIO.read(drawable.resolve("$ORBIT_MINUTE_INDICES.png").toFile())
    val date = listOf(2, 8).map { ImageIO.read(drawable.resolve("orbit_date_$it.png").toFile()) }
    val graph = ImageIO.read(drawable.resolve("orbit_graph_panel.png").toFile())
    val grid = ImageIO.read(drawable.resolve("$ORBIT_GRAPH_GRID.png").toFile())
    for (motion in listOf("", "_tick")) {
        val template = ImageIO.read(drawable.resolve("orbit_option_secondsweep_2$motion.png").toFile())
        val accent = defaultPreviewInk(configs, "normalAccent")
        writeThemedOption(template, accent, drawable.resolve("orbit_option_secondsweep_1$motion.png"))
    }
    for ((resource, values) in previews) {
        val mode = values.getValue("orbitDisplayMode")
        val metallic = mode == "normal"
        val black = mode == "black"
        val accent =
            when (mode) {
                "normal" -> defaultPreviewInk(configs, "normalAccent")
                "black" -> defaultPreviewInk(configs, "orbitBlack")
                else -> defaultPreviewInk(configs, "primary", 2)
            }
        val ink = if (mode == "custom") defaultPreviewInk(configs, "primary") else Color.WHITE
        val surface =
            when (mode) {
                "black" -> orbitBlackSurface(configs.need("ColorConfiguration[@id='orbitBlack']").attr("defaultValue"))
                "custom" -> orbitInsetShade(ink.rgb.toUInt().toString(16))
                else -> "#FF000000"
            }
        val bar = if (mode == "custom") defaultPreviewInk(configs, "secondary", 2) else accent
        val seconds = values.getValue("secondSweep")
        val secondsInk =
            when (seconds) {
                "0" -> Color.WHITE
                "2" -> Color(0xFF4040)
                else ->
                    if (black) {
                        Color(0xFF5F00)
                    } else if (metallic) {
                        accent
                    } else {
                        defaultPreviewInk(configs, "tertiary", 1)
                    }
            }
        val size = if (resource == "orbit_catalog_preview") PREVIEW_CATALOG_SIZE else PREVIEW_OPTION_SIZE
        val preview = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val graphics = preview.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            if (resource.startsWith("orbit_option_apexhands_")) {
                graphics.drawHandOption(face, drawable, values.getValue("apexHands"), size, accent, metallic)
                continue
            }
            if (resource.startsWith("orbit_option_dialink_")) {
                val number = indices.getSubimage(indices.width / 2 - 42, 26, 84, 56)
                val tint = if (values.getValue("dialInk") == "0") Color.WHITE else defaultPreviewInk(configs, "tertiary")
                graphics.drawImage(tintedPreviewImage(number, tint), 22, 42, 116, 76, null)
                continue
            }
            val scale = size.toDouble() / ORBIT_PREVIEW_SIDE
            graphics.scale(scale, scale)
            graphics.clip = Ellipse2D.Double(0.0, 0.0, 512.0, 512.0)
            graphics.color = Color.BLACK
            graphics.fillRect(0, 0, 512, 512)
            if (metallic) {
                graphics.drawImage(metallicDial, 0, 0, 512, 512, null)
                graphics.composite = AlphaComposite.SrcOver.derive(ORBIT_DIAL_LIGHT_ALPHA / 255f)
                graphics.drawImage(light, 0, 0, 512, 512, null)
                graphics.composite = AlphaComposite.SrcOver
            }
            val indexInk = if (mode != "custom" || values.getValue("dialInk") == "0") Color.WHITE else defaultPreviewInk(configs, "tertiary")
            val inset = Color(surface.takeLast(6).toInt(16))
            val progress = values.getValue("progressGradient")
            val gradient = progress == "TRUE" || progress == "indicatorGradient"
            graphics.drawOrbitDialSample(indices, minuteMarks, date, graph, grid, indexInk, ink, accent, inset, metallic, progress.startsWith("indicator"), gradient)
            for ((key, option) in values) {
                if (key.startsWith("outer_progress_")) {
                    val track =
                        when (mode) {
                            "normal" -> Color.BLACK
                            "black" -> Color(0x4C2A4A)
                            else -> defaultPreviewInk(configs, "secondary", 1).let { Color(it.red, it.green, it.blue, 80) }
                        }
                    val focused = resource == "orbit_option_${key}_$option"
                    if (resource.startsWith("orbit_option_outer_progress_") && !focused) graphics.composite = AlphaComposite.SrcOver.derive(0.35f)
                    graphics.drawOuterPreview(face, key, option, bar, if (black) bar else ink, backing = track, continuousBacking = mode == "custom")
                    graphics.composite = AlphaComposite.SrcOver
                }
            }
            graphics.drawPreviewHands(face, drawable, values.getValue("apexHands"), seconds, secondsInk, accent, metallic)
        } finally {
            graphics.dispose()
            ImageIO.write(preview, "png", drawable.resolve("$resource.png").toFile())
        }
    }
}

private fun Graphics2D.drawOrbitDialSample(
    indices: BufferedImage,
    minuteMarks: BufferedImage,
    date: List<BufferedImage>,
    graph: BufferedImage,
    grid: BufferedImage,
    indexInk: Color,
    ink: Color,
    accent: Color,
    inset: Color,
    metallic: Boolean,
    indicator: Boolean,
    gradient: Boolean,
) {
    val center = ORBIT_PREVIEW_CENTER
    drawImage(tintedPreviewImage(minuteMarks, indexInk), 0, 0, 512, 512, null)
    drawImage(tintedPreviewImage(indices, indexInk), 0, 0, 512, 512, null)
    color = Color.BLACK
    fill(RoundRectangle2D.Double(431.0, 234.0, 50.0, 44.0, 10.0, 10.0))
    for ((index, digit) in date.withIndex()) {
        drawImage(tintedPreviewImage(digit, ink), 433 + 21 * index, 239, 25, 34, null)
    }
    drawImage(tintedPreviewImage(graph, inset), 95, 93, 322, 161, null)
    val previousComposite = composite
    composite = AlphaComposite.SrcOver.derive(ORBIT_GRAPH_GRID_ALPHA / 255f)
    drawImage(grid, 95, 93, 322, 161, null)
    composite = previousComposite

    color = inset
    fill(Arc2D.Double(189.0, 187.0, 134.0, 134.0, 0.0, -180.0, Arc2D.CHORD))
    val graphClip = clip
    clip(Arc2D.Double(95.0, 93.0, 322.0, 322.0, 0.0, 180.0, Arc2D.CHORD))
    color = Color((if (metallic) ORBIT_TARGET_NORMAL else ORBIT_TARGET_CUSTOM).drop(3).toInt(16))
    fill(
        java.awt.geom.Rectangle2D
            .Double(135.0, 138.0, 242.0, 87.0),
    )
    clip = graphClip
    drawPreviewHistory(135.0, 138.0, 242.0, 87.0, accent, accent, if (metallic) Color.WHITE else ink)
    color = Color(0x202020)
    stroke = roundedStroke(14.82f)
    draw(Arc2D.Double(200.25, 200.25, 111.5, 111.5, -4.0, -172.0, Arc2D.OPEN))
    color = accent
    stroke = roundedStroke(6.82f)
    draw(Arc2D.Double(200.25, 200.25, 111.5, 111.5, -4.0, -87.0, Arc2D.OPEN))

    color = Color.BLACK
    fill(Ellipse2D.Double(66.0, 286.0, 160.0, 160.0))
    val proportion = (sampleGlucose.toDouble() - 40) / 360
    val position = 280 * proportion
    val gap = orbitIndicatorGap(65.6, 13.87)
    stroke = roundedStroke(13.87f)
    color = if (indicator) accent else Color(0x292929)
    draw(Arc2D.Double(80.4, 300.4, 131.2, 131.2, -130.0 - position - gap, position + gap - 280, Arc2D.OPEN))
    color = accent
    if (gradient) paint = java.awt.GradientPaint(80f, 366f, Color.WHITE, 210f, 366f, accent)
    draw(Arc2D.Double(80.4, 300.4, 131.2, 131.2, -130.0, -position + if (indicator) gap else 0.0, Arc2D.OPEN))
    color = accent
    if (indicator) {
        val angle = Math.toRadians(220 + position)
        fill(Ellipse2D.Double(146 + 65.6 * kotlin.math.sin(angle) - 6.935, 366 - 65.6 * kotlin.math.cos(angle) - 6.935, 13.87, 13.87))
    }
    color = ink
    drawCenteredSample(sampleGlucose, 146.0, 382.0, 49)
    color = accent
    drawPreviewTrend(146.0, 420.0, 31.0)

    color = inset
    val previousClip = clip
    clipRect(ORBIT_CURVE_LEFT, ORBIT_CURVE_TOP, 512 - ORBIT_CURVE_LEFT, 512 - ORBIT_CURVE_TOP)
    stroke = BasicStroke(ORBIT_CURVE_WIDTH.toFloat(), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
    for (diameter in listOf(192.0, ORBIT_OUTER_CURVE)) {
        val start = center - diameter / 2
        draw(Arc2D.Double(start, start, diameter, diameter, 0.0, -90.0, Arc2D.OPEN))
    }
    clip = previousClip
    color = ink
    val original = transform
    rotate(Math.toRadians(-45.0), 256.0, 256.0)
    drawCenteredSample("$sampleDelta $sampleAge", 256.0, 360.0, 24)
    drawCenteredSample("11:00", 256.0, 407.0, 25)
    transform = original
}
