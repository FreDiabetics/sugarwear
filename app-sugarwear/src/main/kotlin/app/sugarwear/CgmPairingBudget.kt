package app.sugarwear

import app.sugarlicious.sensor.protocol.CgmAuthenticationState
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReconnectScheduler
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.sensor.protocol.CgmSessionManager
import app.sugarlicious.sensor.protocol.CgmSessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout

internal const val CGM_PAIRING_TIMEOUT_ERROR_CODE = "G7-PAIRING-TIMEOUT"

internal fun cgmInitialPairingDeadline(state: CgmPersistedState): Long? {
    val setupDeadline =
        listOfNotNull(state.pairingDeadlineEpochMs, state.pairingStartedAtEpochMs?.plus(CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS)).minOrNull()
            ?: return null
    val warmupStart =
        state.sensor
            ?.takeIf { it.state == CgmSensorState.WARMUP && !it.deviceAddress.isNullOrBlank() }
            ?.sensorStartEpochMs
            ?.takeIf { it in 1L..setupDeadline }
            ?: return setupDeadline
    // Allow the first expected reading and one additional sensor interval for a retry.
    return maxOf(setupDeadline, warmupStart + CgmWarmupPolicy.G7_FIRST_READING_DELAY_MS + CgmWarmupPolicy.STEP_MS)
}

/** Only an unbonded rejection after the immediate BLE retry may wait for one more broadcast. */
internal fun cgmCollectorFailureState(
    state: CgmPersistedState,
    error: CgmCollectorError,
    advertisementFoundAt: Long?,
): CgmPersistedState {
    val manager = CgmSessionManager(state)
    if (error.code != CGM_AUTH_REJECTED || !error.recoverable) return manager.failure(error)

    val deadline = cgmInitialPairingDeadline(state)
    val anchor = advertisementFoundAt?.takeIf { it <= error.occurredAtEpochMs } ?: error.occurredAtEpochMs
    val retry = CgmReconnectScheduler.afterExpectedWindowMiss(error.occurredAtEpochMs, anchor)
    val expectedAt = retry.nextReconnectEpochMs + CgmReconnectScheduler.PRECONNECT_LEAD_MS
    if (!state.collectorEnabled ||
        state.pairingAttemptId == null ||
        state.pairingAuthRetryUsed ||
        hasEstablishedCgmSensorSession(state) ||
        deadline == null ||
        expectedAt >= deadline
    ) {
        return manager.failure(error.copy(recoverable = false))
    }
    return state.copy(
        pairingAuthRetryUsed = true,
        sessionState = CgmSessionState.RECOVERING,
        authenticationState = CgmAuthenticationState.FAILED,
        lastError = error.copy(safeMessage = "Kopplung abgelehnt. Bitte warten."),
        nextReconnectEpochMs = retry.nextReconnectEpochMs,
    )
}

internal fun CgmPersistedState.waitingForPairingAuthRetry(): Boolean =
    pairingAuthRetryUsed && activeAttemptId == null && lastError?.let { it.code == CGM_AUTH_REJECTED && it.recoverable } == true

private fun remainingInitialPairingMs(state: CgmPersistedState, nowEpochMs: Long): Long? =
    if (hasEstablishedCgmSensorSession(state)) null else cgmInitialPairingDeadline(state)?.minus(nowEpochMs) ?: 0L

/** Check at authentication/key commit too: a delayed timer must not accept late callbacks. */
internal fun requireCgmInitialPairingBudget(state: CgmPersistedState, nowEpochMs: Long) {
    if (!state.collectorEnabled) throw CancellationException("Collector paused")
    if (remainingInitialPairingMs(state, nowEpochMs)?.let { it <= 0L } == true) {
        throw CgmBleException(CGM_PAIRING_TIMEOUT_ERROR_CODE, "Zeit abgelaufen. Erneut versuchen.", false)
    }
}

internal suspend fun <T> withinCgmInitialPairingBudget(
    state: CgmPersistedState,
    nowEpochMs: Long,
    block: suspend () -> T,
): T {
    if (!state.collectorEnabled) throw CancellationException("Collector paused")
    val remaining = remainingInitialPairingMs(state, nowEpochMs)
    return if (remaining == null) coroutineScope { block() } else withTimeout(remaining) { block() }
}
