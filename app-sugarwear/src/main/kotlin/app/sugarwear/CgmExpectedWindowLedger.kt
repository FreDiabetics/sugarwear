package app.sugarwear

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import androidx.core.content.edit
import app.sugarlicious.sensor.protocol.CgmBackfillOutcome
import app.sugarlicious.sensor.protocol.CgmGapRecoveryState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmReconnectScheduler
import app.sugarlicious.sensor.protocol.CollectorAlarmKind
import app.sugarlicious.sensor.protocol.CollectorCaptureResult
import app.sugarlicious.sensor.protocol.CollectorCycleClassification
import app.sugarlicious.sensor.protocol.CollectorExpectedWindow
import app.sugarlicious.sensor.protocol.CollectorHardwareMetrics
import app.sugarlicious.sensor.protocol.CollectorWindowTerminalState
import app.sugarlicious.sensor.protocol.DirectConnectResult
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.math.ceil

internal class CgmExpectedWindowLedger(
    context: Context,
) {
    private val app = context.applicationContext
    private val preferences =
        app
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }
    private val serializer = ListSerializer(CollectorExpectedWindow.serializer())
    private val failures = CgmWindowFailureHistory(app, json)

    fun failureHistory(nowEpochMs: Long = System.currentTimeMillis()): List<CgmWindowFailureEvidence> =
        synchronized(lock) { failures.snapshot(nowEpochMs) }

    /** Remove scheduled-window metadata; never touch stored glucose readings. */
    fun clearAll() =
        synchronized(lock) {
            preferences.clearSynchronously("G7 window ledger cleanup failed")
            failures.clear()
        }

    fun create(
        expectedAt: Long,
        primaryAlarmScheduledAt: Long,
        alarmKind: CollectorAlarmKind = CollectorAlarmKind.NONE,
        expectedElapsedMs: Long? = null,
    ): CollectorExpectedWindow =
        synchronized(lock) {
            val state = CgmSensorStateStore(app).read()
            val sensor = state.sensor
            val sessionId = sensor?.sessionId ?: sensor?.sensorId
            val windows = load()
            val activeBoot = bootId()
            val matching =
                windows.firstOrNull {
                    it.sensorId == sensor?.sensorId &&
                        it.sessionId == sessionId &&
                        kotlin.math.abs(it.expectedAt - expectedAt) <= WINDOW_CANONICAL_TOLERANCE_MS &&
                        samePhysicalWindow(it, expectedElapsedMs, activeBoot)
                }
            // A safety alarm is staged before BLE starts. A newly stored LIVE reading can
            // correct its prediction by more than the time available for a GATT attempt.
            val replaceSafety =
                matching != null &&
                    matching.finalResult == null &&
                    matching.cycleStartedAt == null &&
                    matching.receiverReachedAt == null &&
                    matching.bootId == activeBoot &&
                    kotlin.math.abs(matching.expectedAt - expectedAt) >= CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS &&
                    state.liveCadenceAnchor(System.currentTimeMillis())?.plus(CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS) == expectedAt
            val current = if (replaceSafety) null else matching
            val canonicalExpectedAt = current?.expectedAt ?: expectedAt
            val baseId = expectedWindowId(sensor?.sensorId, sessionId, canonicalExpectedAt)
            val id = current?.expectedWindowId ?: if (windows.any { it.expectedWindowId == baseId }) "$baseId@$activeBoot-$expectedElapsedMs" else baseId
            val window =
                (current ?: CollectorExpectedWindow(id, canonicalExpectedAt)).copy(
                    windowCreatedAt = current?.windowCreatedAt ?: System.currentTimeMillis(),
                    expectedElapsedMs = current?.expectedElapsedMs ?: expectedElapsedMs,
                    primaryAlarmScheduledAt = primaryAlarmScheduledAt,
                    expectedWakeupMs = primaryAlarmScheduledAt,
                    sensorId = current?.sensorId ?: sensor?.sensorId,
                    sessionId = current?.sessionId ?: sessionId,
                    alarmKind = alarmKind,
                    bootId = current?.bootId ?: activeBoot,
                )
            if (replaceSafety) {
                saveAll(retainExpectedWindows(windows - requireNotNull(matching) + window))
            } else {
                saveUpsert(window)
            }
            window
        }

    private fun samePhysicalWindow(window: CollectorExpectedWindow, expectedElapsedMs: Long?, activeBoot: String): Boolean {
        if (expectedElapsedMs == null) return true
        val previousElapsed = window.expectedElapsedMs
        if (previousElapsed == null || window.bootId != activeBoot) return window.finalResult == null
        return kotlin.math.abs(previousElapsed - expectedElapsedMs) <= WINDOW_CANONICAL_TOLERANCE_MS
    }

    fun discardUnstartedWindow(id: String?) =
        synchronized(lock) {
            val windows = load()
            val window = windows.firstOrNull { it.expectedWindowId == id } ?: return@synchronized
            if (window.cycleStartedAt == null && window.finalResult == null) saveAll(windows - window)
        }

    fun markPrimaryTriggered(
        id: String?,
        at: Long,
    ) = update(id) {
        it.copy(primaryAlarmTriggeredAt = at, alarmDeliveredAt = at, receiverReachedAt = at, actualWakeupMs = at)
    }

    fun markAdvertisementWake(id: String?, at: Long, rssi: Int?) =
        update(id) { it.copy(receiverReachedAt = at, actualWakeupMs = at, advertisementSeenAt = at, rssi = rssi) }

    fun recordPassiveRssi(id: String?, at: Long, rssi: Int) =
        update(id) { window ->
            if (window.rssi != null || window.finalResult != null || kotlin.math.abs(at - window.expectedAt) > CGM_ADVERTISEMENT_SLOT_WINDOW_MS) {
                return@update null
            }
            window.copy(rssi = rssi, advertisementSeenAt = at)
        }

    fun markServiceRequested(
        id: String?,
        at: Long,
    ) = update(id) { it.copy(serviceRequestedAt = at) }

    fun markCycleStarted(
        id: String?,
        at: Long,
        attemptId: Long,
        wakeLockAt: Long?,
    ) = update(id) {
        it.copy(
            cycleStartedAt = at,
            serviceStartedAt = at,
            wakeLockAcquiredAt = wakeLockAt,
            processId = Process.myPid(),
            processInstanceId = CgmProcessInstance.id,
            processUptimeMs = SystemClock.elapsedRealtime(),
            attemptId = attemptId,
        )
    }

    fun markAdvertisement(
        id: String?,
        at: Long,
    ) = update(id) { it.copy(advertisementSeenAt = at) }

    fun markScan(
        id: String?,
        startedAt: Long,
        endedAt: Long,
        resultCount: Int,
        advertisementSeenAt: Long?,
        rssi: Int? = null,
    ) = update(id) {
        it.copy(
            fallbackScanUsed = it.fallbackScanUsed || it.gattAttempts > 0,
            scanStartedAt = it.scanStartedAt ?: startedAt,
            scanEndedAt = endedAt,
            scanResultCount = resultCount,
            advertisementSeenAt = advertisementSeenAt ?: it.advertisementSeenAt,
            scanStartToFoundMs = advertisementSeenAt?.minus(startedAt)?.takeIf { duration -> duration >= 0 } ?: it.scanStartToFoundMs,
            rssi = rssi ?: it.rssi,
        )
    }

    fun markGattStarted(
        id: String?,
        at: Long,
        generation: Long,
    ) = update(id) {
        it.copy(
            gattStartedAt = it.gattStartedAt ?: at,
            lastGattStartedAt = at,
            gattGeneration = generation,
            gattAttempts = it.gattAttempts + 1,
            retryCount = it.gattAttempts,
        )
    }

    fun markGattResult(
        id: String?,
        result: DirectConnectResult,
        status: Int? = null,
    ) = update(id) {
        it.copy(
            gattResult = result,
            lastGattStatus = status ?: it.lastGattStatus,
            gatt133Count = it.gatt133Count + if (result == DirectConnectResult.STATUS_133) 1 else 0,
            noCallbackCount = it.noCallbackCount + if (result == DirectConnectResult.NO_CALLBACK) 1 else 0,
        )
    }

    fun markGattStatus(id: String?, status: Int) = update(id) { it.copy(lastGattStatus = status) }

    fun markGatt133ExtraOutcome(id: String?, outcome: String) =
        update(id) {
            it.copy(gatt133ExtraAttemptOutcome = outcome)
        }

    fun markReading(
        id: String?,
        reading: CgmReading,
        at: Long,
    ): Boolean =
        update(id) {
            if (reading.origin != CgmReadingOrigin.LIVE ||
                reading.displayOnly ||
                reading.status != CgmReadingStatus.VALID ||
                it.sensorId != reading.sensorId ||
                it.sessionId != reading.sessionId ||
                kotlin.math.abs(it.expectedAt - reading.timestampEpochMs) > CGM_READING_IDENTITY_TOLERANCE_MS
            ) {
                return@update null
            }
            it.copy(
                readingReceivedAt = reading.receivedAtEpochMs,
                connectToReadMs = it.lastGattStartedAt?.let { start -> (reading.receivedAtEpochMs - start).takeIf { ms -> ms >= 0 } },
                finalResult = CollectorCycleClassification.SUCCESS_FRESH,
                recoveryRequired = false,
                terminalState = CollectorWindowTerminalState.SUCCESS_FRESH,
                terminalReason = "validated live reading stored",
                completedAt = at,
            )
        }

    fun markFinal(
        id: String?,
        result: CollectorCycleClassification,
        recoveryRequired: Boolean,
        reason: String? = null,
    ): Boolean {
        val at = System.currentTimeMillis()
        return update(id) {
            if (it.readingReceivedAt != null && it.finalResult == CollectorCycleClassification.SUCCESS_FRESH) return@update it
            it.copy(
                finalResult = result,
                recoveryRequired = recoveryRequired,
                gapDetectedAt = if (recoveryRequired) it.gapDetectedAt ?: at else it.gapDetectedAt,
                gapRecoveryState = if (recoveryRequired) CgmGapRecoveryState.RECOVERY_REQUIRED else it.gapRecoveryState,
                terminalState = result.toTerminalState(),
                terminalReason = reason ?: result.name,
                completedAt = at,
            )
        }
    }

    fun markWatchdogScheduled(
        id: String?,
        at: Long,
    ) = update(id) { it.copy(watchdogScheduledAt = at) }

    fun markWatchdogTriggered(
        id: String?,
        at: Long,
    ) = update(id) { it.copy(watchdogTriggeredAt = at) }

    fun markNextLiveAndBackfill(
        sensorId: String,
        sessionId: String,
        liveMeasuredAt: Long,
        liveReceivedAt: Long,
        committedAt: Long,
        requestedAt: Long?,
        responseAt: Long?,
        inserted: List<Long>,
        responseProcessedSuccessfully: Boolean = responseAt != null,
    ) = synchronized(lock) {
        val recovered = inserted.toSet()
        val previous = load()
        val updated =
            previous.map { window ->
                if (
                    window.sensorId != sensorId ||
                    window.sessionId != sessionId ||
                    window.recoveryRequired.not() ||
                    window.expectedAt >= liveMeasuredAt
                ) {
                    return@map window
                }
                val recoveredAt =
                    recovered
                        .minByOrNull { kotlin.math.abs(it - window.expectedAt) }
                        ?.takeIf { kotlin.math.abs(it - window.expectedAt) <= CGM_READING_IDENTITY_TOLERANCE_MS }
                window.copy(
                    gapDetectedAt = window.gapDetectedAt ?: committedAt,
                    nextLiveMeasuredAt = window.nextLiveMeasuredAt ?: liveMeasuredAt,
                    nextLiveReceivedAt = window.nextLiveReceivedAt ?: liveReceivedAt,
                    liveCommittedAt = window.liveCommittedAt ?: committedAt,
                    backfillRequestedAt = window.backfillRequestedAt ?: requestedAt,
                    backfillResponseAt = window.backfillResponseAt ?: responseAt,
                    backfillInsertedAt = if (recoveredAt != null) committedAt else window.backfillInsertedAt,
                    recoveredMeasuredAt = recoveredAt ?: window.recoveredMeasuredAt,
                    terminalState = if (recoveredAt != null) CollectorWindowTerminalState.SUCCESS_BACKFILL_ONLY else window.terminalState,
                    recoveryRequired = if (recoveredAt != null) false else window.recoveryRequired,
                    recoveryAttemptCount = window.recoveryAttemptCount,
                    completeRecoveryMissCount =
                        when {
                            recoveredAt != null -> window.completeRecoveryMissCount
                            requestedAt != null && responseAt != null && responseProcessedSuccessfully ->
                                window.completeRecoveryMissCount + 1
                            else -> window.completeRecoveryMissCount
                        },
                    lastRecoveryAttemptAt = requestedAt ?: window.lastRecoveryAttemptAt,
                    lastRecoveryOutcome =
                        when {
                            recoveredAt != null -> CgmBackfillOutcome.GAP_RECOVERED.name
                            requestedAt != null && responseAt != null ->
                                if (responseProcessedSuccessfully) {
                                    CgmBackfillOutcome.RESPONSE_DID_NOT_CONTAIN_GAP.name
                                } else {
                                    CgmBackfillOutcome.PARTIAL_RECOVERY.name
                                }
                            requestedAt != null -> CgmBackfillOutcome.REQUEST_FAILED.name
                            else -> window.lastRecoveryOutcome
                        },
                    gapRecoveryState = if (recoveredAt != null) CgmGapRecoveryState.RECOVERED else window.gapRecoveryState,
                    firstRecoveryOpportunityAt = window.firstRecoveryOpportunityAt ?: liveReceivedAt,
                )
            }
        saveAll(updated, updated.changedFailuresFrom(previous))
    }

    fun markRecoveryRequestStarted(
        sensorId: String,
        sessionId: String,
        liveMeasuredAt: Long,
        requestedAt: Long,
    ) = synchronized(lock) {
        val previous = load()
        val updated =
            previous.map { window ->
                if (
                    window.sensorId != sensorId ||
                    window.sessionId != sessionId ||
                    window.recoveryRequired.not() ||
                    window.expectedAt >= liveMeasuredAt
                ) {
                    window
                } else {
                    window.copy(
                        gapDetectedAt = window.gapDetectedAt ?: requestedAt,
                        backfillRequestedAt = window.backfillRequestedAt ?: requestedAt,
                        recoveryAttemptCount = window.recoveryAttemptCount + 1,
                        lastRecoveryAttemptAt = requestedAt,
                        lastRecoveryOutcome = CgmBackfillOutcome.REQUEST_STARTED.name,
                        gapRecoveryState = CgmGapRecoveryState.RECOVERY_IN_FLIGHT,
                        firstRecoveryOpportunityAt = window.firstRecoveryOpportunityAt ?: requestedAt,
                    )
                }
            }
        saveAll(updated, updated.changedFailuresFrom(previous))
    }

    fun markSatisfiedByExistingReading(
        id: String,
        measuredAt: Long,
        at: Long,
    ) = update(id) {
        it.copy(
            recoveryRequired = false,
            recoveredMeasuredAt = measuredAt,
            backfillInsertedAt = it.backfillInsertedAt ?: at,
            terminalState = CollectorWindowTerminalState.SUCCESS_BACKFILL_ONLY,
            terminalReason = "validated reading already present",
            lastRecoveryOutcome = CgmBackfillOutcome.ALREADY_PRESENT.name,
            gapRecoveryState = CgmGapRecoveryState.RECOVERED,
        )
    }

    fun markProcessInterrupted(
        id: String?,
        at: Long,
    ) = update(id) {
        if (it.terminalState != null) {
            it
        } else {
            it.copy(
                terminalState = CollectorWindowTerminalState.PROCESS_INTERRUPTED,
                terminalReason = "process restarted before terminal state",
                finalResult = CollectorCycleClassification.PROCESS_INTERRUPTED,
                recoveryRequired = true,
                gapDetectedAt = it.gapDetectedAt ?: at,
                gapRecoveryState = CgmGapRecoveryState.RECOVERY_REQUIRED,
                completedAt = at,
            )
        }
    }

    fun markSessionEnded(
        sensorId: String?,
        sessionId: String?,
        at: Long,
    ) = synchronized(lock) {
        saveAll(
            load().map { window ->
                if (window.sensorId != sensorId || window.sessionId != sessionId || !window.recoveryRequired) {
                    window
                } else {
                    window.copy(
                        recoveryRequired = false,
                        gapRecoveryState = CgmGapRecoveryState.SESSION_ENDED,
                        terminalGapReason = "collector ownership released or sensor session replaced",
                        completedAt = window.completedAt ?: at,
                    )
                }
            },
        )
    }

    fun reconstructMissed(
        sensorId: String,
        sessionId: String,
        fromExpectedAt: Long,
        untilExclusive: Long,
        sensorStartAt: Long?,
        sensorEndAt: Long?,
        nowEpochMs: Long,
        activeBootId: String = bootId(),
    ): Int =
        synchronized(lock) {
            val slots = missingExpectedSlots(fromExpectedAt, untilExclusive, sensorStartAt, sensorEndAt)
            val values = load().toMutableList()
            val previousBootId =
                values
                    .asSequence()
                    .filter { it.sensorId == sensorId && it.sessionId == sessionId }
                    .maxByOrNull(CollectorExpectedWindow::expectedAt)
                    ?.bootId
            val crossesBootBoundary =
                previousBootId != null &&
                    previousBootId != "unknown" &&
                    activeBootId != "unknown" &&
                    previousBootId != activeBootId
            val gapClassification =
                if (crossesBootBoundary) CollectorCycleClassification.DEVICE_OFF_OR_REBOOT_GAP else CollectorCycleClassification.MISSED_SENSOR_WINDOW
            val terminalState =
                if (crossesBootBoundary) CollectorWindowTerminalState.DEVICE_UNAVAILABLE else CollectorWindowTerminalState.MISSED_WINDOW
            var inserted = 0
            slots.forEach { expectedAt ->
                val existing =
                    values.firstOrNull {
                        it.sensorId == sensorId &&
                            it.sessionId == sessionId &&
                            kotlin.math.abs(it.expectedAt - expectedAt) <= WINDOW_CANONICAL_TOLERANCE_MS
                    }
                val id = expectedWindowId(sensorId, sessionId, expectedAt)
                if (existing == null) {
                    values +=
                        CollectorExpectedWindow(
                            expectedWindowId = id,
                            expectedAt = expectedAt,
                            windowCreatedAt = nowEpochMs,
                            sensorId = sensorId,
                            sessionId = sessionId,
                            bootId = activeBootId,
                            terminalState = terminalState,
                            terminalReason =
                                if (crossesBootBoundary) "watch unavailable across reboot boundary" else "reconstructed after lifecycle interruption",
                            finalResult = gapClassification,
                            recoveryRequired = true,
                            gapDetectedAt = nowEpochMs,
                            gapRecoveryState = CgmGapRecoveryState.RECOVERY_REQUIRED,
                            completedAt = nowEpochMs,
                        )
                    inserted += 1
                }
            }
            if (inserted > 0) saveAll(values, values.takeLast(inserted))
            inserted
        }

    fun window(id: String?): CollectorExpectedWindow? =
        synchronized(lock) {
            id?.let { value -> load().firstOrNull { it.expectedWindowId == value } }
        }

    fun snapshot(): List<CollectorExpectedWindow> = synchronized(lock) { load().sortedBy { it.expectedAt } }

    /**
     * Small boot-safe index used by lifecycle recovery. Reading this value never parses the
     * retained window ledger, which can be hundreds of kilobytes on a long-running collector.
     */
    fun latestExpectedAt(
        sensorId: String,
        sessionId: String,
    ): Long? =
        preferences
            .getLong(latestExpectedKey(sensorId, sessionId), NO_EXPECTED_AT)
            .takeUnless { it == NO_EXPECTED_AT }

    fun reconcileUnfinished(
        sensorId: String,
        sessionId: String,
        nowEpochMs: Long,
        readingNear: (CollectorExpectedWindow) -> Long?,
        backfillNear: (CollectorExpectedWindow) -> Long? = { null },
    ): CgmLedgerReconciliationResult =
        synchronized(lock) {
            var satisfiedByReading = 0
            var recoverableGaps = 0
            val existing = load()
            val updated =
                existing.map { window ->
                    if (
                        window.sensorId != sensorId ||
                        window.sessionId != sessionId ||
                        window.terminalState != null ||
                        window.expectedAt > nowEpochMs - WINDOW_CANONICAL_TOLERANCE_MS
                    ) {
                        return@map window
                    }
                    val measuredAt = readingNear(window)
                    if (measuredAt != null) {
                        satisfiedByReading += 1
                        window.copy(
                            recoveredMeasuredAt = window.recoveredMeasuredAt ?: measuredAt,
                            finalResult = CollectorCycleClassification.SUCCESS_FRESH,
                            recoveryRequired = false,
                            terminalState = CollectorWindowTerminalState.SUCCESS_FRESH,
                            terminalReason = "reconciled from validated durable reading",
                            completedAt = window.completedAt ?: nowEpochMs,
                        )
                    } else {
                        val recoveredAt = backfillNear(window)
                        if (recoveredAt == null) recoverableGaps += 1 else satisfiedByReading += 1
                        window.copy(
                            finalResult = CollectorCycleClassification.MISSED_SENSOR_WINDOW,
                            recoveryRequired = recoveredAt == null,
                            gapDetectedAt = window.gapDetectedAt ?: nowEpochMs,
                            gapRecoveryState =
                                if (recoveredAt == null) CgmGapRecoveryState.RECOVERY_REQUIRED else CgmGapRecoveryState.RECOVERED,
                            terminalState =
                                if (recoveredAt == null) CollectorWindowTerminalState.MISSED_WINDOW else CollectorWindowTerminalState.SUCCESS_BACKFILL_ONLY,
                            terminalReason = "unfinished canonical window had no validated live reading",
                            recoveredMeasuredAt = recoveredAt,
                            backfillInsertedAt = nowEpochMs.takeIf { recoveredAt != null },
                            lastRecoveryOutcome = CgmBackfillOutcome.ALREADY_PRESENT.name.takeIf { recoveredAt != null },
                            completedAt = window.completedAt ?: nowEpochMs,
                        )
                    }
                }
            if (updated != existing) saveAll(updated, updated.changedFailuresFrom(existing))
            CgmLedgerReconciliationResult(satisfiedByReading, recoverableGaps)
        }

    fun oldestOpenGap(
        sensorId: String?,
        sessionId: String?,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CollectorExpectedWindow? =
        synchronized(lock) {
            val values = load()
            val repaired =
                values.map { window ->
                    when {
                        window.sensorId != sensorId || window.sessionId != sessionId || !window.recoveryRequired -> window
                        nowEpochMs - window.expectedAt > CgmCollectorBackfillProtocol.MAX_WINDOW_MS ->
                            window.asUnrecoverable("outside Dexcom G7 history window", nowEpochMs)
                        window.completeRecoveryMissCount >= MAX_COMPLETE_BACKFILL_MISSES ->
                            window.asUnrecoverable("complete backfill responses did not contain gap", nowEpochMs)
                        window.gapDetectedAt == null -> window.copy(gapDetectedAt = nowEpochMs)
                        else -> window
                    }
                }
            if (repaired != values) saveAll(repaired, repaired.changedFailuresFrom(values))
            repaired
                .asSequence()
                .filter { it.sensorId == sensorId && it.sessionId == sessionId && it.recoveryRequired }
                .filter { it.terminalState != CollectorWindowTerminalState.SUCCESS_BACKFILL_ONLY }
                .minByOrNull { it.expectedAt }
        }

    private fun CollectorExpectedWindow.asUnrecoverable(
        reason: String,
        at: Long,
    ): CollectorExpectedWindow =
        copy(
            recoveryRequired = false,
            gapRecoveryState = CgmGapRecoveryState.UNRECOVERABLE,
            terminalGapReason = reason,
            completedAt = completedAt ?: at,
        )

    fun metrics(): CollectorHardwareMetrics = calculateCgmHardwareMetrics(snapshot())

    private fun update(
        id: String?,
        transform: (CollectorExpectedWindow) -> CollectorExpectedWindow?,
    ): Boolean =
        synchronized(lock) {
            val value = id ?: return@synchronized false
            val values = load()
            val existing = values.firstOrNull { it.expectedWindowId == value } ?: return@synchronized false
            val updated = transform(existing) ?: return@synchronized false
            if (updated != existing) saveAll(values.map { if (it.expectedWindowId == value) updated else it }, listOf(updated))
            true
        }

    private fun saveUpsert(window: CollectorExpectedWindow) {
        val values =
            (load() + window)
                .associateBy(CollectorExpectedWindow::expectedWindowId)
                .values
                .let(::retainExpectedWindows)
        saveAll(values)
    }

    private fun saveAll(
        values: List<CollectorExpectedWindow>,
        failureCandidates: List<CollectorExpectedWindow> = emptyList(),
    ) {
        failures.record(failureCandidates, values)
        val retained = retainExpectedWindows(values).map { it.withCaptureResult() }
        preferences.edit {
            putString(
                KEY_WINDOWS,
                json.encodeToString(serializer, retained),
            )
            retained
                .asSequence()
                .filter { !it.sensorId.isNullOrBlank() && !it.sessionId.isNullOrBlank() }
                .groupBy { it.sensorId!! to it.sessionId!! }
                .forEach { (identity, windows) ->
                    putLong(latestExpectedKey(identity.first, identity.second), windows.maxOf { it.expectedAt })
                }
        }
    }

    private fun latestExpectedKey(
        sensorId: String,
        sessionId: String,
    ): String {
        val identity = "$sensorId\u0000$sessionId".toByteArray(Charsets.UTF_8)
        return KEY_LATEST_EXPECTED_PREFIX + Base64.encodeToString(identity, Base64.NO_WRAP or Base64.URL_SAFE)
    }

    private fun load(): List<CollectorExpectedWindow> =
        preferences
            .getString(KEY_WINDOWS, null)
            ?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
            .orEmpty()

    private fun bootId(): String =
        runCatching {
            Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT).toString()
        }.getOrDefault("unknown")

    private companion object {
        const val PREFERENCES = "g7_expected_window_ledger"
        const val KEY_WINDOWS = "windows_v1"
        const val KEY_LATEST_EXPECTED_PREFIX = "latest_expected_v1_"
        const val NO_EXPECTED_AT = Long.MIN_VALUE
        const val WINDOW_CANONICAL_TOLERANCE_MS = 60_000L
        val lock = Any()
    }
}

private fun CollectorExpectedWindow.withCaptureResult(): CollectorExpectedWindow {
    val capture =
        when {
            terminalState == CollectorWindowTerminalState.SUCCESS_BACKFILL_ONLY -> CollectorCaptureResult.BACKFILLED
            finalResult == CollectorCycleClassification.SUCCESS_FRESH && gattAttempts == 1 -> CollectorCaptureResult.FIRST_ATTEMPT_OK
            finalResult == CollectorCycleClassification.SUCCESS_FRESH && gattAttempts > 1 -> CollectorCaptureResult.RETRY_OK
            recoveryRequired && finalResult != CollectorCycleClassification.DEVICE_OFF_OR_REBOOT_GAP -> CollectorCaptureResult.MISSED_TIMEOUT
            else -> null
        }
    return if (capture == result) this else copy(result = capture)
}

private fun List<CollectorExpectedWindow>.changedFailuresFrom(previous: List<CollectorExpectedWindow>): List<CollectorExpectedWindow> {
    val byId = previous.associateBy(CollectorExpectedWindow::expectedWindowId)
    return filter { it.finalResult != null && it.finalResult != CollectorCycleClassification.SUCCESS_FRESH && it != byId[it.expectedWindowId] }
}

internal data class CgmLedgerReconciliationResult(
    val satisfiedByReading: Int,
    val recoverableGaps: Int,
)

internal fun retainExpectedWindows(values: Collection<CollectorExpectedWindow>): List<CollectorExpectedWindow> {
    val ordered = values.sortedBy(CollectorExpectedWindow::expectedAt)
    // A sensor exposes at most 300 five-minute history records. Older open windows are no longer
    // technically recoverable and keeping thousands of them in SharedPreferences caused a full
    // megabyte-scale XML rewrite on every callback.
    val open = ordered.filter(CollectorExpectedWindow::recoveryRequired).takeLast(MAX_RECOVERABLE_OPEN_WINDOWS)
    val closed = ordered.filterNot(CollectorExpectedWindow::recoveryRequired).takeLast(MAX_CLOSED_WINDOWS)
    return (open + closed).distinctBy(CollectorExpectedWindow::expectedWindowId).sortedBy(CollectorExpectedWindow::expectedAt)
}

internal const val MAX_RECOVERABLE_OPEN_WINDOWS = 300
internal const val MAX_CLOSED_WINDOWS = 192
internal const val MAX_COMPLETE_BACKFILL_MISSES = 3

private fun CollectorCycleClassification.toTerminalState(): CollectorWindowTerminalState =
    when (this) {
        CollectorCycleClassification.SUCCESS_FRESH, CollectorCycleClassification.SUCCESS_AGED -> CollectorWindowTerminalState.SUCCESS_FRESH
        CollectorCycleClassification.SERVICE_START_FAILED -> CollectorWindowTerminalState.SERVICE_START_FAILED
        CollectorCycleClassification.AUTH_FAILED -> CollectorWindowTerminalState.AUTH_FAILED
        CollectorCycleClassification.GATT_NO_CALLBACK, CollectorCycleClassification.GLUCOSE_TIMEOUT -> CollectorWindowTerminalState.NO_CALLBACK
        CollectorCycleClassification.GATT_CONNECT_FAILED, CollectorCycleClassification.DIRECT_CONNECT_FAILED -> CollectorWindowTerminalState.CONNECT_FAILED
        CollectorCycleClassification.FALLBACK_SCAN_FAILED, CollectorCycleClassification.NO_ADVERTISEMENT, CollectorCycleClassification.SCAN_STARTED_LATE -> CollectorWindowTerminalState.SCAN_FAILED
        CollectorCycleClassification.CANCELLED, CollectorCycleClassification.COALESCED -> CollectorWindowTerminalState.CANCELLED
        CollectorCycleClassification.PROCESS_INTERRUPTED -> CollectorWindowTerminalState.PROCESS_INTERRUPTED
        CollectorCycleClassification.MISSED_SENSOR_WINDOW, CollectorCycleClassification.ALARM_LATE -> CollectorWindowTerminalState.MISSED_WINDOW
        CollectorCycleClassification.DEVICE_OFF_OR_REBOOT_GAP -> CollectorWindowTerminalState.DEVICE_UNAVAILABLE
        else -> CollectorWindowTerminalState.UNKNOWN
    }

internal object CgmProcessInstance {
    val id: String = UUID.randomUUID().toString()
    val startedAtEpochMs: Long = System.currentTimeMillis()
}

internal fun expectedWindowId(
    sensorId: String?,
    sessionId: String?,
    expectedAt: Long,
): String = "g7-window-${sensorId ?: "unknown"}-${sessionId ?: "unknown"}-$expectedAt"

internal fun expectedWindowId(expectedAt: Long): String = expectedWindowId(null, null, expectedAt)

internal fun missingExpectedSlots(
    fromExpectedAt: Long,
    untilExclusive: Long,
    sensorStartAt: Long?,
    sensorEndAt: Long?,
    intervalMs: Long = CGM_SLOT_INTERVAL_MS,
): List<Long> {
    if (intervalMs <= 0L || fromExpectedAt >= untilExclusive) return emptyList()
    val end = minOf(untilExclusive, sensorEndAt ?: Long.MAX_VALUE)
    if (fromExpectedAt >= end) return emptyList()
    return generateSequence(fromExpectedAt) { previous -> (previous + intervalMs).takeIf { it > previous } }
        .dropWhile { it < (sensorStartAt ?: Long.MIN_VALUE) }
        .takeWhile { it < end }
        .toList()
}

internal const val CGM_READING_IDENTITY_TOLERANCE_MS = 60_000L

internal fun calculateCgmHardwareMetrics(windows: List<CollectorExpectedWindow>): CollectorHardwareMetrics {
    val ordered = windows.sortedBy(CollectorExpectedWindow::expectedAt)
    val deviceUnavailable = ordered.filter { it.finalResult == CollectorCycleClassification.DEVICE_OFF_OR_REBOOT_GAP }
    val eligible = ordered.filterNot { it.finalResult == CollectorCycleClassification.DEVICE_OFF_OR_REBOOT_GAP }
    val successes = eligible.filter { it.finalResult == CollectorCycleClassification.SUCCESS_FRESH }
    val delays =
        successes
            .mapNotNull { window -> window.readingReceivedAt?.minus(window.expectedAt) }
            .map { it.coerceAtLeast(0L) }
            .sorted()
    val gaps =
        successes
            .zipWithNext { first, second ->
                if (first.bootId == second.bootId) {
                    first.readingReceivedAt?.let { firstAt -> second.readingReceivedAt?.minus(firstAt) }
                } else {
                    null
                }
            }.filterNotNull()
    val recovered = ordered.filter { it.gapRecoveryState == CgmGapRecoveryState.RECOVERED }
    val withinSla =
        recovered.count { window ->
            val opportunity = window.firstRecoveryOpportunityAt
            val committed = window.backfillInsertedAt
            opportunity != null && committed != null && committed - opportunity <= CGM_BACKFILL_SLA_MS
        }
    val canonicalDuplicates =
        ordered
            .groupBy {
                Triple(it.sensorId, it.sessionId, it.expectedAt / CGM_SLOT_INTERVAL_MS)
            }.values
            .sumOf { (it.size - 1).coerceAtLeast(0) }

    fun percentile(
        values: List<Long>,
        fraction: Double,
    ): Long? = values.takeIf { it.isNotEmpty() }?.get((ceil(values.size * fraction).toInt() - 1).coerceIn(0, values.lastIndex))
    return CollectorHardwareMetrics(
        expectedWindows = eligible.size,
        attemptedWindows = eligible.count { it.cycleStartedAt != null },
        successfulWindows = successes.size,
        missedWindows = eligible.count { it.finalResult == CollectorCycleClassification.MISSED_SENSOR_WINDOW },
        deviceUnavailableWindows = deviceUnavailable.size,
        firstAttemptSuccess = successes.count { it.gattAttempts == 1 && it.gattResult == DirectConnectResult.SUCCESS },
        retrySuccess = successes.count { it.gattAttempts > 1 },
        gatt133Count = ordered.sumOf(CollectorExpectedWindow::gatt133Count),
        noCallbackCount = ordered.sumOf(CollectorExpectedWindow::noCallbackCount),
        fallbackScanCount = ordered.count(CollectorExpectedWindow::fallbackScanUsed),
        longestReadingGapMs = gaps.maxOrNull(),
        availabilityPercent = if (eligible.isEmpty()) 0.0 else successes.size * 100.0 / eligible.size,
        medianReceiveDelayMs = percentile(delays, 0.5),
        p95ReceiveDelayMs = percentile(delays, 0.95),
        connectAttempts = ordered.sumOf(CollectorExpectedWindow::gattAttempts),
        bleScanTimeMs =
            ordered.sumOf { window ->
                val start = window.scanStartedAt
                val end = window.scanEndedAt
                if (start != null && end != null) (end - start).coerceAtLeast(0L) else 0L
            },
        wakeLockDurationMs =
            ordered.sumOf { window ->
                val start = window.wakeLockAcquiredAt
                val end = window.completedAt
                if (start != null && end != null) (end - start).coerceIn(0L, 3L * 60_000L) else 0L
            },
        sensorNotVisibleEpisodes = ordered.count { it.fallbackScanUsed && it.advertisementSeenAt == null },
        silentWindows = eligible.count { it.cycleStartedAt == null && it.expectedAt < System.currentTimeMillis() },
        duplicateCanonicalWindows = canonicalDuplicates,
        recoveredGapCount = recovered.size,
        backfillWithinTenMinutesCount = withinSla,
        backfillWithinTenMinutesPercent = if (recovered.isEmpty()) 0.0 else withinSla * 100.0 / recovered.size,
    )
}

internal const val CGM_BACKFILL_SLA_MS = 10L * 60_000L
