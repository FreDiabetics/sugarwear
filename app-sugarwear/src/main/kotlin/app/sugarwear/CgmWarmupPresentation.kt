package app.sugarwear

import android.content.Context
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState

internal sealed interface CgmWarmupPresentation {
    data object NotWarmingUp : CgmWarmupPresentation

    data object UnknownRemainingTime : CgmWarmupPresentation

    data class CountingDown(
        val remainingMinutes: Long,
        val nextUpdateEpochMs: Long,
    ) : CgmWarmupPresentation

    data object AwaitingFirstReading : CgmWarmupPresentation
}

internal fun CgmWarmupPresentation.title(context: Context): String =
    context.getString(
        if (this == CgmWarmupPresentation.AwaitingFirstReading) R.string.cgm_warmup_awaiting_reading else R.string.cgm_warmup_title,
    )

internal object CgmWarmupPolicy {
    private const val MINUTE_MS = 60_000L
    private const val STEP_MINUTES = 5L
    const val STEP_MS = STEP_MINUTES * MINUTE_MS
    private const val G7_WARMUP_DURATION_MS = 30L * MINUTE_MS
    const val G7_FIRST_READING_DELAY_MS = G7_WARMUP_DURATION_MS + STEP_MS

    fun evaluate(
        state: CgmPersistedState,
        lastValidReading: CgmReading?,
        nowEpochMs: Long,
    ): CgmWarmupPresentation =
        evaluate(
            state.sensor,
            latestOverviewGlucoseReading(state, lastValidReading, nowEpochMs),
            state.collectorEnabled,
            nowEpochMs,
        )

    fun evaluate(
        sensor: CgmSensor?,
        reading: CgmReading?,
        collectorEnabled: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CgmWarmupPresentation {
        if (sensor == null || !collectorEnabled) return CgmWarmupPresentation.NotWarmingUp
        if (sensor.state != CgmSensorState.WARMUP) return CgmWarmupPresentation.NotWarmingUp

        val validReadingAvailable =
            reading != null &&
                reading.status == CgmReadingStatus.VALID &&
                reading.sensorId == sensor.sensorId &&
                (sensor.sessionId == null || sensor.sessionId == reading.sessionId) &&
                !reading.displayOnly &&
                reading.glucoseMgDl.isFinite() &&
                reading.timestampEpochMs in (sensor.sensorStartEpochMs ?: 1L)..nowEpochMs
        if (validReadingAvailable) return CgmWarmupPresentation.NotWarmingUp

        val startMs = sensor.sensorStartEpochMs
        if (startMs == null || startMs <= 0L || startMs > nowEpochMs + STEP_MS) {
            return CgmWarmupPresentation.UnknownRemainingTime
        }

        val firstReadingAt = startMs + G7_FIRST_READING_DELAY_MS
        if (nowEpochMs >= firstReadingAt) return CgmWarmupPresentation.AwaitingFirstReading

        val elapsedSteps = (nowEpochMs - startMs).coerceAtLeast(0L) / STEP_MS
        val remainingMinutes = (G7_WARMUP_DURATION_MS / MINUTE_MS - elapsedSteps * STEP_MINUTES).coerceAtLeast(STEP_MINUTES)
        val nextUpdate = if (remainingMinutes == STEP_MINUTES) firstReadingAt else startMs + (elapsedSteps + 1L) * STEP_MS
        return CgmWarmupPresentation.CountingDown(remainingMinutes, nextUpdate)
    }
}
