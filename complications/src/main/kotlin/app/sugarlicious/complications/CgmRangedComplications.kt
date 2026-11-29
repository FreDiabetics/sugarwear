package app.sugarlicious.complications

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.FreshnessPolicy
import app.sugarlicious.sensor.protocol.CgmReconnectScheduler
import kotlin.math.roundToInt

private const val DELTA_LIMIT = 10f
private const val MINUTE_MS = 60_000L
private val ageLimitMinutes = CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS / MINUTE_MS.toFloat()

class CgmDeltaRangedComplication : TrackedComplicationService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData = cgmDeltaProgress(5.0)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        ActiveProviderUpdates.activate(this, javaClass, request.complicationInstanceId)
        val now = System.currentTimeMillis()
        val reading = DirectSensorReadingResolver.resolveWatchDirect(this, now)?.glucose
        val delta = reading?.takeIf { it.quality == CgmQuality.VALID && now - it.measuredAtEpochMs in 0..FreshnessPolicy.CURRENT_MAX_MS }?.deltaMgDl
        return cgmDeltaProgress(delta)
    }
}

class CgmValueAgeRangedComplication : TrackedComplicationService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData = cgmAgeProgress(2 * MINUTE_MS)

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        ActiveProviderUpdates.activate(this, javaClass, request.complicationInstanceId)
        val now = System.currentTimeMillis()
        val reading = DirectSensorReadingResolver.resolveWatchDirect(this, now)?.glucose
        val age = reading?.takeIf { it.quality == CgmQuality.VALID && it.measuredAtEpochMs > 0L }?.let { now - it.measuredAtEpochMs }
        return cgmAgeProgress(age)
    }
}

internal fun cgmDeltaProgress(deltaMgDl: Double?): ComplicationData {
    if (deltaMgDl == null || !deltaMgDl.isFinite()) return NoDataComplicationData()
    val rounded = deltaMgDl.roundToInt()
    val signed = if (rounded > 0) "+$rounded" else rounded.toString()
    return RangedValueComplicationData
        .Builder(
            deltaMgDl.coerceIn(-DELTA_LIMIT.toDouble(), DELTA_LIMIT.toDouble()).toFloat(),
            -DELTA_LIMIT,
            DELTA_LIMIT,
            PlainComplicationText.Builder("Glukose-Delta $signed mg/dL").build(),
        ).setText(PlainComplicationText.Builder(signed).build())
        .setTitle(PlainComplicationText.Builder("Delta").build())
        .build()
}

internal fun cgmAgeProgress(ageMs: Long?): ComplicationData {
    if (ageMs == null || ageMs < 0L) return NoDataComplicationData()
    val minutes = ageMs / MINUTE_MS
    return RangedValueComplicationData
        .Builder(
            (ageMs / MINUTE_MS.toFloat()).coerceAtMost(ageLimitMinutes),
            0f,
            ageLimitMinutes,
            PlainComplicationText.Builder("Glukosewert vor $minutes Minuten").build(),
        ).setText(PlainComplicationText.Builder("${minutes}m").build())
        .setTitle(PlainComplicationText.Builder("Alter").build())
        .build()
}
