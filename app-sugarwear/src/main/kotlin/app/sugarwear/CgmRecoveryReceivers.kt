package app.sugarwear

import android.app.AlarmManager
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import app.sugarlicious.sensor.protocol.CollectorCycleClassification
import app.sugarlicious.sensor.protocol.CollectorDiagnosticResult
import app.sugarlicious.sensor.protocol.CollectorDiagnosticStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class CgmReceiverWorkDispatcher(
    private val launch: ((() -> Unit) -> Unit),
    private val recover: (Context, String?) -> Unit,
    private val recoveryLock: Any? = null,
    private val scheduleTimeout: (Long, () -> Unit) -> Unit = CgmReceiverDeadline::schedule,
) {
    fun dispatch(
        context: Context,
        action: String?,
        onBeforeLaunch: () -> Unit = {},
        onLaunchFailure: () -> Unit = {},
        onFinished: () -> Unit,
    ) {
        val finished = AtomicBoolean(false)
        val finishOnce = { if (finished.compareAndSet(false, true)) onFinished() }
        try {
            scheduleTimeout(RECEIVER_WORK_TIMEOUT_MS, finishOnce)
            onBeforeLaunch()
            launch {
                try {
                    val appContext = context.applicationContext
                    recoveryLock?.let { lock -> synchronized(lock) { recover(appContext, action) } }
                        ?: recover(appContext, action)
                } catch (error: RuntimeException) {
                    // A receiver worker exception must not kill the foreground collector.
                    android.util.Log.e("CgmReceiverWork", "Background recovery failed for $action", error)
                } finally {
                    finishOnce()
                }
            }
        } catch (error: Throwable) {
            runCatching(onLaunchFailure).exceptionOrNull()?.let(error::addSuppressed)
            finishOnce()
            throw error
        }
    }

    private companion object {
        const val RECEIVER_WORK_TIMEOUT_MS = 8_000L
    }
}

private object CgmReceiverDeadline {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun schedule(timeoutMs: Long, block: () -> Unit) {
        scope.launch {
            delay(timeoutMs)
            block()
        }
    }
}

internal class CgmOrderedWorkLauncher(
    threadName: String,
) : Closeable {
    private val executor: ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, threadName).apply { isDaemon = true }
        }

    fun launch(block: () -> Unit) = executor.execute(block)

    override fun close() = executor.shutdownNow().let { }
}

internal object CgmReceiverWork {
    private val orderedLauncher = CgmOrderedWorkLauncher("g7-receiver-work")
    private val recoveryLock = Any()

    fun dispatcher(recover: (Context, String?) -> Unit) =
        CgmReceiverWorkDispatcher(
            launch = orderedLauncher::launch,
            recover = recover,
            recoveryLock = recoveryLock,
        )
}

private object CgmBootRecovery {
    val dispatcher = CgmReceiverWork.dispatcher(::recover)

    private fun recover(
        context: Context,
        action: String?,
    ) {
        val state = CgmSensorStateStore(context).read()
        if (!shouldRestoreCgmCollector(action, state.collectorEnabled)) return
        if (action == Intent.ACTION_TIME_CHANGED) {
            synchronized(CgmSensorStateStore.lifecycleLock) {
                val store = CgmSensorStateStore(context)
                val current = store.read()
                val now = System.currentTimeMillis()
                if (current.canAutoCollect() && CgmCredentialStore(context).read() != null) {
                    val sensor = current.sensor ?: return@synchronized
                    val pending =
                        CgmCollectorDiagnosticStore(context)
                            .pendingScheduledCycle()
                            ?.takeIf { it.matchesCgmSession(sensor.sensorId, sensor.sessionId ?: sensor.sensorId) }
                    val rebasedExpectedAt =
                        pending?.let {
                            rebaseCgmExpectedReading(it, now, android.os.SystemClock.elapsedRealtime(), currentWakeBootCount(context))
                        }
                    val correction = rebasedExpectedAt?.minus(requireNotNull(pending.expectedReadingEpoch)) ?: 0L
                    val cycle = CgmReconnectAlarmScheduler.rebaseAfterClockChange(context, current, now, pending, rebasedExpectedAt)
                    if (cycle != null && pending?.expectedWindowId != cycle.expectedWindowId) {
                        CgmExpectedWindowLedger(context).discardUnstartedWindow(pending?.expectedWindowId)
                    }
                    store.saveFromCollector(
                        current.copy(
                            nextReconnectEpochMs = cycle?.requestedReconnectEpoch,
                            lastSuccessfulConnectionEpochMs = current.lastSuccessfulConnectionEpochMs?.plus(correction),
                            lastReadingClockCorrectionMs = current.lastReadingClockCorrectionMs + correction,
                        ),
                    )
                    CgmSignalLossMonitor.scheduleFromState(context, store.read(), now)
                }
            }
            return
        }
        val exactAlarmGrant = action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        if (exactAlarmGrant && !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()) return
        // Restore the durable wake path before requesting the service. A foreground-start
        // timeout can arrive asynchronously after startForegroundService has returned.
        try {
            CgmReconnectAlarmScheduler.ensureCollectorSchedule(context, state)
        } catch (error: RuntimeException) {
            android.util.Log.e("CgmBootRecovery", "Could not restore the collector wake", error)
        }
        try {
            // The alarm wake runs independently of the boot broadcast and collector startup.
            CgmSignalLossMonitor.scheduleStartupRecovery(context)
        } catch (error: RuntimeException) {
            android.util.Log.e("CgmBootRecovery", "Could not schedule alarm recovery", error)
        }
        if (!exactAlarmGrant) {
            try {
                CgmCollectorService.resumeEnabled(context, restoringAfterBoot = action == Intent.ACTION_BOOT_COMPLETED)
            } catch (error: RuntimeException) {
                android.util.Log.e("CgmBootRecovery", "Collector restart rejected", error)
            }
        }
    }
}

internal fun shouldRestoreCgmCollector(
    action: String?,
    collectorEnabled: Boolean,
): Boolean =
    collectorEnabled &&
        (
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED ||
                action == Intent.ACTION_TIME_CHANGED ||
                action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )

internal fun shouldRecoverCgmAfterBluetoothState(
    action: String?,
    adapterState: Int,
    collectorEnabled: Boolean,
    hasSensor: Boolean,
): Boolean =
    action == BluetoothAdapter.ACTION_STATE_CHANGED &&
        adapterState == BluetoothAdapter.STATE_ON &&
        collectorEnabled &&
        hasSensor

class CgmBluetoothStateReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
        val adapterState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
        val pendingResult = goAsync()
        CgmReceiverWork
            .dispatcher { app, action ->
                if (adapterState == BluetoothAdapter.STATE_TURNING_OFF || adapterState == BluetoothAdapter.STATE_OFF) {
                    synchronized(CgmSensorStateStore.lifecycleLock) {
                        CgmCollectorRuntimeRegistry.cancelLiveCycle()
                        SensorScanner.forceCleanup()
                        CgmAdvertisementWakeScheduler.disarm(app)
                    }
                }
                if (adapterState == BluetoothAdapter.STATE_OFF || adapterState == BluetoothAdapter.STATE_ON) {
                    CgmAlarmCoordinator.onBluetoothChanged(app, enabled = adapterState == BluetoothAdapter.STATE_ON)
                    CgmCollectorTileService.requestUpdate(app)
                }
                val state = CgmSensorStateStore(app).read()
                if (!shouldRecoverCgmAfterBluetoothState(action, adapterState, state.canAutoCollect(), state.sensor != null)) {
                    return@dispatcher
                }
                SensorScanner.forceCleanup()
                CgmGattCallbackDispatcher.reset()
                CgmRuntimeReconciler.reconcile(app, CgmRuntimeEntryPoint.RECONNECT_RECEIVER)
                CgmReconnectAlarmScheduler.ensureCollectorSchedule(app, CgmSensorStateStore(app).read())
                CgmCollectorService.restart(app)
            }.dispatch(context, intent.action) { pendingResult.finish() }
    }
}

/**
 * Very short alarm→FGS CPU handoff. The normal bounded cycle WakeLock in CgmCollectorService takes
 * over immediately after the service starts. The timeout guarantees that a failed service launch
 * cannot leave the CPU held indefinitely.
 */
internal object CgmWakeHandoff {
    private var wakeLock: PowerManager.WakeLock? = null
    private var nextLease = 0L
    private val leases = mutableSetOf<Long>()

    @Synchronized
    fun acquire(context: Context): Long {
        if (wakeLock?.isHeld != true) {
            leases.clear()
            wakeLock =
                context.applicationContext
                    .getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${context.packageName}:G7AlarmHandoff")
                    .apply {
                        setReferenceCounted(false)
                        acquire(HANDOFF_TIMEOUT_MS)
                    }
        }
        val lease = ++nextLease
        leases.add(lease)
        return lease
    }

    @Synchronized
    fun release(lease: Long) {
        if (leases.remove(lease) && leases.isEmpty()) release()
    }

    @Synchronized
    fun release() {
        leases.clear()
        wakeLock?.let { lock -> if (lock.isHeld) runCatching { lock.release() } }
        wakeLock = null
    }

    private const val HANDOFF_TIMEOUT_MS = 15_000L
}

class CgmBootReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (!shouldRestoreCgmCollector(intent.action, collectorEnabled = true)) return
        val pendingResult = goAsync()
        CgmBootRecovery.dispatcher.dispatch(context, intent.action) { pendingResult.finish() }
    }
}

class CgmReconnectReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val wakeToken = intent.getStringExtra(CgmReconnectAlarmScheduler.EXTRA_WAKE_TOKEN) ?: return
        val receivedAt = System.currentTimeMillis()
        val pendingResult = goAsync()
        var lease = 0L
        CgmReceiverWork
            .dispatcher { app, _ ->
                var transferred = false
                try {
                    transferred = recoverScheduledReconnect(app, wakeToken, receivedAt, lease)
                } finally {
                    if (!transferred) CgmWakeHandoff.release(lease)
                }
            }.dispatch(
                context = context,
                action = intent.action,
                onBeforeLaunch = { lease = CgmWakeHandoff.acquire(context) },
                onLaunchFailure = { CgmWakeHandoff.release(lease) },
                onFinished = pendingResult::finish,
            )
    }

    private fun recoverScheduledReconnect(context: Context, wakeToken: String, receivedAt: Long, lease: Long): Boolean =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val state = CgmSensorStateStore(context).read()
            if (!state.canAutoCollect()) return@synchronized false
            val diagnosticStore = CgmCollectorDiagnosticStore(context)
            val scheduled = diagnosticStore.markScheduledAlarmReceived(wakeToken, receivedAt) ?: return@synchronized false
            var handedOffToService = false
            try {
                val now = System.currentTimeMillis()
                CgmExpectedWindowLedger(context).markPrimaryTriggered(scheduled.expectedWindowId, receivedAt)
                // The service will stage the following slot before BLE work. At receiver level this is an
                // observation-only reconciliation so the just-fired diagnostic envelope is not replaced.
                CgmRuntimeReconciler.reconcile(
                    context,
                    CgmRuntimeEntryPoint.RECONNECT_RECEIVER,
                    allowRepair = false,
                    nowEpochMs = now,
                )
                CgmExpectedWindowLedger(context).markServiceRequested(scheduled.expectedWindowId, System.currentTimeMillis())
                runCatching { CgmCollectorService.startScheduledReconnect(context, wakeToken, lease) }
                    .onSuccess { handedOffToService = it }
                    .onFailure { error ->
                        val attempt =
                            diagnosticStore.begin(
                                manual = false,
                                restart = false,
                                cycle = scheduled.copy(cycleEndedAt = System.currentTimeMillis()),
                                nowEpochMs = now,
                            )
                        diagnosticStore.setClassification(attempt.attemptId, CollectorCycleClassification.SERVICE_START_FAILED)
                        CgmExpectedWindowLedger(
                            context,
                        ).markFinal(
                            scheduled.expectedWindowId,
                            CollectorCycleClassification.SERVICE_START_FAILED,
                            recoveryRequired = true,
                            reason = error.javaClass.simpleName,
                        )
                        diagnosticStore.record(
                            attempt.attemptId,
                            CollectorDiagnosticStage.ERROR,
                            CollectorDiagnosticResult.RECOVERABLE_ERROR,
                            "FGS_RESTART_FAILED · Foreground-Service konnte aus dem Sensorfenster-Alarm nicht gestartet werden; Folgeslot wurde geplant (${error.javaClass.simpleName})",
                            nowEpochMs = System.currentTimeMillis(),
                        )
                    }
            } finally {
                if (!handedOffToService) {
                    CgmReconnectAlarmScheduler.ensureCollectorSchedule(context, CgmSensorStateStore(context).read())
                }
            }
            handedOffToService
        }
}
