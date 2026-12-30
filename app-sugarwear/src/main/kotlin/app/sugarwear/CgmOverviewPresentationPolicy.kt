package app.sugarwear

import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.CgmReadingStatus

internal const val CGM_PAUSED_VALUE_DURATION_MS = 15 * 60_000L

internal enum class CgmOverviewMode { NO_SENSOR, PAUSED, BLUETOOTH_OFF, PERMISSION_REQUIRED, SENSOR_ERROR, CONNECTING, SIGNAL_LOSS, LIVE, ERROR }

internal data class CgmOverviewPresentation(
    val mode: CgmOverviewMode,
    val reading: CgmReading? = null,
    val phase: String? = null,
    val animate: Boolean = false,
    val connectionConfirmed: Boolean = false,
    val pairingFailure: Boolean = false,
)

internal fun hasCgmPairingFailure(state: CgmPersistedState, startedAt: Long): Boolean =
    state.lastError?.let {
        it.occurredAtEpochMs >= startedAt &&
            (
                !it.recoverable ||
                    it.code == "G7-AUTH-204" ||
                    (state.activeAttemptId == null && state.nextReconnectEpochMs == null)
            )
    } == true

internal fun cgmReadingBelongsToSession(state: CgmPersistedState, reading: CgmReading?): Boolean =
    reading != null && state.sensor?.let { it.sensorId == reading.sensorId && (it.sessionId == null || it.sessionId == reading.sessionId) } == true

internal fun cgmResumeMatchesSession(state: CgmPersistedState, transition: CgmUiSensorTransition): Boolean =
    state.sensor != null &&
        transition.sensorId != null &&
        state.sensor?.sensorId == transition.sensorId &&
        (transition.sessionId == null || state.sensor?.sessionId == transition.sessionId)

internal fun cgmHasValidatedTransitionLiveValue(
    state: CgmPersistedState,
    transition: CgmUiSensorTransition,
    now: Long,
): Boolean {
    val reading = state.lastReading ?: return false
    return cgmResumeMatchesSession(state, transition) &&
        cgmReadingBelongsToSession(state, reading) &&
        reading.status == CgmReadingStatus.VALID &&
        !reading.displayOnly &&
        reading.glucoseMgDl.isFinite() &&
        reading.origin == CgmReadingOrigin.LIVE &&
        reading.timestampEpochMs > transition.startedAt &&
        reading.receivedAtEpochMs >= transition.startedAt &&
        reading.timestampEpochMs <= now &&
        now - reading.timestampEpochMs < CGM_SIGNAL_LOSS_AFTER_MS
}

internal fun cgmHasResumedLiveValue(state: CgmPersistedState, transition: CgmUiSensorTransition, now: Long): Boolean =
    cgmHasValidatedTransitionLiveValue(state, transition, now) &&
        (transition.action == CgmUiSensorAction.RESUME || maxOf(transition.connectedAt ?: 0L, state.lastSuccessfulConnectionEpochMs ?: 0L) >= transition.startedAt)

internal fun cgmHasResumedLiveValue(state: CgmPersistedState, startedAtEpochMs: Long, now: Long): Boolean {
    val reading = state.lastReading ?: return false
    return cgmReadingBelongsToSession(state, reading) &&
        reading.status == CgmReadingStatus.VALID &&
        !reading.displayOnly &&
        reading.glucoseMgDl.isFinite() &&
        reading.origin == CgmReadingOrigin.LIVE &&
        reading.timestampEpochMs > startedAtEpochMs &&
        reading.receivedAtEpochMs >= startedAtEpochMs &&
        reading.timestampEpochMs <= now &&
        now - reading.timestampEpochMs < CGM_SIGNAL_LOSS_AFTER_MS
}

/** Single UI projection. Alarm visibility never participates in sensor status selection. */
internal fun cgmOverviewPresentation(
    state: CgmPersistedState,
    credentialsPresent: Boolean,
    transition: CgmUiSensorTransition?,
    now: Long,
    bluetoothEnabled: Boolean = true,
    bluetoothPermission: Boolean = true,
    lastValidReading: CgmReading? = null,
): CgmOverviewPresentation {
    val status = deriveCgmStatusPillState(state, credentialsPresent, now, lastValidReading)
    if (status == CgmStatusPillState.NO_ACTIVE_SENSOR) return CgmOverviewPresentation(CgmOverviewMode.NO_SENSOR)
    val reading = state.lastReading?.takeIf { cgmReadingBelongsToSession(state, it) && it.status == CgmReadingStatus.VALID && !it.displayOnly && it.glucoseMgDl.isFinite() && it.timestampEpochMs <= now }
    val pause =
        transition?.takeIf {
            it.action == CgmUiSensorAction.PAUSE &&
                cgmResumeMatchesSession(state, it)
        }
    if (!state.collectorEnabled && pause != null) {
        val previous =
            reading
                ?: lastValidReading?.takeIf {
                    cgmReadingBelongsToSession(state, it) &&
                        it.status == CgmReadingStatus.VALID &&
                        !it.displayOnly &&
                        it.timestampEpochMs <= now
                }
        val historical =
            previous?.takeIf {
                now >= pause.startedAt &&
                    now - pause.startedAt < CGM_PAUSED_VALUE_DURATION_MS
            }
        return CgmOverviewPresentation(CgmOverviewMode.PAUSED, historical)
    }
    if (!bluetoothPermission) return CgmOverviewPresentation(CgmOverviewMode.PERMISSION_REQUIRED, phase = CGM_BLUETOOTH_PERMISSION_HINT)
    if (!bluetoothEnabled) return CgmOverviewPresentation(CgmOverviewMode.BLUETOOTH_OFF)
    if (status == CgmStatusPillState.SENSOR_ERROR) return CgmOverviewPresentation(CgmOverviewMode.SENSOR_ERROR)
    val resume = transition?.takeIf { it.action in setOf(CgmUiSensorAction.RESUME, CgmUiSensorAction.PAIR) && !it.completed && it.startedAt <= now && cgmResumeMatchesSession(state, it) }
    val completedResume = transition?.takeIf { it.action == CgmUiSensorAction.RESUME && it.completed && cgmResumeMatchesSession(state, it) }
    val pairingStartedAt = resume?.startedAt ?: state.pairingStartedAtEpochMs?.takeIf { it <= now && (completedResume == null || it > completedResume.startedAt) }
    val hasResumed = if (resume != null) cgmHasResumedLiveValue(state, resume, now) else pairingStartedAt?.let { cgmHasResumedLiveValue(state, it, now) } == true
    if (pairingStartedAt != null && !hasResumed) {
        val progress = cgmPairingProgress(state, pairingStartedAt)
        if (isTerminalCgmPairingFailure(state, pairingStartedAt, now)) {
            return CgmOverviewPresentation(CgmOverviewMode.ERROR, phase = progress.message, pairingFailure = true)
        }
        val connected = (resume?.connectedAt ?: state.lastSuccessfulConnectionEpochMs ?: 0L) >= pairingStartedAt
        return CgmOverviewPresentation(
            CgmOverviewMode.CONNECTING,
            phase = if (connected) "Verbunden – warte auf Glukosewert" else progress.message,
            animate = !connected && progress.animate,
            connectionConfirmed = connected,
            pairingFailure = hasCgmPairingFailure(state, pairingStartedAt),
        )
    }
    if (!state.collectorEnabled) return CgmOverviewPresentation(CgmOverviewMode.SIGNAL_LOSS)
    if (status == CgmStatusPillState.SIGNAL_LOSS) return CgmOverviewPresentation(CgmOverviewMode.SIGNAL_LOSS)
    return if (reading != null) CgmOverviewPresentation(CgmOverviewMode.LIVE, reading) else CgmOverviewPresentation(CgmOverviewMode.ERROR, phase = "Keine aktuellen Daten")
}

internal enum class CgmGlucoseTileMode { ALARM, UNLINK_ERROR, PAIRING, STOP, SENSOR }

internal fun cgmGlucoseTileMode(hasPendingAlarm: Boolean, pairingStep: CgmPairingScreenStep?, stopRequested: Boolean, unlinkFailed: Boolean = false): CgmGlucoseTileMode =
    when {
        hasPendingAlarm -> CgmGlucoseTileMode.ALARM
        unlinkFailed -> CgmGlucoseTileMode.UNLINK_ERROR
        pairingStep != null -> CgmGlucoseTileMode.PAIRING
        stopRequested -> CgmGlucoseTileMode.STOP
        else -> CgmGlucoseTileMode.SENSOR
    }
