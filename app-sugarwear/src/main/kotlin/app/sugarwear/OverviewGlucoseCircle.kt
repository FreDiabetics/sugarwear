// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from AndroidAPS BgInfoSection.kt at 916257265a (nightscout/AndroidAPS).
package app.sugarwear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.sugarlicious.model.CgmBoundaryDisplay
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.Freshness
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.Trend
import app.sugarlicious.model.WearGlucoseCardInput
import app.sugarlicious.model.wearGlucoseCardPresentation
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal const val OVERVIEW_GLUCOSE_CIRCLE_DP = 126f
internal const val GLUCOSE_WORDMARK_WIDTH_DP = 79
internal const val GLUCOSE_WORDMARK_HEIGHT_DP = 9
internal const val GLUCOSE_WORDMARK_GAP_DP = 5

internal fun centeredGlucoseCircleSideDp(screenSideDp: Float): Float = minOf(174f, screenSideDp * 0.82f)

internal const val OVERVIEW_GLUCOSE_RING_OUTSET_DP = 13f
internal const val OVERVIEW_GLUCOSE_VALUE_SP = 50f
internal const val OVERVIEW_GLUCOSE_UNIT_SP = 16f
private const val OVERVIEW_GLUCOSE_LOW_LIMIT = 41.0
private const val OVERVIEW_GLUCOSE_HIGH_LIMIT = 399.0
private const val OVERVIEW_GLUCOSE_UNIT = "mg/dL"
private val RingStrokeWidth = 8.dp
internal const val OVERVIEW_GLUCOSE_UNIT_LIFT_DP = 7f
private val UnitLineOverlap = (2f + OVERVIEW_GLUCOSE_UNIT_LIFT_DP).dp
private val TrendColor = Color(0xFF808080)
internal val OVERVIEW_GLUCOSE_UNIT_COLOR = 0xFF707070.toInt()
private val UnitColor = Color(OVERVIEW_GLUCOSE_UNIT_COLOR)
private val ValueStyle =
    TextStyle(
        fontSize = OVERVIEW_GLUCOSE_VALUE_SP.sp,
        lineHeight = 52.sp,
        fontWeight = FontWeight.Bold,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )
private val UnitStyle =
    TextStyle(
        fontSize = OVERVIEW_GLUCOSE_UNIT_SP.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.4.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )

internal data class OverviewGlucoseCircleData(
    val value: String,
    val unit: String?,
    val valueColor: Int,
    val ringColor: Int = Color.White.toArgb(),
    val fillColor: Int? = null,
    val trend: Trend?,
    val isOutdated: Boolean,
    val showRing: Boolean,
)

internal fun overviewGlucoseCircleData(
    reading: CgmReading?,
    thresholds: CgmThresholds,
    now: Long,
    lowColor: Int = CgmAppearanceRole.GLUCOSE_LOW.defaultArgb,
    highColor: Int = CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb,
    alarm: SugarWearAlarmInstance? = null,
): OverviewGlucoseCircleData {
    val valid = reading?.takeIf { it.status == CgmReadingStatus.VALID && !it.displayOnly }
    val presentation =
        wearGlucoseCardPresentation(
            WearGlucoseCardInput(
                valueMgDl = valid?.glucoseMgDl,
                displayUnit = GlucoseUnit.MG_DL,
                deltaMgDl = null,
                trend = valid?.trend ?: Trend.UNKNOWN,
                measuredAtEpochMs = valid?.timestampEpochMs,
                quality = if (valid == null) CgmQuality.INVALID else CgmQuality.VALID,
            ),
            thresholds,
            now,
        )
    val value = valid?.glucoseMgDl?.takeIf(Double::isFinite)
    val boundary =
        when {
            value == null -> null
            value < OVERVIEW_GLUCOSE_LOW_LIMIT -> CgmBoundaryDisplay.LOW
            value > OVERVIEW_GLUCOSE_HIGH_LIMIT -> CgmBoundaryDisplay.HIGH
            else -> null
        }
    val fillColor =
        when (alarm?.takeIf { it.state == SugarWearAlarmState.ACTIVE }?.type) {
            SugarWearAlarmType.HIGH, SugarWearAlarmType.RAPID_RISE -> highColor
            SugarWearAlarmType.LOW, SugarWearAlarmType.URGENT_LOW, SugarWearAlarmType.URGENT_LOW_SOON, SugarWearAlarmType.RAPID_FALL -> lowColor
            else -> null
        }
    return OverviewGlucoseCircleData(
        value = boundary?.label ?: presentation.value,
        unit = OVERVIEW_GLUCOSE_UNIT.takeIf { presentation.displayable && boundary == null },
        valueColor = Color.White.toArgb(),
        fillColor = fillColor,
        trend = presentation.trend.takeIf { boundary == null },
        isOutdated = presentation.freshness == Freshness.STALE || presentation.freshness == Freshness.SIGNAL_LOSS,
        showRing = presentation.displayable || boundary != null,
    )
}

internal fun overviewGlucoseForStatus(
    display: CgmOverviewPresentation,
    snapshot: CgmOverviewSnapshot,
    thresholds: CgmThresholds,
    now: Long,
    lowColor: Int = CgmAppearanceRole.GLUCOSE_LOW.defaultArgb,
    highColor: Int = CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb,
    alarm: SugarWearAlarmInstance? = null,
): OverviewGlucoseCircleData? {
    val placeholder =
        when (display.mode) {
            CgmOverviewMode.SIGNAL_LOSS -> "--"
            CgmOverviewMode.SENSOR_ERROR -> "?"
            else -> null
        }
    if (placeholder != null) {
        return OverviewGlucoseCircleData(
            value = placeholder,
            unit = null,
            valueColor = 0xFFCAC4D0.toInt(),
            trend = null,
            isOutdated = false,
            showRing = true,
        )
    }

    return latestOverviewGlucoseReading(snapshot, now)?.let { overviewGlucoseCircleData(it, thresholds, now, lowColor, highColor, alarm) }
}

internal fun latestOverviewGlucoseReading(snapshot: CgmOverviewSnapshot, now: Long): CgmReading? =
    listOfNotNull(snapshot.persisted.lastReading, snapshot.lastValidReading)
        .filter {
            cgmReadingBelongsToSession(snapshot.persisted, it) &&
                it.status == CgmReadingStatus.VALID &&
                !it.displayOnly &&
                it.glucoseMgDl.isFinite() &&
                it.timestampEpochMs <= now
        }.maxByOrNull { it.timestampEpochMs }

@Composable
internal fun OverviewGlucoseCircle(data: OverviewGlucoseCircleData) {
    val trend = data.trend
    val trendDescription =
        when (trend) {
            Trend.DOUBLE_DOWN -> "stark fallend"
            Trend.SINGLE_DOWN -> "fallend"
            Trend.FORTY_FIVE_DOWN -> "leicht fallend"
            Trend.FLAT -> "gleichbleibend"
            Trend.FORTY_FIVE_UP -> "leicht steigend"
            Trend.SINGLE_UP -> "steigend"
            Trend.DOUBLE_UP -> "stark steigend"
            Trend.UNKNOWN, null -> null
        }
    val spokenReading =
        listOfNotNull(data.value, trendDescription, data.unit)
            .joinToString(", ")

    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .padding(OVERVIEW_GLUCOSE_RING_OUTSET_DP.dp)
                .clearAndSetSemantics { contentDescription = spokenReading },
    ) {
        val size = maxWidth
        val scale = size / OVERVIEW_GLUCOSE_CIRCLE_DP.dp
        if (data.showRing) {
            Canvas(modifier = Modifier.size(size)) { drawOverviewGlucoseRing(data) }
        }

        LinesInsideRing(
            circleSize = size,
            ringStrokeWidth = RingStrokeWidth,
            value = {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1f)) {
                    BasicText(
                        text = data.value,
                        style =
                            ValueStyle.copy(
                                color = Color(data.valueColor),
                                fontSize = ValueStyle.fontSize * scale,
                                lineHeight = ValueStyle.lineHeight * scale,
                                textDecoration = if (data.isOutdated) TextDecoration.LineThrough else TextDecoration.None,
                            ),
                    )
                }
            },
            unit = {
                data.unit?.let {
                    BasicText(
                        text = it,
                        style = UnitStyle.copy(color = UnitColor, fontSize = UnitStyle.fontSize * scale, lineHeight = UnitStyle.lineHeight * scale),
                    )
                }
            },
        )
    }
}

internal fun DrawScope.drawOverviewGlucoseRing(data: OverviewGlucoseCircleData) {
    val strokeWidth = RingStrokeWidth.toPx()
    val diameter = size.minDimension - strokeWidth
    if (diameter <= 0f) return
    val arcSize = Size(diameter, diameter)
    val topLeft = Offset(strokeWidth / 2, strokeWidth / 2)
    val ringRadius = diameter / 2
    val ringGap = 4.dp.toPx()
    drawCircle(
        color = data.fillColor?.let { Color(it) } ?: Color.Black,
        radius = (ringRadius - strokeWidth / 2f - ringGap).coerceAtLeast(0f),
    )
    val ringStroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
    val indicator = data.trend?.toArcIndicator()
    val trendStrokeWidth = strokeWidth + 2.dp.toPx()
    val arcStart = indicator?.let { it.centerAngle - it.sweepAngle / 2 } ?: 0f
    val gapAngle =
        indicator?.let {
            val ringCap = asin((strokeWidth / 2 / ringRadius).coerceAtMost(1f))
            val trendCap = asin((trendStrokeWidth / 2 / ringRadius).coerceAtMost(1f))
            ((ringCap + trendCap + ringGap / ringRadius) * 180f / PI.toFloat())
                .coerceAtMost((360f - it.sweepAngle) / 2)
        } ?: 0f
    val trendSweep = indicator?.sweepAngle ?: 0f

    if (indicator != null) {
        // Both colored strokes end in round caps over the black separation.
        drawArc(
            color = Color.Black,
            startAngle = arcStart - gapAngle,
            sweepAngle = trendSweep + 2 * gapAngle,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
    }

    drawArc(
        color = Color(data.ringColor),
        startAngle = arcStart + trendSweep + gapAngle,
        sweepAngle = 360f - trendSweep - 2 * gapAngle,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = ringStroke,
    )

    if (indicator != null) {
        drawArc(
            color = TrendColor,
            startAngle = arcStart,
            sweepAngle = indicator.sweepAngle,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = trendStrokeWidth, cap = StrokeCap.Round),
        )

        // Triangles pointing outward, each placed on the circle at its own angle
        val ringCenterX = topLeft.x + arcSize.width / 2
        val ringCenterY = topLeft.y + arcSize.height / 2
        val triHeight = strokeWidth * 1.9f
        val triHalfBase = strokeWidth * 2.0f
        val n = indicator.triangleCount
        val baseDist = ringRadius + strokeWidth * 0.3f
        // Same expressions the JDK's Math.toDegrees / Math.toRadians use, written out
        // so they work on every platform. Note the order: toRadians divides first.
        val angularSpacing = ((triHalfBase * 1.6 / ringRadius) * 180.0 / PI).toFloat()

        for (i in 0 until n) {
            val triAngle = indicator.centerAngle + (i - (n - 1) / 2f) * angularSpacing
            val triRad = triAngle.toDouble() / 180.0 * PI
            val dirX = cos(triRad).toFloat()
            val dirY = sin(triRad).toFloat()
            val perpX = -dirY
            val perpY = dirX
            val baseX = ringCenterX + baseDist * dirX
            val baseY = ringCenterY + baseDist * dirY
            val tipX = baseX + triHeight * dirX
            val tipY = baseY + triHeight * dirY
            val tipRounding = 0.35f
            val roundedTipX = tipX - triHeight * tipRounding * dirX
            val roundedTipY = tipY - triHeight * tipRounding * dirY
            val tipHalfWidth = triHalfBase * tipRounding
            drawPath(
                path =
                    Path().apply {
                        moveTo(baseX + triHalfBase * perpX, baseY + triHalfBase * perpY)
                        lineTo(roundedTipX + tipHalfWidth * perpX, roundedTipY + tipHalfWidth * perpY)
                        cubicTo(
                            tipX,
                            tipY,
                            tipX,
                            tipY,
                            roundedTipX - tipHalfWidth * perpX,
                            roundedTipY - tipHalfWidth * perpY,
                        )
                        lineTo(baseX - triHalfBase * perpX, baseY - triHalfBase * perpY)
                        close()
                    },
                color = TrendColor,
            )
            val segmentOuterRadius = ringRadius + trendStrokeWidth / 2f
            val cutoutBase = Offset(ringCenterX + segmentOuterRadius * dirX, ringCenterY + segmentOuterRadius * dirY)
            val cutoutTipInset = strokeWidth * 0.33f
            val cutoutTip = Offset(tipX - cutoutTipInset * dirX, tipY - cutoutTipInset * dirY)
            val cutoutHalfBase = strokeWidth * 0.84f
            val baseOffset = Offset(perpX * cutoutHalfBase, perpY * cutoutHalfBase)
            val corners = listOf(cutoutBase + baseOffset, cutoutTip, cutoutBase - baseOffset)
            val cornerInset = 0.14f
            drawPath(
                path =
                    Path().apply {
                        val baseTop = corners.first()
                        val baseBottom = corners.last()
                        val tipTop = cutoutTip + (baseTop - cutoutTip) * tipRounding
                        val tipBottom = cutoutTip + (baseBottom - cutoutTip) * tipRounding
                        val start = baseTop + (baseBottom - baseTop) * cornerInset
                        moveTo(start.x, start.y)
                        val upper = baseTop + (cutoutTip - baseTop) * cornerInset
                        quadraticTo(baseTop.x, baseTop.y, upper.x, upper.y)
                        lineTo(tipTop.x, tipTop.y)
                        cubicTo(cutoutTip.x, cutoutTip.y, cutoutTip.x, cutoutTip.y, tipBottom.x, tipBottom.y)
                        val lower = baseBottom + (cutoutTip - baseBottom) * cornerInset
                        lineTo(lower.x, lower.y)
                        val end = baseBottom + (baseTop - baseBottom) * cornerInset
                        quadraticTo(baseBottom.x, baseBottom.y, end.x, end.y)
                        close()
                    },
                color = Color.Black,
            )
        }
    }
}

/** Centers the value and fits the unit line into the available chord below it. */
@Composable
private fun LinesInsideRing(
    circleSize: Dp,
    ringStrokeWidth: Dp,
    value: @Composable () -> Unit,
    unit: @Composable () -> Unit,
) {
    Layout(
        contents = listOf(value, unit),
        modifier = Modifier.size(circleSize),
    ) { (valueParts, unitParts), _ ->
        val anySize = Constraints()
        val valueLine = valueParts.first().measure(anySize)
        val unitLine = unitParts.firstOrNull()?.measure(anySize)

        val side = circleSize.roundToPx()
        val hole = (circleSize / 2 - ringStrokeWidth).toPx()
        // Let the smaller lines use some of the unused vertical space at the edges of the value's line box.
        val overlap = UnitLineOverlap.toPx()

        layout(side, side) {
            val ringCenter = side / 2f
            val valueScale = scaleToFit(valueLine.width, 0f, valueLine.height / 2f * NUMBERS_INK, hole)
            val valueBottom = ringCenter + valueLine.height * valueScale / 2
            placeScaled(valueLine, ringCenter, ringCenter, valueScale)

            unitLine?.let { line ->
                val top = valueBottom - overlap
                // Words: letters like "p" and "g" go down to the bottom of the line, also at its ends
                val scale = scaleToFit(line.width, top - ringCenter, line.height.toFloat(), hole)
                placeScaled(line, ringCenter, top + line.height * scale / 2, scale)
            }
        }
    }
}

/**
 * Numbers do not fill their line: there is nothing above the top of a digit, and only the comma goes
 * below it, in the middle. So the outer part of a line of numbers, about 15 %, stays empty and may
 * reach the ring.
 */
private const val NUMBERS_INK = 0.85f

/**
 * The biggest scale, at most 1, at which a line stays inside a hole of [hole] radius. The line is
 * [width] wide, its edge nearest to the centre is [near] from the centre, and at full size its ink
 * reaches [ink] further out. Solves (width·s/2)² + (near + ink·s)² = hole² for s.
 */
private fun scaleToFit(
    width: Int,
    near: Float,
    ink: Float,
    hole: Float,
): Float {
    if (near >= hole) return 0f
    val a = width * width / 4f + ink * ink
    val b = near * ink
    val c = near * near - hole * hole
    return ((-b + sqrt(b * b - a * c)) / a).coerceAtMost(1f)
}

/** Places [line] with its centre at [centerX], [centerY], drawn at [scale] of its size. */
private fun Placeable.PlacementScope.placeScaled(
    line: Placeable,
    centerX: Float,
    centerY: Float,
    scale: Float,
) {
    val x = (centerX - line.width / 2f).roundToInt()
    val y = (centerY - line.height / 2f).roundToInt()
    if (scale >= 1f) {
        line.place(x, y)
    } else {
        line.placeWithLayer(x, y) {
            scaleX = scale
            scaleY = scale
        }
    }
}

internal data class ArcIndicator(
    val centerAngle: Float,
    val sweepAngle: Float,
    val triangleCount: Int,
)

/**
 * Maps Trend to arc indicator with five fixed positions and one or two triangles.
 * Returns null for UNKNOWN (no arc drawn).
 *
 * Positions: Up (-90°), 45°-up (-45°), Flat (0°), 45°-down (45°), Down (90°)
 * Double trends use the same positions and show two triangles.
 */
internal fun Trend.toArcIndicator(): ArcIndicator? {
    val sweepAngle = 40f
    return when (this) {
        Trend.UNKNOWN -> null
        Trend.FLAT -> ArcIndicator(centerAngle = 0f, sweepAngle = sweepAngle, triangleCount = 1)
        Trend.FORTY_FIVE_UP -> ArcIndicator(centerAngle = -45f, sweepAngle = sweepAngle, triangleCount = 1)
        Trend.FORTY_FIVE_DOWN -> ArcIndicator(centerAngle = 45f, sweepAngle = sweepAngle, triangleCount = 1)
        Trend.SINGLE_UP -> ArcIndicator(centerAngle = -90f, sweepAngle = sweepAngle, triangleCount = 1)
        Trend.SINGLE_DOWN -> ArcIndicator(centerAngle = 90f, sweepAngle = sweepAngle, triangleCount = 1)
        Trend.DOUBLE_UP -> ArcIndicator(centerAngle = -90f, sweepAngle = sweepAngle, triangleCount = 2)
        Trend.DOUBLE_DOWN -> ArcIndicator(centerAngle = 90f, sweepAngle = sweepAngle, triangleCount = 2)
    }
}
