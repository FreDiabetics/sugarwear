package app.sugarwear

import android.Manifest
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.edit
import app.sugarlicious.sensor.protocol.CgmReconnectScheduler
import app.sugarlicious.sensor.protocol.CollectorCycleClassification
import app.sugarlicious.sensor.protocol.CollectorDiagnosticResult
import app.sugarlicious.sensor.protocol.CollectorDiagnosticStage

/**
 * Durable, filtered BLE wake-up for the already paired G7 sensor.
 *
 * An advertisement can claim the same slot if the primary alarm was delayed. During
 * a direct connection it can also supply RSSI without scheduling another radio operation.
 */
internal object CgmAdvertisementWakeScheduler {
    const val ACTION_SENSOR_ADVERTISEMENT = "app.aapswear.g7watch.G7_SENSOR_ADVERTISEMENT"
    private const val REQUEST_CODE = 7012
    private const val PREFS = "g7_advertisement_wake"
    private const val KEY_REGISTERED_ADDRESS = "registered_address"
    private const val KEY_REGISTRATION_STATUS = "registration_status"
    private const val KEY_REGISTRATION_AT = "registration_at"
    private const val KEY_LAST_CALLBACK_ERROR = "last_callback_error"
    private const val KEY_LAST_CALLBACK_ERROR_AT = "last_callback_error_at"
    private const val KEY_LAST_FORWARDED_AT = "last_forwarded_at"
    private const val KEY_FORWARDED_COUNT = "forwarded_count"
    private const val KEY_LAST_FORWARDED_SLOT = "last_forwarded_slot"

    // Keep the address filter across slots. A process restart, Bluetooth reset or scan
    // error must invalidate the in-memory registration, even if preferences survived.
    private var registeredAddress: String? = null
    private var registeredAtElapsed = 0L
    private const val REGISTRATION_REFRESH_MS = 30 * 60_000L

    @Synchronized
    fun arm(context: Context): Int? {
        val app = context.applicationContext
        val state = CgmSensorStateStore(app).read()
        val address = state.sensor?.deviceAddress?.takeIf(String::isNotBlank)
        if (!state.canAutoCollect() || address == null) {
            disarm(app)
            return null
        }
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            rememberRegistration(app, address, REGISTRATION_PERMISSION_MISSING)
            return REGISTRATION_PERMISSION_MISSING
        }
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        if (adapter == null || !adapter.isEnabled) {
            rememberRegistration(app, address, REGISTRATION_BLUETOOTH_UNAVAILABLE)
            return REGISTRATION_BLUETOOTH_UNAVAILABLE
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            rememberRegistration(app, address, REGISTRATION_SCANNER_UNAVAILABLE)
            return REGISTRATION_SCANNER_UNAVAILABLE
        }

        val elapsed = SystemClock.elapsedRealtime()
        if (registeredAddress == address && elapsed - registeredAtElapsed < REGISTRATION_REFRESH_MS) return 0
        if (!cgmScanBudget.tryStart(elapsed)) return REGISTRATION_START_FAILED
        registeredAddress = null
        val pending = scanPendingIntent(app)
        runCatching { scanner.stopScan(pending) }
        val status =
            runCatching {
                scanner.startScan(
                    listOf(ScanFilter.Builder().setDeviceAddress(address).build()),
                    ScanSettings
                        .Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                        .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                        .setReportDelay(0L)
                        .build(),
                    pending,
                )
            }.getOrElse { REGISTRATION_START_FAILED }
        if (status == android.bluetooth.le.ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY) {
            cgmScanBudget.onThrottled(elapsed)
        }
        if (status == 0) {
            registeredAddress = address
            registeredAtElapsed = elapsed
        }
        rememberRegistration(app, address, status)
        return status
    }

    @Synchronized
    fun disarm(context: Context) {
        registeredAddress = null
        val app = context.applicationContext
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED) {
            val scanner =
                runCatching {
                    app.getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
                }.getOrNull()
            scanner?.let { runCatching { it.stopScan(scanPendingIntent(app)) } }
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            remove(KEY_REGISTERED_ADDRESS)
            remove(KEY_REGISTRATION_STATUS)
            remove(KEY_REGISTRATION_AT)
        }
    }

    fun lastForwardedAt(context: Context): Long? =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_FORWARDED_AT, 0L)
            .takeIf { it > 0L }

    fun markForwarded(
        context: Context,
        nowEpochMs: Long,
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit {
            putLong(KEY_LAST_FORWARDED_AT, nowEpochMs)
            putLong(KEY_FORWARDED_COUNT, prefs.getLong(KEY_FORWARDED_COUNT, 0L) + 1L)
        }
    }

    fun lastForwardedSlot(context: Context): Long? =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_FORWARDED_SLOT, Long.MIN_VALUE)
            .takeIf { it != Long.MIN_VALUE }

    fun markForwardedSlot(
        context: Context,
        slotEpochMs: Long,
        nowEpochMs: Long,
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit {
            putLong(KEY_LAST_FORWARDED_SLOT, slotEpochMs)
            putLong(KEY_LAST_FORWARDED_AT, nowEpochMs)
            putLong(KEY_FORWARDED_COUNT, prefs.getLong(KEY_FORWARDED_COUNT, 0L) + 1L)
        }
    }

    @Synchronized
    fun markCallbackError(
        context: Context,
        errorCode: Int,
        nowEpochMs: Long,
    ) {
        registeredAddress = null
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putInt(KEY_LAST_CALLBACK_ERROR, errorCode)
            putLong(KEY_LAST_CALLBACK_ERROR_AT, nowEpochMs)
        }
    }

    private fun rememberRegistration(
        context: Context,
        address: String,
        status: Int,
    ) {
        if (status != 0) registeredAddress = null
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_REGISTERED_ADDRESS, address)
            putInt(KEY_REGISTRATION_STATUS, status)
            putLong(KEY_REGISTRATION_AT, System.currentTimeMillis())
        }
    }

    private fun scanPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, CgmAdvertisementWakeReceiver::class.java).setAction(ACTION_SENSOR_ADVERTISEMENT),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    const val REGISTRATION_PERMISSION_MISSING = -1001
    const val REGISTRATION_BLUETOOTH_UNAVAILABLE = -1002
    const val REGISTRATION_SCANNER_UNAVAILABLE = -1003
    const val REGISTRATION_START_FAILED = -1004
}

internal fun shouldForwardCgmAdvertisementWake(
    collectorEnabled: Boolean,
    callbackErrorCode: Int,
    hasMatchingResult: Boolean,
    lastForwardedAtEpochMs: Long?,
    nowEpochMs: Long,
): Boolean {
    if (!collectorEnabled || callbackErrorCode != 0 || !hasMatchingResult) return false
    val previous = lastForwardedAtEpochMs ?: return true
    if (nowEpochMs < previous) return true
    return nowEpochMs - previous >= CGM_ADVERTISEMENT_WAKE_THROTTLE_MS
}

internal fun shouldForwardCgmAdvertisementForSlot(
    collectorEnabled: Boolean,
    hasActiveCycle: Boolean,
    callbackErrorCode: Int,
    hasMatchingResult: Boolean,
    expectedSlotEpochMs: Long?,
    lastForwardedSlotEpochMs: Long?,
    nowEpochMs: Long,
): Boolean {
    if (!collectorEnabled || hasActiveCycle || callbackErrorCode != 0 || !hasMatchingResult) return false
    val slot = expectedSlotEpochMs ?: return false
    if (lastForwardedSlotEpochMs == slot) return false
    return kotlin.math.abs(nowEpochMs - slot) <= CGM_ADVERTISEMENT_SLOT_WINDOW_MS
}

internal fun advertisementSlot(expectedAt: Long, now: Long): Long? {
    val interval = CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS
    val elapsed = now - expectedAt
    if (elapsed < -CGM_ADVERTISEMENT_SLOT_WINDOW_MS) return null
    val periods = (elapsed + interval / 2) / interval
    val slot = expectedAt + periods * interval
    return slot.takeIf { kotlin.math.abs(now - it) <= CGM_ADVERTISEMENT_SLOT_WINDOW_MS }
}

internal const val CGM_ADVERTISEMENT_WAKE_THROTTLE_MS = 45_000L
internal const val CGM_ADVERTISEMENT_SLOT_WINDOW_MS = 90_000L

class CgmAdvertisementWakeReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != CgmAdvertisementWakeScheduler.ACTION_SENSOR_ADVERTISEMENT) return
        val callbackError = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
        val results =
            intent
                .getParcelableArrayListExtra(
                    BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT,
                    ScanResult::class.java,
                ).orEmpty()
        val receivedAt = System.currentTimeMillis()
        val pending = goAsync()
        var lease = 0L
        CgmReceiverWork
            .dispatcher { app, _ ->
                var transferred = false
                try {
                    synchronized(CgmSensorStateStore.lifecycleLock) {
                        transferred = handleAdvertisement(app, callbackError, results, receivedAt, lease)
                    }
                } finally {
                    if (!transferred) CgmWakeHandoff.release(lease)
                }
            }.dispatch(
                context,
                intent.action,
                onBeforeLaunch = { lease = CgmWakeHandoff.acquire(context) },
                onLaunchFailure = { CgmWakeHandoff.release(lease) },
                onFinished = pending::finish,
            )
    }

    private fun handleAdvertisement(
        app: Context,
        callbackError: Int,
        results: List<ScanResult>,
        receivedAt: Long,
        lease: Long,
    ): Boolean {
        val state = CgmSensorStateStore(app).read()
        if (!state.canAutoCollect()) {
            CgmAdvertisementWakeScheduler.disarm(app)
            return false
        }

        val now = receivedAt
        if (callbackError != 0) {
            if (callbackError == android.bluetooth.le.ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY) {
                cgmScanBudget.onThrottled(SystemClock.elapsedRealtime())
            }
            // The AlarmManager watchdog is already staged by the same scheduling operation that
            // armed this scan. Do not immediately re-arm from an error callback: that can create a
            // tight registration-failure loop on a broken Bluetooth stack.
            CgmAdvertisementWakeScheduler.markCallbackError(app, callbackError, now)
            return false
        }

        val knownAddress = state.sensor?.deviceAddress
        val matchingResult =
            knownAddress?.let { address ->
                results.firstOrNull { result ->
                    runCatching { result.device.address.equals(address, ignoreCase = true) }.getOrDefault(false)
                }
            }
        val hasMatchingResult = matchingResult != null
        val diagnostics = CgmCollectorDiagnosticStore(app)
        val sensor = state.sensor ?: return false
        if (!hasMatchingResult) return false
        if (CgmCollectorRuntimeRegistry.hasLiveCycle()) {
            val active = diagnostics.activeAttempt(state.activeAttemptId)?.cycle
            if (active != null && active.matchesCgmSession(sensor.sensorId, sensor.sessionId ?: sensor.sensorId)) {
                CgmExpectedWindowLedger(app).recordPassiveRssi(active.expectedWindowId, receivedAt, matchingResult.rssi)
            }
            return false
        }
        val pending = diagnostics.pendingScheduledCycle()
        if (pending == null) {
            CgmRuntimeReconciler.checkAfterSystemWake(app, now)
            return false
        }
        if (!pending.matchesCgmSession(sensor.sensorId, sensor.sessionId ?: sensor.sensorId)) return false
        val expectedSlot = pending.expectedReadingEpoch ?: return false
        if (pending.wakeBootCount != null && pending.wakeBootCount != currentWakeBootCount(app)) return false
        val slot = advertisementSlot(expectedSlot, now) ?: return false
        if (!shouldForwardCgmAdvertisementForSlot(
                collectorEnabled = state.collectorEnabled,
                hasActiveCycle = CgmCollectorRuntimeRegistry.hasLiveCycle(),
                callbackErrorCode = callbackError,
                hasMatchingResult = hasMatchingResult,
                expectedSlotEpochMs = slot,
                lastForwardedSlotEpochMs = CgmAdvertisementWakeScheduler.lastForwardedSlot(app),
                nowEpochMs = now,
            )
        ) {
            return false
        }

        val cycle =
            if (slot == expectedSlot) {
                pending
            } else {
                // Both timers may have been silent for hours. Claim the current physical
                // window, never label the new sample as the old one or wait another period.
                val ledger = CgmExpectedWindowLedger(app)
                val old = ledger.window(pending.expectedWindowId) ?: return false
                if (old.readingReceivedAt == null && old.finalResult == null) {
                    ledger.markFinal(old.expectedWindowId, CollectorCycleClassification.MISSED_SENSOR_WINDOW, recoveryRequired = true)
                }
                ledger.reconstructMissed(
                    sensorId = sensor.sensorId,
                    sessionId = sensor.sessionId ?: sensor.sensorId,
                    fromExpectedAt = expectedSlot + CgmReconnectScheduler.EXPECTED_READING_INTERVAL_MS,
                    untilExclusive = slot,
                    sensorStartAt = sensor.sensorStartEpochMs,
                    sensorEndAt = sensor.sensorEndEpochMs,
                    nowEpochMs = now,
                )
                CgmReconnectAlarmScheduler.scheduleRequested(app, now, slot)
            }
        val wakeToken = cycle.wakeToken ?: return false
        val advertisementAgeMs = (SystemClock.elapsedRealtimeNanos() - matchingResult.timestampNanos) / 1_000_000L
        val connectableAt = (now - advertisementAgeMs).takeIf { matchingResult.isConnectable && advertisementAgeMs >= 0L }
        if (diagnostics.markScheduledAlarmReceived(wakeToken, now, primary = false, connectableAdvertisementAt = connectableAt) == null) return false
        CgmExpectedWindowLedger(app).markAdvertisementWake(cycle.expectedWindowId, now, matchingResult.rssi)
        CgmAdvertisementWakeScheduler.markForwardedSlot(app, slot, now)
        var transferred = false
        try {
            transferred = CgmCollectorService.startScheduledReconnect(app, wakeToken, lease)
        } catch (error: RuntimeException) {
            val attempt =
                diagnostics.begin(
                    manual = false,
                    restart = false,
                    nowEpochMs = now,
                )
            diagnostics.setClassification(
                attempt.attemptId,
                CollectorCycleClassification.SERVICE_START_FAILED,
            )
            diagnostics.record(
                attempt.attemptId,
                CollectorDiagnosticStage.ERROR,
                CollectorDiagnosticResult.RECOVERABLE_ERROR,
                "SERVICE_START_FAILED · G7-Advertisement erkannt, Foreground-Service konnte aber nicht gestartet werden; Recovery-Slot geplant (${error.javaClass.simpleName})",
                nowEpochMs = System.currentTimeMillis(),
            )
            CgmExpectedWindowLedger(app).markFinal(cycle.expectedWindowId, CollectorCycleClassification.SERVICE_START_FAILED, true)
        } finally {
            if (!transferred) CgmReconnectAlarmScheduler.ensureCollectorSchedule(app, CgmSensorStateStore(app).read())
        }
        return transferred
    }
}
