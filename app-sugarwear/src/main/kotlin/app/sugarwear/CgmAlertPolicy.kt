package app.sugarwear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.edit
import app.sugarlicious.model.CgmPresentationPolicy
import app.sugarlicious.model.CgmPresentationStatus
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.DiagnosticSeverity
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmSessionState
import kotlinx.coroutines.runBlocking

internal object CgmAlertPolicyStore {
    private const val PREFS = "g7_alert_policy"
    private const val KEY_ALARMS_ENABLED = "alarms_enabled"
    private const val KEY_AUTOMATIC_ENABLE_AT = "automatic_enable_at"

    fun alarmsEnabled(
        context: Context,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Boolean = CgmSensorStateStore(context).read().collectorEnabled && configuredEnabled(context, nowEpochMs)

    fun configuredEnabled(context: Context, nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        val preferences =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (preferences.contains("local_alarms_enabled")) return preferences.getBoolean("local_alarms_enabled", false)
        // Retain the saved alarm policy for upgrades until the user chooses the local setting.
        return preferences.getBoolean(KEY_ALARMS_ENABLED, false) ||
            preferences.getLong(KEY_AUTOMATIC_ENABLE_AT, 0L).let { it > 0L && nowEpochMs >= it }
    }

    fun nextAutomaticEnableAt(
        context: Context,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Long? =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_AUTOMATIC_ENABLE_AT, 0L)
            .takeIf { it > nowEpochMs }

    fun setLocalEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean("local_alarms_enabled", enabled) }
    }
}

internal const val CGM_SIGNAL_LOSS_AFTER_MS = CgmPresentationPolicy.SIGNAL_LOSS_AFTER_MS
private const val CGM_SIGNAL_LOSS_RECOVERY_CHECK_MS = 15L * 60_000L

/**
 * Keeps a missed signal-loss deadline on a deterministic recovery cadence. Clamping an expired
 * deadline to now + 1 second caused every failed collector cycle to replace the alarm with another
 * immediate wakeup. Anchoring recovery checks to the original deadline prevents both drift and a
 * wakeup storm while retaining a maximum fifteen-minute recovery check interval.
 */
internal fun nextCgmSignalLossMonitorAt(
    signalLossDeadlineEpochMs: Long,
    nowEpochMs: Long,
): Long {
    if (signalLossDeadlineEpochMs > nowEpochMs) return signalLossDeadlineEpochMs
    val elapsed = nowEpochMs - signalLossDeadlineEpochMs
    val completedIntervals = elapsed / CGM_SIGNAL_LOSS_RECOVERY_CHECK_MS
    return signalLossDeadlineEpochMs + (completedIntervals + 1L) * CGM_SIGNAL_LOSS_RECOVERY_CHECK_MS
}

internal fun isCgmSignalLoss(
    lastReadingEpochMs: Long?,
    nowEpochMs: Long,
): Boolean =
    CgmPresentationPolicy.classify(lastReadingEpochMs, CgmQuality.VALID, nowEpochMs) ==
        CgmPresentationStatus.SIGNAL_LOSS

internal fun shouldPostImmediateCollectorAlert(
    alarmsEnabled: Boolean,
    error: CgmCollectorError,
    sessionState: CgmSessionState,
): Boolean {
    if (!alarmsEnabled) return false
    if (!error.recoverable || error.code == CGM_BLUETOOTH_OFF_CODE) return true
    return sessionState == CgmSessionState.USER_INTERVENTION_REQUIRED ||
        sessionState == CgmSessionState.REQUIRES_REBOND ||
        sessionState == CgmSessionState.REQUIRES_FULL_HANDSHAKE
}

internal object CgmSignalLossMonitor {
    const val ACTION_STARTUP_ALARM_RECOVERY = "app.sugarwear.action.STARTUP_ALARM_RECOVERY"
    private const val REQUEST_CODE = 7011
    private const val MIN_TRIGGER_LEAD_MS = 1_000L

    fun refreshFromAppStart(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        val state = CgmSensorStateStore(context).read()
        if (!state.collectorEnabled || state.sensor == null) return@synchronized
        evaluateAndRearm(context, now, restoring = true)
        CgmAlarmCoordinator.restore(context, now)
    }

    // A delivered one-shot wake must survive failures in notification delivery, storage
    // or BLE recovery. Evaluate first, then rearm from the current session under the lock.
    fun evaluateAndRearm(
        context: Context,
        now: Long,
        restoring: Boolean = false,
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        val state = CgmSensorStateStore(context).read()
        if (!state.collectorEnabled || state.sensor == null) return@synchronized
        try {
            if (restoring) {
                CgmAlarmCoordinator.reevaluateSavedConditions(context, now)
            } else {
                CgmAlarmCoordinator.onSignalLoss(context, state.lastReading, now)
            }
            scheduleFromState(context, CgmSensorStateStore(context).read(), now)
        } catch (error: RuntimeException) {
            scheduleRecoveryHealthCheck(context, now + RETRY_AFTER_FAILURE_MS)
            throw error
        }
    }

    private const val RETRY_AFTER_FAILURE_MS = 60_000L

    fun scheduleStartupRecovery(context: Context) {
        schedule(context, System.currentTimeMillis(), action = ACTION_STARTUP_ALARM_RECOVERY)
    }

    fun scheduleFromState(
        context: Context,
        state: CgmPersistedState,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) {
        if (!state.collectorEnabled) {
            cancel(context)
            return
        }
        val lifetimeCheck = CgmAlarmCoordinator.reconcileSensorLifetime(context, nowEpochMs)
        val healthCheck =
            state.correctedLiveContactAt(nowEpochMs)?.let {
                nextCgmSignalLossMonitorAt(it + CGM_SIGNAL_LOSS_AFTER_MS, nowEpochMs)
            }
        val alarmCheck = CgmAlarmCoordinator.nextTimedEvaluationAt(context, state, nowEpochMs)
        val next = listOfNotNull(healthCheck, alarmCheck, lifetimeCheck).minOrNull()
        if (next == null) cancel(context) else schedule(context, next, nowEpochMs)
    }

    fun cancel(context: Context) {
        val pending = pendingIntent(context)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
    }

    fun schedulePolicyRecheck(
        context: Context,
        atEpochMs: Long,
    ) {
        schedule(context, atEpochMs)
    }

    fun scheduleRecoveryHealthCheck(
        context: Context,
        atEpochMs: Long,
    ) {
        schedule(context, atEpochMs)
    }

    private fun schedule(
        context: Context,
        requestedAtEpochMs: Long,
        nowEpochMs: Long = System.currentTimeMillis(),
        action: String? = null,
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!CgmSensorStateStore(context).read().collectorEnabled) return@synchronized
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val triggerElapsed = SystemClock.elapsedRealtime() + maxOf(requestedAtEpochMs - nowEpochMs, MIN_TRIGGER_LEAD_MS)
        val pending = pendingIntent(app, action)
        val exactAllowed = alarmManager.canScheduleExactAlarms()
        if (exactAllowed) {
            runCatching {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pending)
            }.getOrElse {
                alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pending)
            }
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pending)
        }
    }

    private fun pendingIntent(context: Context, action: String? = null): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, CgmSignalLossReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

class CgmSignalLossReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        // State deserialization, alarm-channel creation and notification delivery may all touch
        // disk or system services. A BroadcastReceiver only has a few seconds on its main thread;
        // keeping the complete signal-loss path behind goAsync avoids ANRs that would kill the
        // collector process precisely while it is waiting for the next sensor advertisement.
        val pending = goAsync()
        CgmReceiverWork
            .dispatcher { app, action ->
                try {
                    val now = System.currentTimeMillis()
                    if (action == CgmSignalLossMonitor.ACTION_STARTUP_ALARM_RECOVERY) {
                        CgmSignalLossMonitor.refreshFromAppStart(app, now)
                        return@dispatcher
                    }
                    try {
                        CgmSignalLossMonitor.evaluateAndRearm(app, now)
                    } finally {
                        // A failed alarm delivery must not strand the next collector slot.
                        CgmRuntimeReconciler.reconcile(app, CgmRuntimeEntryPoint.SIGNAL_LOSS, nowEpochMs = now)
                    }
                    val updatedState = CgmSensorStateStore(app).read()
                    if (!updatedState.collectorEnabled || updatedState.sensor == null) {
                        return@dispatcher
                    }
                    val updatedLastReadingAt = updatedState.correctedLiveContactAt(now)

                    if (!isCgmSignalLoss(updatedLastReadingAt, now)) {
                        return@dispatcher
                    }

                    if (!CgmAlertPolicyStore.alarmsEnabled(app)) {
                        val nextHealthCheck = now + CGM_SIGNAL_LOSS_RECOVERY_CHECK_MS
                        val nextPolicyCheck = CgmAlertPolicyStore.nextAutomaticEnableAt(app, now)
                        CgmSignalLossMonitor.schedulePolicyRecheck(app, minOf(nextPolicyCheck ?: nextHealthCheck, nextHealthCheck))
                        runBlocking {
                            app.recordCgmDiagnostic(
                                code = "G7-SIGNAL-LOSS-SUPPRESSED",
                                message = "Direct G7 signal loss suppressed by the configured alarm policy",
                                severity = DiagnosticSeverity.INFO,
                                metadata = mapOf("lastReadingEpochMs" to updatedLastReadingAt),
                            )
                        }
                        return@dispatcher
                    }
                } catch (error: RuntimeException) {
                    runBlocking {
                        app.recordCgmDiagnostic(
                            code = "G7-SIGNAL-LOSS-500",
                            message = "Asynchronous signal-loss evaluation failed",
                            severity = DiagnosticSeverity.ERROR,
                            metadata = mapOf("errorType" to error.javaClass.simpleName.take(40)),
                        )
                    }
                }
            }.dispatch(context, intent.action, onFinished = pending::finish)
    }
}
