package app.sugarlicious.tools.maintenance.watchface

import app.sugarlicious.model.WatchfacePreview
import org.w3c.dom.Element
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.font.FontRenderContext
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.time.LocalTime
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val PREVIEW_CATALOG_SIZE = 480
internal const val PREVIEW_OPTION_SIZE = 160
private const val CENTER = 256.0
private const val SAMPLE_STEPS = "3.457"
private const val SAMPLE_BATTERY = 30
private const val SAMPLE_STEP_FRACTION = 0.58
private const val SAMPLE_TIR = 100
private const val PREVIEW_HISTORY_MS = 90 * 60_000L
private val previewFont by lazy {
    val source = watchfaceRepositoryRoot().resolve("tools/maintenance/reference/legacy-watchfaces/sugarlicious-orbit/src/main/res/font/inter_tight.ttf")
    Font.createFont(Font.TRUETYPE_FONT, source.toFile())
}
private val previewContext = FontRenderContext(null, true, true)

// Use the same outlines and advances on every host, independent of installed fonts and text hinting.
internal fun previewLabel(label: String, size: Int) =
    previewFont.deriveFont(Font.BOLD, size.toFloat()).createGlyphVector(previewContext, label)

private val history = WatchfacePreview.state(0L).glucoseHistory.filter { it.measuredAtEpochMs >= -PREVIEW_HISTORY_MS }
internal val sampleDelta = "+${WatchfacePreview.DELTA.toInt()}"
internal val sampleAge = "${WatchfacePreview.AGE_MINUTES}m"
internal val sampleGlucose = WatchfacePreview.GLUCOSE.toInt().toString()

internal fun Graphics2D.drawPreviewHistory(
    left: Double,
    top: Double,
    width: Double,
    height: Double,
    high: Color,
    low: Color,
    points: Color,
) {
    fun y(value: Double) = top + height * (180 - value) / 110
    stroke = roundedStroke(1.7f)
    for ((value, ink) in listOf(160.0 to high, 80.0 to low)) {
        color = ink
        draw(Line2D.Double(left, y(value), left + width, y(value)))
    }
    color = points
    for (sample in history) {
        val x = left + width * (1.0 + sample.measuredAtEpochMs.toDouble() / PREVIEW_HISTORY_MS)
        val cy = y(sample.valueMgDl)
        if (sample == history.last()) {
            stroke = roundedStroke(2.2f)
            draw(Ellipse2D.Double(x - 5, cy - 5, 10.0, 10.0))
        } else {
            fill(Ellipse2D.Double(x - 3, cy - 3, 6.0, 6.0))
        }
    }
}

internal fun Graphics2D.drawPreviewTrend(x: Double, y: Double, size: Double) {
    val half = size / 2
    stroke = roundedStroke((size / 6).toFloat())
    draw(Line2D.Double(x - half, y + half, x + half, y - half))
    draw(Line2D.Double(x - half / 2, y - half, x + half, y - half))
    draw(Line2D.Double(x + half, y - half, x + half, y + half / 2))
}

internal fun writeThemedOption(template: BufferedImage, accent: Color, output: Path) {
    val themed = BufferedImage(template.width, template.height, BufferedImage.TYPE_INT_ARGB)
    for (y in 0 until template.height) {
        for (x in 0 until template.width) {
            val source = Color(template.getRGB(x, y), true)
            val intensity = source.red / 255.0
            val color =
                Color(
                    (accent.red * intensity).roundToInt(),
                    (accent.green * intensity).roundToInt(),
                    (accent.blue * intensity).roundToInt(),
                    source.alpha,
                )
            themed.setRGB(x, y, color.rgb)
        }
    }
    ImageIO.write(themed, "png", output.toFile())
}

internal fun Graphics2D.drawHandOption(face: Element, drawable: Path, style: String, size: Int, ink: Color, metallic: Boolean) {
    if (face.one("UserConfigurations/ListConfiguration[@id='handStyle']") != null) {
        val original =
            when (style) {
                OriginalUltraHands.PROGRESS.id -> "ultra_analog_editor_hand_01"
                OriginalUltraHands.ANALOG.id -> "ultra_analog_editor_hand_02"
                else -> null
            }
        if (original != null) {
            val image = ImageIO.read(drawable.resolve("$original.png").toFile())
            // Samsung's two masks contain the seconds hand on the vertical center line.
            val center = image.width / 2
            for (y in 0 until image.height) {
                if (y in center - 9..center + 9) continue
                val halfWidth = if (y < center) 4 else 1
                for (x in center - halfWidth until center + halfWidth) {
                    val alpha = image.getRGB(x, y) and 0xFF000000.toInt()
                    if (alpha != 0) image.setRGB(x, y, alpha or 0xFF1111)
                }
            }
            drawImage(image.getScaledInstance(size, size, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null)
            return
        }
        // Match the transparent margin of the Samsung editor artwork around the longest hand.
        translate(size / 2.0, size / 2.0)
        scale(size / 576.0, size / 576.0)
        translate(-CENTER, -CENTER)
        drawPreviewHands(face, drawable, style, "1", Color(0xFF1111), Color.WHITE, metallic = false, editorOption = true)
        return
    }
    translate(size * .45, size * .8)
    scale(size / 350.0, size / 350.0)
    translate(-256, -256)
    drawPreviewHands(face, drawable, style, "3", ink, ink, metallic)
}

internal fun Graphics2D.drawPreviewHands(
    face: Element,
    drawable: Path,
    style: String,
    seconds: String,
    secondsInk: Color,
    handInk: Color,
    metallic: Boolean,
    editorOption: Boolean = false,
) {
    val apex = face.one("UserConfigurations/ListConfiguration[@id='handStyle']") != null
    val time = LocalTime.parse(face.need("Metadata[@key='PREVIEW_TIME']").attr("value"))
    val minute = time.minute + time.second / 60.0
    val angles =
        if (editorOption) {
            // The three arms on Samsung's static thumbnail are each aligned to a whole dial mark.
            listOf(300.0, 48.0, 180.0)
        } else {
            listOf((time.hour % 12 + minute / 60) * 30, minute * 6, time.second * 6.0)
        }
    val showSeconds = seconds != if (apex) "2" else "3"

    fun image(name: String) = ImageIO.read(drawable.resolve("$name.png").toFile())

    if (style == "balance") {
        for ((i, part) in listOf("hr", "min", "sec").withIndex()) {
            if (i == 2 && !showSeconds) continue
            val hand = image("base_hands_$part")
            val original = transform
            rotate(Math.toRadians(angles[i]), CENTER, CENTER)
            val width = (512.0 * hand.width / hand.height).roundToInt()
            val painted = if (editorOption && i == 2) tintedPreviewImage(hand, secondsInk) else hand
            drawImage(painted, (512 - width) / 2, 0, width, 512, null)
            transform = original
        }
        return
    }
    val original = OriginalUltraHands.entries.firstOrNull { it.id == style }
    val customHub = style == "3" || original != null
    val prefix = if (apex) "hand-style" else "hands"
    val groupId =
        when {
            original != null -> "0"
            style == "15" -> "1"
            else -> style
        }
    val group = face.need("Scene//Group[@name='$prefix-$groupId']")
    val layer = group.one("Group[@name='$ORIGINAL_APEX_HOUR_MINUTE' or @name='hour-minute-color']") ?: group
    val clock = layer.need("AnalogClock[HourHand and MinuteHand] | $HAND_FILL_CONDITION/Default/AnalogClock")
    if (original != null) {
        drawOriginalHands(original, drawable, angles, metallic)
    } else {
        for ((index, tag) in listOf("HourHand", "MinuteHand").withIndex()) {
            val asset = clock.need(tag).attr("resource")
            val shadow = drawable.resolve("${asset}_shadow.png")
            if (!editorOption && shadow.toFile().exists()) drawRotatedHand(ImageIO.read(shadow.toFile()), angles[index], HAND_SHADOW_DROP)
            val hand = image(asset)
            drawRotatedHand(if (style == "0") tintedPreviewImage(hand, handInk) else hand, angles[index])
            if (style == "15") {
                val fill = image("${asset}_metallic_fill")
                drawRotatedHand(tintedPreviewImage(fill, handInk), angles[index])
            }
        }
    }
    if (customHub) drawImage(image("orbit_custom_hub_4"), 0, 0, null)
    if (showSeconds) {
        val asset = if (customHub) MINIMAL_ANALOG_SECONDS else group.need(".//SecondHand[not(contains(@resource,'_shadow'))]").attr("resource")
        drawRotatedHand(tintedPreviewImage(image(asset), secondsInk), angles[2])
        if (editorOption) {
            color = Color.WHITE
            fillOval(244, 244, 24, 24)
            color = Color(0x232323)
            fillOval(252, 252, 8, 8)
        } else if (style != "2") {
            drawSecondsPreviewCap()
        }
    } else if (!customHub) {
        color = Color.WHITE
        fillOval(244, 244, 24, 24)
        color = Color.BLACK
        fillOval(249, 249, 14, 14)
    }
}

internal fun Graphics2D.drawOuterPreview(
    face: Element,
    setting: String,
    option: String,
    ink: Color,
    textInk: Color,
    inset: Boolean = false,
    backing: Color = Color(ink.red, ink.green, ink.blue, 77),
    continuousBacking: Boolean = false,
    highlight: Color? = null,
) {
    val original = transform
    if (inset) {
        translate(CENTER, CENTER)
        scale(.91, .91)
        translate(-CENTER, -CENTER)
    }
    val apex = face.one("UserConfigurations/ListConfiguration[@id='handStyle']") != null
    val quadrant = setting.removePrefix("outer_progress_")
    if (apex) rotate(Math.toRadians(apexQuadrantRotation(quadrant).toDouble()), CENTER, CENTER)
    val delta = quadrant == "upper_left"
    val age = quadrant == "lower_right"
    val name = "outer-$quadrant" + if (delta || age) "-cgm" else ""
    val group = face.need("Scene//Group[@name='$name-indicator']")
    val bar = group.need(".//PartDraw[@name='full-progress-bar']/Arc")
    val start = bar.attr("startAngle").toDouble() + group.attr("angle", "0").toDouble()
    val end = bar.attr("endAngle").toDouble() + group.attr("angle", "0").toDouble()
    val radius = bar.attr("width").toDouble() / 2
    val diameter = bar.need("Stroke | WeightedStroke").attr("thickness").toDouble()
    val fraction =
        when {
            delta -> .5 + WatchfacePreview.DELTA / 20
            age -> WatchfacePreview.AGE_MINUTES / 5.0
            quadrant == "lower_left" -> SAMPLE_TIR / 100.0
            apex -> SAMPLE_BATTERY / 100.0
            else -> SAMPLE_STEP_FRACTION
        }
    val marker = start + (end - start) * fraction
    val track = backing

    fun arc(from: Double, to: Double, paint: Color) {
        if (to <= from) return
        val startRadians = Math.toRadians(start)
        val endRadians = Math.toRadians(end)
        this.paint =
            if (highlight != null && paint == ink) {
                GradientPaint(
                    (CENTER + radius * sin(startRadians)).toFloat(),
                    (CENTER - radius * cos(startRadians)).toFloat(),
                    ink,
                    (CENTER + radius * sin(endRadians)).toFloat(),
                    (CENTER - radius * cos(endRadians)).toFloat(),
                    highlight,
                )
            } else {
                paint
            }
        stroke = roundedStroke(diameter.toFloat())
        draw(Arc2D.Double(CENTER - radius, CENTER - radius, radius * 2, radius * 2, 90 - from, from - to, Arc2D.OPEN))
    }
    val label =
        when {
            delta -> sampleDelta
            age -> sampleAge
            quadrant == "lower_left" -> "$SAMPLE_TIR%"
            apex -> "$SAMPLE_BATTERY%"
            else -> SAMPLE_STEPS
        }
    val caption = group.need("ancestor::Complication").need(".//TextCircular")
    val startAngle = caption.attr("startAngle").toDouble()
    val endAngle = caption.attr("endAngle").toDouble()
    var iconInset = 0.0
    var textInset = 0.0
    when (option) {
        "indicator" -> {
            arc(start, end, track)
            arc(start, marker - OUTER_INDICATOR_GAP, ink)
            arc(marker + OUTER_INDICATOR_GAP, end, ink)
            val angle = Math.toRadians(marker)
            color = ink
            fill(Ellipse2D.Double(CENTER + radius * sin(angle) - diameter / 2, CENTER - radius * cos(angle) - diameter / 2, diameter, diameter))
        }
        "gap" -> {
            val offset = if (fraction == 1.0) 0.0 else OUTER_SEGMENT_GAP / 2.0
            val first = if (delta) (start + end) / 2 else start
            if (delta) arc(start, first - OUTER_SEGMENT_GAP, track)
            arc(first, marker - offset, ink)
            arc(marker + offset, end, track)
        }
        "ticks" -> {
            if (continuousBacking) arc(start, end, track)
            if (!apex && !continuousBacking) {
                val frame = face.need("Scene/PartDraw[@name='metallic-outer-progress-frames']/Arc[@startAngle='${bar.attr("startAngle")}']/Stroke")
                color = Color.BLACK
                stroke = roundedStroke(frame.attr("thickness").toFloat())
                draw(Arc2D.Double(CENTER - radius, CENTER - radius, radius * 2, radius * 2, 90 - start, start - end, Arc2D.OPEN))
            }
            val marks = face.need("Scene//Group[@name='$name-ticks']").all("PartDraw[Line and not(contains(@name,'-gradient')) and not(@name='delta-zero-highlight')]")
            val active = if (delta) deltaThresholds.indexOf(WatchfacePreview.DELTA.toInt()) else (fraction * marks.size).roundToInt() - 1
            for ((i, mark) in marks.withIndex()) {
                val line = mark.need("Line")
                val angle = Math.toRadians(group.attr("angle", "0").toDouble()) + kotlin.math.atan2(line.attr("endX").toDouble() - CENTER, CENTER - line.attr("endY").toDouble())
                val filled = i <= active && (!delta || i >= 6)
                if (!filled && continuousBacking) continue
                color =
                    if (filled) {
                        ink
                    } else if (!apex && track == Color.BLACK) {
                        Color(ink.red, ink.green, ink.blue, 102)
                    } else {
                        track
                    }
                val length =
                    when (kotlin.math.abs(i - active)) {
                        0 -> if (apex) 19.0 else ORBIT_LONG_TICK
                        1 -> if (apex) 14.0 else (ORBIT_LONG_TICK + ORBIT_SHORT_TICK) / 2
                        else -> ORBIT_SHORT_TICK
                    }
                if (!apex) {
                    val layout = orbitTracks.first { it.slot == group.need("ancestor::ComplicationSlot").attr("slotId") }
                    val iconAngle = kotlin.math.atan2(layout.iconX - CENTER, CENTER - layout.iconY)
                    val markAngle = Math.toDegrees(angle) + if (delta) 360 else 0
                    val inset = orbitTickInset(length)
                    if (kotlin.math.abs(Math.toDegrees(angle - iconAngle)) <= 6) iconInset = maxOf(iconInset, inset)
                    if (maxOf(startAngle, endAngle) - markAngle <= label.length * 5 + 2) textInset = maxOf(textInset, inset)
                }
                val outer = radius + 5
                val tick = Line2D.Double(CENTER + (outer - length) * sin(angle), CENTER - (outer - length) * cos(angle), CENTER + outer * sin(angle), CENTER - outer * cos(angle))
                if (!apex && length > ORBIT_SHORT_TICK) {
                    val paint = color
                    color = Color.BLACK
                    stroke = roundedStroke(ORBIT_TICK_OUTLINE.toFloat())
                    draw(tick)
                    color = paint
                }
                val thickness = if (continuousBacking) 6.2519f else line.need("Stroke").attr("thickness").toFloat()
                stroke = roundedStroke(thickness)
                draw(tick)
            }
        }
    }
    val fontSize = caption.need(".//Font").attr("size").toInt()
    val glyphs = previewLabel(label, fontSize)
    val width = glyphs.getGlyphPosition(glyphs.numGlyphs).x
    val textRadius = caption.attr("width").toDouble() / 2 - textInset
    val halfAngle = Math.toDegrees(width / (2 * textRadius))
    val angle =
        when {
            apex && caption.attr("align") == "START" -> startAngle + halfAngle
            apex -> endAngle + halfAngle
            age -> startAngle - halfAngle
            else -> endAngle - halfAngle
        }
    val previous = transform
    rotate(Math.toRadians(if (age || quadrant == "lower_left") angle - 180 else angle), CENTER, CENTER)
    color = textInk
    val offset = if (apex) textRadius else textRadius - fontSize / 2
    val baseline = CENTER + (if (age || quadrant == "lower_left") offset else -offset) + fontSize / 3
    fill(glyphs.getOutline((CENTER - width / 2.0).toFloat(), baseline.toFloat()))
    transform = previous
    drawOuterPreviewIcon(quadrant, apex, ink, iconInset)
    transform = original
}

private fun Graphics2D.drawOuterPreviewIcon(quadrant: String, apex: Boolean, ink: Color, inset: Double) {
    val previous = transform
    val layout =
        when (quadrant) {
            "upper_left" -> orbitTracks[0]
            "upper_right" -> orbitTracks[1]
            else -> orbitTracks[2]
        }
    val (x, y) =
        when (quadrant) {
            "upper_left" -> if (apex) 57.0 to 226.0 else layout.iconX to layout.iconY
            "upper_right" -> if (apex) 303.0 to 60.0 else layout.iconX to layout.iconY
            "lower_right" -> if (apex) 455.0 to 289.0 else layout.iconX to layout.iconY
            else -> if (apex) 216.0 to 454.0 else 211.0 to 453.0
        }
    val direction = kotlin.math.atan2(x - CENTER, CENTER - y)
    translate(x - inset * sin(direction), y + inset * cos(direction))
    color = ink
    stroke = roundedStroke(3f)
    when (quadrant) {
        "upper_left" -> drawPolygon(intArrayOf(0, -9, 9), intArrayOf(-10, 8, 8), 3)
        "upper_right" -> {
            if (apex) {
                fillRoundRect(-7, -9, 14, 19, 3, 3)
                fillRect(-3, -12, 6, 3)
            } else {
                rotate(-.6)
                fillRoundRect(-10, -5, 23, 12, 7, 7)
                fillRoundRect(-10, -10, 9, 11, 4, 4)
            }
        }
        "lower_right" -> {
            drawOval(-9, -9, 18, 18)
            drawLine(0, 0, 0, -5)
            drawLine(0, 0, 5, 0)
        }
        else -> {
            drawOval(-10, -10, 20, 20)
            drawOval(-4, -4, 8, 8)
        }
    }
    transform = previous
}
