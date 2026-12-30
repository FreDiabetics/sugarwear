package app.sugarwear

import android.os.SystemClock
import app.sugarlicious.sensor.protocol.CgmSensor
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Invocation-local candidate state, never a persisted sensor identity or exclusion. */
internal class CgmDiscoveryCandidates(
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val rejected = ConcurrentHashMap.newKeySet<String>()
    private val deferredUntil = ConcurrentHashMap<String, Long>()
    private var previouslyUsedAddressHashes = emptySet<String>()
    private var preferNewUntilMs = 0L

    fun reset(previouslyUsedHashes: Set<String> = emptySet(), preferNewForMs: Long = 0L) {
        rejected.clear()
        deferredUntil.clear()
        previouslyUsedAddressHashes = previouslyUsedHashes
        preferNewUntilMs = elapsedRealtimeMs() + preferNewForMs
    }

    fun reject(address: String) {
        rejected.add(address.uppercase(Locale.ROOT))
    }

    fun defer(address: String) {
        deferredUntil[address.uppercase(Locale.ROOT)] = elapsedRealtimeMs() + CANDIDATE_COOLDOWN_MS
    }

    fun accepts(address: String, explicitlySelected: Boolean = false): Boolean {
        val key = address.uppercase(Locale.ROOT)
        if (key in rejected) return false
        val now = elapsedRealtimeMs()
        if (!explicitlySelected &&
            now < preferNewUntilMs &&
            previouslyUsedAddressHashes.isNotEmpty() &&
            CgmHistoryIdentityStore.hashAddress(key) in previouslyUsedAddressHashes
        ) {
            return false
        }
        val until = deferredUntil[key] ?: return true
        if (now < until) return false
        deferredUntil.remove(key, until)
        return true
    }

    companion object {
        internal const val CANDIDATE_COOLDOWN_MS = 20_000L
    }
}

/** A discovered peer has not earned known-sensor retries until authentication identifies it. */
internal fun shouldDeferUnverifiedCgmCandidate(
    initialSensor: CgmSensor,
    hasSessionKey: Boolean,
    errorCode: String,
    recoverable: Boolean,
): Boolean =
    initialSensor.deviceAddress.isNullOrBlank() &&
        !hasSessionKey &&
        recoverable &&
        errorCode in
        setOf(
            CGM_GATT_133_ERROR_CODE,
            CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE,
            CGM_GATT_DISCONNECTED_ERROR_CODE,
            "G7-GATT-201",
        )
