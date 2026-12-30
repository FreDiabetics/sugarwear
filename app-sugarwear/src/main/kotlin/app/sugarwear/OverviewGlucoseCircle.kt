// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from AndroidAPS BgInfoSection.kt at 916257265a (nightscout/AndroidAPS).
package app.sugarwear

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import app.sugarlicious.model.CgmBoundaryDisplay
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmRangeClass
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.Freshness
import app.sugarlicious.model.GlucoseTrendSizing
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.Trend
import app.sugarlicious.model.WearGlucoseCardInput
import app.sugarlicious.model.wearGlucoseCardPresentation
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.uishared.graphTextContrast
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

private const val OVERVIEW_GLUCOSE_CIRCLE_DP = 126f
internal const val GLUCOSE_WORDMARK_WIDTH_DP = 79
internal const val GLUCOSE_WORDMARK_HEIGHT_DP = 9
internal const val GLUCOSE_WORDMARK_GAP_DP = 0
internal const val GLUCOSE_WORDMARK_TINT = 0x66FFFFFF

internal fun centeredGlucoseCircleSideDp(screenSideDp: Float): Float = minOf(174f, screenSideDp * 0.82f)

private const val OVERVIEW_GLUCOSE_RING_OUTSET_DP = 13f
private const val OVERVIEW_GLUCOSE_LABEL_DP = 45f
private const val OVERVIEW_GLUCOSE_NUMERIC_DP = 50f
private const val OVERVIEW_GLUCOSE_NUMERIC_WEIGHT = 700
private const val OVERVIEW_GLUCOSE_UNIT_DP = 14f
private const val OVERVIEW_GLUCOSE_UNIT_GAP_DP = 7f
private const val OVERVIEW_GLUCOSE_FRACTION_SCALE = 0.65f
internal const val OVERVIEW_GLUCOSE_MAX_TEXT_SCALE_PERCENT = 115
private const val OVERVIEW_GLUCOSE_LOW_LIMIT = 41.0
private const val OVERVIEW_GLUCOSE_HIGH_LIMIT = 399.0
private val BackgroundRingStrokeWidth = 6.dp
private val TrendTipScale = 8.dp
private val InnerRingGap = 5.dp
private val TextInset = 7.dp
private val TextRingInset = 15.dp
private val ValueInset = 3.dp
internal val OVERVIEW_GLUCOSE_UNIT_COLOR = 0xFF777777.toInt()
private val LightOverviewGray = 0xFFA8A8A8.toInt()
private val DarkOverviewGray = 0xFF2D2D2D.toInt()
private const val OVERVIEW_GLUCOSE_UNIT_MIN_CONTRAST = 4.5

internal fun overviewGlucoseInkColor(fillColor: Int?): Int {
    val black = android.graphics.Color.BLACK
    val background = ColorUtils.compositeColors(fillColor ?: black, black)
    val contrastColor = graphTextContrast(background)
    val gray = if (contrastColor == black) DarkOverviewGray else LightOverviewGray
    return when {
        ColorUtils.calculateContrast(OVERVIEW_GLUCOSE_UNIT_COLOR, background) >= OVERVIEW_GLUCOSE_UNIT_MIN_CONTRAST -> OVERVIEW_GLUCOSE_UNIT_COLOR
        ColorUtils.calculateContrast(gray, background) >= OVERVIEW_GLUCOSE_UNIT_MIN_CONTRAST -> gray
        else -> contrastColor
    }
}

internal data class OverviewGlucoseCircleData(
    val value: String,
    val unit: String?,
    val valueColor: Int,
    val ringColor: Int = Color.White.toArgb(),
    val fillColor: Int? = null,
    val trend: Trend?,
    val isOutdated: Boolean,
    val showRing: Boolean,
    val valueScalePercent: Int = GlucoseTrendSizing.DEFAULT_SCALE_PERCENT,
    val proportionalRing: Boolean = false,
    val trendColor: Int = Color.White.toArgb(),
    val backgroundColor: Int = Color.Black.toArgb(),
    val ringStrokeWidth: Dp = BackgroundRingStrokeWidth,
    val range: CircleControl? = null,
    val style: GlucoseCircleStyle = GlucoseCircleStyle(),
)

internal fun OverviewGlucoseCircleData.withCircleStyle(style: GlucoseCircleStyle): OverviewGlucoseCircleData {
    val fill = style.fill(range, fillColor)
    val autoInk = if (fill == fillColor || fill == null) valueColor else graphTextContrast(ColorUtils.compositeColors(fill, android.graphics.Color.BLACK))
    return copy(
        style = style,
        fillColor = fill,
        valueColor = style.color(CircleControl.VALUE_COLOR, autoInk),
        ringColor = style.color(CircleControl.RING_COLOR, ringColor),
        trendColor = style.color(CircleControl.SEGMENT_COLOR, trendColor),
        ringStrokeWidth = style.values[CircleControl.RING_WIDTH]?.dp ?: ringStrokeWidth,
    )
}

internal fun OverviewGlucoseCircleData.withAppChrome(palette: CgmAppearancePalette): OverviewGlucoseCircleData {
    val lightMode = palette.mode == app.sugarlicious.model.AppearanceMode.LIGHT
    val ring = if (lightMode) CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb else palette.argb(CgmAppearanceRole.MENU_SURFACE)
    return copy(
        ringColor = ring,
        trendColor = if (lightMode) palette.argb(CgmAppearanceRole.GLUCOSE_TREND) else trendColor,
        backgroundColor = if (lightMode) palette.argb(CgmAppearanceRole.MENU_BACKGROUND) else backgroundColor,
    )
}

private fun overviewGlucoseBoundary(value: Double?): CgmBoundaryDisplay? =
    when {
        value == null -> null
        value < OVERVIEW_GLUCOSE_LOW_LIMIT -> CgmBoundaryDisplay.LOW
        value > OVERVIEW_GLUCOSE_HIGH_LIMIT -> CgmBoundaryDisplay.HIGH
        else -> null
    }

internal fun alarmGlucoseCircleData(
    alarm: SugarWearAlarmInstance,
    unit: GlucoseUnit,
    fill: Int,
    ink: Int,
): OverviewGlucoseCircleData {
    val value = alarm.triggerGlucoseMgDl?.takeIf(Double::isFinite)
    val boundary = overviewGlucoseBoundary(value)
    return OverviewGlucoseCircleData(
        value = boundary?.label ?: value?.let { cgmGlucoseNumber(it, unit) } ?: "--",
        unit = unit.label.takeIf { value != null && boundary == null },
        valueColor = ink,
        fillColor = fill,
        range = if (cgmAlarmColorRole(alarm.type, null) == CgmAppearanceRole.GLUCOSE_HIGH) CircleControl.HIGH else CircleControl.LOW,
        trend = alarm.triggerTrend?.let { name -> Trend.entries.firstOrNull { it.name == name } }.takeIf { boundary == null && value != null },
        isOutdated = false,
        showRing = true,
        proportionalRing = true,
    )
}

private fun overviewGlucoseRangeAlarm(value: Double?, settings: SugarWearAlarmSettings?): SugarWearAlarmType? {
    if (value == null || !value.isFinite()) return null
    val low = settings?.ruleFor(SugarWearAlarmType.LOW)
    val high = settings?.ruleFor(SugarWearAlarmType.HIGH)
    return when {
        low?.enabled == true && value <= low.thresholdMgDl -> SugarWearAlarmType.LOW
        high?.enabled == true && value >= high.thresholdMgDl -> SugarWearAlarmType.HIGH
        else -> null
    }
}

internal fun overviewGlucoseCircleData(
    reading: CgmReading?,
    thresholds: CgmThresholds,
    now: Long,
    lowColor: Int = CgmAppearanceRole.GLUCOSE_LOW.defaultArgb,
    highColor: Int = CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb,
    alarm: SugarWearAlarmInstance? = null,
    displayUnit: GlucoseUnit = GlucoseUnit.MG_DL,
    targetColor: Int = CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb,
    alarmSettings: SugarWearAlarmSettings? = null,
): OverviewGlucoseCircleData {
    val valid = reading?.takeIf { it.status == CgmReadingStatus.VALID && !it.displayOnly }
    val presentation =
        wearGlucoseCardPresentation(
            WearGlucoseCardInput(
                valueMgDl = valid?.glucoseMgDl,
                displayUnit = displayUnit,
                deltaMgDl = null,
                trend = valid?.trend ?: Trend.UNKNOWN,
                measuredAtEpochMs = valid?.timestampEpochMs,
                quality = if (valid == null) CgmQuality.INVALID else CgmQuality.VALID,
            ),
            thresholds,
            now,
        )
    val value = valid?.glucoseMgDl?.takeIf(Double::isFinite)
    val boundary = overviewGlucoseBoundary(value)
    val activeAlarm =
        alarm?.type?.takeIf {
            alarm.state == SugarWearAlarmState.ACTIVE &&
                alarmSettings?.ruleFor(it)?.enabled != false &&
                // The overview can see a newly stored reading before its alarm evaluation completes.
                alarm.measuredAtEpochMs?.let { it == valid?.timestampEpochMs } != false
        }
    val rangeAlarm = overviewGlucoseRangeAlarm(value, alarmSettings)
    val colorAlarm = activeAlarm ?: rangeAlarm
    val isHighAlarm = colorAlarm == SugarWearAlarmType.HIGH || colorAlarm == SugarWearAlarmType.RAPID_RISE
    val fillColor =
        when (colorAlarm) {
            SugarWearAlarmType.HIGH, SugarWearAlarmType.RAPID_RISE -> highColor
            SugarWearAlarmType.LOW, SugarWearAlarmType.URGENT_LOW, SugarWearAlarmType.URGENT_LOW_SOON, SugarWearAlarmType.RAPID_FALL -> lowColor
            else -> targetColor
        }
    return OverviewGlucoseCircleData(
        value = boundary?.label ?: presentation.value.replace('.', ','),
        unit = displayUnit.label.takeIf { presentation.displayable && boundary == null },
        valueColor =
            when {
                isHighAlarm -> Color.Black.toArgb()
                colorAlarm == null && Color(targetColor).luminance() > 0.179f -> Color.Black.toArgb()
                else -> Color.White.toArgb()
            },
        fillColor = fillColor,
        range =
            when {
                value == null -> null
                isHighAlarm -> CircleControl.HIGH
                colorAlarm != null -> CircleControl.LOW
                else -> CircleControl.TARGET
            },
        ringColor = CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb,
        trend = presentation.trend.takeIf { boundary == null },
        isOutdated = presentation.freshness == Freshness.STALE || presentation.freshness == Freshness.SIGNAL_LOSS,
        showRing = presentation.displayable || boundary != null,
    )
}

internal fun CgmThresholds.glucoseAlertColorRole(valueMgDl: Double): CgmAppearanceRole? =
    when (classify(valueMgDl)) {
        CgmRangeClass.VERY_LOW, CgmRangeClass.LOW -> CgmAppearanceRole.GLUCOSE_LOW
        CgmRangeClass.VERY_HIGH, CgmRangeClass.HIGH -> CgmAppearanceRole.GLUCOSE_HIGH
        CgmRangeClass.IN_RANGE, null -> null
    }

internal fun overviewGlucoseForStatus(
    display: CgmOverviewPresentation,
    snapshot: CgmOverviewSnapshot,
    thresholds: CgmThresholds,
    now: Long,
    palette: CgmAppearancePalette,
    displayUnit: GlucoseUnit = GlucoseUnit.MG_DL,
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
        ).withAppChrome(palette)
    }

    val reading = latestOverviewGlucoseReading(snapshot, now) ?: return null
    val profile = snapshot.alarmSettings?.let { it.forProfile(it.activeProfile(now).profile) }
    val limits = profile?.let(::cgmGraphAlarmGuides) ?: thresholds
    val role = limits.glucoseAlertColorRole(reading.glucoseMgDl)
    val gray = CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb
    val fill = role?.let(palette::argb) ?: gray
    return overviewGlucoseCircleData(reading, thresholds, now, displayUnit = displayUnit, targetColor = fill)
        .withAppChrome(palette)
        .copy(
            range =
                when (role) {
                    CgmAppearanceRole.GLUCOSE_HIGH -> CircleControl.HIGH
                    CgmAppearanceRole.GLUCOSE_LOW -> CircleControl.LOW
                    else -> CircleControl.TARGET
                },
            valueColor = if (role == CgmAppearanceRole.GLUCOSE_HIGH) Color.Black.toArgb() else Color.White.toArgb(),
        )
}

internal fun latestOverviewGlucoseReading(snapshot: CgmOverviewSnapshot, now: Long): CgmReading? =
    latestOverviewGlucoseReading(snapshot.persisted, snapshot.lastValidReading, now)

internal suspend fun CgmReadingDatabase.latestOverviewReading(
    persisted: app.sugarlicious.sensor.protocol.CgmPersistedState,
    now: Long,
): CgmReading? {
    val sensor = persisted.sensor ?: return null
    return getLatestValidBefore(sensor.sensorId, sensor.sessionId ?: persisted.lastReading?.sessionId ?: sensor.sensorId, now + 1L)
}

internal fun latestOverviewGlucoseReading(
    persisted: app.sugarlicious.sensor.protocol.CgmPersistedState,
    lastValidReading: CgmReading?,
    now: Long,
): CgmReading? =
    listOfNotNull(persisted.lastReading, lastValidReading)
        .filter {
            cgmReadingBelongsToSession(persisted, it) &&
                it.status == CgmReadingStatus.VALID &&
                !it.displayOnly &&
                it.glucoseMgDl.isFinite() &&
                it.timestampEpochMs <= now
        }.maxByOrNull { it.timestampEpochMs }

internal fun OverviewGlucoseCircleData.spokenReading(): String {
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
    return listOfNotNull(value, trendDescription, unit).joinToString(", ")
}

@Composable
internal fun OverviewGlucoseCircle(data: OverviewGlucoseCircleData) {
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = Modifier.clearAndSetSemantics { contentDescription = data.spokenReading() },
    ) {
        Canvas(modifier = Modifier.size(minOf(maxWidth, maxHeight))) { drawOverviewGlucoseCircle(data) }
    }
}

internal fun DrawScope.drawOverviewGlucoseCircle(data: OverviewGlucoseCircleData) {
    val outset = OVERVIEW_GLUCOSE_RING_OUTSET_DP.dp.toPx()
    val referenceSize = OVERVIEW_GLUCOSE_CIRCLE_DP.dp.toPx() + 2 * outset
    val ringScale = if (data.proportionalRing) size.minDimension / referenceSize else 1f
    inset(outset * ringScale) {
        val style = data.style
        val inkColor = style.color(CircleControl.UNIT_COLOR, overviewGlucoseInkColor(data.fillColor))
        if (data.showRing) drawOverviewGlucoseRing(data, ringScale)
        val circleScale = size.minDimension / OVERVIEW_GLUCOSE_CIRCLE_DP.dp.toPx()
        val textRadius = (size.minDimension / 2f - (TextRingInset + InnerRingGap).toPx() * ringScale).coerceAtLeast(0f)
        val valueOffset = Offset(style[CircleControl.VALUE_X].dp.toPx(), style[CircleControl.VALUE_Y].dp.toPx()) * circleScale
        val unitOffset = Offset(style[CircleControl.UNIT_X].dp.toPx(), style[CircleControl.UNIT_Y].dp.toPx()) * circleScale
        if (textRadius <= 0f) return@inset

        val valueTypeface =
            if (data.unit != null) {
                Typeface.create(Typeface.SANS_SERIF, OVERVIEW_GLUCOSE_NUMERIC_WEIGHT, false)
            } else {
                Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
        val unitTypeface = Typeface.create("sans-serif", Typeface.NORMAL)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                typeface = valueTypeface
                textAlign = Paint.Align.LEFT
                color = data.valueColor
                isStrikeThruText = data.isOutdated
            }
        val valueInk = Rect()
        val unitInk = Rect()
        val runInk = Rect()
        var digitHeight = 0
        var digitWidth = 0f
        var unitFitHeight = 0
        val valueScale = GlucoseTrendSizing.scaleFactor(data.valueScalePercent.coerceAtMost(OVERVIEW_GLUCOSE_MAX_TEXT_SCALE_PERCENT))
        val baseValueSize = if (data.unit != null) OVERVIEW_GLUCOSE_NUMERIC_DP else OVERVIEW_GLUCOSE_LABEL_DP
        val valueSize = baseValueSize.dp.toPx() * circleScale * valueScale
        val baseUnitSize = OVERVIEW_GLUCOSE_UNIT_DP.dp.toPx() * circleScale
        val unitSize = baseUnitSize * style[CircleControl.UNIT_SIZE] / 100f
        val unitGap = if (data.unit == null) 0f else OVERVIEW_GLUCOSE_UNIT_GAP_DP.dp.toPx() * circleScale
        val separator = data.value.indexOf(',')
        val valueRuns =
            if (separator in 1 until data.value.lastIndex) {
                listOf(
                    data.value.substring(0, separator) to 1f,
                    "," to OVERVIEW_GLUCOSE_FRACTION_SCALE,
                    data.value.substring(separator + 1) to OVERVIEW_GLUCOSE_FRACTION_SCALE,
                )
            } else {
                listOf(data.value to 1f)
            }

        fun measureValue(fit: Float): Float {
            valueInk.setEmpty()
            paint.typeface = valueTypeface
            var width = 0f
            for ((text, scale) in valueRuns) {
                paint.textSize = valueSize * fit * scale
                if (text != ",") {
                    paint.getTextBounds(text, 0, text.length, runInk)
                    valueInk.union(runInk)
                }
                width += paint.measureText(text)
            }
            digitHeight = valueInk.height()
            digitWidth = width
            if (data.unit != null) {
                // Size the numeric block for up to three digits in either unit.
                val digits = "0123456789"
                paint.textSize = valueSize * fit
                paint.getTextBounds(digits, 0, digits.length, runInk)
                digitHeight = runInk.height()
                digitWidth = maxOf(width, paint.measureText("000"))
            }
            return width
        }

        fun measureUnit(textSize: Float): Float {
            val unit = data.unit ?: return 0f
            paint.typeface = unitTypeface
            paint.textSize = textSize
            paint.getTextBounds(unit, 0, unit.length, unitInk)
            // Fit to the larger unit so switching units cannot resize the glucose value.
            val reference = GlucoseUnit.MMOL_L.label
            paint.getTextBounds(reference, 0, reference.length, runInk)
            val mmolHeight = runInk.height()
            val mgDl = GlucoseUnit.MG_DL.label
            paint.getTextBounds(mgDl, 0, mgDl.length, runInk)
            unitFitHeight = maxOf(mmolHeight, runInk.height())
            return maxOf(paint.measureText(mgDl), paint.measureText(reference))
        }

        var width = measureValue(1f)
        val unitWidth = measureUnit(baseUnitSize)
        val isBoundary = data.value == CgmBoundaryDisplay.HIGH.label || data.value == CgmBoundaryDisplay.LOW.label
        val fit =
            if (isBoundary) {
                // Use the wider label to set a shared type size for HOCH and TIEF.
                val label = CgmBoundaryDisplay.HIGH.label
                paint.textSize = valueSize
                paint.getTextBounds(label, 0, label.length, runInk)
                val radius = hypot(paint.measureText(label), runInk.height().toFloat()) / 2f
                (textRadius / radius).coerceAtMost(1f)
            } else {
                val availableRadius = textRadius + (TextInset - ValueInset).toPx()
                val digitRadius = hypot(digitWidth, digitHeight.toFloat()) / 2f
                val digitFit = (availableRadius / digitRadius).coerceAtMost(1f)
                if (data.unit == null) {
                    digitFit
                } else {
                    // The unit sits below the centered number, so each line has its own bounds.
                    val unitRadius = hypot(unitWidth / 2f, digitHeight / 2f + unitFitHeight)
                    minOf(digitFit, (availableRadius - unitGap).coerceAtLeast(0f) / unitRadius)
                }
            }
        if (fit < 1f) width = measureValue(fit)
        measureUnit(unitSize * fit)
        val digitBottom = center.y + valueInk.height() / 2f

        drawIntoCanvas { canvas ->
            var x = center.x - width / 2f + valueOffset.x
            val baseline = digitBottom - valueInk.bottom + valueOffset.y
            paint.typeface = valueTypeface
            for ((text, scale) in valueRuns) {
                paint.textSize = valueSize * fit * scale
                canvas.nativeCanvas.drawText(text, x, baseline, paint)
                x += paint.measureText(text)
            }
            data.unit?.let { unit ->
                val unitTop = digitBottom + unitGap
                paint.color = inkColor
                paint.textAlign = Paint.Align.CENTER
                paint.isStrikeThruText = false
                paint.typeface = unitTypeface
                paint.textSize = unitSize * fit
                canvas.nativeCanvas.drawText(unit, center.x + unitOffset.x, unitTop - unitInk.top + unitOffset.y, paint)
            }
        }
    }
}

internal fun DrawScope.drawOverviewGlucoseRing(data: OverviewGlucoseCircleData, ringScale: Float = 1f) {
    val style = data.style
    val strokeWidth = style[CircleControl.SEGMENT_WIDTH].dp.toPx() * ringScale
    val ringWidth = data.ringStrokeWidth.toPx() * ringScale
    val diameter = size.minDimension * style[CircleControl.RING_SIZE] / 100f - maxOf(strokeWidth, ringWidth)
    if (diameter <= 0f) return
    val arcSize = Size(diameter, diameter)
    val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
    val ringRadius = diameter / 2
    val ringGap = style[CircleControl.SEGMENT_GAP].dp.toPx() * ringScale
    drawCircle(
        color = Color(data.fillColor ?: data.backgroundColor),
        radius =
            (ringRadius - maxOf(strokeWidth, ringWidth) / 2f - InnerRingGap.toPx() * ringScale)
                .coerceAtLeast(0f) * style[CircleControl.FILL_SIZE] / 100f,
    )
    val ringStroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
    val indicator =
        data.trend?.toArcIndicator()?.let {
            it.copy(
                centerAngle = it.centerAngle + style[CircleControl.SEGMENT_ROTATION],
                sweepAngle = style[CircleControl.SEGMENT_LENGTH].toFloat(),
            )
        }
    val arcStart = indicator?.let { it.centerAngle - it.sweepAngle / 2 } ?: 0f
    val gapAngle =
        indicator?.let {
            val ringCap = asin((ringWidth / 2 / ringRadius).coerceAtMost(1f))
            val segmentCap = asin((strokeWidth / 2 / ringRadius).coerceAtMost(1f))
            ((ringCap + segmentCap + ringGap / ringRadius) * 180f / PI.toFloat())
                .coerceAtMost((360f - it.sweepAngle) / 2)
        } ?: 0f
    val trendSweep = indicator?.sweepAngle ?: 0f

    drawArc(
        color = Color(data.ringColor),
        startAngle = arcStart + trendSweep + gapAngle,
        sweepAngle = 360f - trendSweep - 2 * gapAngle,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = ringWidth, cap = StrokeCap.Round),
    )

    if (indicator != null) {
        drawArc(
            color = Color(data.trendColor),
            startAngle = arcStart,
            sweepAngle = indicator.sweepAngle,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = ringStroke,
        )

        // Triangles pointing outward, each placed on the circle at its own angle
        val ringCenterX = topLeft.x + arcSize.width / 2
        val ringCenterY = topLeft.y + arcSize.height / 2
        val tipScale = TrendTipScale.toPx() * ringScale
        val triHalfBase = tipScale * 2.0f * style[CircleControl.ARROW_WIDTH] / 100f
        val n = indicator.triangleCount
        val baseDist = ringRadius + tipScale * 0.3f + style[CircleControl.ARROW_POSITION].dp.toPx() * ringScale
        val canvasRadius = size.minDimension / 2f + OVERVIEW_GLUCOSE_RING_OUTSET_DP.dp.toPx() * ringScale
        val triHeight = minOf(tipScale * 1.9f * style[CircleControl.ARROW_HEIGHT] / 100f, canvasRadius - baseDist)
        val segmentOuterRadius = ringRadius + strokeWidth / 2f
        // Offset both flanks by the same perpendicular distance, then intersect them at the base.
        val cutoutBorder = tipScale * 0.30f
        val flankLength = sqrt(triHeight * triHeight + triHalfBase * triHalfBase)
        val cutoutTipInset = cutoutBorder * flankLength / triHalfBase
        val cutoutRadius = segmentOuterRadius + style[CircleControl.TRIANGLE_POSITION].dp.toPx() * ringScale
        val cutoutHeight =
            (baseDist + triHeight - cutoutTipInset - segmentOuterRadius)
                .coerceAtLeast(0f) * style[CircleControl.TRIANGLE_SIZE] / 100f
        val cutoutHalfBase = cutoutHeight * triHalfBase / triHeight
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
            val tipRounding = style[CircleControl.ARROW_ROUNDING] / 100f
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
                color = Color(style.color(CircleControl.ARROW_COLOR, data.trendColor)),
            )
            if (cutoutHeight <= 0f) continue
            val cutoutBase = Offset(ringCenterX + cutoutRadius * dirX, ringCenterY + cutoutRadius * dirY)
            val cutoutTip = cutoutBase + Offset(cutoutHeight * dirX, cutoutHeight * dirY)
            val baseOffset = Offset(perpX * cutoutHalfBase, perpY * cutoutHalfBase)
            val baseTop = cutoutBase + baseOffset
            val baseBottom = cutoutBase - baseOffset
            val cornerInset = 0.14f
            drawPath(
                path =
                    Path().apply {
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
                color = Color(style.color(CircleControl.TRIANGLE_COLOR, data.backgroundColor)),
            )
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
