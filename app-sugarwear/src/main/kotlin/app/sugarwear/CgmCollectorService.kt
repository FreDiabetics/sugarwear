package app.sugarwear

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import app.sugarlicious.complications.SugarWearComplicationUpdates
import app.sugarlicious.model.DiagnosticSeverity
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmConnectionState
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmProtocolState
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmReconnectScheduler
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.sensor.protocol.CgmSessionManager
import app.sugarlicious.sensor.protocol.CgmSessionState
import app.sugarlicious.sensor.protocol.CollectorCycleClassification
import app.sugarlicious.sensor.protocol.CollectorCycleTiming
import app.sugarlicious.sensor.protocol.CollectorDiagnosticResult
import app.sugarlicious.sensor.protocol.CollectorDiagnosticStage
import app.sugarlicious.sensor.protocol.CollectorSlotStrategy
import app.sugarlicious.sensor.protocol.toCgm
import app.sugarlicious.uishared.ProductMigrationLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@dagger.hilt.android.AndroidEntryPoint
class CgmCollectorService : Service() {
    @javax.inject.Inject internal lateinit var sensorStore: dagger.Lazy<CgmSensorStateStore>

    @javax.inject.Inject internal lateinit var credentialStore: dagger.Lazy<CgmCredentialStore>

    @javax.inject.Inject internal lateinit var diagnosticStore: dagger.Lazy<CgmCollectorDiagnosticStore>
    private val processStartedElapsedMs by lazy { SystemClock.elapsedRealtime() }
    private lateinit var store: CgmSensorStateStore
    private lateinit var credentials: CgmCredentialStore
    private lateinit var attemptStore: CgmCollectorDiagnosticStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startMutex = Mutex()
    private var collectionJob: Job? = null
    private val cycleWakeLock by lazy { CgmCycleWakeLock(this) }

    @Volatile
    private var cycleToken: Long = 0L
    private var runtimeRecycleRequested = false
    private val vigilClockUpdates by lazy {
        val timedRefresh = SugarWearComplicationUpdates.TimedRefresh(this)
        CgmVigilClockUpdates(this, refreshComplications = { scope.launch { timedRefresh.refresh() } })
    }

    private var startupReadingRecoveryPending = true
    private var systemWakeRegistered = false

    // These system broadcasts cost no extra wakeups. They can arrive even when a
    // scheduled alarm was lost, before the user ever opens SugarWear.
    private val systemWakeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch {
                    try {
                        CgmRuntimeReconciler.checkAfterSystemWake(applicationContext, System.currentTimeMillis())
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: RuntimeException) {
                        android.util.Log.e("CgmCollectorService", "System wake recovery failed", error)
                    }
                }
            }
        }

    override fun onCreate() {
        super.onCreate()
        if (ProductMigrationLifecycle
                .isQuiesced(this) ||
            ProductMigrationLifecycle
                .isRetired(this)
        ) {
            stopSelf()
            return
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "SugarWear", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Permanenter direkter Sensor-Collector"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    private fun initializeForegroundRuntime() {
        store = sensorStore.get()
        credentials = credentialStore.get()
        attemptStore = diagnosticStore.get()
        synchronized(CgmSensorStateStore.lifecycleLock) {
            store.saveFromCollector(CgmCollectorReliability.rehydrate(store.read(), System.currentTimeMillis()))
        }
        CgmCollectorRuntimeRegistry.register(
            owner = this,
            activeCheck = { collectionJob?.isActive == true },
            cancelAction = {
                ++cycleToken
                collectionJob?.cancel()
            },
        )
        CgmErrorNotifier.ensureChannel(this)
        registerReceiver(
            systemWakeReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_TIME_TICK) },
            Context.RECEIVER_NOT_EXPORTED,
        )
        systemWakeRegistered = true
        vigilClockUpdates.start()
        serviceRunning = true
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (ProductMigrationLifecycle
                .isQuiesced(this) ||
            ProductMigrationLifecycle
                .isRetired(this)
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        val serviceStartAt = System.currentTimeMillis()
        if (intent?.action == ACTION_STOP) {
            stop(this)
            stopRuntimeForeground()
            return START_NOT_STICKY
        }

        val wakeToken = intent?.getStringExtra(CgmReconnectAlarmScheduler.EXTRA_WAKE_TOKEN)
        val lease = intent?.getLongExtra(EXTRA_HANDOFF_LEASE, 0L) ?: 0L
        if (!::store.isInitialized) {
            // Sticky recreations can reach onStartCommand with a null intent and no FGS allowance.
            // Promote once, before opening stores or starting BLE work.
            if (!promoteCgmForeground(::startForegroundCollector) { recoverDeniedForegroundStart(wakeToken, serviceStartAt, it) }) {
                CgmWakeHandoff.release(lease)
                return START_NOT_STICKY
            }
            initializeForegroundRuntime()
        }

        val persisted =
            synchronized(CgmSensorStateStore.lifecycleLock) {
                enforceCgmCollectorEligibility(this, serviceStartAt, credentials.read() != null)
            }
        if (!persisted.collectorEnabled) {
            CgmSignalLossMonitor.cancel(this)
            CgmErrorNotifier.clearActive(this)
            CgmWakeHandoff.release(lease)
            stopRuntimeForeground()
            return START_NOT_STICKY
        }

        val action = intent?.action
        scope.launch {
            startMutex.withLock {
                try {
                    if (startupReadingRecoveryPending) {
                        restoreStoredLiveReading()
                        CgmSignalLossMonitor.refreshFromAppStart(this@CgmCollectorService)
                        startupReadingRecoveryPending = false
                    } else if (isCgmSignalLoss(store.read().correctedLiveContactAt(serviceStartAt), serviceStartAt)) {
                        // The collector may be the first callback after a long device sleep.
                        CgmSignalLossMonitor.evaluateAndRearm(this@CgmCollectorService, serviceStartAt)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: RuntimeException) {
                    android.util.Log.e("CgmCollectorService", "Alarm recovery failed", error)
                }
                try {
                    prepareAndLaunchCycle(action, wakeToken, serviceStartAt, lease)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: RuntimeException) {
                    android.util.Log.e("CgmCollectorService", "Collector startup failed", error)
                    try {
                        synchronized(CgmSensorStateStore.lifecycleLock) {
                            CgmReconnectAlarmScheduler.ensureCollectorSchedule(this@CgmCollectorService, store.read())
                        }
                    } finally {
                        CgmWakeHandoff.release(lease)
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun recoverDeniedForegroundStart(
        wakeToken: String?,
        now: Long,
        error: ForegroundServiceStartNotAllowedException,
    ) {
        android.util.Log.w("CgmCollectorService", "Foreground start denied; restoring scheduled collector wake", error)
        try {
            synchronized(CgmSensorStateStore.lifecycleLock) {
                val state = sensorStore.get().read()
                val cycle = wakeToken?.let { diagnosticStore.get().consumeScheduledCycle(it, now) }
                CgmReconnectAlarmScheduler.ensureCollectorSchedule(this, state, now)
                cycle?.expectedWindowId?.let { windowId ->
                    CgmExpectedWindowLedger(this).markFinal(
                        windowId,
                        CollectorCycleClassification.SERVICE_START_FAILED,
                        recoveryRequired = true,
                        reason = error.javaClass.simpleName,
                    )
                }
            }
        } finally {
            stopSelf()
        }
    }

    private suspend fun restoreStoredLiveReading() {
        val (snapshot, generation) =
            synchronized(CgmSensorStateStore.lifecycleLock) {
                store.read() to store.collectorGeneration()
            }

        val sensor = snapshot.sensor ?: return

        if (
            !snapshot.collectorEnabled ||
            collectionJob?.isActive == true
        ) {
            return
        }

        val recovered =
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    CgmReadingDatabase(this@CgmCollectorService).use { database ->
                        database.getLatestValidLiveForSession(
                            sensor.sensorId,
                            sensor.sessionId ?: sensor.sensorId,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w(
                    "CgmCollectorService",
                    "Stored reading recovery failed",
                    error,
                )
                return
            } ?: return

        synchronized(CgmSensorStateStore.lifecycleLock) {
            val current = store.read()
            val now = System.currentTimeMillis()

            if (
                current != snapshot ||
                store.collectorGeneration() != generation ||
                collectionJob?.isActive == true
            ) {
                return@synchronized
            }

            if (!shouldPublishAsCurrentReading(
                    recovered,
                    sensor,
                    current.lastReading,
                    now,
                )
            ) {
                return@synchronized
            }

            if (current.lastReading == recovered) {
                CgmAlarmCoordinator.onLiveReading(this, recovered, now)
                return@synchronized
            }
            val restored = current.copy(lastReading = recovered, lastReadingClockCorrectionMs = 0L)
            val restoredHealth =
                CgmCollectorReliability.rehydrate(restored, now).health

            val next =
                restored.copy(
                    health =
                        current.health.copy(
                            dataHealth = restoredHealth.dataHealth,
                            lastFreshReadingAt = restoredHealth.lastFreshReadingAt,
                        ),
                )
            if (store.saveFromCollector(next, generation)) {
                CgmAlarmCoordinator.onLiveReading(this, recovered, now)
            }
        }
    }

    private fun prepareAndLaunchCycle(
        action: String?,
        wakeToken: String?,
        serviceStartAt: Long,
        lease: Long,
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        val initial = store.read()
        if (!initial.canAutoCollect()) {
            if (!initial.collectorEnabled || action !in setOf(ACTION_MANUAL_SCAN, ACTION_RESTART)) {
                CgmWakeHandoff.release(lease)
                return@synchronized
            }
            store.save(resetCgmRuntimeForRestart(initial))
        }
        CgmRuntimeReconciler.reconcile(
            context = this,
            entryPoint = CgmRuntimeEntryPoint.SERVICE_START,
            liveCycle = collectionJob?.isActive == true,
            // ACTION_RECONNECT owns a receiver-delivered envelope that is consumed immediately
            // below. Repairing before consumption would replace slot N with N+1, after which the
            // safety scheduler would incorrectly arm N+2 for the duration of this BLE attempt.
            allowRepair = shouldRepairCgmRuntimeOnServiceStart(action),
            cancelLiveCycle = { collectionJob?.cancel() },
            nowEpochMs = serviceStartAt,
        )
        var persisted = store.read()
        if (!persisted.collectorEnabled) {
            CgmWakeHandoff.release(lease)
            return@synchronized
        }

        try {
            CgmSignalLossMonitor.scheduleFromState(this, persisted)
        } catch (error: RuntimeException) {
            android.util.Log.e("CgmCollectorService", "Timed alarm scheduling failed", error)
        }
        val request =
            when (action) {
                ACTION_RESTART -> CycleRequest.RESTART
                ACTION_MANUAL_SCAN -> CycleRequest.MANUAL
                else -> CycleRequest.AUTOMATIC
            }
        val scheduledCycle =
            if (action == ACTION_RECONNECT) {
                wakeToken?.let { token ->
                    attemptStore.consumeScheduledCycle(token, serviceStartAt) { delivered ->
                        CgmReconnectAlarmScheduler.scheduleSafetyForCycle(this, delivered, persisted, serviceStartAt)
                    }
                } ?: run {
                    CgmWakeHandoff.release(lease)
                    return@synchronized
                }
            } else {
                null
            }
        if (action == ACTION_RECONNECT) {
            scope.launch {
                applicationContext.recordCgmDiagnostic(
                    "FGS_RESTART_REQUESTED",
                    "Foreground-Service handoff accepted for scheduled G7 recovery",
                    DiagnosticSeverity.INFO,
                    mapOf("requestedReconnectEpoch" to scheduledCycle?.requestedReconnectEpoch),
                )
            }
        }

        // A process restored during sensor silence must not consume/rewrite the
        // already armed real window, including after a signal-loss gap.
        val startupWindow =
            if (request == CycleRequest.AUTOMATIC && scheduledCycle == null && collectionJob?.isActive != true) {
                cgmStartupSensorWindow(
                    persisted,
                    attemptStore.pendingScheduledCycle(),
                    serviceStartAt,
                    restoringAfterBoot = action == ACTION_BOOT_RECOVERY,
                )
            } else {
                null
            }
        if (startupWindow != null) {
            val restored = CgmReconnectAlarmScheduler.rearmScheduledCycle(this, startupWindow, persisted)
            restored.requestedReconnectEpoch?.let { reconnectAt ->
                store.saveFromCollector(
                    clearCgmScanRuntime(store.read()).copy(
                        nextReconnectEpochMs = reconnectAt,
                        protocolState = CgmProtocolState.WAITING_FOR_NEXT_READING,
                        connectionState = CgmConnectionState.DISCONNECTED,
                        activeAttemptId = null,
                    ),
                )
            }
            CgmWakeHandoff.release(lease)
            return@synchronized
        }

        // Stage the next automatic slot before any scan/GATT work starts. The prior implementation
        // consumed the current alarm first and scheduled the next one only after cycle completion;
        // a process death mid-scan therefore left the collector with no future wake-up at all.
        if (request == CycleRequest.AUTOMATIC) {
            val safetyCycle =
                if (scheduledCycle != null) {
                    attemptStore.pendingScheduledCycle()
                } else {
                    CgmReconnectAlarmScheduler.scheduleSafetyForCycle(this, null, persisted, serviceStartAt)
                }
            safetyCycle?.requestedReconnectEpoch?.let { reconnectAt ->
                store.saveFromCollector(store.read().copy(nextReconnectEpochMs = reconnectAt))
                persisted = store.read()
            }
        }

        // A new primary alarm is also the bounded liveness checkpoint for an older cycle. The
        // future N+1 trigger has already been staged above, so stale cleanup cannot strand the
        // collector or recreate the consumed N envelope.
        val staleCycleReplaced =
            if (request == CycleRequest.AUTOMATIC && collectionJob?.isActive == true) {
                CgmRuntimeReconciler
                    .reconcile(
                        context = this,
                        entryPoint = CgmRuntimeEntryPoint.SERVICE_START,
                        liveCycle = true,
                        allowRepair = true,
                        cancelLiveCycle = { collectionJob?.cancel() },
                        nowEpochMs = serviceStartAt,
                    ).detected.cleanupRequired
            } else {
                false
            }

        if (!staleCycleReplaced && shouldCoalesceCgmCollectorTrigger(request == CycleRequest.AUTOMATIC, collectionJob?.isActive == true)) {
            scope.launch {
                applicationContext.recordCgmDiagnostic(
                    "RECOVERY_TRIGGER_COALESCED",
                    "Duplicate automatic trigger ignored while the canonical collector cycle is active",
                    DiagnosticSeverity.INFO,
                    mapOf("expectedReadingEpoch" to scheduledCycle?.expectedReadingEpoch),
                )
            }
            CgmWakeHandoff.release(lease)
            return@synchronized
        }
        launchCycle(request, scheduledCycle, serviceStartAt, lease)
    }

    private fun launchCycle(
        request: CycleRequest,
        scheduledCycle: CollectorCycleTiming?,
        serviceStartAt: Long,
        lease: Long,
    ) {
        if (request != CycleRequest.AUTOMATIC) {
            // Replace the existing PendingIntent alarm directly. Never cancel first: process death
            // in a cancel -> set gap was one of the ways the recovery chain could disappear.
            val recovery = CgmReconnectAlarmScheduler.scheduleRecovery(this, store.read(), serviceStartAt)
            recovery?.requestedReconnectEpoch?.let { reconnectAt ->
                store.saveFromCollector(store.read().copy(nextReconnectEpochMs = reconnectAt))
            }
        }
        val previous = collectionJob
        val token = ++cycleToken
        collectionJob =
            scope.launch {
                try {
                    previous?.cancelAndJoin()
                    if (token != cycleToken) return@launch
                    val wakeAt = cycleWakeLock.acquire(this, collectorAttemptDeadlineMs(store.read()))
                    CgmWakeHandoff.release(lease)
                    val cycle =
                        scheduledCycle?.copy(
                            serviceOnStartCommandAt = serviceStartAt,
                            wakeLockAcquiredAt = wakeAt,
                        )
                    applicationContext.recordCgmDiagnostic(
                        "G7-COLLECT-100",
                        when (request) {
                            CycleRequest.AUTOMATIC -> "Automatic collector cycle started"
                            CycleRequest.MANUAL -> "Bounded manual sensor scan started"
                            CycleRequest.RESTART -> "Collector runtime restarted with retained sensor/session state"
                        },
                        metadata =
                            mapOf(
                                "scheduled" to (cycle != null),
                                "alarmLatenessMs" to cycle?.alarmLatenessMs,
                                "serviceStartLatenessMs" to cycle?.serviceStartLatenessMs,
                            ),
                    )
                    collectOnce(token, request, cycle)
                } finally {
                    try {
                        finishCycle(token, scheduledCycle)
                    } finally {
                        CgmWakeHandoff.release(lease)
                        cycleWakeLock.release()
                    }
                }
            }
    }

    private suspend fun collectOnce(
        token: Long,
        request: CycleRequest,
        scheduledCycle: CollectorCycleTiming?,
    ) {
        val generation = store.collectorGeneration()

        fun persist(state: CgmPersistedState): Boolean =
            synchronized(CgmSensorStateStore.lifecycleLock) {
                if (token != cycleToken) return@synchronized false
                store.saveFromCollector(state, generation)
            }
        val startedAt = System.currentTimeMillis()
        val attempt =
            attemptStore.begin(
                manual = request == CycleRequest.MANUAL,
                restart = request == CycleRequest.RESTART,
                cycle = scheduledCycle,
                nowEpochMs = startedAt,
                deadlineEpochMs = startedAt + collectorAttemptDeadlineMs(store.read()),
                startedAtElapsedMs = SystemClock.elapsedRealtime(),
            )
        val attemptId = attempt.attemptId
        CgmExpectedWindowLedger(
            this,
        ).markCycleStarted(scheduledCycle?.expectedWindowId, startedAt, attemptId, scheduledCycle?.wakeLockAcquiredAt)
        val persisted =
            store.read().let { state ->
                if (request == CycleRequest.RESTART) resetCgmRuntimeForRestart(state) else state
            }
        if (!persist(persisted.copy(activeAttemptId = attemptId))) {
            return
        }
        val configuredSensor = persisted.sensor
        if (!persisted.collectorEnabled) {
            attemptStore.setClassification(attemptId, CollectorCycleClassification.CANCELLED)
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.COMPLETE,
                CollectorDiagnosticResult.CANCELLED,
                "Collector ist deaktiviert",
            )
            persist(store.read().copy(activeAttemptId = null, lastAttemptCompletedAtEpochMs = System.currentTimeMillis()))
            return
        }
        if (configuredSensor == null) {
            fail(
                persisted,
                CgmCollectorError(
                    "G7-SETUP-001",
                    false,
                    System.currentTimeMillis(),
                    "Kein Sensor. Sensor verbinden.",
                ),
                attemptId,
                startedAt,
            )
            return
        }
        val storedCredentials = credentials.read()
        if (storedCredentials == null) {
            fail(
                persisted,
                CgmCollectorError("G7-SETUP-002", false, System.currentTimeMillis(), "Sensorcode fehlt. Erneut eingeben."),
                attemptId,
                startedAt,
            )
            return
        }

        // A shared key is only emitted after the candidate completed the G7 application-level
        // authentication exchange. Keep that authenticated address as the sensor-change anchor
        // even when the following asynchronous Android bond has not completed yet. Otherwise the
        // next discovery can pick the still-advertising removed sensor again.
        val collectionSensor = restoreAuthenticatedCgmAddress(configuredSensor, storedCredentials.sharedKeyAddress)
        if (collectionSensor != configuredSensor) {
            persist(store.read().copy(sensor = collectionSensor))
        }

        try {
            val collector = CgmHardwareCollector(this)
            persist(store.read().copy(health = CgmCollectorReliability.collecting(store.read().health)))
            val sessionId = collectionSensor.sessionId ?: collectionSensor.sensorId
            val ledger = CgmExpectedWindowLedger(this)
            var recoveryGap: app.sugarlicious.sensor.protocol.CollectorExpectedWindow?
            val lastStoredSensorClock =
                CgmReadingDatabase(this).let { database ->
                    try {
                        val reconciliation =
                            ledger.reconcileUnfinished(
                                sensorId = collectionSensor.sensorId,
                                sessionId = sessionId,
                                nowEpochMs = System.currentTimeMillis(),
                                readingNear = { window ->
                                    database.validReadingNear(collectionSensor.sensorId, sessionId, window.expectedAt, CgmReadingOrigin.LIVE)
                                },
                                backfillNear = { window ->
                                    database.validReadingNear(collectionSensor.sensorId, sessionId, window.expectedAt, CgmReadingOrigin.BACKFILL)
                                },
                            )
                        if (reconciliation.satisfiedByReading > 0 || reconciliation.recoverableGaps > 0) {
                            applicationContext.recordCgmDiagnostic(
                                "G7-LEDGER-RECONCILED",
                                "Persisted collector windows reconciled against durable readings",
                                metadata =
                                    mapOf(
                                        "satisfiedByReading" to reconciliation.satisfiedByReading,
                                        "recoverableGaps" to reconciliation.recoverableGaps,
                                    ),
                            )
                        }
                        recoveryGap = ledger.oldestOpenGap(collectionSensor.sensorId, sessionId)
                        while (recoveryGap != null) {
                            val gap = recoveryGap
                            val presentAt =
                                database.validReadingNear(collectionSensor.sensorId, sessionId, gap.expectedAt)
                                    ?: break
                            ledger.markSatisfiedByExistingReading(gap.expectedWindowId, presentAt, System.currentTimeMillis())
                            recoveryGap = ledger.oldestOpenGap(collectionSensor.sensorId, sessionId)
                        }
                        recoveryGap?.let {
                            database.getBackfillAnchorSensorClockForGap(collectionSensor.sensorId, sessionId, it.expectedAt)
                        } ?: database.getBackfillAnchorSensorClock(collectionSensor.sensorId, sessionId)
                    } finally {
                        database.close()
                    }
                }
            if (recoveryGap != null) {
                applicationContext.recordCgmDiagnostic(
                    "G7-BACKFILL-GAP-SELECTED",
                    "Oldest persisted recoverable gap selected for the next successful LIVE cycle",
                    metadata =
                        mapOf(
                            "expectedWindowId" to recoveryGap.expectedWindowId,
                            "gapExpectedAt" to recoveryGap.expectedAt,
                            "sensorId" to collectionSensor.sensorId,
                            "sessionId" to sessionId,
                            "recoveryAttemptCount" to recoveryGap.recoveryAttemptCount,
                            "anchorSensorClock" to lastStoredSensorClock,
                        ),
                )
            }
            val pairingRemainingMs =
                store
                    .read()
                    .takeIf { !hasEstablishedCgmSensorSession(it) }
                    ?.let(::cgmInitialPairingDeadline)
                    ?.minus(System.currentTimeMillis())
            if (pairingRemainingMs != null && pairingRemainingMs <= 0L) {
                throw CgmBleException(CGM_PAIRING_TIMEOUT_ERROR_CODE, "Zeit abgelaufen. Erneut versuchen.", false)
            }
            val reconnectStrategy = effectiveCgmReconnectStrategy(CgmReconnectStrategyStore.read(this), persisted.health)
            val boundedScanTimeout =
                when {
                    pairingRemainingMs != null -> pairingRemainingMs
                    request == CycleRequest.AUTOMATIC -> null
                    else -> CGM_RECONNECT_SCAN_TIMEOUT_MS
                }
            var liveCommittedBeforeBackfill = false
            var backfillRequest: CgmBackfillRequestTelemetry? = null
            var liveMeasuredAtForRecovery: Long? = null
            val result =
                withinCgmInitialPairingBudget(store.read(), System.currentTimeMillis()) {
                    val cycleContext = currentCoroutineContext()
                    collector.collect(
                        initialSensor = collectionSensor,
                        credentials = storedCredentials,
                        unconfirmedCandidateAddress = store.read().unconfirmedCandidateAddress,
                        onState = { protocolState ->
                            cycleContext.ensureActive()
                            if (token != cycleToken || !store.read().collectorEnabled) throw CancellationException("Collector paused")
                            val current = store.read()
                            val now = System.currentTimeMillis()
                            val health =
                                when (protocolState) {
                                    CgmProtocolState.SENSOR_FOUND -> CgmCollectorReliability.reachable(current.health, now)
                                    CgmProtocolState.DISCOVERING, CgmProtocolState.DISCOVERING_SERVICES ->
                                        CgmCollectorReliability.reachable(current.health, now, connected = true)
                                    CgmProtocolState.AUTHENTICATED -> CgmCollectorReliability.authenticated(current.health, now)
                                    else -> current.health
                                }
                            val next =
                                current.copy(
                                    protocolState = protocolState,
                                    connectionState = protocolState.toConnectionState(),
                                    sessionState = protocolState.toSessionState(),
                                    authenticationState =
                                        if (protocolState == CgmProtocolState.AUTHENTICATED || protocolState == CgmProtocolState.REQUESTING_GLUCOSE) {
                                            app.sugarlicious.sensor.protocol.CgmAuthenticationState.AUTHENTICATED
                                        } else {
                                            current.authenticationState
                                        },
                                    pairingAttemptId = current.pairingAttemptId,
                                    pairingStartedAtEpochMs = current.pairingStartedAtEpochMs,
                                    pairingDeadlineEpochMs = current.pairingDeadlineEpochMs,
                                    lastError = if (protocolState == CgmProtocolState.AUTHENTICATED || protocolState == CgmProtocolState.REQUESTING_GLUCOSE) null else current.lastError,
                                    scanStartedAtEpochMs =
                                        if (protocolState == CgmProtocolState.SCANNING) now else current.scanStartedAtEpochMs,
                                    scanTimeoutAtEpochMs =
                                        if (protocolState == CgmProtocolState.SCANNING) {
                                            current.pairingDeadlineEpochMs
                                                ?: now + (boundedScanTimeout ?: cgmScanTimeoutMs(collectionSensor))
                                        } else {
                                            current.scanTimeoutAtEpochMs
                                        },
                                    lastScanAtEpochMs =
                                        if (protocolState == CgmProtocolState.SCANNING) now else current.lastScanAtEpochMs,
                                    health = health,
                                )
                            persist(next)
                            updateAttemptCycleForProtocolState(attemptId, protocolState, now)
                            recordAttemptProtocolState(attemptId, protocolState, collectionSensor.sensorId)
                            scope.launch {
                                applicationContext.recordCgmDiagnostic(
                                    protocolState.diagnosticCode(),
                                    protocolState.label(),
                                    metadata = mapOf("protocolState" to protocolState.name),
                                )
                            }
                        },
                        onSharedKey = { address, key ->
                            synchronized(CgmSensorStateStore.lifecycleLock) {
                                cycleContext.ensureActive()
                                if (token != cycleToken || generation != store.collectorGeneration() || !store.read().collectorEnabled) {
                                    throw CancellationException("Collector paused")
                                }
                                credentials.saveSharedKey(address, key)
                                val current = store.read()
                                if (current.sensor?.deviceAddress?.equals(address, ignoreCase = true) != true) {
                                    if (!persist(current.copy(sensor = current.sensor?.copy(deviceAddress = address)))) {
                                        throw CancellationException("Collector association changed")
                                    }
                                }
                                if (allowsRetiredCgmCandidateForSetup(collectionSensor, storedCredentials.sharedKey != null, storedCredentials.sharedKeyAddress)) {
                                    CgmRetiredSensors(this@CgmCollectorService).reactivateAuthenticated(address)
                                }
                            }
                        },
                        onSessionKeyReset = {
                            synchronized(CgmSensorStateStore.lifecycleLock) {
                                cycleContext.ensureActive()
                                if (token != cycleToken || generation != store.collectorGeneration() || !store.read().collectorEnabled) {
                                    throw CancellationException("Collector association changed")
                                }
                                credentials.clearSessionKey()
                            }
                        },
                        scanTimeoutMsOverride = boundedScanTimeout,
                        pairingElapsedMs = persisted.pairingStartedAtEpochMs?.let { (startedAt - it).coerceAtLeast(0L) } ?: 0L,
                        reconnectStrategy = reconnectStrategy,
                        widenRecoveryScan = reconnectStrategy == CgmReconnectStrategy.BOUNDED_SCAN && shouldWidenCgmRecoveryScan(persisted),
                        onTelemetry = { telemetry ->
                            // Cleanup telemetry runs while the cycle is cancelling; never interrupt
                            // it before AndroidSensorBle has disconnected and closed the GATT client.
                            if (telemetry is CgmDiscoveryCandidateRejected) {
                                val current = store.read()
                                persist(
                                    current.copy(
                                        otherSensorCount = current.otherSensorCount + 1,
                                        lastError =
                                            current.lastError?.takeUnless {
                                                it.code == "G7-AUTH-MISMATCH"
                                            },
                                    ),
                                )
                            }
                            if (telemetry is CgmBackfillRequestTelemetry) {
                                backfillRequest = telemetry
                                liveMeasuredAtForRecovery?.let { liveMeasuredAt ->
                                    CgmExpectedWindowLedger(this).markRecoveryRequestStarted(
                                        sensorId = collectionSensor.sensorId,
                                        sessionId = sessionId,
                                        liveMeasuredAt = liveMeasuredAt,
                                        requestedAt = telemetry.timestampEpochMs,
                                    )
                                }
                            }
                            recordBleTelemetry(attemptId, telemetry)
                        },
                        attemptId = attemptId,
                        lastStoredSensorClock = lastStoredSensorClock,
                        historyAnchor = { authenticatedSensor, live ->
                            val address = authenticatedSensor.deviceAddress
                            val started = live.sensorStartEpochMs
                            if (address != null && started != null && live.toCgm().status == CgmReadingStatus.VALID) {
                                CgmHistoryIdentityStore(this).rememberAuthenticated(address, started, live.sensorId, live.sessionId)
                                val historyClock = CgmReadingDatabase(this).use { it.getBackfillAnchorSensorClock(live.sensorId, live.sessionId) }
                                if (recoveryGap != null && historyClock != null) {
                                    minOf(historyClock, lastStoredSensorClock ?: historyClock)
                                } else {
                                    historyClock
                                }
                            } else {
                                lastStoredSensorClock
                            }
                        },
                        allowFallbackScan = CgmCollectorReliability.shouldRunPresenceScan(store.read().health),
                        expectedWindowElapsedMs = scheduledCycle?.expectedReadingElapsedMs?.takeIf { hasEstablishedCgmSensorSession(persisted) },
                        setupAdvertisementAt =
                            scheduledCycle?.advertisementFoundAt?.takeIf {
                                pairingRemainingMs != null &&
                                    scheduledCycle.matchesCgmSession(collectionSensor.sensorId, sessionId)
                            },
                        onLiveReading = { live ->
                            cycleContext.ensureActive()
                            if (token != cycleToken || !store.read().collectorEnabled) throw CancellationException("Collector paused")
                            val now = System.currentTimeMillis()
                            CgmReadingDatabase(this).let { database ->
                                try {
                                    database.coalesceChangeNotifications {
                                        val previous = database.getLatestValidBefore(live.toCgm())
                                        val provisional = live.toCgm(previous)
                                        val current = store.read()

                                        if (shouldPublishAsCurrentReading(provisional, collectionSensor, current.lastReading, now)) {
                                            val insertedLive = database.insertOrIgnore(provisional)

                                            if (!insertedLive) {
                                                return@coalesceChangeNotifications
                                            }

                                            liveCommittedBeforeBackfill = true

                                            val published =
                                                current.copy(
                                                    sensor = sensorForCgmLivePublication(collectionSensor, current.sensor, live.sensorState),
                                                    lastReading = provisional,
                                                    lastReadingClockCorrectionMs = 0L,
                                                    sessionState = app.sugarlicious.sensor.protocol.CgmSessionState.ACTIVE,
                                                    protocolState = CgmProtocolState.BACKFILL,
                                                    lastSuccessfulConnectionEpochMs = now,
                                                )

                                            synchronized(CgmSensorStateStore.lifecycleLock) {
                                                if (!persist(published)) {
                                                    throw CancellationException("Collector lifecycle changed")
                                                }
                                                CgmAlarmCoordinator.onLiveReading(this@CgmCollectorService, provisional, now)
                                                ledger.markReading(scheduledCycle?.expectedWindowId, provisional, now)
                                            }

                                            liveMeasuredAtForRecovery = provisional.timestampEpochMs

                                            if (hasEstablishedCgmSensorSession(published)) {
                                                CgmConnectionCue.confirmed(this@CgmCollectorService, published)
                                            }
                                        }
                                    }
                                } finally {
                                    database.close()
                                }
                            }
                        },
                    )
                }
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.GATT_CLOSE,
                CollectorDiagnosticResult.SUCCESS,
                "GATT-Verbindung sauber geschlossen",
                sensorId = result.sensor.sensorId,
            )
            val now = System.currentTimeMillis()
            val expectedSessionId = collectionSensor.sessionId ?: collectionSensor.sensorId

            val validResultIdentity =
                result.sensor.sensorId == collectionSensor.sensorId &&
                    (result.sensor.sessionId ?: result.sensor.sensorId) == expectedSessionId &&
                    result.reading.sensorId == collectionSensor.sensorId &&
                    result.reading.sessionId == expectedSessionId

            val validResultTiming =
                result.reading.sensorTimestampEpochMs > 0L &&
                    result.reading.sensorTimestampEpochMs <= now &&
                    result.reading.receivedAtEpochMs >= result.reading.sensorTimestampEpochMs &&
                    result.reading.receivedAtEpochMs <= now

            val validResultOrigin =
                result.reading.origin ==
                    app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE

            if (!validResultIdentity || !validResultTiming || !validResultOrigin) {
                throw CgmBleException(
                    "G7-DATA-INVALID-ENVELOPE",
                    "Collector-Ergebnis enthält eine ungültige Sensoridentität, Zeitangabe oder Herkunft",
                    true,
                )
            }

            result.sharedKey?.let { key -> result.sensor.deviceAddress?.let { credentials.saveSharedKey(it, key) } }
            val previousValid =
                CgmReadingDatabase(this).let { database ->
                    try {
                        database.getLatestValidBefore(result.reading.toCgm())
                    } finally {
                        database.close()
                    }
                }
            var reading = result.reading.toCgm(previousValid)
            attemptStore.updateCycle(attemptId) {
                it.copy(
                    glucosePacketReceivedAt = it.glucosePacketReceivedAt ?: now,
                    sensorAgeSeconds = reading.sensorAgeSeconds,
                    measurementTimestamp = reading.timestampEpochMs,
                    sequenceNumber = reading.sequenceNumber,
                )
            }
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.VALIDATION,
                if (reading.status ==
                    CgmReadingStatus.INVALID
                ) {
                    CollectorDiagnosticResult.RECOVERABLE_ERROR
                } else {
                    CollectorDiagnosticResult.SUCCESS
                },
                when (reading.status) {
                    CgmReadingStatus.VALID -> "Glukosewert validiert"
                    CgmReadingStatus.SENSOR_ERROR -> "Sensorfehlerstatus validiert"
                    CgmReadingStatus.INVALID -> "Ungültiger Glukosewert verworfen"
                },
                sensorId = reading.sensorId,
                sequence = reading.sequenceNumber,
            )

            val inserted =
                try {
                    CgmReadingDatabase(this).let { database ->
                        try {
                            liveCommittedBeforeBackfill || database.insertOrIgnore(reading)
                        } finally {
                            database.close()
                        }
                    }
                } catch (error: Throwable) {
                    throw CgmBleException("G7-STORE-500", "Lokaler G7-Wert konnte nicht gespeichert werden", true, error)
                }
            var backfillProcessedSuccessfully = result.backfill.complete
            var backfillInserted = 0
            val storedBackfillMeasurements = mutableListOf<Long>()
            try {
                CgmReadingDatabase(this).let { database ->
                    try {
                        database.coalesceChangeNotifications {
                            result.backfill.readings
                                .sortedBy { it.sensorTimestampEpochMs }
                                .forEach { historical ->
                                    val validHistoricalEnvelope =
                                        historical.sensorId == collectionSensor.sensorId &&
                                            historical.sessionId == expectedSessionId &&
                                            historical.origin ==
                                            app.sugarlicious.sensor.protocol.CgmReadingOrigin.BACKFILL &&
                                            historical.sensorTimestampEpochMs > 0L &&
                                            historical.sensorTimestampEpochMs < reading.timestampEpochMs &&
                                            historical.receivedAtEpochMs >= historical.sensorTimestampEpochMs &&
                                            historical.receivedAtEpochMs <= now

                                    if (!validHistoricalEnvelope) {
                                        backfillProcessedSuccessfully = false
                                        return@forEach
                                    }

                                    val predecessor =
                                        database.getLatestValidBefore(
                                            historical.sensorId,
                                            historical.sessionId,
                                            historical.sensorTimestampEpochMs,
                                        )

                                    val converted = historical.toCgm(predecessor)

                                    if (
                                        converted.status != CgmReadingStatus.VALID ||
                                        converted.displayOnly ||
                                        !converted.glucoseMgDl.isFinite() ||
                                        converted.glucoseMgDl !in 20.0..1_000.0
                                    ) {
                                        backfillProcessedSuccessfully = false
                                        return@forEach
                                    }

                                    if (database.insertOrIgnore(converted)) {
                                        backfillInserted += 1
                                    }

                                    database
                                        .validReadingNear(
                                            converted.sensorId,
                                            converted.sessionId,
                                            converted.timestampEpochMs,
                                        )?.let { storedMeasurementAt ->
                                            storedBackfillMeasurements += storedMeasurementAt
                                        }
                                }
                        }
                    } finally {
                        database.close()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                backfillProcessedSuccessfully = false
                applicationContext.recordCgmDiagnostic(
                    "G7-BACKFILL-500",
                    "Collector history could not be stored",
                    metadata = mapOf("error" to error.javaClass.simpleName),
                )
            }
            val committedBackfillMeasurements = storedBackfillMeasurements.distinct()
            // The live packet arrives before its history stream. After a signal-loss gap the
            // first live value was therefore initially compared with the old pre-gap value and
            // had no valid delta. Re-resolve its immediate predecessor after committing backfill,
            // then update the already stored live row and all observing surfaces atomically.
            if (
                inserted &&
                reading.status == CgmReadingStatus.VALID &&
                !reading.displayOnly &&
                result.backfill.readings.isNotEmpty()
            ) {
                CgmReadingDatabase(this).let { database ->
                    try {
                        val restoredPrevious =
                            database.getLatestValidBefore(reading)
                        reading = result.reading.toCgm(restoredPrevious)
                        database.updateDerivedFields(reading)
                    } finally {
                        database.close()
                    }
                }
            }
            val historyRequest = backfillRequest
            if (historyRequest != null) {
                applicationContext.recordCgmDiagnostic(
                    "G7-BACKFILL-200",
                    if (backfillProcessedSuccessfully) {
                        "Collector history request completed"
                    } else {
                        "Collector history processing incomplete"
                    },
                    metadata =
                        mapOf(
                            "backfillRequestId" to "$attemptId:${historyRequest.startSensorClock}-${historyRequest.endSensorClock}",
                            "triggerReason" to if (lastStoredSensorClock == null) "INITIAL_HISTORY" else "GAP_OR_RECONNECT",
                            "requestedStartSensorClock" to historyRequest.startSensorClock,
                            "requestedEndSensorClock" to historyRequest.endSensorClock,
                            "responseReceived" to (result.backfill.responseAt != null),
                            "parsed" to result.backfill.readings.size,
                            "inserted" to backfillInserted,
                            "duplicateOrRejected" to (result.backfill.readings.size - backfillInserted).coerceAtLeast(0),
                            "terminalState" to if (backfillProcessedSuccessfully) "COMPLETE" else "INCOMPLETE",
                            "responseProcessedSuccessfully" to backfillProcessedSuccessfully,
                            "transportErrorCode" to result.backfill.transportErrorCode,
                        ),
                )
            }
            currentCoroutineContext().ensureActive()

            if (
                token != cycleToken ||
                generation != store.collectorGeneration() ||
                !store.read().collectorEnabled
            ) {
                throw CancellationException("Collector lifecycle changed")
            }

            val storedAt = System.currentTimeMillis()

            attemptStore.updateCycle(attemptId) { it.copy(storeCompletedAt = storedAt) }
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.STORE,
                CollectorDiagnosticResult.SUCCESS,
                when {
                    !inserted -> "Bereits gespeichertes Collector-Ereignis dedupliziert"
                    reading.status == CgmReadingStatus.VALID -> "Glukosewert lokal auf der Watch gespeichert"
                    else -> "Collector-Status lokal zur Diagnose gespeichert"
                },
                sensorId = reading.sensorId,
                sequence = reading.sequenceNumber,
                nowEpochMs = storedAt,
            )

            currentCoroutineContext().ensureActive()
            if (token != cycleToken) throw CancellationException("Collector paused")
            val documentedSensor =
                result.sensor.copy(
                    sensorStartEpochMs = result.reading.sensorStartEpochMs,
                    sensorEndEpochMs = result.reading.sensorEndEpochMs,
                    graceEndEpochMs = result.reading.graceEndEpochMs,
                )
            val fresh = isFreshCgmCycleReading(reading, storedAt)
            val currentState = store.read()
            val isMatchingSensor =
                result.sensor.sensorId == collectionSensor.sensorId &&
                    result.sensor.sessionId == (collectionSensor.sessionId ?: collectionSensor.sensorId)
            val sensorToAdopt = if (isMatchingSensor) documentedSensor else currentState.sensor ?: collectionSensor

            val publishCurrent =
                inserted &&
                    shouldPublishAsCurrentReading(
                        reading,
                        collectionSensor,
                        currentState.lastReading,
                        storedAt,
                    )
            val acceptsSensorError =
                isMatchingSensor &&
                    reading.status == CgmReadingStatus.SENSOR_ERROR &&
                    CgmAlarmCoordinator.acceptsSensorError(
                        reading,
                        currentState,
                        CgmAlarmCoordinator.read(this).technicalSensorState,
                        storedAt,
                    )
            val reportedState = result.reading.sensorState
            val adoptedState =
                when {
                    !isMatchingSensor -> sensorToAdopt.state
                    reading.status == CgmReadingStatus.SENSOR_ERROR && !acceptsSensorError ->
                        currentState.sensor?.state ?: collectionSensor.state
                    else -> reportedState
                }
            val manager = CgmSessionManager(currentState.copy(sensor = sensorToAdopt))
            manager.authenticationSucceeded()
            val sessionAfterReading = manager.readingReceived(reading, fresh = publishCurrent, nowEpochMs = storedAt)
            val warmupStart =
                sensorToAdopt.sensorStartEpochMs
                    ?.takeIf { isMatchingSensor && reportedState == CgmSensorState.WARMUP && it in 1L..storedAt }
            val nextReconnect = warmupStart?.let { CgmReconnectScheduler.afterExpectedWindowMiss(storedAt, it).nextReconnectEpochMs }
            val candidateState =
                clearCgmScanRuntime(sessionAfterReading).copy(
                    sensor = sensorToAdopt.copy(state = adoptedState),
                    nextReconnectEpochMs = nextReconnect ?: sessionAfterReading.nextReconnectEpochMs,
                    connectionState = CgmConnectionState.DISCONNECTED,
                    protocolState = CgmProtocolState.WAITING_FOR_NEXT_READING,
                    lastSuccessfulConnectionEpochMs =
                        if (publishCurrent) storedAt else currentState.lastSuccessfulConnectionEpochMs,
                    lastReadingClockCorrectionMs = if (publishCurrent) 0L else currentState.lastReadingClockCorrectionMs,
                    activeAttemptId = null,
                    lastAttemptCompletedAtEpochMs = storedAt,
                    health =
                        if (publishCurrent) {
                            CgmCollectorReliability.succeeded(
                                currentState.health,
                                reading.timestampEpochMs,
                                storedAt,
                                attemptStore.activeAttempt(attemptId)?.cycle,
                            )
                        } else {
                            val retainedMeasurementAt =
                                currentState.lastReading
                                    ?.takeIf {
                                        it.sensorId == collectionSensor.sensorId &&
                                            it.sessionId == expectedSessionId &&
                                            it.source == app.sugarlicious.model.DataSourceId.DEXCOM_G7_WATCH &&
                                            it.status == CgmReadingStatus.VALID &&
                                            it.origin == app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE &&
                                            !it.displayOnly &&
                                            it.glucoseMgDl.isFinite() &&
                                            it.glucoseMgDl in 20.0..1_000.0 &&
                                            it.timestampEpochMs > 0L &&
                                            it.timestampEpochMs <= storedAt &&
                                            it.receivedAtEpochMs >= it.timestampEpochMs &&
                                            it.receivedAtEpochMs <= storedAt
                                    }?.timestampEpochMs

                            currentState.health.copy(
                                bleLink = app.sugarlicious.sensor.protocol.CgmBleLinkState.DISCONNECTED,
                                runtime = app.sugarlicious.sensor.protocol.CgmCollectorRuntimeState.WAITING_FOR_WINDOW,
                                dataHealth =
                                    CgmCollectorReliability.dataHealth(
                                        retainedMeasurementAt,
                                        storedAt,
                                    ),
                                lastFreshReadingAt = retainedMeasurementAt,
                            )
                        },
                )
            val established = hasEstablishedCgmSensorSession(candidateState)
            val next =
                candidateState.copy(
                    pairingAttemptId = if (established) null else currentState.pairingAttemptId,
                    pairingAuthRetryUsed = !established && currentState.pairingAuthRetryUsed,
                    pairingStartedAtEpochMs = if (established) null else currentState.pairingStartedAtEpochMs,
                    pairingDeadlineEpochMs = if (established) null else currentState.pairingDeadlineEpochMs,
                )
            if (!persist(next)) throw CancellationException("Collector lifecycle changed")

            // Persistence is the collector's critical commit point. Finalize the attempt before
            // notifications, alarm presentation or the general diagnostic stream: none of those
            // secondary consumers may leave an already stored glucose packet looking HUNG.
            val classification = classifyStoredCgmPacket(reading.status, inserted, publishCurrent, acceptsSensorError)
            attemptStore.updateCycle(attemptId) { cycle ->
                cycle.copy(
                    slotStrategy =
                        when {
                            cycle.fallbackScanUsed -> CollectorSlotStrategy.FALLBACK_SCAN_SUCCESS
                            cycle.directConnectAttempts > 1 -> CollectorSlotStrategy.DIRECT_RETRY_SUCCESS
                            else -> CollectorSlotStrategy.DIRECT_ONLY_SUCCESS
                        },
                    radioFailureStreak = 0,
                    radioDegradedCluster = false,
                )
            }
            attemptStore.setClassification(attemptId, classification)
            val ageMinutes = ((storedAt - reading.timestampEpochMs).coerceAtLeast(0L) / 60_000L)
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.COMPLETE,
                if (classification ==
                    CollectorCycleClassification.SUCCESS_FRESH
                ) {
                    CollectorDiagnosticResult.SUCCESS
                } else {
                    CollectorDiagnosticResult.RECOVERABLE_ERROR
                },
                when (classification) {
                    CollectorCycleClassification.SUCCESS_FRESH -> "SUCCESS_FRESH · ${reading.glucoseMgDl.toInt()} mg/dL"
                    CollectorCycleClassification.SUCCESS_AGED -> "SUCCESS_AGED · Empfangen jetzt · Messwert $ageMinutes min alt"
                    else -> "${classification.name} · kein frischer aktueller CGM-Wert"
                },
                sensorId = reading.sensorId,
                sequence = reading.sequenceNumber,
                durationMs = storedAt - startedAt,
                nowEpochMs = storedAt,
            )

            try {
                if (currentState.sensor?.state != adoptedState &&
                    (currentState.sensor?.state == CgmSensorState.WARMUP || adoptedState == CgmSensorState.WARMUP)
                ) {
                    CgmCollectorTileService.requestUpdate(this)
                }
                applicationContext.recordCgmDiagnostic(
                    "G7-DATA-200",
                    when {
                        publishCurrent -> "Fresh validated G7 reading stored and published locally on Watch"
                        !inserted -> "G7 packet not inserted or replaced; current reading not published"
                        reading.status == CgmReadingStatus.SENSOR_ERROR -> "G7 sensor-error status stored locally on Watch"
                        reading.status == CgmReadingStatus.VALID && fresh -> "G7 reading stored but not accepted as current"
                        reading.status == CgmReadingStatus.VALID -> "G7 reading stored without passing current freshness validation"
                        else -> "Invalid G7 glucose stored for diagnostics only"
                    },
                    metadata =
                        mapOf(
                            "sequence" to reading.sequenceNumber,
                            "sensorState" to result.reading.sensorState,
                            "sensorClockSeconds" to reading.rawSourceTimestamp,
                            "sensorAgeSeconds" to reading.sensorAgeSeconds,
                            "measurementTimestamp" to reading.timestampEpochMs,
                            "freshCycle" to publishCurrent,
                            "passedFreshnessCheck" to fresh,
                            "inserted" to inserted,
                            "classification" to classification.name,
                            "mobileBackfill" to false,
                            "collectorBackfillReceived" to result.backfill.readings.size,
                            "collectorBackfillInserted" to backfillInserted,
                        ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // The collector attempt is already durably COMPLETE; diagnostics are best effort.
            }

            val expectedWindowMismatch =
                synchronized(CgmSensorStateStore.lifecycleLock) {
                    if (token != cycleToken || generation != store.collectorGeneration() || !store.read().collectorEnabled) {
                        throw CancellationException("Collector lifecycle changed")
                    }
                    if (publishCurrent) {
                        CgmExpectedWindowLedger(this).markNextLiveAndBackfill(
                            sensorId = reading.sensorId,
                            sessionId = reading.sessionId,
                            liveMeasuredAt = reading.timestampEpochMs,
                            liveReceivedAt = reading.receivedAtEpochMs,
                            committedAt = storedAt,
                            requestedAt = historyRequest?.timestampEpochMs,
                            responseAt = result.backfill.responseAt,
                            inserted = committedBackfillMeasurements,
                            responseProcessedSuccessfully = backfillProcessedSuccessfully,
                        )
                    }

                    val matchesExpectedWindow =
                        scheduledCycle?.expectedReadingEpoch?.let { expectedAt ->
                            expectedAt > 0L &&
                                kotlin.math.abs(reading.timestampEpochMs - expectedAt) <=
                                CGM_READING_IDENTITY_TOLERANCE_MS
                        } == true

                    val eligibleForLedgerSuccess =
                        publishCurrent && matchesExpectedWindow

                    val ledgerUpdated =
                        if (eligibleForLedgerSuccess) {
                            CgmExpectedWindowLedger(this).markReading(
                                scheduledCycle.expectedWindowId,
                                reading,
                                storedAt,
                            )
                        } else {
                            false
                        }

                    val isMatchingSensor =
                        reading.sensorId == collectionSensor.sensorId &&
                            reading.sessionId == (collectionSensor.sessionId ?: collectionSensor.sensorId)
                    if (isMatchingSensor) {
                        when {
                            reading.status == CgmReadingStatus.VALID && publishCurrent -> {
                                runCatching { CgmErrorNotifier.markRecovered(this) }
                                runCatching { CgmAlarmCoordinator.onLiveReading(this, reading) }
                            }
                            acceptsSensorError -> {
                                runCatching { CgmAlarmCoordinator.onReading(this, reading) }
                            }
                        }
                    }
                    if (shouldUpdateCgmForegroundNotification(inserted, classification)) {
                        updateForegroundForNewReading()
                    }
                    // For aged/invalid packets next.lastReading still points to the last fresh value, so
                    // signal loss remains anchored to real current data rather than receive time.
                    val scheduledReconnectAt = scheduleReconnect(next) ?: next.nextReconnectEpochMs
                    CgmSignalLossMonitor.scheduleFromState(this, next)
                    scheduledReconnectAt?.let { reconnectAt ->
                        attemptStore.record(
                            attemptId,
                            CollectorDiagnosticStage.WAITING_FOR_WINDOW,
                            CollectorDiagnosticResult.INFO,
                            "Nächstes Sensorfenster geplant",
                            durationMs = (reconnectAt - System.currentTimeMillis()).coerceAtLeast(0L),
                        )
                    }
                    eligibleForLedgerSuccess && scheduledCycle.expectedWindowId != null && !ledgerUpdated
                }
            if (expectedWindowMismatch && scheduledCycle != null) {
                applicationContext.recordCgmDiagnostic(
                    "G7-LEDGER-ID-MISMATCH",
                    "Successful collector cycle could not resolve its expected window",
                    DiagnosticSeverity.ERROR,
                    mapOf(
                        "expectedWindowId" to scheduledCycle.expectedWindowId,
                        "expectedReadingEpoch" to scheduledCycle.expectedReadingEpoch,
                        "classification" to CollectorCycleClassification.SUCCESS_FRESH.name,
                    ),
                )
            }
        } catch (error: CgmBleException) {
            currentCoroutineContext().ensureActive()
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.GATT_CLOSE,
                CollectorDiagnosticResult.INFO,
                "BLE-/GATT-Ressourcen geschlossen",
            )
            val authProcessingError = error.errorCode == "G7-AUTH-202" || error.errorCode == "G7-AUTH-204"
            val message = if (authProcessingError) "Kopplung fehlgeschlagen. Erneut versuchen." else error.message
            fail(
                store.read(),
                CgmCollectorError(error.errorCode, error.recoverable, System.currentTimeMillis(), message),
                attemptId,
                startedAt,
                if (authProcessingError) mapOf("authenticationDetail" to error.message) else emptyMap(),
            )
        } catch (_: TimeoutCancellationException) {
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.GATT_CLOSE,
                CollectorDiagnosticResult.INFO,
                "Scan-/GATT-Zeitfenster beendet",
            )
            fail(
                store.read(),
                CgmCollectorError(
                    "G7-BLE-111",
                    true,
                    System.currentTimeMillis(),
                    "Sensor offline. Bitte warten.",
                ),
                attemptId,
                startedAt,
            )
        } catch (_: CancellationException) {
            attemptStore.setClassification(attemptId, CollectorCycleClassification.CANCELLED)
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.COMPLETE,
                CollectorDiagnosticResult.CANCELLED,
                "CANCELLED · Collection-Versuch kontrolliert beendet",
                durationMs = System.currentTimeMillis() - startedAt,
            )
            persist(store.read().copy(activeAttemptId = null, lastAttemptCompletedAtEpochMs = System.currentTimeMillis()))
        } catch (_: SecurityException) {
            fail(
                store.read(),
                CgmCollectorError(CGM_BLUETOOTH_PERMISSION_ERROR, false, System.currentTimeMillis(), "Bluetooth-Berechtigung fehlt"),
                attemptId,
                startedAt,
            )
        } catch (error: Throwable) {
            fail(
                store.read(),
                CgmCollectorError("G7-INT-500", true, System.currentTimeMillis(), "Unerwarteter Collector-Fehler"),
                attemptId,
                startedAt,
                unexpectedFailureMetadata("COLLECT", error),
            )
        }
    }

    private fun fail(
        state: CgmPersistedState,
        failure: CgmCollectorError,
        attemptId: Long,
        startedAtEpochMs: Long,
        failureMetadata: Map<String, Any?> = emptyMap(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!store.read().collectorEnabled || store.read().activeAttemptId != attemptId) return@synchronized
        val cycle = attemptStore.snapshot().firstOrNull { it.attemptId == attemptId }?.cycle
        val bounded = ensureCgmPairingAttempt(state, System.currentTimeMillis())
        if (!bounded.collectorEnabled) {
            attemptStore.setClassification(attemptId, classifyCgmCycleFailure(failure.code, cycle))
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.ERROR,
                CollectorDiagnosticResult.FATAL_ERROR,
                bounded.lastError?.safeMessage ?: "Verbindung beendet",
                errorCode = bounded.lastError?.code,
                durationMs = System.currentTimeMillis() - startedAtEpochMs,
            )
            store.save(bounded)
            enforceCgmCollectorEligibility(this, System.currentTimeMillis(), credentials.read() != null)
            return@synchronized
        }
        val managed = cgmCollectorFailureState(bounded, failure, cycle?.advertisementFoundAt)
        val error = requireNotNull(managed.lastError)
        val pairingRetry = error.code == CGM_AUTH_REJECTED && error.recoverable
        val stagedSafety = if (pairingRetry) null else stagedSafetyCycle(cycle, attemptStore.pendingScheduledCycle())
        val softWindowFailure = pairingRetry || (error.recoverable && error.code in SOFT_WINDOW_ERRORS)
        val sensorAdvertisementSeen = (cycle?.scanNamedCgmResults ?: 0) > 0 || (cycle?.scanExactAddressResults ?: 0) > 0
        val foreignAdvertisementsSeen = (cycle?.scanTotalResults ?: 0) > 0 && !sensorAdvertisementSeen
        val failureClass = cgmFailureClass(error.code, sensorAdvertisementSeen, foreignAdvertisementsSeen, cycle?.directConnectResult)
        val reliability =
            CgmCollectorReliability.failed(
                health = state.health,
                failure = failureClass,
                sensorAdvertisementSeen = sensorAdvertisementSeen,
                foreignAdvertisementsSeen = foreignAdvertisementsSeen,
                now = System.currentTimeMillis(),
            )
        val next =
            clearCgmScanRuntime(managed).copy(
                connectionState = CgmConnectionState.DISCONNECTED,
                protocolState = if (softWindowFailure) CgmProtocolState.RECOVERING else CgmProtocolState.ERROR,
                activeAttemptId = null,
                lastAttemptCompletedAtEpochMs = System.currentTimeMillis(),
                nextReconnectEpochMs =
                    if (managed.canAutoCollect()) {
                        stagedSafety?.expectedReadingEpoch?.minus(CgmReconnectScheduler.PRECONNECT_LEAD_MS)
                            ?: managed.nextReconnectEpochMs
                    } else {
                        null
                    },
                health = reliability,
            )
        store.saveFromCollector(next)
        if (!next.canAutoCollect()) cancelScheduledReconnect(this)
        // The safety slot was armed with the PREVIOUS health/strategy. Reapply the same
        // canonical slot after failure so presence-first recovery gets its full scan lead.
        // scheduleReconnect replaces the PendingIntent directly; it never cancels first.
        val scheduledReconnectAt = scheduleReconnect(next)
        scheduledReconnectAt?.let { reconnectAt ->
            attemptStore.record(
                attemptId,
                CollectorDiagnosticStage.WAITING_FOR_WINDOW,
                CollectorDiagnosticResult.INFO,
                "Nächstes Sensorfenster geplant",
                errorCode = error.code,
                durationMs = (reconnectAt - System.currentTimeMillis()).coerceAtLeast(0L),
            )
        }
        CgmSignalLossMonitor.scheduleFromState(this, next)
        val classification =
            when {
                error.code.startsWith("G7-SETUP-") || error.code.startsWith("G7-PERM-") -> CollectorCycleClassification.SERVICE_START_FAILED
                error.code == "G7-STORE-500" -> CollectorCycleClassification.STORE_FAILED
                else -> classifyCgmCycleFailure(error.code, cycle)
            }
        val ledgerUpdated = CgmExpectedWindowLedger(this).markFinal(cycle?.expectedWindowId, classification, recoveryRequired = true)
        if (cycle?.expectedWindowId != null && !ledgerUpdated) {
            scope.launch {
                applicationContext.recordCgmDiagnostic(
                    "G7-LEDGER-ID-MISMATCH",
                    "Failed collector cycle could not resolve its expected window",
                    DiagnosticSeverity.ERROR,
                    mapOf(
                        "expectedWindowId" to cycle.expectedWindowId,
                        "expectedReadingEpoch" to cycle.expectedReadingEpoch,
                        "classification" to classification.name,
                    ),
                )
            }
        }
        if (isCompleteRadioFailure(classification, cycle)) {
            // Attempt-shape counting used to reset on the direct-only cycle between two fallback
            // cycles. A watch could therefore spend days in NO_CALLBACK while always reporting
            // radioFailureStreak=1. The persisted health state is the canonical cross-cycle
            // counter and survives process/service recreation.
            val streak = nextRadioFailureStreak(state.health, failureClass)
            val degraded = streak >= RADIO_DEGRADED_CLUSTER_THRESHOLD
            attemptStore.updateCycle(attemptId) {
                it.copy(
                    radioFailureStreak = streak,
                    radioDegradedCluster = degraded,
                    slotStrategy = CollectorSlotStrategy.FULL_SLOT_FAILED,
                )
            }
            if (degraded) {
                val staleScannerStopped = SensorScanner.forceCleanup()
                val callbackRuntimeReset = CgmGattCallbackDispatcher.reset()
                val now = System.currentTimeMillis()
                val recycleStore = CgmRuntimeRecycleStore(this)
                val recycleRuntime =
                    shouldRecycleCgmRuntime(
                        cycle = cycle?.copy(radioFailureStreak = streak, radioDegradedCluster = degraded),
                        radioFailureStreak = streak,
                        knownSensorAddress = !state.sensor?.deviceAddress.isNullOrBlank(),
                        lastRecycleAtEpochMs = recycleStore.lastRecycleAtEpochMs(),
                        nowEpochMs = now,
                    ) &&
                        recycleStore.tryClaim(now)
                if (recycleRuntime) {
                    // Retain the user setting, sensor/session, last reading, history and ledger.
                    // Only volatile protocol state is reset before recreating the Service runtime.
                    // This is an internal radio reset. The user still needs the failed attempt
                    // and its restart action until the next scan or an explicit retry.
                    store.saveFromCollector(resetCgmRuntimeForRestart(store.read(), automaticRecovery = true))
                    runtimeRecycleRequested = true
                }
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.RECOVERY,
                    CollectorDiagnosticResult.INFO,
                    "RADIO_DEGRADED_CLUSTER · streak=$streak · staleScannerStopped=$staleScannerStopped · callbackRuntimeReset=$callbackRuntimeReset · serviceRuntimeRecycle=$recycleRuntime",
                    errorCode = "G7-RADIO-CLUSTER",
                )
            }
        } else {
            attemptStore.updateCycle(attemptId) { it.copy(slotStrategy = CollectorSlotStrategy.FULL_SLOT_FAILED) }
        }
        attemptStore.setClassification(attemptId, classification)
        attemptStore.record(
            attemptId,
            CollectorDiagnosticStage.ERROR,
            if (error.recoverable) CollectorDiagnosticResult.RECOVERABLE_ERROR else CollectorDiagnosticResult.FATAL_ERROR,
            "${classification.name} · ${error.safeMessage}",
            errorCode = error.code,
            sensorId = next.sensor?.sensorId,
            durationMs = System.currentTimeMillis() - startedAtEpochMs,
        )

        val alarmsEnabled = CgmAlertPolicyStore.alarmsEnabled(this)
        if (shouldPostImmediateCollectorAlert(alarmsEnabled, error, next.sessionState)) {
            CgmErrorNotifier.show(this, error)
        }
        scope.launch {
            applicationContext.recordCgmDiagnostic(
                error.code,
                error.safeMessage,
                if (error.recoverable) DiagnosticSeverity.WARNING else DiagnosticSeverity.ERROR,
                mapOf(
                    "recoverable" to error.recoverable,
                    "classification" to classification.name,
                    "canonicalWatchAlerts" to alarmsEnabled,
                    "userAlertPosted" to shouldPostImmediateCollectorAlert(alarmsEnabled, error, next.sessionState),
                    "retryCount" to next.retryCount,
                    "nextReconnectEpochMs" to next.nextReconnectEpochMs,
                    "sessionState" to next.sessionState.name,
                ) + failureMetadata,
            )
        }
    }

    private fun recordBleTelemetry(
        attemptId: Long,
        telemetry: CgmBleTelemetry,
    ) {
        when (telemetry) {
            is CgmDiscoveryCandidateRejected ->
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.RECOVERY,
                    CollectorDiagnosticResult.RECOVERABLE_ERROR,
                    "G7-Signal und GATT-Verbindung vorhanden, aber Authentifizierungsnachweis fehlgeschlagen · nächster Kandidat",
                    errorCode = telemetry.errorCode,
                    nowEpochMs = telemetry.timestampEpochMs,
                )
            is CgmDiscoveryCandidateDeferred -> {
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.RECOVERY,
                    CollectorDiagnosticResult.RECOVERABLE_ERROR,
                    "Nicht authentifizierter G7-Kandidat vorübergehend zurückgestellt · weitere Kandidaten prüfen",
                    errorCode = telemetry.errorCode,
                    durationMs = CgmDiscoveryCandidates.CANDIDATE_COOLDOWN_MS,
                    nowEpochMs = telemetry.timestampEpochMs,
                )
            }
            is CgmDirectConnectStarted -> {
                attemptStore.updateCycle(attemptId) { cycle ->
                    cycle.copy(
                        connectGattStartedAt = cycle.connectGattStartedAt ?: telemetry.timestampEpochMs,
                        directConnectStartedElapsedRealtimeMs = telemetry.elapsedRealtimeMs,
                        processUptimeAtDirectConnectMs = (telemetry.elapsedRealtimeMs - processStartedElapsedMs).coerceAtLeast(0L),
                        directConnectAttempts = cycle.directConnectAttempts + 1,
                        gattGeneration = telemetry.gattGeneration,
                    )
                }
                val windowId = attemptStore.activeAttempt(attemptId)?.cycle?.expectedWindowId
                CgmExpectedWindowLedger(this).markGattStarted(windowId, telemetry.timestampEpochMs, telemetry.gattGeneration)
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.CONNECT_REQUEST,
                    CollectorDiagnosticResult.STARTED,
                    "GATT_GENERATION_CREATED · generation=${telemetry.gattGeneration}",
                    nowEpochMs = telemetry.timestampEpochMs,
                )
            }
            is CgmDirectConnectCompleted -> {
                attemptStore.updateCycle(attemptId) { cycle ->
                    cycle.copy(
                        directConnectCallbackAt = telemetry.timestampEpochMs,
                        directConnectResult = telemetry.result,
                        directConnectStatus = telemetry.status,
                        directConnectNewState = telemetry.newState,
                    )
                }
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.CONNECT_REQUEST,
                    if (telemetry.result ==
                        app.sugarlicious.sensor.protocol.DirectConnectResult.SUCCESS
                    ) {
                        CollectorDiagnosticResult.SUCCESS
                    } else {
                        CollectorDiagnosticResult.RECOVERABLE_ERROR
                    },
                    when (telemetry.result) {
                        app.sugarlicious.sensor.protocol.DirectConnectResult.STATUS_133 -> "GATT_133_RECEIVED · callback=${telemetry.durationMs}ms · generation=${telemetry.gattGeneration}"
                        app.sugarlicious.sensor.protocol.DirectConnectResult.NO_CALLBACK -> "GATT_NO_CALLBACK_TIMEOUT · timeout=${telemetry.durationMs}ms · generation=${telemetry.gattGeneration}"
                        else -> "Direct Connect ${telemetry.result.name} · callback=${telemetry.durationMs}ms · status=${telemetry.status ?: "—"} · state=${telemetry.newState ?: "—"}"
                    },
                    errorCode = directConnectDiagnosticCode(telemetry.result),
                    durationMs = telemetry.durationMs,
                    nowEpochMs = telemetry.timestampEpochMs,
                )
                CgmExpectedWindowLedger(this).markGattResult(
                    attemptStore.activeAttempt(attemptId)?.cycle?.expectedWindowId,
                    telemetry.result,
                    telemetry.status,
                )
            }
            is CgmGattStatusTelemetry -> {
                CgmExpectedWindowLedger(this).markGattStatus(attemptStore.activeAttempt(attemptId)?.cycle?.expectedWindowId, telemetry.status)
            }
            is CgmScanTelemetry -> {
                attemptStore.updateCycle(attemptId) { cycle ->
                    cycle.copy(
                        fallbackScanUsed = cycle.fallbackScanUsed || cycle.directConnectAttempts > 0,
                        scanStartedAt = cycle.scanStartedAt ?: telemetry.startedAtEpochMs,
                        scanEndedAt = telemetry.endedAtEpochMs,
                        scanMode = telemetry.scanMode,
                        scanCallbackType = telemetry.callbackType,
                        scanTotalResults = telemetry.totalResults,
                        scanConnectableResults = telemetry.connectableResults,
                        scanNamedCgmResults = telemetry.namedCgmResults,
                        scanExactAddressResults = telemetry.exactAddressResults,
                        scanDuplicateResults = telemetry.duplicateResults,
                        scanMinRssi = telemetry.minRssi,
                        scanMaxRssi = telemetry.maxRssi,
                        bluetoothAdapterState = telemetry.adapterState,
                    )
                }
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.SCANNING,
                    CollectorDiagnosticResult.INFO,
                    "Scan beendet · total=${telemetry.totalResults} · connectable=${telemetry.connectableResults} · manufacturer=${telemetry.manufacturerDataResults} · g7=${telemetry.namedCgmResults} · known=${telemetry.exactAddressResults} · rejectedNonConnectable=${telemetry.rejectedNotConnectable} · rejectedIdentity=${telemetry.rejectedByIdentity} · duplicates=${telemetry.duplicateResults} · rssi=${telemetry.minRssi ?: "—"}..${telemetry.maxRssi ?: "—"}",
                    durationMs = telemetry.durationMs,
                    nowEpochMs = telemetry.endedAtEpochMs,
                )
                CgmExpectedWindowLedger(this).markScan(
                    attemptStore.activeAttempt(attemptId)?.cycle?.expectedWindowId,
                    telemetry.startedAtEpochMs,
                    telemetry.endedAtEpochMs,
                    telemetry.totalResults,
                    telemetry.endedAtEpochMs.takeIf { telemetry.foundRssi != null },
                    telemetry.foundRssi,
                )
            }
            is CgmGattCleanupTelemetry ->
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.GATT_CLOSE,
                    CollectorDiagnosticResult.INFO,
                    "${if (telemetry.started) "GATT_CLEANUP_START" else "GATT_CLOSED"} · generation=${telemetry.gattGeneration}",
                    nowEpochMs = telemetry.timestampEpochMs,
                )
            is CgmStaleGattCallbackTelemetry ->
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.GATT_CLOSE,
                    CollectorDiagnosticResult.INFO,
                    "STALE_GATT_CALLBACK · generation=${telemetry.gattGeneration} · callback=${telemetry.callback}",
                    errorCode = "STALE_GATT_CALLBACK",
                    nowEpochMs = telemetry.timestampEpochMs,
                )
            is CgmGatt133ExtraTelemetry -> {
                attemptStore.updateCycle(attemptId) { it.copy(gatt133ExtraAttemptOutcome = telemetry.outcome.name) }
                val windowId = attemptStore.activeAttempt(attemptId)?.cycle?.expectedWindowId
                CgmExpectedWindowLedger(this).markGatt133ExtraOutcome(windowId, telemetry.outcome.name)
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.RECOVERY,
                    CollectorDiagnosticResult.INFO,
                    "GATT_133_SAME_WINDOW · ${telemetry.outcome.name}",
                )
            }
            is CgmBackfillRequestTelemetry ->
                attemptStore.record(
                    attemptId,
                    CollectorDiagnosticStage.SYNC,
                    CollectorDiagnosticResult.STARTED,
                    "BACKFILL_REQUEST_STARTED · ${telemetry.startSensorClock}-${telemetry.endSensorClock} · generation=${telemetry.gattGeneration}",
                    nowEpochMs = telemetry.timestampEpochMs,
                )
        }
    }

    private fun startForegroundCollector() {
        val notification = notification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateForegroundForNewReading() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    internal fun notification(): Notification {
        val openIntent = cgmOpenAppIntent(this)
        val openApp =
            PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return Notification
            .Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cgm_collector_notification)
            .setColor(getColor(R.color.sugarwear_system_accent))
            .setContentTitle("Foreground Channel")
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
    }

    private fun scheduleReconnect(state: CgmPersistedState): Long? {
        val cycle = CgmReconnectAlarmScheduler.scheduleForState(this, state) ?: return null
        scope.launch {
            applicationContext.recordCgmDiagnostic(
                if (cycle.alarmKind == app.sugarlicious.sensor.protocol.CollectorAlarmKind.EXACT) "G7-SCHED-200" else "G7-SCHED-201",
                if (cycle.alarmKind == app.sugarlicious.sensor.protocol.CollectorAlarmKind.EXACT) {
                    "Exact G7 reconnect scheduled"
                } else {
                    "DEGRADED BACKGROUND RELIABILITY · exact alarm unavailable; inexact fallback scheduled"
                },
                if (cycle.alarmKind == app.sugarlicious.sensor.protocol.CollectorAlarmKind.EXACT) DiagnosticSeverity.INFO else DiagnosticSeverity.WARNING,
                mapOf(
                    "expectedReadingEpoch" to cycle.expectedReadingEpoch,
                    "requestedReconnectEpoch" to cycle.requestedReconnectEpoch,
                    "alarmKind" to cycle.alarmKind.name,
                    "canScheduleExactAlarms" to cycle.canScheduleExactAlarms,
                    "batteryUnrestricted" to cycle.batteryUnrestricted,
                    "deviceIdleMode" to cycle.deviceIdleMode,
                    "isInteractive" to cycle.isInteractive,
                    "charging" to cycle.charging,
                ),
            )
        }
        return cycle.requestedReconnectEpoch
    }

    private fun finishCycle(token: Long, scheduledCycle: CollectorCycleTiming?) =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            if (token != cycleToken) return@synchronized
            collectionJob = null
            var current = store.read()
            val now = System.currentTimeMillis()
            val pending = CgmReconnectAlarmScheduler.confirmFollowUp(this, current, now)
            val reconnectAt = pending?.requestedReconnectEpoch
            if (reconnectAt != null && pending.receiverReceivedAt == null && reconnectAt != current.nextReconnectEpochMs) {
                current = current.copy(nextReconnectEpochMs = reconnectAt)
                store.saveFromCollector(current)
            }
            if (scheduledCycle != null && pending != null && pending.alternateWatchdog != scheduledCycle.alternateWatchdog) {
                val completed = CgmExpectedWindowLedger(this).window(scheduledCycle.expectedWindowId)?.finalResult != null
                if (completed) CgmSensorWindowWatchdog.cancelSlot(this, scheduledCycle.alternateWatchdog)
            }
            if (shouldKeepCgmRuntimeForeground(current.collectorEnabled)) {
                // The ongoing notification is only a foreground-service anchor. Runtime phase and
                // diagnostics belong in Systemstatus and must not churn the notification surface.
            } else {
                stopRuntimeForeground()
            }
            if (runtimeRecycleRequested) {
                runtimeRecycleRequested = false
                stopRuntimeForeground()
            }
        }

    private fun stopRuntimeForeground() {
        cycleWakeLock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (systemWakeRegistered) {
            unregisterReceiver(systemWakeReceiver)
            systemWakeRegistered = false
        }
        vigilClockUpdates.stop()
        serviceRunning = false
        CgmCollectorRuntimeRegistry.unregister(this)
        cycleWakeLock.release()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile
        private var serviceRunning = false

        internal fun isServiceRunning(): Boolean = serviceRunning

        const val ACTION_START = "app.aapswear.g7watch.START"
        private const val ACTION_BOOT_RECOVERY = "app.sugarwear.action.BOOT_RECOVERY"
        const val ACTION_STOP = "app.aapswear.g7watch.STOP"
        const val ACTION_RESTART = "app.aapswear.g7watch.RESTART"
        const val ACTION_MANUAL_SCAN = "app.aapswear.g7watch.MANUAL_SCAN"
        const val ACTION_RECONNECT = "app.aapswear.g7watch.RECONNECT"
        internal const val CHANNEL = "g7_collector"
        internal const val NOTIFICATION_ID = 7001
        private const val EXTRA_HANDOFF_LEASE = "g7_handoff_lease"
        private val SOFT_WINDOW_ERRORS =
            setOf(
                CGM_GATT_133_ERROR_CODE,
                CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE,
                CGM_DISCOVERY_CALLBACK_TIMEOUT_ERROR_CODE,
                CGM_DESCRIPTOR_CALLBACK_TIMEOUT_ERROR_CODE,
                CGM_WRITE_CALLBACK_TIMEOUT_ERROR_CODE,
                CGM_RESPONSE_TIMEOUT_ERROR_CODE,
                "G7-BLE-107",
                "G7-BLE-111",
                "G7-BLE-FALLBACK-107",
            )

        fun start(context: Context) = start(context, ACTION_START, explicit = true)

        private fun start(context: Context, action: String, explicit: Boolean = false) =
            synchronized(CgmSensorStateStore.lifecycleLock) {
                val app = context.applicationContext
                if (ProductMigrationLifecycle
                        .isQuiesced(app) ||
                    ProductMigrationLifecycle
                        .isRetired(app)
                ) {
                    return@synchronized
                }
                val stateStore = CgmSensorStateStore(app)
                val current = stateStore.read()
                if (current.sensor == null || CgmCredentialStore(app).read() == null) return@synchronized
                if (!current.collectorEnabled) {
                    val started = CgmSessionManager(current).startCollector()
                    val now = System.currentTimeMillis()
                    stateStore.save(startCgmPairingAttempt(started, now))
                }
                CgmSignalLossMonitor.scheduleFromState(app, stateStore.read())
                app.startForegroundService(
                    Intent(app, CgmCollectorService::class.java).setAction(
                        if (explicit && current.collectorEnabled && !current.canAutoCollect()) ACTION_RESTART else action,
                    ),
                )
                CgmReadingDatabase(app).use { it.notifyCollectorStateChanged() }
            }

        fun startScheduledReconnect(context: Context, wakeToken: String, lease: Long): Boolean {
            val app = context.applicationContext
            val current = CgmSensorStateStore(app).read()
            if (!current.canAutoCollect() || current.sensor == null || CgmCredentialStore(app).read() == null) {
                return false
            }
            app.startForegroundService(
                Intent(app, CgmCollectorService::class.java)
                    .setAction(ACTION_RECONNECT)
                    .putExtra(CgmReconnectAlarmScheduler.EXTRA_WAKE_TOKEN, wakeToken)
                    .putExtra(EXTRA_HANDOFF_LEASE, lease),
            )
            return true
        }

        internal fun resumeEnabled(context: Context, restoringAfterBoot: Boolean) =
            synchronized(CgmSensorStateStore.lifecycleLock) {
                if (!CgmSensorStateStore(context).read().canAutoCollect()) return@synchronized
                start(context, if (restoringAfterBoot) ACTION_BOOT_RECOVERY else ACTION_START)
            }

        fun stop(context: Context) =
            synchronized(CgmSensorStateStore.lifecycleLock) {
                val app = context.applicationContext
                val stateStore = CgmSensorStateStore(app)
                stateStore.save(CgmSessionManager(stateStore.read()).stop())
                CgmCollectorRuntimeRegistry.cancelLiveCycle()
                cancelScheduledReconnect(app)
                CgmSignalLossMonitor.cancel(app)
                CgmErrorNotifier.clearActive(app)
                CgmAlarmCoordinator.clearSuppressed(app)
                CgmWakeHandoff.release()
                app.stopService(Intent(app, CgmCollectorService::class.java))
                app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                CgmReadingDatabase(app).use { it.notifyCollectorStateChanged() }
            }

        fun restart(context: Context) {
            val app = context.applicationContext
            val current = CgmSensorStateStore(app).read()
            if (!current.collectorEnabled || current.sensor == null || CgmCredentialStore(app).read() == null) return
            app.startForegroundService(Intent(app, CgmCollectorService::class.java).setAction(ACTION_RESTART))
        }

        fun scanNow(context: Context) {
            val app = context.applicationContext
            val current = CgmSensorStateStore(app).read()
            if (!current.collectorEnabled || current.sensor == null || CgmCredentialStore(app).read() == null) return
            app.startForegroundService(Intent(app, CgmCollectorService::class.java).setAction(ACTION_MANUAL_SCAN))
        }

        private fun cancelScheduledReconnect(context: Context) {
            CgmReconnectAlarmScheduler.cancel(context)
        }
    }
}

private enum class CycleRequest { AUTOMATIC, MANUAL, RESTART }

private fun CgmCollectorService.updateAttemptCycleForProtocolState(
    attemptId: Long,
    state: CgmProtocolState,
    nowEpochMs: Long,
) {
    CgmCollectorDiagnosticStore(this).updateCycle(attemptId) { cycle ->
        when (state) {
            CgmProtocolState.SCANNING -> cycle.copy(scanStartedAt = cycle.scanStartedAt ?: nowEpochMs)
            CgmProtocolState.SENSOR_FOUND -> cycle.copy(advertisementFoundAt = cycle.advertisementFoundAt ?: nowEpochMs)
            CgmProtocolState.CONNECTING -> cycle.copy(connectGattStartedAt = cycle.connectGattStartedAt ?: nowEpochMs)
            CgmProtocolState.DISCOVERING_SERVICES ->
                cycle.copy(
                    gattConnectedAt = cycle.gattConnectedAt ?: nowEpochMs,
                    serviceDiscoveryAt = cycle.serviceDiscoveryAt ?: nowEpochMs,
                )
            CgmProtocolState.AUTHENTICATION_START -> cycle.copy(authStartedAt = cycle.authStartedAt ?: nowEpochMs)
            CgmProtocolState.AUTHENTICATED -> cycle.copy(authSucceededAt = cycle.authSucceededAt ?: nowEpochMs)
            CgmProtocolState.RECEIVING_GLUCOSE -> cycle.copy(glucosePacketReceivedAt = cycle.glucosePacketReceivedAt ?: nowEpochMs)
            else -> cycle
        }
    }
}

private fun CgmCollectorService.recordAttemptProtocolState(
    attemptId: Long,
    state: CgmProtocolState,
    sensorId: String,
) {
    val store = CgmCollectorDiagnosticStore(this)

    fun record(
        stage: CollectorDiagnosticStage,
        result: CollectorDiagnosticResult,
        message: String,
    ) = store.record(attemptId, stage, result, message, sensorId = sensorId)

    when (state) {
        CgmProtocolState.SCANNING -> {
            record(CollectorDiagnosticStage.SCAN_START, CollectorDiagnosticResult.STARTED, "Scan gestartet")
            record(CollectorDiagnosticStage.SCANNING, CollectorDiagnosticResult.INFO, "Suche nach Sensor")
        }
        CgmProtocolState.SENSOR_FOUND ->
            record(
                CollectorDiagnosticStage.ADVERTISEMENT_FOUND,
                CollectorDiagnosticResult.SUCCESS,
                "G7 Advertisement erkannt · connectable=true",
            )
        CgmProtocolState.CONNECTING ->
            record(CollectorDiagnosticStage.CONNECT_REQUEST, CollectorDiagnosticResult.STARTED, "GATT-Verbindung angefordert")
        CgmProtocolState.DISCOVERING_SERVICES -> {
            record(CollectorDiagnosticStage.GATT_CONNECTED, CollectorDiagnosticResult.SUCCESS, "GATT verbunden")
            record(CollectorDiagnosticStage.SERVICE_DISCOVERY, CollectorDiagnosticResult.STARTED, "Service Discovery")
        }
        CgmProtocolState.ENABLING_NOTIFICATIONS ->
            record(CollectorDiagnosticStage.SERVICE_READY, CollectorDiagnosticResult.SUCCESS, "Dexcom Service gefunden")
        CgmProtocolState.AUTHENTICATION_START ->
            record(CollectorDiagnosticStage.AUTH_START, CollectorDiagnosticResult.STARTED, "Authentifizierung gestartet")
        CgmProtocolState.AUTHENTICATING -> {
            record(CollectorDiagnosticStage.AUTH_CHALLENGE, CollectorDiagnosticResult.INFO, "Authentifizierungs-Challenge empfangen")
            record(CollectorDiagnosticStage.AUTH_RESPONSE, CollectorDiagnosticResult.INFO, "Authentifizierungs-Response gesendet")
        }
        CgmProtocolState.AUTHENTICATED ->
            record(CollectorDiagnosticStage.AUTH_SUCCESS, CollectorDiagnosticResult.SUCCESS, "Authentifizierung erfolgreich")
        CgmProtocolState.REQUESTING_GLUCOSE ->
            record(CollectorDiagnosticStage.GLUCOSE_REQUEST, CollectorDiagnosticResult.STARTED, "Glukose Request")
        CgmProtocolState.RECEIVING_GLUCOSE ->
            record(CollectorDiagnosticStage.GLUCOSE_RECEIVED, CollectorDiagnosticResult.SUCCESS, "Glukose Packet empfangen")
        CgmProtocolState.RECOVERING -> {
            record(CollectorDiagnosticStage.RETRY, CollectorDiagnosticResult.RECOVERABLE_ERROR, "Begrenzter Retry")
            record(CollectorDiagnosticStage.RECOVERY, CollectorDiagnosticResult.INFO, "Recovery aktiv")
        }
        else -> Unit
    }
}

internal fun promoteCgmForeground(
    promote: () -> Unit,
    onDenied: (ForegroundServiceStartNotAllowedException) -> Unit,
): Boolean =
    try {
        promote()
        true
    } catch (error: ForegroundServiceStartNotAllowedException) {
        onDenied(error)
        false
    }
