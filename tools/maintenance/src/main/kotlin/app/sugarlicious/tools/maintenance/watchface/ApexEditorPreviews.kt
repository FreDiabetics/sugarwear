package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.cos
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
    val images = mutableMapOf<String, BufferedImage>()
    val written = mutableSetOf<String>()

    fun image(name: String): BufferedImage = images.getOrPut(name) { ImageIO.read(drawable.resolve("$name.png").toFile()) }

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
                    APEX_HOUR_STYLE -> id == defaultHands
                    "outerIndexRing" -> id == "off"
                    "secondStyle" -> id == "2"
                    else -> false
                }
            val resource = if (isDefaultDial) shared else individual
            option.set("icon" to resource)
            if (!written.add(resource)) continue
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
                if (setting == APEX_COLOR_STYLE && id == "metallic") {
                    canvas.paint =
                        LinearGradientPaint(
                            35f,
                            35f,
                            475f,
                            475f,
                            floatArrayOf(0f, .32f, .55f, .76f, 1f),
                            arrayOf(Color(0x42123D), Color(0x914587), Color(0x56214F), Color(0x73326B), Color(0x42123D)),
                        )
                    canvas.fill(dial)
                }
                if (setting == "backgroundPattern" && id != "0") {
                    val pattern = if (id == "1") "background-web" else "background-target"
                    canvas.drawBackgroundSample(face.need("Scene//Group[@name='$pattern']/PartDraw"))
                }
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
                if (setting == APEX_COLOR_STYLE) canvas.drawColorStyleSample(id)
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
    drawImage(tinted, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
}

private fun Graphics2D.drawRotatedHand(image: BufferedImage, angle: Double) {
    val original = transform
    rotate(Math.toRadians(angle), DIAL_CENTER, DIAL_CENTER)
    drawImage(image, 0, 0, DIAL_SIZE, DIAL_SIZE, null)
    transform = original
}

private fun Graphics2D.drawColorStyleSample(id: String) {
    val normal = listOf(Color(0xFEBA18), Color(0x14DC6F), Color(0x42B9E1), Color(0xFF4137))
    stroke = roundedStroke(12f)
    for ((index, angle) in progressAngles.values.withIndex()) {
        color =
            when (id) {
                "custom" -> normal[index]
                "metallic" -> Color(0xC278BA)
                else -> previewAccent
            }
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
