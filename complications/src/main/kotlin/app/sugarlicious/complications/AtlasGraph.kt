package app.sugarlicious.complications

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import app.sugarlicious.model.CgmGraphHistoryPresentation
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.model.RelativeGraphTimeAxis
import app.sugarlicious.uishared.WearCgmGraphScale

// Each 306 × 112 row is a transparent mask. The WFF slot clips the selected
// row and tints it with the editor accent, including the time scale.
internal enum class AtlasGraphStyle { BARS, LINE, DOTS }

private const val PLOT_BOTTOM = 84f
private const val PLOT_TOP = 3f
private const val LEFT = 2f
private const val RIGHT = 304f
private const val MAX_CONNECTED_GAP_MS = 10 * 60_000L

internal fun drawAtlasGraph(
    canvas: Canvas,
    history: List<GlucoseSample>,
    window: GraphTimeWindow,
    thresholds: CgmThresholds,
    activeIdentity: CgmGraphSensorIdentity?,
) {
    val samples =
        history
            .filter {
                it.quality == CgmQuality.VALID && it.valueMgDl in 20.0..1_000.0 &&
                    it.measuredAtEpochMs in window.startEpochMs..window.liveEdgeEpochMs
            }.sortedBy(GlucoseSample::measuredAtEpochMs)
            .distinctBy { listOf(it.sensorId, it.sessionId, it.source, it.measuredAtEpochMs) }
    val scale = WearCgmGraphScale.complicationAxis(samples, thresholds)
    fun y(value: Double) = PLOT_BOTTOM - (PLOT_BOTTOM - PLOT_TOP) * scale.ratio(value).toFloat()
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textSize = 19f
        }
    val ticks = RelativeGraphTimeAxis.ticks(window.startEpochMs, window.endEpochMs, window.liveEdgeEpochMs)
    val rowHeight = WatchfaceGraphProfile.ATLAS.height
    for (style in AtlasGraphStyle.entries) {
        val saved = canvas.save()
        canvas.translate(0f, (style.ordinal * rowHeight).toFloat())
        canvas.clipRect(0, 0, canvas.width, rowHeight)
        paint.style = Paint.Style.FILL
        paint.alpha = 30
        for (top in listOf(0f, 28f, 56f)) canvas.drawRect(0f, top, 306f, top + 13f, paint)
        paint.alpha = 95
        canvas.drawRect(0f, y(thresholds.highMgDl), 306f, y(thresholds.lowMgDl), paint)
        paint.alpha = 255
        paint.strokeWidth = 1.5f
        paint.strokeCap = Paint.Cap.BUTT
        canvas.drawLine(0f, PLOT_BOTTOM, 306f, PLOT_BOTTOM, paint)
        for (tick in ticks) {
            val x = window.plotX(tick.timestampEpochMs, LEFT, RIGHT - LEFT)
            canvas.drawLine(x, PLOT_BOTTOM, x, 89f, paint)
            val labelWidth = paint.measureText(tick.label)
            canvas.drawText(tick.label, (x - labelWidth / 2).coerceIn(0f, 306f - labelWidth), 107f, paint)
        }
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 3f
        var previous: GlucoseSample? = null
        for (sample in samples) {
            val x = window.plotX(sample.measuredAtEpochMs, LEFT, RIGHT - LEFT)
            val y = y(sample.valueMgDl)
            val retired = CgmGraphHistoryPresentation.isRetired(sample, activeIdentity)
            paint.alpha = if (retired) CgmGraphHistoryPresentation.RETIRED_ALPHA else 255
            when (style) {
                AtlasGraphStyle.BARS -> canvas.drawLine(x, y, x, PLOT_BOTTOM - 1f, paint)
                AtlasGraphStyle.LINE -> {
                    val last = previous
                    if (last != null && sample.measuredAtEpochMs - last.measuredAtEpochMs <= MAX_CONNECTED_GAP_MS &&
                        last.source == sample.source && last.sensorId == sample.sensorId && last.sessionId == sample.sessionId
                    ) {
                        canvas.drawLine(window.plotX(last.measuredAtEpochMs, LEFT, RIGHT - LEFT), y(last.valueMgDl), x, y, paint)
                    }
                    canvas.drawCircle(x, y, 1.5f, paint)
                }
                AtlasGraphStyle.DOTS -> canvas.drawCircle(x, y, 2f, paint)
            }
            previous = sample
        }
        canvas.restoreToCount(saved)
    }
}
