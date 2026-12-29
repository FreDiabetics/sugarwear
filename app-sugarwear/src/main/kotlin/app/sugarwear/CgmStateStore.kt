package app.sugarwear

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.edit
import app.sugarlicious.sensor.protocol.CgmPersistedState
import kotlinx.serialization.json.Json

internal const val CGM_COLLECTOR_PREFERENCES = "g7_collector_state"

internal class CgmSensorStateStore(
    private val context: Context,
) {
    private val preferences: android.content.SharedPreferences
        get() = (context.applicationContext ?: context).getSharedPreferences(CGM_COLLECTOR_PREFERENCES, Context.MODE_PRIVATE)
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    fun read(): CgmPersistedState =
        preferences
            .getString(KEY_STATE, null)
            ?.let { runCatching { json.decodeFromString<CgmPersistedState>(it) }.getOrNull() }
            ?: CgmPersistedState()

    fun save(state: CgmPersistedState) {
        synchronized(lifecycleLock) {
            saveLocked(state)
        }
    }

    @SuppressLint("UseKtx")
    private fun saveLocked(state: CgmPersistedState): Boolean {
        // Authentication material is intentionally not part of CgmPersistedState. Once the
        // protocol is validated, secrets must be stored with Android Keystore protection.
        val editor = preferences.edit()

        val previous = read()
        if (previous.collectorEnabled != state.collectorEnabled) {
            editor.putLong(KEY_GENERATION, lifecycleGeneration + 1L)
        }

        editor.putString(
            KEY_STATE,
            json.encodeToString(CgmPersistedState.serializer(), state),
        )

        if (!editor.commit()) return false
        if (previous.providerStateChanged(state)) {
            context.contentResolver.notifyChange(CgmReadingProvider.STATE_URI, null)
        }
        return true
    }

    // Sugarlicious observes the provider root. Only wake it for changes visible at /state.
    private fun CgmPersistedState.providerStateChanged(next: CgmPersistedState): Boolean =
        collectorEnabled != next.collectorEnabled ||
            sessionState != next.sessionState ||
            sensor?.state != next.sensor?.state ||
            sensor?.sensorId != next.sensor?.sensorId ||
            sensor?.sessionId != next.sensor?.sessionId

    /** Durably forget every sensor identity and reject stale collector writes. */
    fun reset() =
        synchronized(lifecycleLock) {
            val nextGen = lifecycleGeneration + 1L
            preferences.clearSynchronously("G7 sensor state could not be removed")
            lifecycleGeneration = nextGen
        }

    /** Reject an in-flight cycle's snapshot after an intentional pause. */
    fun collectorGeneration(): Long = synchronized(lifecycleLock) { lifecycleGeneration }

    fun saveFromCollector(
        state: CgmPersistedState,
        expectedGeneration: Long = collectorGeneration(),
    ): Boolean =
        synchronized(lifecycleLock) {
            if (!read().collectorEnabled || expectedGeneration != lifecycleGeneration) return@synchronized false
            saveLocked(state)
        }

    private var lifecycleGeneration: Long
        get() = preferences.getLong(KEY_GENERATION, 0L)
        set(value) {
            preferences.edit(commit = true) { putLong(KEY_GENERATION, value) }
        }

    companion object {
        internal val lifecycleLock = Any()
        private const val KEY_STATE = "state"
        private const val KEY_GENERATION = "lifecycle_generation"
    }
}

internal class CgmRuntimeRecycleStore(
    context: Context,
) {
    private val preferences =
        context.applicationContext.getSharedPreferences("g7_runtime_recovery", Context.MODE_PRIVATE)

    fun lastRecycleAtEpochMs(): Long? =
        preferences.getLong(KEY_LAST_RECYCLE_AT, 0L).takeIf { it > 0L }

    @Synchronized
    @SuppressLint("UseKtx") // The Boolean commit result is the ownership claim result.
    fun tryClaim(nowEpochMs: Long): Boolean {
        val previous = lastRecycleAtEpochMs()
        if (previous != null && nowEpochMs - previous < CGM_RUNTIME_RECYCLE_COOLDOWN_MS) return false
        return preferences.edit().putLong(KEY_LAST_RECYCLE_AT, nowEpochMs).commit()
    }

    private companion object {
        const val KEY_LAST_RECYCLE_AT = "last_runtime_recycle_at"
    }
}

internal fun maskedPairingCode(pairingCode: String?): String =
    if (pairingCode.isNullOrBlank()) "—" else "•".repeat(pairingCode.length)

internal fun pairingCodeDisplayValue(pairingCode: String?, revealed: Boolean): String =
    if (revealed) pairingCode ?: "—" else maskedPairingCode(pairingCode)
