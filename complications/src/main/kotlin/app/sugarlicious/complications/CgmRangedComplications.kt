package app.sugarlicious.complications

import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ColorRamp
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.CountUpTimeReference
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.TimeDifferenceComplicationText
import androidx.wear.watchface.complications.data.TimeDifferenceStyle
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingTimelineComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.TimeInterval
import androidx.wear.watchface.complications.datasource.TimelineEntry
import app.sugarlicious.model.CgmPresentationPolicy
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.ComplicationPresentationFormatter
import app.sugarlicious.model.Freshness
import app.sugarlicious.model.FreshnessPolicy
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.TherapyDisplayFormatter
import app.sugarlicious.model.TherapyDisplayState
import app.sugarlicious.model.WatchfacePreview
import app.sugarlicious.sensor.protocol.CgmReconnectScheduler
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private const val DELTA_LIMIT = 10f
private const val MINUTE_MS = 60_000L
private const val AGE_TICK_MS = MINUTE_MS / 2
private val ageLimitMinutes = CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS / MINUTE_MS.toFloat()

// Short complication fields have a seven-character budget. The watch faces expand this marker.
internal fun deltaComplicationWireText(text: String): String =
    if (text == ComplicationPresentationFormatter.DELTA_SIGNAL_LOSS) "Signalv" else text

class CgmDeltaRangedComplication : TrackedTimelineComplicationService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData = cgmDeltaProgress(this, WatchfacePreview.DELTA)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline {
        ActiveProviderUpdates.activate(this, javaClass, request.complicationInstanceId)
        val now = System.currentTimeMillis()
        val state = DirectSensorReadingResolver.resolveWatchDirect(this, now)
        return cgmDeltaTimeline(this, state, now, DirectToWatchActions.collector(this))
    }
}

internal fun pulseDeltaAge(
    context: Context,
    state: TherapyDisplayState?,
    nowMs: Long,
    preview: Boolean = false,
): Pair<ComplicationText, ComplicationText> {
    val value = cgmDeltaForState(context, state, nowMs)
    val measuredAt =
        state
            ?.glucose
            ?.takeIf { it.quality == CgmQuality.VALID }
            ?.measuredAtEpochMs
            ?.takeIf { it in 1..nowMs }
    val age =
        if (preview) {
            PlainComplicationText.Builder("${WatchfacePreview.AGE_MINUTES} Min.").build()
        } else {
            measuredAt?.let {
                TimeDifferenceComplicationText
                    .Builder(
                        TimeDifferenceStyle.SHORT_SINGLE_UNIT,
                        CountUpTimeReference(Instant.ofEpochMilli(it)),
                    ).setMinimumTimeUnit(TimeUnit.MINUTES)
                    .setDisplayAsNow(false)
                    .build()
            } ?: PlainComplicationText.Builder("–").build()
        }
    return requireNotNull(value.text) to age
}

abstract class TrackedTimelineComplicationService : SuspendingTimelineComplicationDataSourceService() {
    override fun onComplicationActivated(complicationInstanceId: Int, type: ComplicationType) {
        super.onComplicationActivated(complicationInstanceId, type)
        ActiveProviderUpdates.activate(this, javaClass, complicationInstanceId)
    }

    override fun onComplicationDeactivated(complicationInstanceId: Int) {
        ActiveProviderUpdates.deactivate(this, javaClass, complicationInstanceId)
        super.onComplicationDeactivated(complicationInstanceId)
    }
}

class CgmValueAgeRangedComplication : TrackedTimelineComplicationService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData = cgmAgeProgress(this, WatchfacePreview.AGE_MINUTES * MINUTE_MS)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationDataTimeline {
        ActiveProviderUpdates.activate(this, javaClass, request.complicationInstanceId)
        val now = System.currentTimeMillis()
        val reading = DirectSensorReadingResolver.resolveWatchDirect(this, now)?.glucose
        val measuredAt = reading?.takeIf { it.quality == CgmQuality.VALID }?.measuredAtEpochMs
        return cgmAgeTimeline(this, measuredAt, now, DirectToWatchActions.collector(this))
    }
}

internal fun cgmDeltaTimeline(context: Context, state: TherapyDisplayState?, nowMs: Long, tap: PendingIntent? = null): ComplicationDataTimeline {
    val current = cgmDeltaForState(context, state, nowMs, tap)
    val measuredAt = state?.glucose?.measuredAtEpochMs
    val freshness = TherapyDisplayFormatter.freshness(state, nowMs)
    if (measuredAt == null || measuredAt !in 1..nowMs || freshness in setOf(Freshness.NO_DATA, Freshness.ERROR, Freshness.SIGNAL_LOSS)) {
        return ComplicationDataTimeline(current, emptyList())
    }

    val delayedAt = measuredAt + FreshnessPolicy.CURRENT_MAX_MS + 1
    val signalLossAt = measuredAt + CgmPresentationPolicy.SIGNAL_LOSS_AFTER_MS
    val entries =
        listOf(delayedAt, signalLossAt, Long.MAX_VALUE)
            .zipWithNext()
            .filter { (_, end) -> end > nowMs }
            .map { (start, end) ->
                TimelineEntry(
                    TimeInterval(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end)),
                    cgmDeltaForState(context, state, start, tap),
                )
            }
    return ComplicationDataTimeline(current, entries)
}

internal fun cgmAgeTimeline(context: Context, measuredAtMs: Long?, nowMs: Long, tap: PendingIntent? = null): ComplicationDataTimeline {
    if (measuredAtMs == null || measuredAtMs !in 1..nowMs) {
        return ComplicationDataTimeline(NoDataComplicationData(), emptyList())
    }
    val interval = CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS
    val age = nowMs - measuredAtMs
    val current = cgmAgeProgress(context, age, tap = tap)
    if (age >= interval) return ComplicationDataTimeline(current, emptyList())

    // Wear OS selects the appropriate half-minute entry when the face is drawn.
    val measuredAt = Instant.ofEpochMilli(measuredAtMs)
    val entries =
        (0L until interval step AGE_TICK_MS).map { offset ->
            TimelineEntry(
                TimeInterval(measuredAt.plusMillis(offset), measuredAt.plusMillis(offset + AGE_TICK_MS)),
                cgmAgeProgress(context, offset, tap = tap),
            )
        }
    val completed =
        TimelineEntry(
            TimeInterval(measuredAt.plusMillis(interval), Instant.ofEpochMilli(Long.MAX_VALUE)),
            cgmAgeProgress(context, interval, minimumAge = true, tap = tap),
        )
    return ComplicationDataTimeline(current, entries + completed)
}

internal fun cgmDeltaForState(context: Context, state: TherapyDisplayState?, nowMs: Long, tap: PendingIntent? = null): RangedValueComplicationData {
    val reading = state?.glucose
    if (reading == null || reading.measuredAtEpochMs !in 1..nowMs || !TherapyDisplayFormatter.isGlucoseDisplayable(state, nowMs)) {
        return cgmDeltaProgress(context, null, tap = tap)
    }
    return cgmDeltaProgress(context, reading.deltaMgDl, TherapyDisplayFormatter.freshness(state, nowMs), reading.displayUnit, tap)
}

internal fun cgmDeltaProgress(
    context: Context,
    deltaMgDl: Double?,
    freshness: Freshness = Freshness.CURRENT,
    unit: GlucoseUnit = GlucoseUnit.MG_DL,
    tap: PendingIntent? = null,
): RangedValueComplicationData {
    val delta = deltaMgDl?.takeIf { it.isFinite() && freshness != Freshness.SIGNAL_LOSS }
    val rounded = delta?.roundToInt()
    val signed =
        if (unit == GlucoseUnit.MMOL_L) {
            delta?.let { TherapyDisplayFormatter.signedDelta(it, unit).replace('.', ',') }
        } else {
            rounded?.let { if (it > 0) "+$it" else it.toString() }
        }
    val text = ComplicationPresentationFormatter.deltaText(signed, freshness)
    val status = TherapyDisplayFormatter.freshnessLabel(freshness)
    val description =
        when {
            freshness == Freshness.SIGNAL_LOSS -> text
            signed == null -> "Glukose-Delta nicht verfügbar"
            else -> "Glukose-Delta $signed ${if (unit == GlucoseUnit.MMOL_L) "mmol/L" else "mg/dL"} – $status"
        }
    return RangedValueComplicationData
        .Builder(
            rounded?.toFloat()?.coerceIn(-DELTA_LIMIT, DELTA_LIMIT) ?: 0f,
            -DELTA_LIMIT,
            DELTA_LIMIT,
            PlainComplicationText.Builder(description).build(),
        ).setText(PlainComplicationText.Builder(deltaComplicationWireText(text)).build())
        .setTitle(PlainComplicationText.Builder("Delta").build())
        .setMonochromaticImage(metadataIcon(context, R.drawable.ic_delta))
        .setColorRamp(ColorRamp(intArrayOf(if (delta == null) NativeProgressColors.UNAVAILABLE else NativeProgressColors.HIGH), false))
        .setTapAction(tap)
        .build()
}

internal fun cgmAgeProgress(context: Context, ageMs: Long?, minimumAge: Boolean = false, tap: PendingIntent? = null): ComplicationData {
    if (ageMs == null || ageMs < 0L) return NoDataComplicationData()
    val minutes = ageMs / MINUTE_MS
    val description = if (minimumAge) "Glukosewert vor mindestens $minutes Minuten" else "Glukosewert vor $minutes Minuten"
    val text = if (minimumAge) "${minutes}m+" else "${minutes}m"
    return RangedValueComplicationData
        .Builder(
            (ageMs / MINUTE_MS.toFloat()).coerceAtMost(ageLimitMinutes),
            0f,
            ageLimitMinutes,
            PlainComplicationText.Builder(description).build(),
        ).setText(PlainComplicationText.Builder(text).build())
        .setTitle(PlainComplicationText.Builder("Alter").build())
        .setMonochromaticImage(metadataIcon(context, R.drawable.ic_clock))
        .setColorRamp(ColorRamp(intArrayOf(NativeProgressColors.LOW), false))
        .setTapAction(tap)
        .build()
}

private fun metadataIcon(context: Context, drawable: Int): MonochromaticImage {
    val icon = Icon.createWithResource(context, drawable)
    return MonochromaticImage.Builder(icon).setAmbientImage(icon).build()
}
