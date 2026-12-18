package app.sugarwear

import android.content.Context
import app.sugarlicious.model.CanonicalCgmHistory
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.TherapyDisplayFormatter
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.uishared.GraphBloodGlucoseMarker
import app.sugarlicious.uishared.SharedWearCgmGraphInput
import app.sugarlicious.uishared.SharedWearCgmGraphPalette
import app.sugarlicious.uishared.SharedWearCgmGraphStyle

/** Geometry shared by the scale control and its background contrast sample.
 * 12dp clears the rounded graph corner without changing the plot geometry.
 */
internal object CgmGraphOverlayStyle {
    const val INSET_DP = 12
    const val HORIZONTAL_PADDING_DP = 10
    const val MIN_HEIGHT_DP = 36
}

internal const val CGM_OVERVIEW_GRAPH_HEIGHT_DP = 150
internal const val CGM_OVERVIEW_HORIZONTAL_INSET_DP = 18

internal fun cgmGraphAlarmGuides(alarms: SugarWearAlarmSettings): CgmThresholds {
    val defaults = CgmThresholds.DEFAULT
    val low = alarms.ruleFor(SugarWearAlarmType.LOW).thresholdMgDl
    val high = alarms.ruleFor(SugarWearAlarmType.HIGH).thresholdMgDl
    return defaults
        .copy(
            lowMgDl = low,
            highMgDl = high,
            veryLowMgDl = minOf(defaults.veryLowMgDl, low - 1),
            veryHighMgDl = maxOf(defaults.veryHighMgDl, high + 1),
        ).takeIf(CgmThresholds::isValid) ?: defaults
}

internal fun cgmGraphLatestLive(readings: List<CgmReading>): CgmReading? =
    readings.asSequence().filter { it.origin == CgmReadingOrigin.LIVE }.maxByOrNull { it.receivedAtEpochMs }

internal fun cgmGraphFingerstickMarkers(entries: List<FingerstickEntry>): List<GraphBloodGlucoseMarker> =
    entries.mapNotNull { entry ->
        val value = entry.value.toDoubleOrNull() ?: return@mapNotNull null
        val valueMgDl = if (entry.unit.equals("mmol/l", ignoreCase = true)) value * 18.0 else value
        GraphBloodGlucoseMarker(entry.measuredAt, valueMgDl)
    }

internal fun cgmGraphHistoryIdentity(identity: Pair<String, String>?): CgmGraphSensorIdentity? =
    identity?.let { CgmGraphSensorIdentity(DataSourceId.DEXCOM_G7_WATCH, it.first, it.second) }

internal fun cgmGraphHeader(
    context: Context,
    graphHours: Int,
    latest: CgmReading?,
    now: Long,
    unit: GlucoseUnit = GlucoseUnit.MG_DL,
): String = context.getString(R.string.cgm_graph_period_hours, graphHours) + cgmGraphReadingSuffix(latest, now, unit)

internal fun cgmGraphGlucoseLabel(context: Context, valueMgDl: Int, unit: GlucoseUnit): String =
    context.getString(
        R.string.cgm_graph_maximum_option,
        cgmGlucoseNumber(valueMgDl.toDouble(), unit),
        unit.label,
    )

/** Shared SugarWear adapter. Both the in-app Canvas and Graph Tile use this exact input. */
internal fun cgmSharedGraphInput(
    readings: List<CgmReading>,
    palette: CgmAppearancePalette,
    settings: CgmDirectToWatchSettingsStore,
    graphHours: Int,
    nowEpochMs: Long,
    emptyLabel: String = "",
    styleOverride: SharedWearCgmGraphStyle? = null,
    outsideClipColor: Int? = null,
    topLeftLabel: String = "",
    activeIdentity: app.sugarlicious.model.CgmGraphSensorIdentity? = null,
    maximumMgDl: Int = settings.graphMaximumMgDl(),
    displayUnit: app.sugarlicious.model.GlucoseUnit = settings.glucoseUnit(),
    thresholds: app.sugarlicious.model.CgmThresholds = settings.thresholds(),
    guideThresholds: CgmThresholds = thresholds,
    bloodGlucoseMarkers: List<GraphBloodGlucoseMarker> = emptyList(),
    historical: Boolean = false,
): SharedWearCgmGraphInput {
    val colors =
        settings.graphColors().copy(
            graphBackground = palette.argb(CgmAppearanceRole.GRAPH_BACKGROUND),
            rangeLow = palette.argb(CgmAppearanceRole.GRAPH_LOW_AREA),
            rangeInRange = palette.argb(CgmAppearanceRole.GRAPH_TARGET_AREA),
            rangeHigh = palette.argb(CgmAppearanceRole.GRAPH_HIGH_AREA),
            cgmLow = palette.argb(CgmAppearanceRole.GRAPH_DOT_LOW),
            cgmInRange = palette.argb(CgmAppearanceRole.GRAPH_DOT_IN_RANGE),
            cgmHigh = palette.argb(CgmAppearanceRole.GRAPH_DOT_HIGH),
            cgmVeryLow = palette.argb(CgmAppearanceRole.GRAPH_DOT_LOW),
            cgmVeryHigh = palette.argb(CgmAppearanceRole.GRAPH_DOT_HIGH),
            divider = palette.argb(CgmAppearanceRole.GRAPH_TILE_BORDER),
            border = palette.argb(CgmAppearanceRole.GRAPH_TILE_BORDER),
            highLine = palette.argb(CgmAppearanceRole.GRAPH_HIGH_LINE),
            lowLine = palette.argb(CgmAppearanceRole.GRAPH_LOW_LINE),
            axisLabel = palette.argb(CgmAppearanceRole.GRAPH_AXIS_TEXT),
            axisTick = palette.argb(CgmAppearanceRole.GRAPH_GRID),
            outline = palette.argb(CgmAppearanceRole.GRAPH_DOT_OUTLINE),
        )
    val hours = graphHours.takeIf { it in CgmDirectToWatchSettingsStore.HOUR_OPTIONS } ?: 3
    val history = CanonicalCgmHistory.merge(normalizeCgmGraphHistory(readings).map(CgmReading::toCgmGraphSample), nowEpochMs, windowMs = hours * 60L * 60_000L, maxPoints = 2000)
    return SharedWearCgmGraphInput(
        history = history,
        activeIdentity =
            activeIdentity ?: app.sugarlicious.model.CgmGraphHistoryPresentation
                .latestIdentity(history),
        timeWindow = cgmCollectorGraphWindow(nowEpochMs, hours),
        nowEpochMs = nowEpochMs,
        thresholds = thresholds,
        palette =
            SharedWearCgmGraphPalette(
                background = colors.graphBackground,
                targetArea = colors.rangeInRange,
                highArea = colors.rangeHigh,
                lowArea = colors.rangeLow,
                highLine = colors.highLine,
                lowLine = colors.lowLine,
                dotHigh = colors.cgmHigh,
                dotInRange = colors.cgmInRange,
                dotLow = colors.cgmLow,
                dotVeryHigh = colors.cgmVeryHigh,
                dotVeryLow = colors.cgmVeryLow,
                dotOutline = colors.outline,
                axisText = colors.axisLabel,
                axisTick = colors.axisTick,
                nowLine = colors.nowLine,
                border = colors.border,
                predictionIob = colors.predictionIob,
                predictionCob = colors.predictionCob,
                predictionUam = colors.predictionUam,
                predictionZeroTemp = colors.predictionZeroTemp,
                targetText = colors.targetValue,
                emptyText = colors.signalLoss,
            ),
        style =
            (styleOverride ?: settings.graphStyle()).copy(
                maximumScaleEnabled = true,
                dotOutlineWidthDp = 0.95f,
                historicalDotOutlineWidthDp = 0.95f,
                currentDotOutlineWidthDp = 0.95f,
            ),
        maximumMgDl = maximumMgDl,
        displayUnit = displayUnit,
        decimalSeparator = ',',
        emptyLabel = emptyLabel,
        topLeftLabel = topLeftLabel,
        outsideClipColor = outsideClipColor ?: colors.graphBackground,
        compactLowRange = true,
        guideThresholds = guideThresholds,
        bloodGlucoseMarkers = bloodGlucoseMarkers,
        absoluteTimeAxis = historical,
        bloodGlucoseMarkerCornerRadiusDp = settings.graphStyle().cornerRadiusDp,
    )
}

internal fun cgmGraphReadingSuffix(reading: CgmReading?, now: Long, unit: GlucoseUnit): String {
    if (reading == null || reading.status != CgmReadingStatus.VALID || reading.displayOnly || reading.timestampEpochMs > now) return ""
    val age = TherapyDisplayFormatter.ageMinutes(reading.timestampEpochMs, now)
    val delta = TherapyDisplayFormatter.signedDelta(reading.deltaMgDl?.takeIf(Double::isFinite), unit).replace('.', ',')
    return listOf(age, delta).filter(String::isNotBlank).joinToString(separator = " · ", prefix = " · ")
}

internal fun normalizeCgmLocalHistory(source: List<CgmReading>): List<CgmReading> {
    val valid = source.filter { it.status == CgmReadingStatus.VALID }
    val newest = valid.maxByOrNull(CgmReading::timestampEpochMs)
    val sameSession =
        newest
            ?.let { latest ->
                valid.filter { it.sensorId == latest.sensorId && it.sessionId == latest.sessionId }
            }.orEmpty()

    return sameSession
        .groupBy { reading -> Triple(reading.sensorId, reading.sessionId, reading.timestampEpochMs) }
        .values
        .map { duplicates ->
            duplicates.maxWithOrNull(
                compareBy<CgmReading> { if (it.origin == CgmReadingOrigin.LIVE) 1 else 0 }
                    .thenBy(CgmReading::receivedAtEpochMs),
            ) ?: duplicates.first()
        }.sortedBy(CgmReading::timestampEpochMs)
}

internal fun normalizeCgmGraphHistory(readings: List<CgmReading>): List<CgmReading> =
    readings
        .groupBy { it.sensorId to it.sessionId }
        .values
        .flatMap(::normalizeCgmLocalHistory)
        .sortedBy(CgmReading::timestampEpochMs)

internal fun CgmReading.toCgmGraphSample() =
    GlucoseSample(
        valueMgDl = glucoseMgDl,
        measuredAtEpochMs = timestampEpochMs,
        source = source,
        sensorId = sensorId,
        sessionId = sessionId,
        sequenceNumber = sequenceNumber,
        receivedAtEpochMs = receivedAtEpochMs,
        quality = CgmQuality.VALID,
    )
