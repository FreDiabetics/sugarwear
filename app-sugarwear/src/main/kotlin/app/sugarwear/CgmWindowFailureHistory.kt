package app.sugarwear

import android.content.Context
import app.sugarlicious.sensor.protocol.CgmGapRecoveryState
import app.sugarlicious.sensor.protocol.CollectorCycleClassification
import app.sugarlicious.sensor.protocol.CollectorExpectedWindow
import app.sugarlicious.sensor.protocol.DirectConnectResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class CgmWindowFailureEvidence(
    val windowId: String,
    val expectedAt: Long,
    val wakeScheduledAt: Long?,
    val alarmDeliveredAt: Long?,
    val collectorStartedAt: Long?,
    val bleResult: DirectConnectResult?,
    val gattAttempts: Int,
    val gatt133Count: Int,
    val gatt133ExtraAttemptOutcome: String?,
    val liveOutcome: CollectorCycleClassification,
    val failedAt: Long,
    val recoveryState: CgmGapRecoveryState,
    val backfillOutcome: String?,
    val backfillResponseAt: Long?,
    val backfillStoredAt: Long?,
    val recoveredMeasuredAt: Long?,
)

/** Compact evidence survives eviction of detailed attempts and of completed ledger windows. */
internal class CgmWindowFailureHistory(
    context: Context,
    private val json: Json,
) {
    private val preferences = context.getSharedPreferences("g7_window_failure_evidence", Context.MODE_PRIVATE)

    fun record(changed: List<CollectorExpectedWindow>, retained: List<CollectorExpectedWindow>) {
        val initialized = preferences.getBoolean(KEY_INITIALIZED, false)
        val windows = if (initialized) changed else retained
        val now = System.currentTimeMillis()
        val cutoff = now - RETENTION_MS
        val prune = now >= preferences.getLong(KEY_NEXT_PRUNE, 0)
        if (windows.isEmpty() && initialized && !prune) return

        val edit = preferences.edit()
        var dirty = !initialized || prune
        if (!initialized) edit.putBoolean(KEY_INITIALIZED, true)
        if (prune) {
            preferences.all.forEach { (key, raw) ->
                if (raw is String && decode(raw)?.failedAt?.let { it < cutoff } == true) edit.remove(key)
            }
            edit.putLong(KEY_NEXT_PRUNE, now + PRUNE_INTERVAL_MS)
        }
        for (window in windows) {
            val result = window.finalResult
            if (result == null || result == CollectorCycleClassification.SUCCESS_FRESH) continue
            val key = window.expectedWindowId
            val previous = preferences.getString(key, null)?.let(::decode)
            val failedAt = previous?.failedAt ?: window.completedAt ?: window.expectedAt
            if (failedAt < cutoff) continue
            val evidence =
                CgmWindowFailureEvidence(
                    windowId = key,
                    expectedAt = window.expectedAt,
                    wakeScheduledAt = window.primaryAlarmScheduledAt,
                    alarmDeliveredAt = window.alarmDeliveredAt,
                    collectorStartedAt = window.serviceStartedAt,
                    bleResult = window.gattResult,
                    gattAttempts = window.gattAttempts,
                    gatt133Count = window.gatt133Count,
                    gatt133ExtraAttemptOutcome = window.gatt133ExtraAttemptOutcome,
                    liveOutcome = previous?.liveOutcome ?: result,
                    failedAt = failedAt,
                    recoveryState = window.gapRecoveryState,
                    backfillOutcome = window.lastRecoveryOutcome,
                    backfillResponseAt = window.backfillResponseAt,
                    backfillStoredAt = window.backfillInsertedAt,
                    recoveredMeasuredAt = window.recoveredMeasuredAt,
                )
            if (previous != evidence) {
                edit.putString(key, json.encodeToString(CgmWindowFailureEvidence.serializer(), evidence))
                dirty = true
            }
        }
        if (dirty && !edit.commit()) android.util.Log.e("CgmWindowFailureHistory", "Window evidence could not be persisted")
    }

    fun snapshot(now: Long): List<CgmWindowFailureEvidence> =
        preferences.all.values
            .asSequence()
            .filterIsInstance<String>()
            .mapNotNull(::decode)
            .filter { it.failedAt >= now - RETENTION_MS }
            .sortedBy(CgmWindowFailureEvidence::expectedAt)
            .toList()

    fun clear() = preferences.clearSynchronously("G7 failure history cleanup failed")

    private fun decode(raw: String): CgmWindowFailureEvidence? =
        try {
            json.decodeFromString(CgmWindowFailureEvidence.serializer(), raw)
        } catch (error: kotlinx.serialization.SerializationException) {
            android.util.Log.w("CgmWindowFailureHistory", "Stored window evidence could not be decoded", error)
            null
        }

    private companion object {
        const val KEY_INITIALIZED = "_initialized"
        const val KEY_NEXT_PRUNE = "_nextPrune"
        const val PRUNE_INTERVAL_MS = 60 * 60_000L
        const val RETENTION_MS = 8 * 24 * 60 * 60_000L
    }
}
