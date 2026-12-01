package app.sugarwear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import app.sugarlicious.complications.DirectToWatchPreferences
import app.sugarlicious.model.CgmGraphPolicy
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmRangeClass
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.model.RangeExcursion
import app.sugarlicious.model.TherapyDisplayFormatter
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.uishared.WearCgmGraphScale
import kotlin.math.max

internal fun currentCgmSessionReadings(
    readings: List<CgmReading>,
    sensor: CgmSensor?,
): List<CgmReading> =
    if (sensor == null) {
        emptyList()
    } else {
        readings.filter { reading ->
            reading.sensorId == sensor.sensorId &&
                (sensor.sessionId == null || reading.sessionId == sensor.sessionId)
        }
    }

internal class CgmGlucoseChart
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : View(context, attrs) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bounds = RectF()
        private val colorStore = CgmGraphColorStore(context)
        private var readings: List<CgmReading> = emptyList()
        private var samples: List<GlucoseSample> = emptyList()
        private var nowEpochMs: Long = System.currentTimeMillis()
        private var colors = colorStore.read()
        private var thresholds = DirectToWatchPreferences.thresholds(context)

        fun update(
            values: List<CgmReading>,
            nowEpochMs: Long = System.currentTimeMillis(),
        ) {
            readings =
                values
                    .filter {
                        it.status == app.sugarlicious.sensor.protocol.CgmReadingStatus.VALID &&
                            it.glucoseMgDl.isFinite() &&
                            it.glucoseMgDl in 20.0..1_000.0 &&
                            it.timestampEpochMs in (nowEpochMs - WINDOW_MS)..(nowEpochMs + FUTURE_TOLERANCE_MS) &&
                            it.receivedAtEpochMs >= it.timestampEpochMs - FUTURE_TOLERANCE_MS &&
                            it.receivedAtEpochMs <= nowEpochMs + FUTURE_TOLERANCE_MS
                    }.sortedBy(CgmReading::timestampEpochMs)
            samples =
                readings.map { reading ->
                    GlucoseSample(
                        valueMgDl = reading.glucoseMgDl,
                        measuredAtEpochMs = reading.timestampEpochMs,
                        source = reading.source,
                        sensorId = reading.sensorId,
                        sessionId = reading.sessionId,
                        sequenceNumber = reading.sequenceNumber,
                        receivedAtEpochMs = reading.receivedAtEpochMs,
                        quality = CgmQuality.VALID,
                    )
                }
            this.nowEpochMs = nowEpochMs
            colors = colorStore.read()
            thresholds = DirectToWatchPreferences.thresholds(context)
            invalidate()
        }

        override fun onSizeChanged(
            width: Int,
            height: Int,
            oldWidth: Int,
            oldHeight: Int,
        ) {
            super.onSizeChanged(width, height, oldWidth, oldHeight)
            bounds.set(0f, 0f, width.toFloat(), height.toFloat())
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.style = Paint.Style.FILL
            paint.color = colors.graphBackground
            canvas.drawRoundRect(bounds, 18f * density, 18f * density, paint)

            val excursion = CgmGraphPolicy.rangeExcursion(samples, thresholds)
            if (excursion != null) {
                paint.color =
                    when (excursion) {
                        RangeExcursion.LOW -> colors.rangeLow
                        RangeExcursion.HIGH -> colors.rangeHigh
                    }
                paint.alpha = 42
                canvas.drawRoundRect(bounds, 18f * density, 18f * density, paint)
                paint.alpha = 255
            }

            val maximumMgDl = DirectToWatchPreferences.graphMaximumMgDl(context)
            val left = 16f * density
            val displayUnit = DirectToWatchPreferences.glucoseUnit(context)
            paint.textSize = 12f * density
            val highLabel = TherapyDisplayFormatter.glucose(thresholds.highMgDl, displayUnit)
            val lowLabel = TherapyDisplayFormatter.glucose(thresholds.lowMgDl, displayUnit)
            val labelRight = width - left
            val maximumLabel = TherapyDisplayFormatter.glucose(maximumMgDl.toDouble(), displayUnit)
            val column = labelRight - maxOf(paint.measureText(highLabel), paint.measureText(lowLabel), paint.measureText(maximumLabel))
            val right = column - 6f * density
            val labelHeight = paint.descent() - paint.ascent() + 4f * density
            val top = 2f * labelHeight
            val bottom = height - labelHeight
            paint.strokeWidth = max(1f, density)
            paint.alpha = 100
            paint.color = colors.lowLine
            val lowY = bottom - WearCgmGraphScale.ratio(thresholds.lowMgDl, maximumMgDl).toFloat() * (bottom - top)
            if (WearCgmGraphScale.contains(thresholds.lowMgDl, maximumMgDl)) canvas.drawLine(left, lowY, right, lowY, paint)
            paint.color = colors.highLine
            val highY = bottom - WearCgmGraphScale.ratio(thresholds.highMgDl, maximumMgDl).toFloat() * (bottom - top)
            if (WearCgmGraphScale.contains(thresholds.highMgDl, maximumMgDl)) canvas.drawLine(left, highY, right, highY, paint)
            paint.alpha = 255

            paint.textAlign = Paint.Align.LEFT
            paint.color = colors.targetValue
            canvas.drawText(maximumLabel, column, labelHeight - density - paint.descent(), paint)
            if (WearCgmGraphScale.contains(thresholds.highMgDl, maximumMgDl)) canvas.drawText(highLabel, column, highY - paint.descent() - density, paint)
            if (WearCgmGraphScale.contains(thresholds.lowMgDl, maximumMgDl)) canvas.drawText(lowLabel, column, lowY - paint.ascent() + density, paint)
            val timeWindow = GraphTimeWindow.live(nowEpochMs, WINDOW_MS)
            readings.forEachIndexed { index, reading ->
                val x = timeWindow.plotX(reading.timestampEpochMs, left, right - left)
                val y = bottom - WearCgmGraphScale.ratio(reading.glucoseMgDl, maximumMgDl).toFloat() * (bottom - top)
                paint.style = Paint.Style.FILL
                paint.color =
                    when (thresholds.classify(reading.glucoseMgDl)) {
                        CgmRangeClass.VERY_LOW -> colors.cgmVeryLow
                        CgmRangeClass.LOW -> colors.cgmLow
                        CgmRangeClass.IN_RANGE -> colors.cgmInRange
                        CgmRangeClass.HIGH -> colors.cgmHigh
                        CgmRangeClass.VERY_HIGH -> colors.cgmVeryHigh
                        null -> colors.cgmInRange
                    }
                canvas.drawCircle(x, y, if (index == readings.lastIndex) 4.2f * density else 3.0f * density, paint)
                if (index == readings.lastIndex) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1.1f * density
                    paint.color = colors.outline
                    canvas.drawCircle(x, y, 4.2f * density, paint)
                }
            }
        }

        private val density: Float get() = resources.displayMetrics.density

        private companion object {
            const val WINDOW_MS = 3L * 60L * 60_000L
            const val FUTURE_TOLERANCE_MS = 5L * 60_000L
        }
    }
