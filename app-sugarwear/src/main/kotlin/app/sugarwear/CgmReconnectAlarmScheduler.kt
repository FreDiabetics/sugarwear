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
 * The exact/inexact AlarmManager slot is the primary wake path. The legacy bounded-scan strategy
 * may additionally register a filtered PendingIntent scan; direct reconnect deliberately disarms
 * it so the OS does not scan continuously between sensor windows. A future alarm is staged before
 * risky BLE/GATT work begins, so process
 * death during a cycle cannot strand the collector.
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
        if (!state.collectorEnabled) return null
        val pending = CgmCollectorDiagnosticStore(context.applicationContext).pendingScheduledCycle()
        val validPending =
            pending?.takeIf {
                it.requestedReconnectEpoch?.let { requested -> requested > nowEpochMs + MIN_TRIGGER_LEAD_MS } == true &&
                    it.matchesCgmSession(sensor.sensorId, sensor.sessionId ?: sensor.sensorId)
            }
        return validPending?.let { rearmScheduledCycle(context, it, state) }
            ?: scheduleRecovery(context, state, nowEpochMs)
    }

    fun rebaseAfterClockChange(
        context: Context,
        state: CgmPersistedState,
        now: Long,
        pending: CollectorCycleTiming?,
        expectedAt: Long?,
    ): CollectorCycleTiming? {
        if (!state.collectorEnabled || state.sensor == null) return null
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
        if (!state.collectorEnabled) return null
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
        if (!state.collectorEnabled) return null
        val requestedAt = nextSafetyReconnectEpoch(scheduledCycle, state, nowEpochMs) ?: return null
        val expectedAt =
            scheduledCycle?.expectedReadingEpoch?.plus(CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS)
                ?: requestedAt + CgmReconnectScheduler.PRECONNECT_LEAD_MS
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
        if (!state.collectorEnabled) return null
        val plan = CgmReconnectScheduler.afterExpectedWindowMiss(nowEpochMs, state.lastReading?.timestampEpochMs)
        return scheduleRequested(
            context,
            plan.nextReconnectEpochMs,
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
            if (!current.collectorEnabled) throw kotlinx.coroutines.CancellationException("Collector paused")
            val app = context.applicationContext

            if (directReconnect) {
                CgmAdvertisementWakeScheduler.disarm(app)
            } else {
                CgmAdvertisementWakeScheduler.arm(app)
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
            val wakeToken = UUID.randomUUID().toString()
            val pending = reconnectPendingIntent(app, wakeToken)
            val alarmManager = app.getSystemService(AlarmManager::class.java)
            val exactAllowed = alarmManager.canScheduleExactAlarms()
            val exactScheduled =
                if (exactAllowed) {
                    runCatching {
                        alarmManager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pending)
                        true
                    }.getOrElse {
                        alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pending)
                        false
                    }
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pending)
                    false
                }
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
                    )
                }
            CgmCollectorDiagnosticStore(app).stageScheduledCycle(cycle)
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
        val pending = reconnectPendingIntent(app)
        app.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
        CgmCollectorDiagnosticStore(app).discardScheduledCycle()
    }

    private fun reconnectPendingIntent(context: Context, wakeToken: String? = null): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, CgmReconnectReceiver::class.java).putExtra(EXTRA_WAKE_TOKEN, wakeToken),
            PendingIntent.FLAG_IMMUTABLE or if (wakeToken != null) PendingIntent.FLAG_CANCEL_CURRENT else 0,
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

// Healthy direct connections retain the short lead. Periodic direct probes during radio
// recovery preserve the earlier scan wake so a 20 s GATT timeout leaves time to hear advertising.
internal const val CGM_DIRECT_PRECONNECT_LEAD_MS = 10_000L

internal fun alignReconnectRequestToStrategy(
    requestedReconnectEpochMs: Long,
    expectedReadingEpochMs: Long,
    directReconnect: Boolean,
    reserveFallbackLead: Boolean = false,
): Long =
    if (directReconnect && !reserveFallbackLead) {
        maxOf(requestedReconnectEpochMs, expectedReadingEpochMs - CGM_DIRECT_PRECONNECT_LEAD_MS)
    } else {
        requestedReconnectEpochMs
    }

internal fun nextSafetyReconnectEpoch(
    scheduledCycle: CollectorCycleTiming?,
    state: CgmPersistedState,
    nowEpochMs: Long,
): Long? {
    if (!state.collectorEnabled) return null
    scheduledCycle?.expectedReadingEpoch?.let { expected ->
        return expected +
            CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS -
            CgmReconnectScheduler.PRECONNECT_LEAD_MS
    }
    state.nextReconnectEpochMs
        ?.takeIf { it > nowEpochMs + 1_000L && state.lastReading?.timestampEpochMs?.let { measured -> measured > nowEpochMs } != true }
        ?.let { return it }
    return CgmReconnectScheduler
        .afterExpectedWindowMiss(
            nowEpochMs,
            state.lastReading?.timestampEpochMs,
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
