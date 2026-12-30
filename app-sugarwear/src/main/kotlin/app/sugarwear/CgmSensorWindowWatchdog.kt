package app.sugarwear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import app.sugarlicious.model.DiagnosticSeverity
import app.sugarlicious.sensor.protocol.CollectorCycleClassification
import app.sugarlicious.sensor.protocol.CollectorCycleTiming
import kotlinx.coroutines.runBlocking

internal data class CgmWatchdogDecision(
    val missed: Boolean,
    val reason: String,
)

internal fun evaluateCgmWindowWatchdog(
    expectedAt: Long,
    nowEpochMs: Long,
    primaryTriggeredAt: Long?,
    cycleStartedAt: Long?,
    readingReceivedAt: Long?,
    finalResult: CollectorCycleClassification?,
    activeCycle: Boolean,
    plausibleFutureTriggerEpochMs: Long?,
    toleranceMs: Long = CgmSensorWindowWatchdog.WINDOW_TOLERANCE_MS,
): CgmWatchdogDecision {
    if (nowEpochMs < expectedAt + toleranceMs) return CgmWatchdogDecision(false, "WINDOW_NOT_DUE")
    if (readingReceivedAt != null || finalResult != null) return CgmWatchdogDecision(false, "WINDOW_COMPLETED")
    if (activeCycle) return CgmWatchdogDecision(false, "CYCLE_ACTIVE")
    if (plausibleFutureTriggerEpochMs != null && plausibleFutureTriggerEpochMs > nowEpochMs) {
        return CgmWatchdogDecision(false, "FUTURE_RECOVERY_PRESENT")
    }
    return CgmWatchdogDecision(
        true,
        when {
            cycleStartedAt != null -> "STALE_CYCLE_WITHOUT_RUNTIME"
            primaryTriggeredAt != null -> "SERVICE_START_FAILED"
            else -> "MISSED_SENSOR_WINDOW"
        },
    )
}

internal object CgmSensorWindowWatchdog {
    const val WINDOW_TOLERANCE_MS = 45_000L
    private const val REQUEST_CODE = 7011
    private const val ALTERNATE_REQUEST_CODE = 7013
    private const val EXTRA_WINDOW_ID = "expectedWindowId"
    private const val EXTRA_EXPECTED_AT = "expectedAt"
    private const val EXTRA_DUE_ELAPSED = "dueElapsed"

    fun arm(
        context: Context,
        cycle: CollectorCycleTiming,
    ) {
        val expectedAt = cycle.expectedReadingEpoch ?: return
        val windowId = cycle.expectedWindowId ?: expectedWindowId(expectedAt)
        val triggerAt = expectedAt + WINDOW_TOLERANCE_MS
        val app = context.applicationContext
        val dueElapsed =
            cycle.expectedReadingElapsedMs?.plus(WINDOW_TOLERANCE_MS)
                ?: (SystemClock.elapsedRealtime() + (triggerAt - System.currentTimeMillis()))
        val pending = pendingIntent(app, windowId, expectedAt, dueElapsed, cycle.alternateWatchdog)
        val alarms = app.getSystemService(AlarmManager::class.java)
        val exactAllowed = alarms.canScheduleExactAlarms()
        if (exactAllowed) {
            runCatching { alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, dueElapsed, pending) }
                .getOrElse { alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, dueElapsed, pending) }
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, dueElapsed, pending)
        }
        CgmExpectedWindowLedger(app).markWatchdogScheduled(windowId, triggerAt)
    }

    fun cancel(context: Context) {
        val app = context.applicationContext
        cancelSlot(app, false)
        cancelSlot(app, true)
    }

    fun cancelSlot(context: Context, alternate: Boolean) {
        val pending = pendingIntent(context, null, 0L, alternate = alternate)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
    }

    private fun pendingIntent(
        context: Context,
        windowId: String?,
        expectedAt: Long,
        dueElapsed: Long = 0L,
        alternate: Boolean = false,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            if (alternate) ALTERNATE_REQUEST_CODE else REQUEST_CODE,
            Intent(context, CgmSensorWindowWatchdogReceiver::class.java).apply {
                putExtra(EXTRA_WINDOW_ID, windowId)
                putExtra(EXTRA_EXPECTED_AT, expectedAt)
                putExtra(EXTRA_DUE_ELAPSED, dueElapsed)
            },
            PendingIntent.FLAG_IMMUTABLE or if (windowId != null) PendingIntent.FLAG_UPDATE_CURRENT else 0,
        )

    fun windowId(intent: Intent): String? = intent.getStringExtra(EXTRA_WINDOW_ID)

    fun expectedAt(intent: Intent): Long = intent.getLongExtra(EXTRA_EXPECTED_AT, 0L)

    fun dueElapsed(intent: Intent): Long = intent.getLongExtra(EXTRA_DUE_ELAPSED, 0L)
}

class CgmSensorWindowWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val windowId = CgmSensorWindowWatchdog.windowId(intent)
        val expectedAt = CgmSensorWindowWatchdog.expectedAt(intent)
        if (windowId == null || expectedAt <= 0L) return
        val dueElapsed = CgmSensorWindowWatchdog.dueElapsed(intent)
        val pendingResult = goAsync()
        CgmReceiverWork
            .dispatcher { app, _ -> handleWatchdog(app, windowId, expectedAt, dueElapsed) }
            .dispatch(context, intent.action, onFinished = pendingResult::finish)
    }

    private fun handleWatchdog(
        app: Context,
        windowId: String,
        expectedAt: Long,
        dueElapsed: Long,
    ) {
        val now = System.currentTimeMillis()
        val decisionNow =
            if (dueElapsed > 0L) {
                expectedAt + CgmSensorWindowWatchdog.WINDOW_TOLERANCE_MS + (SystemClock.elapsedRealtime() - dueElapsed)
            } else {
                now
            }
        val ledger = CgmExpectedWindowLedger(app)
        ledger.markWatchdogTriggered(windowId, now)
        val window = ledger.window(windowId) ?: return
        val state = CgmSensorStateStore(app).read()
        val sensor = state.sensor ?: return
        if (!state.canAutoCollect() ||
            CgmCredentialStore(app).read() == null ||
            window.sensorId != sensor.sensorId ||
            window.sessionId != (sensor.sessionId ?: sensor.sensorId)
        ) {
            return
        }
        val pending = CgmCollectorDiagnosticStore(app).pendingScheduledCycle()
        if (decisionNow < expectedAt + CgmSensorWindowWatchdog.WINDOW_TOLERANCE_MS) {
            synchronized(CgmSensorStateStore.lifecycleLock) {
                val current = CgmCollectorDiagnosticStore(app).pendingScheduledCycle()
                val stillOpen = ledger.window(windowId)?.let { it.finalResult == null && it.readingReceivedAt == null } == true
                if (current?.expectedWindowId == windowId && stillOpen) {
                    CgmSensorWindowWatchdog.arm(app, current)
                }
            }
            return
        }
        val decision =
            evaluateCgmWindowWatchdog(
                expectedAt = expectedAt,
                nowEpochMs = decisionNow,
                primaryTriggeredAt = window.primaryAlarmTriggeredAt,
                cycleStartedAt = window.cycleStartedAt,
                readingReceivedAt = window.readingReceivedAt,
                finalResult = window.finalResult,
                activeCycle = CgmCollectorRuntimeRegistry.hasLiveCycle(),
                plausibleFutureTriggerEpochMs =
                    pending?.takeIf { it.expectedWindowId == windowId }?.requestedReconnectEpoch?.let { decisionNow + (it - now) },
            )
        runBlocking {
            app.recordCgmDiagnostic(
                code = "WATCHDOG_FIRED",
                message = "WATCHDOG_FIRED · ${decision.reason}",
                severity = if (decision.missed) DiagnosticSeverity.WARNING else DiagnosticSeverity.INFO,
                metadata =
                    mapOf(
                        "expectedWindowId" to windowId,
                        "expectedAt" to expectedAt,
                        "latenessMs" to (now - expectedAt),
                        "primaryAlarmTriggeredAt" to window.primaryAlarmTriggeredAt,
                        "cycleStartedAt" to window.cycleStartedAt,
                        "futureTriggerEpochMs" to pending?.requestedReconnectEpoch,
                    ),
            )
        }
        if (!decision.missed) return
        ledger.markFinal(windowId, CollectorCycleClassification.MISSED_SENSOR_WINDOW, recoveryRequired = true)
        runBlocking {
            app.recordCgmDiagnostic(
                "WINDOW_RECOVERY_STARTED",
                "WINDOW_RECOVERY_STARTED · verpasstes Sensorfenster",
                DiagnosticSeverity.WARNING,
                mapOf("expectedWindowId" to windowId, "expectedAt" to expectedAt),
            )
        }
        CgmRuntimeReconciler.reconcile(
            context = app,
            entryPoint = CgmRuntimeEntryPoint.WATCHDOG,
            nowEpochMs = now,
        )
        val repaired = CgmCollectorDiagnosticStore(app).pendingScheduledCycle()
        runBlocking {
            app.recordCgmDiagnostic(
                code = "MISSED_SENSOR_WINDOW",
                message = "MISSED_SENSOR_WINDOW · Recovery-Zeitpfad wiederhergestellt",
                severity = DiagnosticSeverity.WARNING,
                metadata =
                    mapOf(
                        "expectedWindowId" to windowId,
                        "expectedAt" to expectedAt,
                        "nextReconnectEpochMs" to repaired?.requestedReconnectEpoch,
                    ),
            )
            app.recordCgmDiagnostic(
                if (repaired?.requestedReconnectEpoch != null) "WINDOW_RECOVERY_SUCCESS" else "WINDOW_RECOVERY_FAILED",
                if (repaired?.requestedReconnectEpoch != null) {
                    "WINDOW_RECOVERY_SUCCESS · NEXT_WINDOW_REARMED"
                } else {
                    "WINDOW_RECOVERY_FAILED · kein zukünftiger Trigger"
                },
                if (repaired?.requestedReconnectEpoch != null) DiagnosticSeverity.INFO else DiagnosticSeverity.ERROR,
                mapOf("expectedWindowId" to windowId, "nextReconnectEpochMs" to repaired?.requestedReconnectEpoch),
            )
        }
    }
}
