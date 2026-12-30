package app.sugarlicious.uishared

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import app.sugarlicious.model.CgmGraphHistoryPresentation
import app.sugarlicious.model.CgmGraphPolicy
import app.sugarlicious.model.CgmGraphScaleMode
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmGraphYScale
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmRangeClass
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.GlucosePrediction
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.GraphAxisLayoutSpec
import app.sugarlicious.model.GraphAxisScale
import app.sugarlicious.model.GraphBounds
import app.sugarlicious.model.GraphScaleAnchor
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.model.PredictionKind
import app.sugarlicious.model.RangeExcursion
import app.sugarlicious.model.RelativeGraphTimeAxis
import app.sugarlicious.model.TherapyDisplayFormatter
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** Semantic colors shared by the Sugarlicious Wear and G7 Collector graph adapters. */
data class SharedWearCgmGraphPalette(
    val background: Int,
    val targetArea: Int,
    val highArea: Int,
    val lowArea: Int,
    val highLine: Int,
    val lowLine: Int,
    val dotHigh: Int,
    val dotInRange: Int,
    val dotLow: Int,
    val dotOutline: Int,
    val axisText: Int,
    val axisTick: Int,
    val nowLine: Int,
    val border: Int,
    val predictionIob: Int,
    val predictionCob: Int,
    val predictionUam: Int,
    val predictionZeroTemp: Int,
    val dotVeryHigh: Int = dotHigh,
    val dotVeryLow: Int = dotLow,
    val targetText: Int = axisText,
    val emptyText: Int = axisText,
)

data class SharedWearCgmGraphStyle(
    val dotRadiusDp: Float = 2.4f,
    val dotOutlineWidthDp: Float = 0.95f,
    val dotOutlineEnabled: Boolean = true,
    val historicalDotOutlineEnabled: Boolean = true,
    val currentDotOutlineEnabled: Boolean = true,
    val historicalDotOutlineWidthDp: Float = dotOutlineWidthDp,
    val currentDotOutlineWidthDp: Float = dotOutlineWidthDp,
    val cornerRadiusDp: Float = 20f,
    val borderEnabled: Boolean = true,
    val timeAxisEnabled: Boolean = true,
    val timeAxisVisible: Boolean = true,
    val targetTicksEnabled: Boolean = false,
    val targetLabelsOutsideRange: Boolean = true,
    val targetLabelsInsidePlot: Boolean = false,
    val rangeBackgroundEnabled: Boolean = true,
    val scaleLaneOpacityPercent: Int = 30,
    val axisTextSizeSp: Float = 8.5f,
    val plotToScaleGapDp: Float = 4f,
    val scaleLaneWidthDp: Float = 25f,
    val maximumScaleEnabled: Boolean = true,
    val scaleEndpointsEnabled: Boolean = false,
    val currentDotContourAtLiveEdge: Boolean = false,
    val suppressCurrentDotOutline: Boolean = false,
    val timeHoursBold: Boolean = true,
    val timeAxisBottomInsetDp: Float? = null,
    val regularTypeface: android.graphics.Typeface? = null,
    val boldTypeface: android.graphics.Typeface? = null,
)

object DirectToWatchGraphDefaults {
    fun vigilStyle() = style().copy(currentDotOutlineWidthDp = .7f)

    fun style() =
        SharedWearCgmGraphStyle(
            dotOutlineWidthDp = 0.35f,
            historicalDotOutlineWidthDp = 0.35f,
            currentDotOutlineWidthDp = 0.35f,
            borderEnabled = false,
            timeAxisEnabled = true,
            targetTicksEnabled = false,
            targetLabelsOutsideRange = true,
            targetLabelsInsidePlot = true,
            axisTextSizeSp = 12f,
            plotToScaleGapDp = 0f,
            scaleLaneWidthDp = 31f,
            maximumScaleEnabled = false,
            currentDotContourAtLiveEdge = true,
        )
}

/** SugarWear graph axis bounds are stored in mg/dL. */
object WearCgmGraphScale {
    const val MINIMUM_MG_DL = CgmGraphYScale.DEFAULT_MINIMUM_MG_DL
    const val MAXIMUM_MG_DL = CgmGraphYScale.DEFAULT_MAXIMUM_MG_DL
    val maximumOptionsMgDl = listOf(200, 250, 300, 350, 400)
    private const val REFERENCE_LOW_GUIDE_MG_DL = 75.0
    private const val REFERENCE_HIGH_GUIDE_MG_DL = 150.0
    private const val REFERENCE_CEILING_MG_DL = 300.0
    private const val REFERENCE_RANGE_MG_DL = REFERENCE_CEILING_MG_DL - MINIMUM_MG_DL
    private const val IN_APP_LOW_GUIDE_FRACTION = (REFERENCE_LOW_GUIDE_MG_DL - MINIMUM_MG_DL) / REFERENCE_RANGE_MG_DL
    private const val IN_APP_HIGH_GUIDE_FRACTION = (REFERENCE_HIGH_GUIDE_MG_DL - MINIMUM_MG_DL) / REFERENCE_RANGE_MG_DL
    private val popupAnchors = listOf(GraphScaleAnchor(value = 80.0, fraction = 0.03))
    private const val COMPLICATION_RANGE_STEP_MG_DL = 20.0
    private const val COMPLICATION_RANGE_PADDING_FRACTION = 0.15

    fun normalizeMaximumMgDl(value: Int): Int = value.takeIf { it in maximumOptionsMgDl } ?: MAXIMUM_MG_DL.toInt()

    fun contains(valueMgDl: Double, maximumMgDl: Int): Boolean = valueMgDl in MINIMUM_MG_DL..normalizeMaximumMgDl(maximumMgDl).toDouble()

    fun ratio(valueMgDl: Double, maximumMgDl: Int = MAXIMUM_MG_DL.toInt()): Double =
        ((valueMgDl - MINIMUM_MG_DL) / (normalizeMaximumMgDl(maximumMgDl) - MINIMUM_MG_DL)).coerceIn(0.0, 1.0)

    internal fun fixedAxis(
        maximumMgDl: Int = MAXIMUM_MG_DL.toInt(),
        anchors: List<GraphScaleAnchor> = emptyList(),
    ): GraphAxisScale =
        GraphAxisScale(
            CgmGraphScaleMode.STATIC,
            GraphBounds(MINIMUM_MG_DL, normalizeMaximumMgDl(maximumMgDl).toDouble()),
            anchors = anchors,
        )

    internal fun inAppAxis(maximumMgDl: Int, thresholds: CgmThresholds): GraphAxisScale {
        val maximum = normalizeMaximumMgDl(maximumMgDl)
        if (!thresholds.isValid) return fixedAxis(maximum)
        val anchors =
            listOf(
                GraphScaleAnchor(thresholds.lowMgDl, IN_APP_LOW_GUIDE_FRACTION),
                GraphScaleAnchor(thresholds.highMgDl, IN_APP_HIGH_GUIDE_FRACTION),
            ).filter { it.value > MINIMUM_MG_DL && it.value < maximum }
        return fixedAxis(maximum, anchors)
    }

    internal fun popupAxis(maximumMgDl: Int): GraphAxisScale = fixedAxis(maximumMgDl, popupAnchors)

    /** Pad the visible readings and configured guides, then round outward to a 20 mg/dL interval. */
    fun complicationAxis(visibleSamples: List<GlucoseSample>, thresholds: CgmThresholds): GraphAxisScale {
        val lowest = minOf(thresholds.lowMgDl, visibleSamples.minOfOrNull(GlucoseSample::valueMgDl) ?: thresholds.lowMgDl)
        val highest = maxOf(thresholds.highMgDl, visibleSamples.maxOfOrNull(GlucoseSample::valueMgDl) ?: thresholds.highMgDl)
        val step = COMPLICATION_RANGE_STEP_MG_DL
        val padding = maxOf(step, (highest - lowest) * COMPLICATION_RANGE_PADDING_FRACTION)
        return GraphAxisScale(
            CgmGraphScaleMode.DYNAMIC,
            GraphBounds(floor((lowest - padding) / step) * step, ceil((highest + padding) / step) * step),
        )
    }
}

internal fun GraphAxisScale.includes(valueMgDl: Double): Boolean = valueMgDl in bounds.minimum..bounds.maximum

internal fun effectiveDotOutlineWidthDp(
    style: SharedWearCgmGraphStyle,
    isCurrent: Boolean,
): Float? =
    if (isCurrent) {
        style.currentDotOutlineWidthDp.coerceIn(0.25f, 3f).takeUnless { style.suppressCurrentDotOutline }
    } else if (style.dotOutlineEnabled && style.historicalDotOutlineEnabled) {
        style.historicalDotOutlineWidthDp.coerceIn(0.25f, 3f)
    } else {
        null
    }

data class GraphBloodGlucoseMarker(
    val measuredAtEpochMs: Long,
    val valueMgDl: Double,
)

data class SharedWearCgmGraphInput(
    val history: List<GlucoseSample>,
    val predictions: List<GlucosePrediction> = emptyList(),
    val timeWindow: GraphTimeWindow,
    val nowEpochMs: Long,
    val thresholds: CgmThresholds,
    val palette: SharedWearCgmGraphPalette,
    val style: SharedWearCgmGraphStyle = SharedWearCgmGraphStyle(),
    val emptyLabel: String = "",
    val topLeftLabel: String = "",
    val outsideClipColor: Int = palette.background,
    val activeIdentity: CgmGraphSensorIdentity? = CgmGraphHistoryPresentation.latestIdentity(history),
    val maximumMgDl: Int = WearCgmGraphScale.MAXIMUM_MG_DL.toInt(),
    val displayUnit: GlucoseUnit = GlucoseUnit.MG_DL,
    val dynamicScale: Boolean = false,
    val compactLowRange: Boolean = false,
    val guideThresholds: CgmThresholds = thresholds,
    val bloodGlucoseMarkers: List<GraphBloodGlucoseMarker> = emptyList(),
    val absoluteTimeAxis: Boolean = false,
    val bloodGlucoseMarkerCornerRadiusDp: Float = 0f,
    val decimalSeparator: Char = '.',
    val fixedWatchfaceTarget: Boolean = false,
)

private fun SharedWearCgmGraphInput.glucoseLabel(valueMgDl: Double): String =
    TherapyDisplayFormatter.glucose(valueMgDl, displayUnit).replace('.', decimalSeparator)

data class SharedWearCgmGraphMetrics(
    val visualBounds: RectF,
    val plot: RectF,
    val axisLeftPx: Float,
    val highY: Float,
    val lowY: Float,
    val liveX: Float,
    val sampleContourOffsetPx: Float = 0f,
    val yScale: GraphAxisScale = WearCgmGraphScale.fixedAxis(),
) {
    fun xFor(
        window: GraphTimeWindow,
        timestampEpochMs: Long,
    ): Float = window.plotX(timestampEpochMs, plot.left, plot.width())

    fun sampleXFor(window: GraphTimeWindow, timestampEpochMs: Long): Float = xFor(window, timestampEpochMs) - sampleContourOffsetPx

    fun yFor(valueMgDl: Double): Float = plot.bottom - yScale.ratio(valueMgDl).toFloat() * plot.height()
}

internal fun Paint.graphLabelInk(text: String): Rect = Rect().apply { getTextBounds(text, 0, text.length, this) }

private fun scaleLabelHeight(style: SharedWearCgmGraphStyle, density: Float, scaledDensity: Float): Float =
    style.axisTextSizeSp * scaledDensity * 1.25f + 3f * density

internal fun graphScaleEndpointColor(rangeColor: Int): Int =
    androidx.core.graphics.ColorUtils
        .setAlphaComponent(rangeColor, 179)

internal data class WearMaximumScaleLayout(
    val labelX: Float,
    val centerY: Float,
)

internal fun wearMaximumScaleLayout(
    metrics: SharedWearCgmGraphMetrics,
    widthPx: Int,
    density: Float,
    textWidth: Float,
    style: SharedWearCgmGraphStyle,
): WearMaximumScaleLayout {
    val spec = GraphAxisLayoutSpec.COMPACT
    val centerY = 7f * density
    val labelX =
        if (style.targetLabelsInsidePlot) {
            metrics.axisLeftPx + 2f * density
        } else {
            minOf(
                metrics.axisLeftPx + spec.plotToTickGapDp * density + 1.5f * density,
                widthPx - spec.outerEdgePaddingDp * density - textWidth,
            )
        }
    return WearMaximumScaleLayout(labelX, centerY)
}

/**
 * One Canvas renderer for both Wear applications. App-specific code only adapts data and colors;
 * geometry, range confirmation, axes, clipping policy and timestamp placement stay identical.
 */
object SharedWearCgmGraphRenderer {
    fun metrics(
        widthPx: Int,
        heightPx: Int,
        density: Float,
        thresholds: CgmThresholds,
        style: SharedWearCgmGraphStyle = SharedWearCgmGraphStyle(),
        maximumMgDl: Int = WearCgmGraphScale.MAXIMUM_MG_DL.toInt(),
        scaledDensity: Float = density,
        yScale: GraphAxisScale = WearCgmGraphScale.fixedAxis(maximumMgDl),
        eventLaneHeightDp: Float = 0f,
    ): SharedWearCgmGraphMetrics {
        fun dp(value: Float) = value * density
        val dotInset =
            dp(
                style.dotRadiusDp.coerceAtLeast(0f) +
                    maxOf(
                        if (style.historicalDotOutlineEnabled) style.historicalDotOutlineWidthDp else 0f,
                        style.currentDotOutlineWidthDp,
                    ).coerceIn(0f, 3f),
            )
        val left = dotInset
        // Reserve one explicit label lane so data cannot run through the target values.
        // Keep the target-value lane only as wide as a three-digit value needs. The live edge
        // remains visibly separate from that (invisible) lane boundary.
        val axisLeft = widthPx - dp(style.scaleLaneWidthDp)
        val visualBottom = heightPx - dp(if (style.timeAxisEnabled) 20f else 6f)
        val labelHeight = scaleLabelHeight(style, density, scaledDensity)
        // Keep the label above/below its guide even for a threshold at a scale endpoint.
        val ordinaryHeight = (visualBottom - 2f * dotInset).coerceAtLeast(0f)
        val compact = yScale.anchors.isNotEmpty() && style.scaleEndpointsEnabled
        // Reserve room for the highest guide position across ceilings so the plot does not move.
        val highLayoutScale =
            if (compact) {
                val ceiling = WearCgmGraphScale.maximumOptionsMgDl.firstOrNull { it > thresholds.highMgDl }
                ceiling?.let { WearCgmGraphScale.inAppAxis(it, CgmThresholds.DEFAULT) }
            } else {
                yScale
            }
        val highRatio = highLayoutScale?.ratio(thresholds.highMgDl)?.toFloat() ?: 0f
        val lowRatio = yScale.ratio(thresholds.lowMgDl).toFloat()
        val endpointSpacing = if (style.scaleEndpointsEnabled) 2.5f * labelHeight else labelHeight
        val highReserve = minOf(endpointSpacing, visualBottom / 3f)
        val minimumTop = dotInset + dp(eventLaneHeightDp)
        val top =
            if (highLayoutScale?.includes(thresholds.highMgDl) == true && dotInset + (1f - highRatio) * ordinaryHeight < highReserve) {
                maxOf(minimumTop, highReserve)
            } else {
                minimumTop
            }
        val bottomReserve =
            when {
                compact && style.timeAxisEnabled && style.timeAxisVisible -> {
                    if (lowRatio > 0f && lowRatio < 1f) {
                        val labelSpace = 1.3f * labelHeight
                        val spaceInsidePlot = lowRatio * (visualBottom - top)
                        val spaceBelowPlot = (labelSpace - spaceInsidePlot) / (1f - lowRatio)
                        minOf(maxOf(dotInset, spaceBelowPlot), visualBottom / 3f)
                    } else {
                        dotInset
                    }
                }
                compact -> minOf(1.5f * labelHeight, visualBottom / 3f)
                yScale.includes(thresholds.lowMgDl) && dotInset + lowRatio * (visualBottom - dotInset - top) < endpointSpacing -> minOf(endpointSpacing, visualBottom / 3f)
                else -> dotInset
            }
        val bottom = visualBottom - bottomReserve
        // Contour anchoring already subtracts the current radius when drawing the samples.
        // Reserving it here as well left a second gap between the live edge and the scale.
        val rightInset = if (style.currentDotContourAtLiveEdge) 0f else dotInset
        val plot = RectF(left, top, axisLeft - dp(style.plotToScaleGapDp.coerceAtLeast(0f)) - rightInset, bottom)

        fun y(value: Double): Float = plot.bottom - yScale.ratio(value).toFloat() * plot.height()
        return SharedWearCgmGraphMetrics(
            visualBounds = RectF(0f, 0f, widthPx.toFloat(), visualBottom),
            plot = plot,
            axisLeftPx = axisLeft,
            highY = y(thresholds.highMgDl),
            lowY = y(thresholds.lowMgDl),
            liveX = plot.right,
            yScale = yScale,
            sampleContourOffsetPx = if (style.currentDotContourAtLiveEdge) dp(style.dotRadiusDp.coerceIn(1.5f, 6f) + (effectiveDotOutlineWidthDp(style, true) ?: 0f)) else 0f,
        )
    }

    fun render(
        canvas: Canvas,
        widthPx: Int,
        heightPx: Int,
        density: Float,
        scaledDensity: Float,
        input: SharedWearCgmGraphInput,
    ): SharedWearCgmGraphMetrics? {
        if (widthPx <= 0 || heightPx <= 0 || !input.thresholds.isValid) return null

        fun dp(value: Float) = value * density
        val palette = input.palette
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val line =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
            }
        val axisText =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.axisText
                textSize = input.style.axisTextSizeSp * scaledDensity
                app.sugarlicious.uishared.SystemTypography
                    .apply(this, true)
                input.style.boldTypeface?.let { typeface = it }
            }
        val emptyText =
            Paint(axisText).apply {
                color = palette.emptyText
                textAlign = Paint.Align.CENTER
                textSize = 10f * scaledDensity
            }
        val history =
            input.history
                .asSequence()
                .filter {
                    it.quality == CgmQuality.VALID &&
                        it.valueMgDl.isFinite() &&
                        it.valueMgDl in 20.0..1_000.0 &&
                        it.measuredAtEpochMs in input.timeWindow.startEpochMs..input.timeWindow.endEpochMs
                }.sortedBy(GlucoseSample::measuredAtEpochMs)
                .distinctBy { listOf(it.sensorId, it.sessionId, it.sequenceNumber, it.measuredAtEpochMs, it.source) }
                .toList()
        val baseScale =
            when {
                input.dynamicScale ->
                    WearCgmGraphScale.complicationAxis(
                        history,
                        if (input.fixedWatchfaceTarget) WatchfaceGraphTarget.axisThresholds(input.thresholds) else input.thresholds,
                    )
                input.compactLowRange -> WearCgmGraphScale.inAppAxis(input.maximumMgDl, CgmThresholds.DEFAULT)
                else -> WearCgmGraphScale.fixedAxis(input.maximumMgDl)
            }
        val bloodGlucoseMarkers =
            input.bloodGlucoseMarkers.filter {
                it.measuredAtEpochMs in input.timeWindow.startEpochMs..input.timeWindow.endEpochMs &&
                    it.valueMgDl.isFinite() &&
                    it.valueMgDl > 0.0
            }
        val minimum = minOf(baseScale.bounds.minimum, bloodGlucoseMarkers.minOfOrNull { it.valueMgDl } ?: baseScale.bounds.minimum)
        val maximum = maxOf(baseScale.bounds.maximum, bloodGlucoseMarkers.maxOfOrNull { it.valueMgDl } ?: baseScale.bounds.maximum)
        val yScale =
            if (minimum == baseScale.bounds.minimum && maximum == baseScale.bounds.maximum) {
                baseScale
            } else {
                baseScale.copy(bounds = GraphBounds(kotlin.math.floor(minimum), kotlin.math.ceil(maximum)))
            }
        val cornerRadius = dp(input.style.cornerRadiusDp).coerceAtLeast(0f)
        val markerCornerRadius = maxOf(cornerRadius, dp(input.bloodGlucoseMarkerCornerRadiusDp)).coerceAtMost(minOf(widthPx, heightPx) / 2f)
        val dropTopDp = 3f
        val dropHalfWidthDp = 3.2f

        fun dropVerticalShift(x: Float): Float {
            val distanceFromEdge = minOf(x, widthPx - x) - dp(dropHalfWidthDp)
            val distanceFromCornerCenter = (markerCornerRadius - distanceFromEdge).coerceIn(0f, markerCornerRadius)
            val topOfClip = markerCornerRadius - sqrt(markerCornerRadius * markerCornerRadius - distanceFromCornerCenter * distanceFromCornerCenter)
            return (topOfClip - dp(dropTopDp)).coerceAtLeast(0f)
        }

        fun graphMetrics(eventLaneHeightDp: Float) =
            metrics(
                widthPx,
                heightPx,
                density,
                input.guideThresholds,
                input.style,
                scaledDensity = scaledDensity,
                yScale = yScale,
                eventLaneHeightDp = eventLaneHeightDp,
            )

        val eventLaneHeightDp = if (bloodGlucoseMarkers.isEmpty()) 0f else 14f
        val baseMetrics = graphMetrics(eventLaneHeightDp)
        val extraLaneHeight = bloodGlucoseMarkers.maxOfOrNull { dropVerticalShift(baseMetrics.xFor(input.timeWindow, it.measuredAtEpochMs)) } ?: 0f
        val metrics = if (extraLaneHeight > 0f) graphMetrics(eventLaneHeightDp + extraLaneHeight / density) else baseMetrics
        val plot = metrics.plot
        val visual = metrics.visualBounds
        if (plot.width() <= 0f || plot.height() <= 0f) return null

        // RGB_565 tile resources have no alpha channel. Matte only the pixels outside the graph
        // contour with the surrounding surface; all pixels inside the contour belong to the graph.
        canvas.drawColor(input.outsideClipColor)
        val canvasState = canvas.save()
        canvas.clipPath(
            Path().apply {
                addRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), cornerRadius, cornerRadius, Path.Direction.CW)
            },
        )

        // Paint the complete tile first. Previously the configured background only covered the
        // plot bands, leaving the time-axis strip and parts of the scale lane transparent.
        fill.color = palette.background
        canvas.drawRect(0f, 0f, widthPx.toFloat(), heightPx.toFloat(), fill)

        val predictions =
            input.predictions
                .map { series ->
                    series.copy(
                        samples =
                            series.samples.filter {
                                it.measuredAtEpochMs in input.timeWindow.startEpochMs..input.timeWindow.endEpochMs
                            },
                    )
                }.filter { it.samples.isNotEmpty() }

        fun laneColor(color: Int): Int {
            val alpha = (color ushr 24) * input.style.scaleLaneOpacityPercent.coerceIn(0, 100) / 100
            return (color and 0x00FFFFFF) or (alpha shl 24)
        }

        fun drawSplitArea(
            top: Float,
            bottom: Float,
            color: Int,
        ) {
            fill.color = color
            canvas.drawRect(visual.left, top, metrics.axisLeftPx, bottom, fill)
            fill.color = laneColor(color)
            canvas.drawRect(metrics.axisLeftPx, top, visual.right, bottom, fill)
        }
        fill.color = palette.background
        canvas.drawRect(visual.left, visual.top, metrics.axisLeftPx, visual.bottom, fill)
        fill.color = laneColor(palette.background)
        val targetTop = if (input.compactLowRange) metrics.yFor(CgmThresholds.DEFAULT_HIGH_MG_DL) else metrics.highY
        val targetBottom = if (input.compactLowRange) metrics.yFor(CgmThresholds.DEFAULT_LOW_MG_DL) else metrics.lowY
        canvas.drawRect(metrics.axisLeftPx, visual.top, visual.right, targetTop, fill)
        canvas.drawRect(metrics.axisLeftPx, targetBottom, visual.right, visual.bottom, fill)
        if (input.fixedWatchfaceTarget) {
            WatchfaceGraphTarget.draw(canvas, visual.left, metrics.axisLeftPx, metrics::yFor)
        } else {
            drawSplitArea(targetTop, targetBottom, palette.targetArea)
        }
        val activeHistory = history.filter { !CgmGraphHistoryPresentation.isRetired(it, input.activeIdentity) }
        when (CgmGraphPolicy.rangeExcursion(activeHistory, input.thresholds).takeIf { input.style.rangeBackgroundEnabled }) {
            RangeExcursion.HIGH -> {
                drawSplitArea(visual.top, metrics.highY, palette.highArea)
            }
            RangeExcursion.LOW -> {
                drawSplitArea(metrics.lowY, visual.bottom, palette.lowArea)
            }
            null -> Unit
        }

        line.pathEffect = null
        line.strokeWidth = dp(0.8f)
        line.strokeCap = Paint.Cap.BUTT
        val targetText = Paint(axisText).apply { color = palette.targetText }
        val highLabel = input.glucoseLabel(input.guideThresholds.highMgDl)
        val lowLabel = input.glucoseLabel(input.guideThresholds.lowMgDl)
        val scaleMinimum = metrics.yScale.bounds.minimum
        val scaleMaximum = metrics.yScale.bounds.maximum
        val minimumLabel = input.glucoseLabel(scaleMinimum)
        val maximumLabel = input.glucoseLabel(scaleMaximum)
        val endpointText =
            Paint(axisText).apply {
                SystemTypography.apply(this, emphasized = false)
                input.style.regularTypeface?.let { typeface = it }
                color =
                    if (androidx.core.graphics.ColorUtils
                            .calculateLuminance(palette.background) > 0.45
                    ) {
                        0xFF606060.toInt()
                    } else {
                        0xFFA0A0A0.toInt()
                    }
                textAlign = Paint.Align.LEFT
            }
        val columnX =
            if (input.style.scaleEndpointsEnabled) {
                val widest = maxOf(targetText.measureText(highLabel), targetText.measureText(lowLabel), endpointText.measureText(maximumLabel), endpointText.measureText(minimumLabel))
                minOf(metrics.axisLeftPx + dp(2f), widthPx - dp(7f) - widest)
            } else {
                null
            }
        if (metrics.yScale.includes(input.guideThresholds.highMgDl)) {
            line.color = palette.highLine
            canvas.drawLine(visual.left, metrics.highY, metrics.axisLeftPx, metrics.highY, line)
            line.color = laneColor(palette.highLine)
            canvas.drawLine(metrics.axisLeftPx, metrics.highY, visual.right, metrics.highY, line)
            drawTargetLabel(
                canvas,
                highLabel.takeUnless { columnX != null && input.guideThresholds.highMgDl == scaleMaximum },
                metrics.highY,
                true,
                metrics.axisLeftPx,
                widthPx,
                density,
                targetText,
                line,
                palette.axisTick,
                input.style,
                columnX,
            )
        }
        if (metrics.yScale.includes(input.guideThresholds.lowMgDl)) {
            line.color = palette.lowLine
            canvas.drawLine(visual.left, metrics.lowY, metrics.axisLeftPx, metrics.lowY, line)
            line.color = laneColor(palette.lowLine)
            canvas.drawLine(metrics.axisLeftPx, metrics.lowY, visual.right, metrics.lowY, line)
            drawTargetLabel(
                canvas,
                lowLabel.takeUnless { columnX != null && input.guideThresholds.lowMgDl == scaleMinimum },
                metrics.lowY,
                false,
                metrics.axisLeftPx,
                widthPx,
                density,
                targetText,
                line,
                palette.axisTick,
                input.style,
                columnX,
            )
        }
        line.strokeCap = Paint.Cap.ROUND

        val liveX = metrics.xFor(input.timeWindow, input.timeWindow.liveEdgeEpochMs)
        val radius = input.style.dotRadiusDp.coerceIn(1.5f, 6f) * density
        val bloodGlucoseColor = Color.rgb(239, 68, 68)
        bloodGlucoseMarkers.forEach { marker ->
            val x = metrics.xFor(input.timeWindow, marker.measuredAtEpochMs)
            val drop =
                Path().apply {
                    moveTo(x, dp(dropTopDp))
                    cubicTo(x - dp(1f), dp(5f), x - dp(dropHalfWidthDp), dp(7f), x - dp(dropHalfWidthDp), dp(9f))
                    cubicTo(x - dp(dropHalfWidthDp), dp(13f), x + dp(dropHalfWidthDp), dp(13f), x + dp(dropHalfWidthDp), dp(9f))
                    cubicTo(x + dp(dropHalfWidthDp), dp(7f), x + dp(1f), dp(5f), x, dp(dropTopDp))
                    close()
                    offset(0f, dropVerticalShift(x))
                }
            fill.color = bloodGlucoseColor
            canvas.drawPath(drop, fill)
        }
        val currentSample = history.lastOrNull { !CgmGraphHistoryPresentation.isRetired(it, input.activeIdentity) }
        history.sortedBy { if (CgmGraphHistoryPresentation.isRetired(it, input.activeIdentity)) 0 else 1 }.forEach { sample ->
            val isCurrent = sample == currentSample
            // "Current" controls styling only. Every point, including the newest one, belongs to
            // its real sensor event time; it must drift left as the wall-clock viewport advances.
            val x = metrics.sampleXFor(input.timeWindow, sample.measuredAtEpochMs)
            val y = metrics.yFor(sample.valueMgDl)
            if (CgmGraphHistoryPresentation.isRetired(sample, input.activeIdentity)) {
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = CgmGraphHistoryPresentation.RETIRED_OUTLINE_WIDTH_DP * density
                fill.color =
                    androidx.core.graphics.ColorUtils
                        .setAlphaComponent(palette.dotInRange, CgmGraphHistoryPresentation.RETIRED_ALPHA)
                canvas.drawCircle(x, y, radius, fill)
                fill.style = Paint.Style.FILL
                return@forEach
            }
            val outline = effectiveDotOutlineWidthDp(input.style, isCurrent)?.times(density)
            if (outline != null) {
                fill.color = palette.dotOutline
                canvas.drawCircle(x, y, radius + outline, fill)
            }
            fill.color =
                when (input.thresholds.classify(sample.valueMgDl)) {
                    CgmRangeClass.VERY_LOW -> palette.dotVeryLow
                    CgmRangeClass.LOW -> palette.dotLow
                    CgmRangeClass.HIGH -> palette.dotHigh
                    CgmRangeClass.VERY_HIGH -> palette.dotVeryHigh
                    else -> palette.dotInRange
                }
            canvas.drawCircle(x, y, radius, fill)
        }

        predictions.forEach { series ->
            fill.color =
                when (series.kind) {
                    PredictionKind.IOB -> palette.predictionIob
                    PredictionKind.COB, PredictionKind.ACOB -> palette.predictionCob
                    PredictionKind.UAM -> palette.predictionUam
                    PredictionKind.ZERO_TEMP -> palette.predictionZeroTemp
                }
            series.samples.forEach { sample ->
                canvas.drawCircle(
                    metrics.xFor(input.timeWindow, sample.measuredAtEpochMs),
                    metrics.yFor(sample.valueMgDl),
                    dp(1.8f),
                    fill,
                )
            }
        }

        fill.color = bloodGlucoseColor
        bloodGlucoseMarkers.forEach { marker ->
            canvas.drawCircle(
                metrics.xFor(input.timeWindow, marker.measuredAtEpochMs),
                metrics.yFor(marker.valueMgDl),
                radius,
                fill,
            )
        }

        if (columnX != null) {
            val labelHeight = scaleLabelHeight(input.style, density, scaledDensity)
            val baselineOffset = -(endpointText.ascent() + endpointText.descent()) / 2f
            canvas.drawText(maximumLabel, columnX, 1.15f * labelHeight + baselineOffset, endpointText)
            val preferredBaseline = visual.bottom - 0.75f * labelHeight + baselineOffset
            val minimumInk = endpointText.graphLabelInk(minimumLabel)
            val baselineAboveTimeAxis = visual.bottom - dp(1f) - minimumInk.bottom
            val minimumBaseline =
                when {
                    !input.compactLowRange -> preferredBaseline
                    input.style.timeAxisEnabled && input.style.timeAxisVisible -> baselineAboveTimeAxis
                    else -> {
                        val lowLabelBottom =
                            if (metrics.yScale.includes(input.guideThresholds.lowMgDl) && input.guideThresholds.lowMgDl != scaleMinimum) {
                                targetLabelBaseline(metrics.lowY, false, density, targetText, input.style) + targetText.graphLabelInk(lowLabel).bottom
                            } else {
                                plot.bottom
                            }
                        minOf(baselineAboveTimeAxis, maxOf(plot.bottom, lowLabelBottom) + dp(1f) - minimumInk.top)
                    }
                }
            canvas.drawText(minimumLabel, columnX, minimumBaseline, endpointText)
        } else if (input.style.maximumScaleEnabled) {
            drawMaximumScale(canvas, input, metrics, widthPx, dp(1f), axisText)
        }
        if (input.topLeftLabel.isNotBlank()) {
            val area =
                if (7f * density in metrics.highY..metrics.lowY) {
                    palette.targetArea
                } else if (input.style.rangeBackgroundEnabled && CgmGraphPolicy.rangeExcursion(activeHistory, input.thresholds) == RangeExcursion.HIGH) {
                    palette.highArea
                } else {
                    android.graphics.Color.TRANSPARENT
                }
            axisText.color = graphTextContrast(palette.background, area)
            axisText.textAlign = Paint.Align.LEFT
            canvas.drawText(input.topLeftLabel, maxOf(3f * density, input.style.cornerRadiusDp * density * 0.7f), 7f * density - (axisText.ascent() + axisText.descent()) / 2f, axisText)
        }
        if (input.style.timeAxisEnabled && input.style.timeAxisVisible) drawTimeAxis(canvas, input, metrics, widthPx, heightPx, dp(1f), axisText, line)
        if (history.isEmpty() && predictions.isEmpty() && input.emptyLabel.isNotBlank()) {
            emptyText.color = palette.emptyText
            canvas.drawText(input.emptyLabel, plot.centerX(), plot.centerY() - (emptyText.ascent() + emptyText.descent()) / 2f, emptyText)
        }

        if (input.style.borderEnabled) {
            val borderInset = dp(0.5f)
            line.color = palette.border
            line.strokeWidth = dp(1f)
            line.pathEffect = null
            canvas.drawRoundRect(
                borderInset,
                borderInset,
                widthPx - borderInset,
                heightPx - borderInset,
                (dp(input.style.cornerRadiusDp) - borderInset).coerceAtLeast(0f),
                (dp(input.style.cornerRadiusDp) - borderInset).coerceAtLeast(0f),
                line,
            )
        }
        canvas.restoreToCount(canvasState)
        return metrics.copy(liveX = liveX)
    }

    private fun targetLabelBaseline(y: Float, isHigh: Boolean, density: Float, text: Paint, style: SharedWearCgmGraphStyle): Float =
        if (style.targetLabelsOutsideRange) {
            if (style.scaleEndpointsEnabled) {
                val ink = text.graphLabelInk("0")
                if (isHigh) y - density - ink.bottom else y + density - ink.top
            } else {
                if (isHigh) y - 2f * density - text.descent() else y + 2f * density - text.ascent()
            }
        } else {
            y - (text.ascent() + text.descent()) / 2f
        }

    private fun drawTargetLabel(
        canvas: Canvas,
        label: String?,
        y: Float,
        isHigh: Boolean,
        plotRight: Float,
        widthPx: Int,
        density: Float,
        text: Paint,
        line: Paint,
        tickColor: Int,
        style: SharedWearCgmGraphStyle,
        columnX: Float?,
    ) {
        val spec = GraphAxisLayoutSpec.COMPACT
        val gap = spec.plotToTickGapDp * density
        val tickLength = spec.tickLengthDp * density
        val labelGap = spec.tickToLabelGapDp * density
        line.color = tickColor
        line.strokeWidth = 0.8f * density
        line.pathEffect = null
        val tickStart = plotRight + gap
        val tickEnd = if (style.targetTicksEnabled) tickStart + tickLength else tickStart
        if (style.targetTicksEnabled) canvas.drawLine(tickStart, y, tickEnd, y, line)
        if (label == null) return
        text.textAlign = Paint.Align.LEFT
        val baseline = targetLabelBaseline(y, isHigh, density, text, style)
        val labelX =
            if (style.targetLabelsInsidePlot) {
                plotRight + 2f * density
            } else {
                minOf(
                    tickEnd + if (style.targetTicksEnabled) labelGap else 1.5f * density,
                    widthPx - spec.outerEdgePaddingDp * density - text.measureText(label),
                )
            }
        canvas.drawText(label, columnX ?: labelX, baseline, text)
    }

    private fun drawTimeAxis(
        canvas: Canvas,
        input: SharedWearCgmGraphInput,
        metrics: SharedWearCgmGraphMetrics,
        widthPx: Int,
        heightPx: Int,
        oneDp: Float,
        text: Paint,
        line: Paint,
    ) {
        text.color = input.palette.axisText
        line.color = input.palette.axisTick
        line.strokeWidth = 0.8f * oneDp
        line.pathEffect = null
        val clock = if (input.absoluteTimeAxis) java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()) else null
        RelativeGraphTimeAxis
            .ticks(
                input.timeWindow.startEpochMs,
                input.timeWindow.endEpochMs,
                input.nowEpochMs,
            ).forEach { tick ->
                if (tick.hoursBack > 0 && tick.timestampEpochMs <= input.timeWindow.startEpochMs + 30_000L) return@forEach
                val x = metrics.xFor(input.timeWindow, tick.timestampEpochMs)
                line.color = if (tick.hoursBack == 0) input.palette.nowLine else input.palette.axisTick
                text.textAlign = if (tick.hoursBack == 0) Paint.Align.RIGHT else Paint.Align.CENTER
                val labelX = if (tick.hoursBack == 0) minOf(widthPx - 3f * oneDp, x) else x
                val spec = GraphAxisLayoutSpec.COMPACT
                val tickStart = metrics.plot.bottom + spec.plotToTickGapDp * oneDp
                val tickEnd = tickStart + spec.tickLengthDp * oneDp
                // The live position is marked like every other axis value: a short solid tick at the
                // exact X of the former full-height Now line. Label alignment must not move the tick.
                val bold = tick.hoursBack == 0 || input.style.timeHoursBold
                SystemTypography.apply(text, bold)
                (if (bold) input.style.boldTypeface else input.style.regularTypeface)?.let { text.typeface = it }
                val baseline = tickEnd + spec.tickToLabelGapDp * oneDp - text.ascent()
                val bottomInset = input.style.timeAxisBottomInsetDp
                val labelBaseline =
                    if (bottomInset == null) {
                        minOf(heightPx - spec.outerEdgePaddingDp * oneDp, baseline)
                    } else {
                        heightPx - bottomInset * oneDp - text.descent()
                    }
                val shift = if (bottomInset == null) 0f else labelBaseline - baseline
                canvas.drawLine(x, tickStart + shift, x, tickEnd + shift, line)
                canvas.drawText(clock?.format(java.util.Date(tick.timestampEpochMs)) ?: tick.label, labelX, labelBaseline, text)
            }
    }

    private fun drawMaximumScale(
        canvas: Canvas,
        input: SharedWearCgmGraphInput,
        metrics: SharedWearCgmGraphMetrics,
        widthPx: Int,
        oneDp: Float,
        text: Paint,
    ) {
        val label = input.glucoseLabel(metrics.yScale.bounds.maximum)
        val layout = wearMaximumScaleLayout(metrics, widthPx, oneDp, text.measureText(label), input.style)
        val baseline = layout.centerY - (text.ascent() + text.descent()) / 2f
        text.color = input.palette.axisText
        text.textAlign = Paint.Align.LEFT
        val collidesWithHigh =
            metrics.yScale.includes(input.guideThresholds.highMgDl) &&
                metrics.highY - 2f * oneDp - (text.descent() - text.ascent()) < baseline + text.descent()
        val x = if (collidesWithHigh) layout.labelX - text.measureText(label) - 3f * oneDp else layout.labelX
        canvas.drawText(label, x, baseline, text)
    }
}
