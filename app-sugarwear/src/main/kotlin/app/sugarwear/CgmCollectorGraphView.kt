package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewOutlineProvider
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.model.RelativeGraphTimeAxis
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.uishared.GraphBloodGlucoseMarker
import app.sugarlicious.uishared.SharedWearCgmGraphInput
import app.sugarlicious.uishared.SharedWearCgmGraphRenderer
import app.sugarlicious.uishared.graphTextContrast

internal fun cgmCollectorGraphWindow(
    nowEpochMs: Long,
    graphHours: Int,
): GraphTimeWindow = GraphTimeWindow.live(nowEpochMs, graphHours * RelativeGraphTimeAxis.HOUR_MS)

@SuppressLint("DrawAllocation")
internal class CgmCollectorGraphView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : View(context, attrs) {
        var onHeaderColorChanged: ((Int) -> Unit)? = null
        private var headerColor: Int? = null

        private val density = resources.displayMetrics.density
        private val directSettings by lazy { CgmDirectToWatchSettingsStore(context) }
        private val appearanceStore by lazy { CgmAppearanceStore(context) }
        private var bloodGlucoseMarkers = emptyList<GraphBloodGlucoseMarker>()
        private val calibrationState by lazy { G7CalibrationStateStore(context) }
        private val calibrationPreferences by lazy { context.getSharedPreferences(G7_CALIBRATION_STATE_PREFERENCES, Context.MODE_PRIVATE) }
        private var outlineReading: CgmReading? = null
        private val calibrationListener =
            SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                val input = boundInput
                val suppress = calibrationState.hideOutline(outlineReading)
                if (input != null && input.style.suppressCurrentDotOutline != suppress) {
                    boundInput = input.copy(style = input.style.copy(suppressCurrentDotOutline = suppress))
                    invalidate()
                }
            }

        fun setFingersticks(entries: List<FingerstickEntry>) {
            bloodGlucoseMarkers =
                entries.mapNotNull { entry ->
                    val value = entry.value.toDoubleOrNull() ?: return@mapNotNull null
                    val valueMgDl = if (entry.unit.equals("mmol/l", ignoreCase = true)) value * 18.0 else value
                    GraphBloodGlucoseMarker(entry.measuredAt, valueMgDl)
                }
            boundInput = boundInput?.copy(bloodGlucoseMarkers = bloodGlucoseMarkers)
            invalidate()
        }

        private var boundInput: SharedWearCgmGraphInput? = null
        private var outlineRadiusPx = 0f

        init {
            outlineProvider =
                object : ViewOutlineProvider() {
                    override fun getOutline(
                        view: View,
                        outline: Outline,
                    ) {
                        if (view.width > 0 && view.height > 0) {
                            outline.setRoundRect(
                                0,
                                0,
                                view.width,
                                view.height,
                                outlineRadiusPx,
                            )
                        }
                    }
                }
            clipToOutline = true
        }

        override fun onSizeChanged(
            w: Int,
            h: Int,
            oldw: Int,
            oldh: Int,
        ) {
            super.onSizeChanged(w, h, oldw, oldh)
            invalidateOutline()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            calibrationPreferences.registerOnSharedPreferenceChangeListener(calibrationListener)
        }

        override fun onDetachedFromWindow() {
            calibrationPreferences.unregisterOnSharedPreferenceChangeListener(calibrationListener)
            super.onDetachedFromWindow()
        }

        fun bind(
            readings: List<CgmReading>,
            palette: CgmAppearancePalette,
            graphHours: Int,
            nowEpochMs: Long? = null,
            activeHistoryIdentity: Pair<String, String>? = null,
            historical: Boolean = false,
        ) {
            val now = nowEpochMs ?: System.currentTimeMillis()
            val alarms = CgmAlarmSettingsStore.readActive(context, now)
            val defaults = CgmThresholds.DEFAULT
            val low = alarms.ruleFor(SugarWearAlarmType.LOW).thresholdMgDl
            val high = alarms.ruleFor(SugarWearAlarmType.HIGH).thresholdMgDl
            val guides =
                defaults
                    .copy(
                        lowMgDl = low,
                        highMgDl = high,
                        veryLowMgDl = minOf(defaults.veryLowMgDl, low - 1),
                        veryHighMgDl = maxOf(defaults.veryHighMgDl, high + 1),
                    ).takeIf { it.isValid } ?: defaults
            val cornerRadiusDp = directSettings.graphStyle().cornerRadiusDp
            val latestLive =
                readings
                    .asSequence()
                    .filter { it.origin == app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE }
                    .maxByOrNull { it.receivedAtEpochMs }
            outlineReading = latestLive.takeUnless { historical }
            val graphStyle = appearanceStore.inAppGraphStyle()
            val hideCurrentOutline = calibrationState.hideOutline(outlineReading)
            val input =
                cgmSharedGraphInput(
                    readings,
                    palette,
                    directSettings,
                    graphHours,
                    now,
                    styleOverride = graphStyle.copy(suppressCurrentDotOutline = hideCurrentOutline),
                    activeIdentity = activeHistoryIdentity?.let { CgmGraphSensorIdentity(DataSourceId.DEXCOM_G7_WATCH, it.first, it.second) },
                ).copy(
                    compactLowRange = true,
                    guideThresholds = guides,
                    bloodGlucoseMarkers = bloodGlucoseMarkers,
                    absoluteTimeAxis = historical,
                    bloodGlucoseMarkerCornerRadiusDp = cornerRadiusDp,
                )
            val radius = cornerRadiusDp * density
            if (radius != outlineRadiusPx) {
                outlineRadiusPx = radius
                invalidateOutline()
            }
            if (input != boundInput) {
                boundInput = input
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val input = boundInput ?: return
            val metrics =
                SharedWearCgmGraphRenderer.render(
                    canvas,
                    width,
                    height,
                    density,
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics),
                    input,
                ) ?: return
            // Match the surface underneath the centre of the scale/age control.
            val labelY = (CgmGraphOverlayStyle.INSET_DP + CgmGraphOverlayStyle.MIN_HEIGHT_DP / 2f) * density
            val area =
                if (labelY in metrics.yFor(CgmThresholds.DEFAULT_HIGH_MG_DL)..metrics.yFor(CgmThresholds.DEFAULT_LOW_MG_DL)) {
                    input.palette.targetArea
                } else {
                    Color.TRANSPARENT
                }
            val color = graphTextContrast(input.palette.background, area)
            if (headerColor != color) {
                headerColor = color
                onHeaderColorChanged?.invoke(color)
            }
        }
    }
