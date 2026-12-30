package app.sugarwear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import app.sugarlicious.model.DiagnosticSeverity
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReconnectScheduler
import app.sugarlicious.sensor.protocol.CollectorAlarmKind
import app.sugarlicious.sensor.protocol.CollectorCycleTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Owns the durable recovery wake paths for the Watch collector.
 *
 * The scheduled slot starts direct reconnect before the sensor broadcasts. A filtered BLE
 * wake can claim the same slot if Android does not deliver the scheduled alarm.
 * Stage a future slot before risky BLE/GATT work to survive process death.
 */
internal object CgmReconnectAlarmScheduler {
    const val EXTRA_WAKE_TOKEN = "g7_wake_token"
    private const val REQUEST_CODE = 0
    private const val MIN_TRIGGER_LEAD_MS = 1_000L

    /** Idempotent lifecycle entry point: retain a valid future slot or rebuild exactly one. */
    fun ensureCollectorSchedule(
        context: Context,
        state: CgmPersistedState,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CollectorCycleTiming? {
        val sensor = state.sensor ?: return null
        if (!state.canAutoCollect()) return null
        val pending = CgmCollectorDiagnosticStore(context.applicationContext).pendingScheduledCycle()
        val validPending =
            pending?.takeIf {
                it.receiverReceivedAt == null &&
                    it.requestedReconnectEpoch?.let { requested -> requested > nowEpochMs + MIN_TRIGGER_LEAD_MS } == true &&
                    it.matchesCgmSession(sensor.sensorId, sensor.sessionId ?: sensor.sensorId)
            }
        return validPending?.let { rearmScheduledCycle(context, it, state) }
            ?: scheduleRecovery(context, state, nowEpochMs)
    }

    /** A persisted token alone does not prove that Android still has the alarm. */
    fun confirmFollowUp(context: Context, state: CgmPersistedState, now: Long): CollectorCycleTiming? =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val sensor = state.sensor ?: return@synchronized null
            if (!state.canAutoCollect()) return@synchronized null
            val app = context.applicationContext
            val pending = CgmCollectorDiagnosticStore(app).pendingScheduledCycle()
            // The receiver owns this token until the service consumes it and stages its successor.
            if (pending?.receiverReceivedAt != null) return@synchronized pending
            val trigger = pending?.requestedReconnectEpoch
            if (pending == null ||
                trigger == null ||
                trigger <= now ||
                pending.wakeToken == null ||
                !pending.matchesCgmSession(sensor.sensorId, sensor.sessionId ?: sensor.sensorId)
            ) {
                return@synchronized scheduleRecovery(app, state, now)
            }
            val alarms = app.getSystemService(AlarmManager::class.java)
            val clock = if (hasEstablishedCgmSensorSession(state)) alarmClock(app, trigger) else null
            val next = alarms.nextAlarmClock
            if (clock != null && next?.triggerTime == trigger && next.showIntent == clock.showIntent) {
                return@synchronized pending
            }
            // Another app can own the earliest visible alarm. Reusing the operation is idempotent.
            val operation = reconnectPendingIntent(app, pending.wakeToken)
            val elapsed = SystemClock.elapsedRealtime() + (trigger - now)
            val exact = armPrimary(alarms, operation, clock, elapsed, alarms.canScheduleExactAlarms())
            CgmSensorWindowWatchdog.arm(app, pending)
            if (exact == (pending.alarmKind == CollectorAlarmKind.EXACT)) pending else rearmScheduledCycle(app, pending, state)
        }

    fun rebaseAfterClockChange(
        context: Context,
        state: CgmPersistedState,
        now: Long,
        pending: CollectorCycleTiming?,
        expectedAt: Long?,
    ): CollectorCycleTiming? {
        if (!state.canAutoCollect() || state.sensor == null) return null
        if (expectedAt == null || pending == null) {
            return scheduleRecovery(context, state.copy(lastReading = null), now)
        }
        val oldExpectedAt = requireNotNull(pending.expectedReadingEpoch)
        val oldRequestedAt = requireNotNull(pending.requestedReconnectEpoch)
        val direct = directReconnectAvailable(context, state)
        val requestedAt = expectedAt + (oldRequestedAt - oldExpectedAt)
        if (expectedAt + CgmSensorWindowWatchdog.WINDOW_TOLERANCE_MS > now) {
            return scheduleRequested(context, requestedAt, expectedAt, directReconnect = direct, reserveFallbackLead = shouldReserveCgmFallbackLead(state.health))
        }
        val planned = CgmReconnectScheduler.afterExpectedWindowMiss(now, expectedAt)
        return scheduleRequested(context, planned.nextReconnectEpochMs, directReconnect = direct, reserveFallbackLead = shouldReserveCgmFallbackLead(state.health))
    }

    fun scheduleForState(
        context: Context,
        state: CgmPersistedState,
    ): CollectorCycleTiming? {
        if (!state.canAutoCollect()) return null
        val requestedAt = state.nextReconnectEpochMs ?: return null
        return scheduleRequested(
            context,
            requestedAt,
            directReconnect = directReconnectAvailable(context, state),
            reserveFallbackLead = shouldReserveCgmFallbackLead(state.health),
        )
    }

    fun scheduleSafetyForCycle(
        context: Context,
        scheduledCycle: CollectorCycleTiming?,
        state: CgmPersistedState,
        nowEpochMs: Long,
    ): CollectorCycleTiming? {
        if (!state.canAutoCollect()) return null
        val requestedAt = nextSafetyReconnectEpoch(scheduledCycle, state, nowEpochMs) ?: return null
        val expectedAt = requestedAt + CgmReconnectScheduler.PRECONNECT_LEAD_MS
        return scheduleRequested(
            context,
            requestedAt,
            expectedAt,
            directReconnect = directReconnectAvailable(context, state),
            reserveFallbackLead = shouldReserveCgmFallbackLead(state.health),
        )
    }

    fun scheduleRecovery(
        context: Context,
        state: CgmPersistedState,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CollectorCycleTiming? {
        if (!state.canAutoCollect()) return null
        val retryAt = state.nextReconnectEpochMs?.takeIf { state.waitingForPairingAuthRetry() && it > nowEpochMs }
        val requestedAt = retryAt ?: CgmReconnectScheduler.afterExpectedWindowMiss(nowEpochMs, state.liveCadenceAnchor(nowEpochMs)).nextReconnectEpochMs
        return scheduleRequested(
            context,
            requestedAt,
            directReconnect = directReconnectAvailable(context, state),
            reserveFallbackLead = shouldReserveCgmFallbackLead(state.health),
        )
    }

    /** Reasserts an already calculated slot without changing its cadence or PendingIntent identity. */
    fun rearmScheduledCycle(
        context: Context,
        cycle: CollectorCycleTiming,
        state: CgmPersistedState,
    ): CollectorCycleTiming {
        val requested =
            cycle.requestedReconnectEpoch
                ?: error("Scheduled G7 cycle has no reconnect time")
        return scheduleRequested(
            context = context,
            requestedReconnectEpochMs = requested,
            expectedReadingEpochMs =
                cycle.expectedReadingEpoch
                    ?: (requested + CgmReconnectScheduler.PRECONNECT_LEAD_MS),
            directReconnect = directReconnectAvailable(context, state),
            reserveFallbackLead = shouldReserveCgmFallbackLead(state.health),
        )
    }

    fun scheduleRequested(
        context: Context,
        requestedReconnectEpochMs: Long,
        expectedReadingEpochMs: Long = requestedReconnectEpochMs + CgmReconnectScheduler.PRECONNECT_LEAD_MS,
        directReconnect: Boolean = false,
        reserveFallbackLead: Boolean = false,
    ): CollectorCycleTiming =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val current = CgmSensorStateStore(context).read()
            if (!current.canAutoCollect()) throw kotlinx.coroutines.CancellationException("Collector paused")
            val app = context.applicationContext

            // The optional BLE wake must never prevent the primary alarm from being armed.
            try {
                CgmAdvertisementWakeScheduler.arm(app)
            } catch (error: RuntimeException) {
                android.util.Log.w("CgmReconnect", "BLE wake registration failed", error)
            }

            val strategyRequest =
                alignReconnectRequestToStrategy(
                    if (!directReconnect && shouldWidenCgmRecoveryScan(current)) {
                        minOf(requestedReconnectEpochMs, expectedReadingEpochMs - CGM_RECOVERY_SCAN_LEAD_MS)
                    } else {
                        requestedReconnectEpochMs
                    },
                    expectedReadingEpochMs,
                    directReconnect,
                    reserveFallbackLead,
                )
            val wallNow = System.currentTimeMillis()
            val elapsedNow = SystemClock.elapsedRealtime()
            val triggerAt = maxOf(strategyRequest, wallNow + MIN_TRIGGER_LEAD_MS)
            val triggerElapsed = elapsedNow + (triggerAt - wallNow)
            val diagnostics = CgmCollectorDiagnosticStore(app)
            val previous = diagnostics.pendingScheduledCycle()
            val wakeToken = UUID.randomUUID().toString()
            val pending = reconnectPendingIntent(app, wakeToken)
            val alarmManager = app.getSystemService(AlarmManager::class.java)
            val exactAllowed = alarmManager.canScheduleExactAlarms()
            val clock = if (hasEstablishedCgmSensorSession(current)) alarmClock(app, triggerAt) else null
            val exactScheduled = armPrimary(alarmManager, pending, clock, triggerElapsed, exactAllowed)
            val power = app.getSystemService(PowerManager::class.java)
            val cycle =
                canonicalCollectorCycle(
                    ledger = CgmExpectedWindowLedger(app),
                    requestedReconnectEpochMs = triggerAt,
                    expectedReadingEpochMs = expectedReadingEpochMs,
                    exactScheduled = exactScheduled,
                    canScheduleExactAlarms = exactAllowed,
                    batteryUnrestricted = CgmBackgroundAccess.isBatteryUnrestricted(app),
                    deviceIdleMode = power.isDeviceIdleMode,
                    isInteractive = power.isInteractive,
                    charging = runCatching { app.getSystemService(BatteryManager::class.java).isCharging }.getOrNull(),
                    expectedElapsedMs = elapsedNow + (expectedReadingEpochMs - wallNow),
                ).let {
                    it.copy(
                        wakeToken = wakeToken,
                        expectedReadingElapsedMs = elapsedNow + (requireNotNull(it.expectedReadingEpoch) - wallNow),
                        wakeBootCount = currentWakeBootCount(app),
                        alternateWatchdog = previous?.let { old -> old.alternateWatchdog xor (old.receiverReceivedAt != null) } ?: false,
                    )
                }
            diagnostics.stageScheduledCycle(cycle)
            // Keep the old operation until the replacement has been accepted and persisted.
            previous?.wakeToken?.let { token ->
                val replaced = reconnectPendingIntent(app, token)
                alarmManager.cancel(replaced)
                replaced.cancel()
            }
            CgmSensorWindowWatchdog.arm(app, cycle)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                app.recordCgmDiagnostic(
                    "EXPECTED_WINDOW_CREATED",
                    "EXPECTED_WINDOW_CREATED · Primary und Watchdog armiert",
                    DiagnosticSeverity.INFO,
                    mapOf(
                        "expectedWindowId" to cycle.expectedWindowId,
                        "expectedAt" to cycle.expectedReadingEpoch,
                        "primaryAlarmScheduledAt" to triggerAt,
                        "watchdogScheduledAt" to
                            (requireNotNull(cycle.expectedReadingEpoch) + CgmSensorWindowWatchdog.WINDOW_TOLERANCE_MS),
                    ),
                )
                app.recordCgmDiagnostic(
                    "PRIMARY_ALARM_ARMED",
                    "PRIMARY_ALARM_ARMED · ${cycle.alarmKind.name}",
                    DiagnosticSeverity.INFO,
                    mapOf("expectedWindowId" to cycle.expectedWindowId, "requestedReconnectEpoch" to triggerAt),
                )
            }
            cycle
        }

    fun cancel(context: Context) {
        val app = context.applicationContext
        CgmAdvertisementWakeScheduler.disarm(app)
        CgmSensorWindowWatchdog.cancel(app)
        val diagnostics = CgmCollectorDiagnosticStore(app)
        val pending = reconnectPendingIntent(app, diagnostics.pendingScheduledCycle()?.wakeToken)
        app.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
        diagnostics.discardScheduledCycle()
    }

    private fun alarmClock(context: Context, trigger: Long): AlarmManager.AlarmClockInfo {
        val show = PendingIntent.getActivity(context, REQUEST_CODE, cgmOpenAppIntent(context), PendingIntent.FLAG_IMMUTABLE)
        return AlarmManager.AlarmClockInfo(trigger, show)
    }

    private fun armPrimary(
        alarms: AlarmManager,
        operation: PendingIntent,
        clock: AlarmManager.AlarmClockInfo?,
        elapsed: Long,
        exactAllowed: Boolean,
    ): Boolean {
        if (exactAllowed) {
            try {
                if (clock != null) {
                    alarms.setAlarmClock(clock, operation)
                } else {
                    // Initial pairing has no confirmed sensor cadence.
                    alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, operation)
                }
                return true
            } catch (error: RuntimeException) {
                android.util.Log.w("CgmReconnect", "Exact wake rejected", error)
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsed, operation)
        return false
    }

    private fun reconnectPendingIntent(context: Context, wakeToken: String? = null): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, CgmReconnectReceiver::class.java).setIdentifier(wakeToken).putExtra(EXTRA_WAKE_TOKEN, wakeToken),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun directReconnectAvailable(
        context: Context,
        state: CgmPersistedState,
    ): Boolean =
        shouldUseDirectReconnect(
            effectiveCgmReconnectStrategy(
                CgmReconnectStrategyStore.read(context.applicationContext),
                state.health,
            ),
            state.sensor?.deviceAddress,
        )
}

internal fun canonicalCollectorCycle(
    ledger: CgmExpectedWindowLedger,
    requestedReconnectEpochMs: Long,
    expectedReadingEpochMs: Long,
    exactScheduled: Boolean,
    canScheduleExactAlarms: Boolean = exactScheduled,
    batteryUnrestricted: Boolean = false,
    deviceIdleMode: Boolean = false,
    isInteractive: Boolean = false,
    charging: Boolean? = null,
    expectedElapsedMs: Long? = null,
): CollectorCycleTiming {
    val alarmKind = if (exactScheduled) CollectorAlarmKind.EXACT else CollectorAlarmKind.INEXACT
    val canonical = ledger.create(expectedReadingEpochMs, requestedReconnectEpochMs, alarmKind, expectedElapsedMs)
    return CollectorCycleTiming(
        expectedWindowId = canonical.expectedWindowId,
        expectedReadingEpoch = canonical.expectedAt,
        requestedReconnectEpoch = requestedReconnectEpochMs,
        alarmKind = alarmKind,
        canScheduleExactAlarms = canScheduleExactAlarms,
        batteryUnrestricted = batteryUnrestricted,
        deviceIdleMode = deviceIdleMode,
        isInteractive = isInteractive,
        charging = charging,
    )
}

internal fun currentWakeBootCount(context: Context): Int? =
    runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
        .getOrNull()
        ?.takeIf { it >= 0 }

internal fun rebaseCgmExpectedReading(cycle: CollectorCycleTiming, wallNow: Long, elapsedNow: Long, bootCount: Int?): Long? =
    cycle.expectedReadingElapsedMs
        ?.takeIf { bootCount != null && cycle.wakeBootCount == bootCount }
        ?.let { wallNow + (it - elapsedNow) }

internal fun CollectorCycleTiming.matchesCgmSession(sensorId: String, sessionId: String): Boolean {
    val expected = expectedReadingEpoch ?: return false
    val canonicalId = expectedWindowId(sensorId, sessionId, expected)
    return expectedWindowId == canonicalId || expectedWindowId?.startsWith("$canonicalId@") == true
}

// After repeated radio failures, retain the longer recovery scan budget.
internal const val CGM_DIRECT_PRECONNECT_LEAD_MS = CgmReconnectScheduler.PRECONNECT_LEAD_MS

internal fun alignReconnectRequestToStrategy(
    requestedReconnectEpochMs: Long,
    expectedReadingEpochMs: Long,
    directReconnect: Boolean,
    reserveFallbackLead: Boolean = false,
): Long =
    when {
        reserveFallbackLead -> requestedReconnectEpochMs
        directReconnect -> expectedReadingEpochMs - CGM_DIRECT_PRECONNECT_LEAD_MS
        else -> requestedReconnectEpochMs
    }

internal fun nextSafetyReconnectEpoch(
    scheduledCycle: CollectorCycleTiming?,
    state: CgmPersistedState,
    nowEpochMs: Long,
): Long? {
    if (!state.canAutoCollect()) return null
    scheduledCycle?.expectedReadingEpoch?.let { expected ->
        return CgmReconnectScheduler.afterExpectedWindowMiss(maxOf(nowEpochMs, expected), expected).nextReconnectEpochMs
    }
    state.nextReconnectEpochMs
        ?.takeIf { it > nowEpochMs + 1_000L && state.lastReading?.timestampEpochMs?.let { measured -> measured > nowEpochMs } != true }
        ?.let { return it }
    return CgmReconnectScheduler
        .afterExpectedWindowMiss(
            nowEpochMs,
            state.liveCadenceAnchor(nowEpochMs),
        ).nextReconnectEpochMs
}

internal fun stagedSafetyCycle(
    currentCycle: CollectorCycleTiming?,
    pendingCycle: CollectorCycleTiming?,
): CollectorCycleTiming? {
    val currentExpected = currentCycle?.expectedReadingEpoch ?: return null
    val expectedSafetySlot = currentExpected + CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS
    val currentElapsed = currentCycle.expectedReadingElapsedMs
    return pendingCycle?.takeIf {
        if (currentElapsed != null && it.expectedReadingElapsedMs != null && it.wakeBootCount == currentCycle.wakeBootCount) {
            val expectedElapsed = currentElapsed + CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS
            kotlin.math.abs(requireNotNull(it.expectedReadingElapsedMs) - expectedElapsed) <= CGM_READING_IDENTITY_TOLERANCE_MS
        } else {
            it.expectedReadingEpoch == expectedSafetySlot
        }
    }
}
