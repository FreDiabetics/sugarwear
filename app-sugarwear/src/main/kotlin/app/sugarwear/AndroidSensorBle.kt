package app.sugarwear

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.util.size
import app.sugarlicious.sensor.protocol.CgmAuthenticationSession
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmGattProfile
import app.sugarlicious.sensor.protocol.CgmGlucosePacketParser
import app.sugarlicious.sensor.protocol.CgmProtocolState
import app.sugarlicious.sensor.protocol.CgmScanner
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.sensor.protocol.DirectConnectResult
import app.sugarlicious.sensor.protocol.G7CalibrationProtocol
import app.sugarlicious.sensor.protocol.SensorProtocolReading
import app.sugarlicious.sensor.protocol.toCgm
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS = 30 * 60_000L

// Samsung Wear OS can stop delivering results from a long discovery scan after five minutes.
internal const val CGM_DISCOVERY_SEGMENT_MS = 4 * 60_000L
internal const val CGM_RECONNECT_SCAN_TIMEOUT_MS = 60_000L
internal const val CGM_GATT_133_ERROR_CODE = "G7-GATT-133"
internal const val CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE = "G7-GATT-215"
internal const val CGM_DISCOVERY_CALLBACK_TIMEOUT_ERROR_CODE = "G7-GATT-216"
internal const val CGM_DESCRIPTOR_CALLBACK_TIMEOUT_ERROR_CODE = "G7-GATT-217"
internal const val CGM_WRITE_CALLBACK_TIMEOUT_ERROR_CODE = "G7-GATT-218"
internal const val CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS = 8_000L
internal const val CGM_RESPONSE_TIMEOUT_ERROR_CODE = "G7-GATT-219"
internal const val CGM_FALLBACK_SCAN_TIMEOUT_MS = 15_000L

internal sealed interface CgmBleTelemetry

internal enum class CgmGatt133ExtraOutcome { BUDGET_EXPIRED, NO_FRESH_ADVERTISEMENT, STARTED, LIVE_RECEIVED, FAILED }

internal data class CgmGatt133ExtraTelemetry(
    val outcome: CgmGatt133ExtraOutcome,
) : CgmBleTelemetry

internal data class CgmDiscoveryCandidateDeferred(
    val timestampEpochMs: Long,
    val errorCode: String,
) : CgmBleTelemetry

/** A scanned G7 spoke BLE but failed application-level authentication. Never persist its address or keys. */
internal data class CgmDiscoveryCandidateRejected(
    val timestampEpochMs: Long,
    val errorCode: String,
) : CgmBleTelemetry

internal data class CgmDirectConnectStarted(
    val timestampEpochMs: Long,
    val elapsedRealtimeMs: Long,
    val attemptId: Long = 0L,
    val gattGeneration: Long = 0L,
) : CgmBleTelemetry

internal data class CgmDirectConnectCompleted(
    val timestampEpochMs: Long,
    val elapsedRealtimeMs: Long,
    val durationMs: Long,
    val result: DirectConnectResult,
    val status: Int? = null,
    val newState: Int? = null,
    val attemptId: Long = 0L,
    val gattGeneration: Long = 0L,
) : CgmBleTelemetry

internal data class CgmGattCleanupTelemetry(
    val timestampEpochMs: Long,
    val attemptId: Long,
    val gattGeneration: Long,
    val disconnected: Boolean,
    val started: Boolean,
) : CgmBleTelemetry

internal data class CgmStaleGattCallbackTelemetry(
    val timestampEpochMs: Long,
    val attemptId: Long,
    val gattGeneration: Long,
    val callback: String,
) : CgmBleTelemetry

internal data class CgmBackfillRequestTelemetry(
    val timestampEpochMs: Long,
    val attemptId: Long,
    val gattGeneration: Long,
    val startSensorClock: Long,
    val endSensorClock: Long,
) : CgmBleTelemetry

internal data class CgmScanTelemetry(
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long,
    val durationMs: Long,
    val totalResults: Int,
    val connectableResults: Int,
    val namedCgmResults: Int,
    val exactAddressResults: Int,
    val manufacturerDataResults: Int,
    val duplicateResults: Int,
    val rejectedNotConnectable: Int,
    val rejectedByIdentity: Int,
    val minRssi: Int?,
    val maxRssi: Int?,
    val adapterState: Int,
    val scanMode: Int,
    val callbackType: Int,
    val foundRssi: Int? = null,
) : CgmBleTelemetry

internal data class CgmGattStatusTelemetry(
    val status: Int,
) : CgmBleTelemetry

@Suppress("DEPRECATION")
private fun BluetoothGattCharacteristic.copyLegacyCgmNotificationValue(): ByteArray = copyCgmNotificationValue(value ?: ByteArray(0))

internal object CgmGattCallbackDispatcher {
    private val lock = Any()
    private var generation = 0L
    private var runtime: Pair<HandlerThread, Handler>? = null

    val handler: Handler
        get() =
            synchronized(lock) {
                runtime?.second ?: createRuntime().also { runtime = it }.second
            }

    /** Rotates only the app-owned callback looper after a completed degraded cycle. */
    fun reset(): Boolean =
        synchronized(lock) {
            val previous = runtime ?: return@synchronized false
            runtime = null
            previous.first.quitSafely()
        }

    private fun createRuntime(): Pair<HandlerThread, Handler> {
        generation += 1
        val thread = HandlerThread("G7-Gatt-Callbacks-$generation").apply { start() }
        return thread to Handler(thread.looper)
    }
}

// API 36 deprecates every public connectGatt overload without exposing a
// replacement. Keep the unavoidable call isolated and use the fullest overload
// so callbacks stay on the collector-owned background thread.
@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
private fun connectCgmGatt(
    device: BluetoothDevice,
    context: Context,
    callback: BluetoothGattCallback,
): BluetoothGatt =
    device.connectGatt(
        context,
        false,
        callback,
        BluetoothDevice.TRANSPORT_LE,
        BluetoothDevice.PHY_LE_1M_MASK,
        CgmGattCallbackDispatcher.handler,
    )

internal fun interface CgmDeviceMatcher {
    fun matches(
        device: BluetoothDevice,
        advertisedName: String?,
        knownSensor: CgmSensor?,
    ): Boolean
}

internal fun isCgmAdvertisedName(name: String?): Boolean = name?.uppercase()?.matches(Regex("^DX(?:CM|01|02)[A-Z0-9]{0,8}$")) == true

internal class KnownCgmDeviceMatcher : CgmDeviceMatcher {
    @SuppressLint("MissingPermission")
    override fun matches(
        device: BluetoothDevice,
        advertisedName: String?,
        knownSensor: CgmSensor?,
    ): Boolean {
        knownCgmAddressMatches(knownSensor?.deviceAddress, device.address)?.let { return it }
        val name = advertisedName ?: runCatching { device.name }.getOrNull() ?: return false
        return isCgmAdvertisedName(name)
    }
}

internal class SensorScanner(
    private val context: Context,
    private val matcher: CgmDeviceMatcher = KnownCgmDeviceMatcher(),
) : CgmScanner {
    private val retiredSensors = CgmRetiredSensors(context)
    private var freshSetup: Boolean = false
    private val candidates = CgmDiscoveryCandidates()

    fun prepareDiscovery(freshSetup: Boolean, discoveryBudgetMs: Long, pairingElapsedMs: Long = 0L) {
        this.freshSetup = freshSetup
        if (freshSetup) {
            // Give an unrecognized sensor a full receive interval before offering an old peer.
            // A shorter remaining budget still allows a previously used sensor a second chance.
            val bonded =
                try {
                    cgmBondedSensorAddresses(context).map(CgmHistoryIdentityStore::hashAddress)
                } catch (_: SecurityException) {
                    android.util.Log.w("G7Discovery", "Existing Bluetooth bonds could not be read")
                    emptyList()
                }
            val previouslyUsed = CgmHistoryIdentityStore(context).authenticatedAddressHashes() + bonded
            val preferenceMs = minOf((CGM_SLOT_INTERVAL_MS - pairingElapsedMs).coerceAtLeast(0L), discoveryBudgetMs / 2)
            candidates.reset(previouslyUsed, preferenceMs)
        } else {
            candidates.reset()
        }
    }

    fun rejectCandidate(address: String) = candidates.reject(address)

    fun deferCandidate(address: String) = candidates.defer(address)

    var telemetryListener: (CgmBleTelemetry) -> Unit = {}
    private val pendingTelemetry = AtomicReference<CgmScanTelemetry?>(null)

    fun flushTelemetry(radioEvent: CgmBleTelemetry? = null) {
        if (radioEvent != null && radioEvent !is CgmDirectConnectStarted && radioEvent !is CgmGattCleanupTelemetry) return
        pendingTelemetry.getAndSet(null)?.let(telemetryListener)
    }

    override suspend fun findKnownSensor(
        sensor: CgmSensor?,
        timeoutMs: Long,
        candidateAddressHint: String?,
    ): CgmSensor? {
        if (!freshSetup || !sensor?.deviceAddress.isNullOrBlank() || !candidateAddressHint.isNullOrBlank()) {
            return scan(sensor, timeoutMs, candidateAddressHint)
        }
        // Keep the candidate exclusions and the original deadline across platform scan renewals.
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var remaining = timeoutMs
        while (remaining > CGM_DISCOVERY_SEGMENT_MS) {
            try {
                return scan(sensor, CGM_DISCOVERY_SEGMENT_MS, null)
            } catch (error: CgmBleException) {
                if (error.errorCode != "G7-BLE-107") throw error
                flushTelemetry()
                remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) throw error
            }
        }
        return scan(sensor, remaining, null)
    }

    suspend fun findInWindow(sensor: CgmSensor, timeoutMs: Long, expectedMs: Long, allowRotation: Boolean): CgmSensor? {
        val now = SystemClock.elapsedRealtime()
        val knownBudget = (expectedMs + MAC_SCAN_GRACE_MS - now).coerceIn(MIN_MAC_SCAN_MS, timeoutMs)
        if (timeoutMs - knownBudget < MIN_MAC_SCAN_MS) return findKnownSensor(sensor, timeoutMs)
        return try {
            findKnownSensor(sensor, knownBudget)
        } catch (error: CgmBleException) {
            if (error.errorCode != "G7-BLE-107") throw error
            flushTelemetry()
            val remaining = timeoutMs - maxOf(knownBudget, SystemClock.elapsedRealtime() - now)
            if (remaining <= 0L) throw error
            scan(sensor, remaining, candidateAddressHint = null, serviceFallback = true, allowRotation = allowRotation)
        }
    }

    suspend fun findFreshKnownSensor(sensor: CgmSensor, timeoutMs: Long): CgmSensor? =
        scan(sensor, timeoutMs, candidateAddressHint = null, earliestAdvertisementNanos = android.os.SystemClock.elapsedRealtimeNanos())

    @SuppressLint("MissingPermission")
    private suspend fun scan(
        sensor: CgmSensor?,
        timeoutMs: Long,
        candidateAddressHint: String?,
        earliestAdvertisementNanos: Long? = null,
        serviceFallback: Boolean = false,
        allowRotation: Boolean = false,
    ): CgmSensor? {
        requirePermission(Manifest.permission.BLUETOOTH_SCAN, "G7-BLE-101")
        val adapter =
            context.getSystemService(BluetoothManager::class.java).adapter
                ?: throw CgmBleException("G7-BLE-102", "Bluetooth ist auf der Uhr nicht verfügbar", false)
        if (!adapter.isEnabled) throw CgmBleException("G7-BLE-103", "Bluetooth ist ausgeschaltet", true)
        val scanner =
            adapter.bluetoothLeScanner
                ?: throw CgmBleException("G7-BLE-104", "Bluetooth-Suche ist nicht verfügbar", true)

        if (!cgmScanBudget.tryStart(SystemClock.elapsedRealtime())) {
            throw CgmBleException("G7-BLE-105", "Bluetooth-Suchlimit erreicht", true)
        }
        return suspendCancellableCoroutine { continuation ->
            val scanStartedAt = System.currentTimeMillis()
            val finished = AtomicBoolean(false)
            val totalResults = AtomicInteger(0)
            val connectableResults = AtomicInteger(0)
            val namedCgmResults = AtomicInteger(0)
            val exactAddressResults = AtomicInteger(0)
            val manufacturerDataResults = AtomicInteger(0)
            val duplicateResults = AtomicInteger(0)
            val rejectedNotConnectable = AtomicInteger(0)
            val rejectedByIdentity = AtomicInteger(0)
            val seenAddresses = mutableSetOf<String>()
            var minRssi: Int? = null
            var maxRssi: Int? = null
            val handler = android.os.Handler(context.mainLooper)
            var timeoutCallback: Runnable? = null
            lateinit var callback: ScanCallback

            fun finish(
                result: CgmSensor?,
                error: Throwable? = null,
                foundRssi: Int? = null,
            ) {
                if (!finished.compareAndSet(false, true)) return
                timeoutCallback?.let(handler::removeCallbacks)
                timeoutCallback = null
                runCatching { scanner.stopScan(callback) }
                clearActiveScan(scanner, callback)
                val endedAt = System.currentTimeMillis()
                pendingTelemetry.set(
                    CgmScanTelemetry(
                        scanStartedAt,
                        endedAt,
                        endedAt - scanStartedAt,
                        totalResults.get(),
                        connectableResults.get(),
                        namedCgmResults.get(),
                        exactAddressResults.get(),
                        manufacturerDataResults.get(),
                        duplicateResults.get(),
                        rejectedNotConnectable.get(),
                        rejectedByIdentity.get(),
                        minRssi,
                        maxRssi,
                        adapter.state,
                        ScanSettings.SCAN_MODE_LOW_LATENCY,
                        ScanSettings.CALLBACK_TYPE_ALL_MATCHES,
                        foundRssi,
                    ),
                )
                if (!continuation.isActive) return
                if (error != null) continuation.resumeWithException(error) else continuation.resume(result)
            }
            callback =
                object : ScanCallback() {
                    override fun onScanResult(
                        callbackType: Int,
                        result: ScanResult,
                    ) {
                        if (earliestAdvertisementNanos != null && result.timestampNanos < earliestAdvertisementNanos) return
                        totalResults.incrementAndGet()
                        synchronized(seenAddresses) {
                            if (!seenAddresses.add(result.device.address)) duplicateResults.incrementAndGet()
                        }
                        minRssi = minRssi?.let { minOf(it, result.rssi) } ?: result.rssi
                        maxRssi = maxRssi?.let { maxOf(it, result.rssi) } ?: result.rssi
                        val advertisedName = result.scanRecord?.deviceName
                        if ((result.scanRecord?.manufacturerSpecificData?.size ?: 0) > 0) {
                            manufacturerDataResults.incrementAndGet()
                        }
                        if (isCgmAdvertisedName(advertisedName)) namedCgmResults.incrementAndGet()
                        if (knownCgmAddressMatches(sensor?.deviceAddress, result.device.address) == true) {
                            exactAddressResults.incrementAndGet()
                        }
                        if (!isConnectableCgmAdvertisement(result.isConnectable)) {
                            rejectedNotConnectable.incrementAndGet()
                            return
                        }
                        connectableResults.incrementAndGet()
                        val effectiveAddress = sensor?.deviceAddress ?: candidateAddressHint
                        val differentAddress = knownCgmAddressMatches(effectiveAddress, result.device.address) == false
                        val serviceCandidate =
                            serviceFallback &&
                                allowRotation &&
                                differentAddress &&
                                result.scanRecord?.serviceUuids?.any { it.uuid == CgmGattProfile.serviceUuid } == true &&
                                isCgmAdvertisedName(advertisedName) &&
                                result.device.bondState == BluetoothDevice.BOND_BONDED
                        if (differentAddress && !serviceCandidate) {
                            rejectedByIdentity.incrementAndGet()
                            return
                        }
                        if ((!serviceCandidate && !matcher.matches(result.device, advertisedName, sensor)) ||
                            !candidates.accepts(result.device.address, explicitlySelected = effectiveAddress != null) ||
                            retiredSensors.excludesDiscovery(result.device.address, freshSetup)
                        ) {
                            rejectedByIdentity.incrementAndGet()
                            return
                        }
                        val name = advertisedName ?: runCatching { result.device.name }.getOrNull() ?: sensor?.deviceName
                        val sensorId = sensor?.sensorId ?: name ?: "Dexcom-G7"
                        finish(
                            CgmSensor(
                                sensorId = sensorId,
                                sessionId = sensor?.sessionId ?: sensorId,
                                deviceName = name ?: "Dexcom G7",
                                deviceAddress = result.device.address,
                                sensorStartEpochMs = sensor?.sensorStartEpochMs,
                                state = sensor?.state ?: app.sugarlicious.sensor.protocol.CgmSensorState.UNKNOWN,
                            ),
                            foundRssi = result.rssi,
                        )
                    }

                    override fun onScanFailed(errorCode: Int) {
                        if (errorCode == SCAN_FAILED_SCANNING_TOO_FREQUENTLY) {
                            cgmScanBudget.onThrottled(SystemClock.elapsedRealtime())
                        }
                        finish(null, CgmBleException("G7-BLE-105", "Sensorsuche fehlgeschlagen ($errorCode)", true))
                    }
                }
            runCatching {
                replaceActiveScan(scanner, callback)
                scanner.startScan(
                    cgmScanFilters(sensor?.deviceAddress ?: candidateAddressHint, serviceFallback),
                    ScanSettings
                        .Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                        .build(),
                    callback,
                )
            }.onFailure { finish(null, CgmBleException("G7-BLE-106", "Sensorsuche konnte nicht gestartet werden", true, it)) }
            if (!finished.get()) {
                timeoutCallback =
                    Runnable {
                        finish(
                            null,
                            CgmBleException(
                                "G7-BLE-107",
                                "Kein sendender Dexcom-G7-Sensor gefunden · scan=${totalResults.get()} · connectable=${connectableResults.get()} · g7Name=${namedCgmResults.get()} · exactAddress=${exactAddressResults.get()}",
                                true,
                            ),
                        )
                    }
                handler.postDelayed(
                    requireNotNull(timeoutCallback),
                    timeoutMs.coerceIn(1L, CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS),
                )
            }
            continuation.invokeOnCancellation { finish(null) }
        }
    }

    private fun requirePermission(
        permission: String,
        code: String,
    ) {
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            throw CgmBleException(code, "Bluetooth-Berechtigung fehlt", false)
        }
    }

    companion object {
        private const val MAC_SCAN_GRACE_MS = 5_000L
        private const val MIN_MAC_SCAN_MS = 5_000L
        private val activeScanLock = Any()
        private var activeScan: Pair<android.bluetooth.le.BluetoothLeScanner, ScanCallback>? = null

        @SuppressLint("MissingPermission")
        private fun replaceActiveScan(
            scanner: android.bluetooth.le.BluetoothLeScanner,
            callback: ScanCallback,
        ) = synchronized(activeScanLock) {
            activeScan?.let { (oldScanner, oldCallback) -> runCatching { oldScanner.stopScan(oldCallback) } }
            activeScan = scanner to callback
        }

        private fun clearActiveScan(
            scanner: android.bluetooth.le.BluetoothLeScanner,
            callback: ScanCallback,
        ) = synchronized(activeScanLock) {
            if (activeScan?.first === scanner && activeScan?.second === callback) activeScan = null
        }

        @SuppressLint("MissingPermission")
        fun forceCleanup(): Boolean =
            synchronized(activeScanLock) {
                val stale = activeScan ?: return@synchronized false
                runCatching { stale.first.stopScan(stale.second) }
                activeScan = null
                true
            }
    }
}

internal data class CgmCollectionResult(
    val sensor: CgmSensor,
    val reading: SensorProtocolReading,
    val backfill: CgmBackfillTransfer,
    val sharedKey: ByteArray?,
)

internal data class CgmBackfillTransfer(
    val readings: List<SensorProtocolReading> = emptyList(),
    val responseAt: Long? = null,
    val complete: Boolean = false,
    val transportErrorCode: String? = null,
)

internal suspend fun publishCgmLiveBeforeBackfill(
    live: SensorProtocolReading,
    publishLive: suspend (SensorProtocolReading) -> Unit,
    requestHistory: suspend () -> CgmBackfillTransfer,
): Pair<SensorProtocolReading, CgmBackfillTransfer> {
    publishLive(live)
    return live to requestHistory()
}

internal suspend fun receiveCgmBackfillTransfer(
    sensor: CgmSensor,
    live: SensorProtocolReading,
    totalTimeoutMs: Long,
    maxRecords: Int,
    receiveEvent: suspend () -> Pair<UUID, ByteArray>?,
    sendRequest: suspend () -> Unit,
): CgmBackfillTransfer {
    var responseAt: Long? = null
    var complete = false
    var invalidRecords = false
    val historical = mutableListOf<SensorProtocolReading>()
    // History is a stream on 3536 followed by the 0x59 completion response on
    // the control characteristic. Waiting only 2.5 seconds after the first record
    // truncated real Watch transfers to a single value, especially while Wear OS
    // throttled the BLE callback stream. Consume until the protocol completion
    // marker (with bounded total/idle guards), and tolerate an Android callback
    // containing more than one complete 9-byte record.
    try {
        sendRequest()
        withTimeoutOrNull(totalTimeoutMs) {
            backfill@ while (historical.size < maxRecords) {
                val event =
                    receiveEvent()
                        ?: break@backfill
                when (event.first) {
                    CgmGattProfile.backfillUuid -> {
                        if (responseAt == null) responseAt = System.currentTimeMillis()
                        if (event.second.isEmpty() || event.second.size % CgmCollectorBackfillProtocol.RECORD_BYTES != 0) {
                            invalidRecords = true
                        }
                        event.second
                            .asList()
                            .chunked(CgmCollectorBackfillProtocol.RECORD_BYTES)
                            .filter { it.size == CgmCollectorBackfillProtocol.RECORD_BYTES }
                            .forEach { record ->
                                val decoded =
                                    runCatching {
                                        CgmCollectorBackfillProtocol.parseRecord(
                                            record.toByteArray(),
                                            sensor,
                                            live,
                                            System.currentTimeMillis(),
                                        )
                                    }.getOrNull()
                                if (decoded != null) historical.add(decoded) else invalidRecords = true
                            }
                    }

                    CgmGattProfile.controlUuid ->
                        if (event.second.firstOrNull() == CgmCollectorBackfillProtocol.REQUEST_OPCODE) {
                            if (responseAt == null) responseAt = System.currentTimeMillis()
                            complete = true
                            break@backfill
                        }
                }
            }
        }
    } catch (error: CgmBleException) {
        if (!error.recoverable) throw error
        // The live sample has already been published. A failed history transfer leaves its gaps open.
        return CgmBackfillTransfer(historical, responseAt, transportErrorCode = error.errorCode)
    }
    return CgmBackfillTransfer(historical, responseAt, complete && !invalidRecords)
}

internal class CgmBleException(
    val errorCode: String,
    override val message: String,
    val recoverable: Boolean,
    cause: Throwable? = null,
    val gattStatus: Int? = null,
) : Exception(message, cause)

internal class CgmHardwareCollector(
    private val context: Context,
    private val scanner: CgmScanner = SensorScanner(context),
    private val packetParser: CgmGlucosePacketParser = CgmGlucosePacketParser(),
) {
    @SuppressLint("MissingPermission")
    suspend fun collect(
        initialSensor: CgmSensor,
        credentials: StoredCgmCredentials,
        onState: (CgmProtocolState) -> Unit,
        onSharedKey: (String, ByteArray) -> Unit = { _, _ -> },
        onSessionKeyReset: () -> Unit = {},
        scanTimeoutMsOverride: Long? = null,
        pairingElapsedMs: Long = 0L,
        reconnectStrategy: CgmReconnectStrategy = CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
        unconfirmedCandidateAddress: String? = null,
        onTelemetry: (CgmBleTelemetry) -> Unit = {},
        attemptId: Long = 0L,
        lastStoredSensorClock: Long? = null,
        onLiveReading: suspend (SensorProtocolReading) -> Unit = {},
        historyAnchor: suspend (CgmSensor, SensorProtocolReading) -> Long? = { _, _ -> null },
        allowFallbackScan: Boolean = true,
        expectedWindowElapsedMs: Long? = null,
        widenRecoveryScan: Boolean = false,
        setupAdvertisementAt: Long? = null,
    ): CgmCollectionResult {
        var sensor = initialSensor
        if (CgmRetiredSensors(context).contains(sensor.deviceAddress)) {
            throw CgmBleException("G7-SETUP-RETIRED", "Dieser Sensor wurde vollständig getrennt und wird nicht erneut verbunden", false)
        }
        val discoveryBudgetMs = scanTimeoutMsOverride ?: cgmScanTimeoutMs(initialSensor)
        (scanner as? SensorScanner)?.prepareDiscovery(
            freshSetup = allowsRetiredCgmCandidateForSetup(initialSensor, credentials.sharedKey != null, credentials.sharedKeyAddress),
            discoveryBudgetMs = discoveryBudgetMs,
            pairingElapsedMs = pairingElapsedMs,
        )
        val discoveryDeadline = android.os.SystemClock.elapsedRealtime() + discoveryBudgetMs
        var sharedKey =
            credentials.sharedKey?.takeIf {
                credentials.sharedKeyAddress == null || credentials.sharedKeyAddress.equals(sensor.deviceAddress, true)
            }

        fun currentBondState(address: String?): Int? =
            address?.let {
                runCatching {
                    val adapter = context.getSystemService(BluetoothManager::class.java).adapter
                    val device = adapter.getRemoteDevice(it)
                    readableCgmBondState({ adapter.state }, { device.bondState })
                }.getOrNull()
            }

        val initialBondState = currentBondState(sensor.deviceAddress)
        val pairingRecoveryRequired = shouldResumeCgmPairing(sharedKey, initialBondState)
        sharedKey = usableCgmSharedKey(sharedKey, initialBondState)
        var bondReconnectAttempts = 0
        var recoveryHintAttempted = false
        var authenticationRecoveryAttempted = false
        var gatt133Retries = 0
        var noCallbackRetries = 0
        var attempts = 0
        var liveReceived = false
        val sameWindowDeadlineElapsedMs = expectedWindowElapsedMs?.plus(CgmSensorWindowWatchdog.WINDOW_TOLERANCE_MS)
        val scheduledReconnect = sameWindowDeadlineElapsedMs != null && !initialSensor.deviceAddress.isNullOrBlank()
        var extraGatt133Attempt = false
        var extraLiveReceived = false
        // A late LIVE packet can shift the wake beyond the original measurement phase.
        // Leave the radio listening if even one direct timeout would bridge that phase.
        val leadMs = expectedWindowElapsedMs?.minus(SystemClock.elapsedRealtime())
        val shortLead = leadMs != null && leadMs in 1L until (CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS + CGM_GATT_RETRY_DELAY_MS)
        // The filtered wake already found the known peer. Waiting for a second
        // advertisement can miss the only opportunity to connect in this window.
        var sensorFoundPending = canUseCgmSetupAdvertisement(sensor.deviceAddress, setupAdvertisementAt, System.currentTimeMillis())
        var discoveryRequired =
            !sensorFoundPending && (pairingRecoveryRequired || shortLead || !shouldUseDirectReconnect(reconnectStrategy, sensor.deviceAddress))
        var fallbackUsed = false
        (scanner as? SensorScanner)?.telemetryListener = onTelemetry

        while (true) {
            if (discoveryRequired) {
                onState(CgmProtocolState.SCANNING)
                val scanTimeout =
                    cgmDiscoveryScanTimeoutMs(sensor, scanTimeoutMsOverride, pairingRecoveryRequired, fallbackUsed, widenRecoveryScan)
                val remainingDiscoveryMs =
                    when {
                        initialSensor.deviceAddress.isNullOrBlank() -> discoveryDeadline - SystemClock.elapsedRealtime()
                        scheduledReconnect && !widenRecoveryScan -> requireNotNull(sameWindowDeadlineElapsedMs) - SystemClock.elapsedRealtime()
                        else -> scanTimeout
                    }
                if (remainingDiscoveryMs <= 0L) {
                    throw CgmBleException("G7-BLE-107", "Kein authentifizierbarer G7 im Suchzeitfenster gefunden", true)
                }
                val searchSensor = sensor
                val availableScanMs =
                    if (scheduledReconnect && fallbackUsed) remainingDiscoveryMs else minOf(scanTimeout, remainingDiscoveryMs)

                val useRecoveryHint =
                    !recoveryHintAttempted &&
                        initialSensor.deviceAddress.isNullOrBlank() &&
                        sensor.deviceAddress.isNullOrBlank() &&
                        !unconfirmedCandidateAddress.isNullOrBlank() &&
                        allowFallbackScan &&
                        availableScanMs >=
                        CGM_FALLBACK_SCAN_TIMEOUT_MS +
                        SCAN_TIMEOUT_GUARD_MS +
                        CGM_RECONNECT_SCAN_TIMEOUT_MS

                recoveryHintAttempted = true

                val remainingScan =
                    if (useRecoveryHint) {
                        CGM_FALLBACK_SCAN_TIMEOUT_MS
                    } else {
                        availableScanMs
                    }

                val addressHint =
                    if (useRecoveryHint) unconfirmedCandidateAddress else null

                val scanExecutionTimeoutMs =
                    if (initialSensor.deviceAddress.isNullOrBlank()) {
                        minOf(
                            remainingScan + SCAN_TIMEOUT_GUARD_MS,
                            remainingDiscoveryMs,
                        )
                    } else {
                        remainingScan + SCAN_TIMEOUT_GUARD_MS
                    }

                val discovered =
                    try {
                        val result =
                            withTimeoutOrNull(scanExecutionTimeoutMs) {
                                if (scheduledReconnect && scanner is SensorScanner && remainingScan >= 5_000L) {
                                    scanner.findInWindow(searchSensor, remainingScan, requireNotNull(expectedWindowElapsedMs), sharedKey != null)
                                } else {
                                    scanner.findKnownSensor(searchSensor, remainingScan, addressHint)
                                }
                            } ?: throw CgmBleException(
                                "G7-BLE-111",
                                "Sensorsuche hat ihr begrenztes Zeitfenster überschritten",
                                true,
                            )
                        result
                    } catch (error: CgmBleException) {
                        (scanner as? SensorScanner)?.flushTelemetry()
                        if (
                            useRecoveryHint &&
                            (
                                error.errorCode == "G7-BLE-107" ||
                                    error.errorCode == "G7-BLE-111"
                            )
                        ) {
                            continue
                        }
                        if (fallbackUsed && error.errorCode == "G7-BLE-107") {
                            throw CgmBleException(
                                "G7-BLE-FALLBACK-107",
                                "Direct Reconnect und kurzer Fallback-Scan ohne Sensor",
                                true,
                                error,
                            )
                        }
                        throw error
                    }
                sensor = discovered
                sensorFoundPending = true
                discoveryRequired = false
            }
            val rotatingAddress = scheduledReconnect && knownCgmAddressMatches(initialSensor.deviceAddress, sensor.deviceAddress.orEmpty()) == false
            if (sharedKey != null &&
                !rotatingAddress &&
                credentials.sharedKeyAddress != null &&
                !credentials.sharedKeyAddress.equals(sensor.deviceAddress, ignoreCase = true)
            ) {
                sharedKey = null
            }

            val bondStateBeforeAttempt = currentBondState(sensor.deviceAddress)
            val connectedFromScan = sensorFoundPending
            sharedKey = usableCgmSharedKey(sharedKey, bondStateBeforeAttempt)
            if (rotatingAddress && sharedKey == null) {
                throw CgmBleException("G7-BLE-ROTATION", "Neue Sensoradresse ohne bestätigte Sitzung", true)
            }
            if (scheduledReconnect && attempts >= CGM_MAX_GATT_ATTEMPTS) {
                throw CgmBleException("G7-GATT-201", "Maximale Verbindungsversuche im Sensorfenster erreicht", true)
            }
            var lastProtocolState = CgmProtocolState.IDLE
            if (extraGatt133Attempt &&
                requireNotNull(sameWindowDeadlineElapsedMs) - SystemClock.elapsedRealtime() < CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS
            ) {
                onTelemetry(CgmGatt133ExtraTelemetry(CgmGatt133ExtraOutcome.BUDGET_EXPIRED))
                throw CgmBleException(CGM_GATT_133_ERROR_CODE, "Zeitfenster für zusätzlichen BLE-Versuch abgelaufen", true)
            }

            // An application key can already have been emitted immediately before Android starts
            // its asynchronous bond. If that bond was interrupted, replaying the key while the
            // platform still reports BOND_NONE enters the stored-session path and fails before a
            // fresh createBond() can be requested. Keep the persisted key intact, but use the
            // normal pairing exchange for this connection so Android can establish the bond.
            val connection =
                CgmGattConnection(
                    context,
                    sensor,
                    { event ->
                        // A successful scan must hand off to actual connectGatt first. Its
                        // callback only captured telemetry; serialize it here off the UI/BLE
                        // callback thread, after radio registration (or physical cleanup).
                        if (event is CgmDirectConnectStarted || event is CgmGattCleanupTelemetry) {
                            (scanner as? SensorScanner)?.flushTelemetry(event)
                            if (sensorFoundPending) {
                                sensorFoundPending = false
                                onState(CgmProtocolState.SENSOR_FOUND)
                            }
                        }
                        onTelemetry(event)
                    },
                    CgmGattGenerationRegistry.acquire(attemptId),
                )
            attempts++
            val usedSessionKey = sharedKey?.size == 16
            connection.traceAuthentication("start cached=$usedSessionKey bond=$bondStateBeforeAttempt")
            try {
                val outcome =
                    withTimeout(SESSION_TIMEOUT_MS) {
                        connection.collect(
                            CgmAuthenticationSession(credentials.pairingCode, credentials.gKey, sharedKey),
                            packetParser,
                            onState = { protocolState ->
                                lastProtocolState = protocolState
                                onState(protocolState)
                            },
                            onSharedKey = {
                                if (rotatingAddress && !it.contentEquals(sharedKey)) {
                                    throw CgmBleException("G7-AUTH-MISMATCH", "Sensoradresse gehört zu einer anderen Sitzung", false)
                                }
                                sharedKey = it
                                // The sensor confirmed authentication. Reuse this key even if the
                                // measurement window closes before the glucose reply arrives.
                                if (!rotatingAddress) sensor.deviceAddress?.let { address -> onSharedKey(address, it) }
                            },
                            lastStoredSensorClock = lastStoredSensorClock,
                            onLiveReading = { live ->
                                if (rotatingAddress) {
                                    val fresh = isFreshCgmCycleReading(live.toCgm(), System.currentTimeMillis())
                                    if (!canAdoptCgmAddress(initialSensor.sensorStartEpochMs, live.sensorStartEpochMs, fresh)) {
                                        throw CgmBleException("G7-AUTH-MISMATCH", "Neue Adresse ohne bestätigte G7-Sitzung", false)
                                    }
                                    onSharedKey(requireNotNull(sensor.deviceAddress), requireNotNull(sharedKey))
                                }
                                liveReceived = true
                                onLiveReading(live)
                                if (extraGatt133Attempt && isFreshCgmCycleReading(live.toCgm(), System.currentTimeMillis())) {
                                    extraLiveReceived = true
                                    onTelemetry(CgmGatt133ExtraTelemetry(CgmGatt133ExtraOutcome.LIVE_RECEIVED))
                                }
                            },
                            historyAnchor = { live -> historyAnchor(sensor, live) },
                        )
                    }
                if (extraGatt133Attempt && !extraLiveReceived) {
                    onTelemetry(CgmGatt133ExtraTelemetry(CgmGatt133ExtraOutcome.FAILED))
                }
                return CgmCollectionResult(sensor, outcome.first, outcome.second, sharedKey)
            } catch (rebond: CgmBondReconnectRequired) {
                connection.close()
                if (extraGatt133Attempt) {
                    onTelemetry(CgmGatt133ExtraTelemetry(CgmGatt133ExtraOutcome.FAILED))
                    throw CgmBleException("G7-AUTH-207", "Erneute Verbindung nach Kopplung erforderlich", true, rebond)
                }
                sharedKey = rebond.sharedKey
                bondReconnectAttempts += 1
                if (bondReconnectAttempts >= MAX_BOND_RECONNECT_ATTEMPTS) {
                    throw CgmBleException("G7-AUTH-207", "Sensor wurde verbunden, die erneute Verbindung schlug aber fehl", true, rebond)
                }
                discoveryRequired = false
                onState(CgmProtocolState.RECOVERING)
                delay(BOND_RECONNECT_DELAY_MS)
            } catch (error: CgmBleException) {
                // close-before-retry is deliberate: no delay or new connect may overlap the
                // terminal lifecycle of the generation that just failed.
                connection.close()
                android.util.Log.w(
                    "G7Pairing",
                    "BLE attempt failed code=${error.errorCode} state=$lastProtocolState recoverable=${error.recoverable}",
                )
                error.gattStatus?.let { onTelemetry(CgmGattStatusTelemetry(it)) }
                if (extraGatt133Attempt) {
                    if (!extraLiveReceived) onTelemetry(CgmGatt133ExtraTelemetry(CgmGatt133ExtraOutcome.FAILED))
                    throw error
                }
                if (liveReceived) throw error
                if (rotatingAddress) throw unconfirmedCgmAddressFailure(error)
                val observedBondState = currentBondState(sensor.deviceAddress)
                val restartBondedSession =
                    shouldRestartCgmAuthentication(
                        recordedAddress = initialSensor.deviceAddress,
                        candidateAddress = sensor.deviceAddress,
                        bondState = observedBondState,
                        usedSessionKey = usedSessionKey,
                        errorCode = error.errorCode,
                        recoveryAlreadyAttempted = authenticationRecoveryAttempted,
                    )
                val retryAbsentBond =
                    shouldRetryAbsentCgmBond(
                        initialAddress = initialSensor.deviceAddress,
                        candidateAddress = sensor.deviceAddress,
                        bondState = observedBondState,
                        errorCode = error.errorCode,
                        recoveryAlreadyAttempted = authenticationRecoveryAttempted,
                    )
                if (restartBondedSession || retryAbsentBond) {
                    authenticationRecoveryAttempted = true
                    // A fresh setup (including reinstall) has no recorded address. Retry only
                    // the peer that just rejected authentication; do not persist its identity
                    // or remove any platform bond as part of this recovery.
                    val hadSessionKey = sharedKey != null || !initialSensor.deviceAddress.isNullOrBlank()
                    sharedKey = null
                    if (hadSessionKey) onSessionKeyReset()
                    discoveryRequired = retryAbsentBond && !initialSensor.deviceAddress.isNullOrBlank()
                    if (retryAbsentBond) {
                        fallbackUsed = false
                        bondReconnectAttempts = 0
                        gatt133Retries = 0
                        noCallbackRetries = 0
                    } else {
                        android.util.Log.i("G7Pairing", "Restarting authentication without the saved session key")
                    }
                    onState(CgmProtocolState.RECOVERING)
                    delay(BOND_RECONNECT_DELAY_MS)
                    continue
                }
                if (error.errorCode == CGM_AUTH_REJECTED) {
                    throw CgmBleException(
                        error.errorCode,
                        cgmAuthenticationRejectionMessage(observedBondState),
                        observedBondState == BluetoothDevice.BOND_NONE,
                        error,
                    )
                }
                if (error.errorCode == "G7-AUTH-MISMATCH" && initialSensor.deviceAddress.isNullOrBlank() && scanner is SensorScanner) {
                    sensor.deviceAddress?.let(scanner::rejectCandidate)
                    // This event was previously dropped: exports showed successful GATT and
                    // auth challenges, then a new scan with no explanation for rejection.
                    onTelemetry(CgmDiscoveryCandidateRejected(System.currentTimeMillis(), error.errorCode))
                    sensor = initialSensor
                    sharedKey = null
                    discoveryRequired = true
                    onState(CgmProtocolState.RECOVERING)
                } else if (scanner is SensorScanner &&
                    shouldDeferUnverifiedCgmCandidate(initialSensor, sharedKey != null, error.errorCode, error.recoverable)
                ) {
                    sensor.deviceAddress?.let(scanner::deferCandidate)
                    onTelemetry(CgmDiscoveryCandidateDeferred(System.currentTimeMillis(), error.errorCode))
                    sensor = initialSensor
                    discoveryRequired = true
                    gatt133Retries = 0
                    noCallbackRetries = 0
                    onState(CgmProtocolState.RECOVERING)
                    delay(GATT_133_STACK_SETTLE_DELAY_MS)
                } else if (scheduledReconnect && isCgmTransientGattFailure(error)) {
                    val deadline = requireNotNull(sameWindowDeadlineElapsedMs)
                    val now = SystemClock.elapsedRealtime()
                    if (!canRetryCgmGatt(error, attempts, deadline, now)) throw error
                    onState(CgmProtocolState.RECOVERING)
                    if (connectedFromScan) {
                        // Only a new advertisement can establish that a failed scanned peer is still sending.
                        val outcome =
                            probeCgmGattSameWindow(
                                deadline,
                                SystemClock::elapsedRealtime,
                                earliestScanElapsedMs = requireNotNull(expectedWindowElapsedMs) - CGM_DIRECT_PRECONNECT_LEAD_MS,
                            ) { timeoutMs ->
                                onState(CgmProtocolState.SCANNING)
                                (scanner as? SensorScanner)?.findFreshKnownSensor(sensor, timeoutMs) != null
                            }
                        if (error.gattStatus == 133 && attempts == CGM_MAX_GATT_ATTEMPTS - 1) {
                            onTelemetry(CgmGatt133ExtraTelemetry(outcome))
                            extraGatt133Attempt = outcome == CgmGatt133ExtraOutcome.STARTED
                        }
                        if (outcome != CgmGatt133ExtraOutcome.STARTED) {
                            (scanner as? SensorScanner)?.flushTelemetry()
                            throw error
                        }
                        sensorFoundPending = true
                    } else {
                        delay(CGM_GATT_RETRY_DELAY_MS)
                        if (error.errorCode == CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE ||
                            (error.gattStatus == 133 && gatt133Retries > 0)
                        ) {
                            // A scheduled retry stays inside the same window and shares the global scan budget.
                            fallbackUsed = true
                            discoveryRequired = true
                        } else if (error.gattStatus == 133) {
                            gatt133Retries++
                        }
                    }
                } else if (shouldRetryNoCallbackDirectly(error.errorCode, noCallbackRetries, fallbackUsed)) {
                    noCallbackRetries++
                    discoveryRequired = false
                    onState(CgmProtocolState.RECOVERING)
                    delay(CGM_GATT_RETRY_DELAY_MS)
                } else if (error.errorCode == CGM_GATT_133_ERROR_CODE && gatt133Retries < maxGatt133RetriesForCycle(fallbackUsed)) {
                    gatt133Retries++
                    discoveryRequired = false
                    onState(CgmProtocolState.RECOVERING)
                    delay(CGM_GATT_RETRY_DELAY_MS)
                } else if (allowFallbackScan &&
                    shouldUseFallbackDiscovery(reconnectStrategy, sensor.deviceAddress, fallbackUsed, error.recoverable)
                ) {
                    fallbackUsed = true
                    discoveryRequired = true
                    onState(CgmProtocolState.RECOVERING)
                } else {
                    throw error
                }
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                throw CgmBleException("G7-BLE-111", "G7-Sitzungszeitfenster abgelaufen", true, timeout)
            } finally {
                connection.close()
            }
        }
    }

    private companion object {
        const val SESSION_TIMEOUT_MS = 75_000L
        const val SCAN_TIMEOUT_GUARD_MS = 2_000L
        const val MAX_BOND_RECONNECT_ATTEMPTS = 2
        const val BOND_RECONNECT_DELAY_MS = 1_500L
        const val GATT_133_STACK_SETTLE_DELAY_MS = 1_500L
    }
}

private const val GATT_133_EXTRA_SCAN_MS = 6_000L

internal suspend fun probeCgmGattSameWindow(
    deadlineElapsedMs: Long,
    elapsedRealtimeMs: () -> Long,
    earliestScanElapsedMs: Long? = null,
    awaitFreshAdvertisement: suspend (Long) -> Boolean,
): CgmGatt133ExtraOutcome {
    val connectBudget = CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS
    val now = elapsedRealtimeMs()
    val scanAt = maxOf(now + CGM_GATT_RETRY_DELAY_MS, earliestScanElapsedMs ?: now)
    if (deadlineElapsedMs - scanAt <= connectBudget) {
        return CgmGatt133ExtraOutcome.BUDGET_EXPIRED
    }
    delay(scanAt - now)
    val scanLimitMs = if (earliestScanElapsedMs == null) GATT_133_EXTRA_SCAN_MS else CGM_RECONNECT_SCAN_TIMEOUT_MS
    val scanBudget = minOf(scanLimitMs, deadlineElapsedMs - elapsedRealtimeMs() - connectBudget)
    if (scanBudget <= 0L) return CgmGatt133ExtraOutcome.BUDGET_EXPIRED
    val hasFreshAdvertisement =
        try {
            withTimeoutOrNull(scanBudget) { awaitFreshAdvertisement(scanBudget) } == true
        } catch (_: CgmBleException) {
            false
        }
    if (deadlineElapsedMs - elapsedRealtimeMs() < connectBudget) return CgmGatt133ExtraOutcome.BUDGET_EXPIRED
    return if (hasFreshAdvertisement) CgmGatt133ExtraOutcome.STARTED else CgmGatt133ExtraOutcome.NO_FRESH_ADVERTISEMENT
}

private class CgmBondReconnectRequired(
    val sharedKey: ByteArray,
) : Exception()

internal enum class CgmBondWaitDecision { KEEP_WAITING, BONDED, FAILED }

internal fun cgmBondWaitDecision(
    bondState: Int,
    observedBonding: Boolean,
): CgmBondWaitDecision =
    when (bondState) {
        BluetoothDevice.BOND_BONDED -> CgmBondWaitDecision.BONDED
        BluetoothDevice.BOND_BONDING -> CgmBondWaitDecision.KEEP_WAITING
        BluetoothDevice.BOND_NONE -> if (observedBonding) CgmBondWaitDecision.FAILED else CgmBondWaitDecision.KEEP_WAITING
        else -> CgmBondWaitDecision.KEEP_WAITING
    }

private data class CgmConnectionCallback(
    val status: Int,
    val state: Int,
    val epochMs: Long,
    val elapsedMs: Long,
)

internal class CgmGattConnection(
    private val context: Context,
    private val sensor: CgmSensor,
    private val onTelemetry: (CgmBleTelemetry) -> Unit,
    private val ownership: CgmGattOwnership,
) {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val connectionEvents = Channel<CgmConnectionCallback>(CONTROL_EVENT_BUFFER_CAPACITY)
    private val serviceEvents = Channel<Int>(CONTROL_EVENT_BUFFER_CAPACITY)
    private val descriptorEvents = Channel<Pair<UUID, Int>>(CONTROL_EVENT_BUFFER_CAPACITY)
    private val writeEvents = Channel<Pair<UUID, Int>>(CONTROL_EVENT_BUFFER_CAPACITY)
    private val notifications = Channel<Pair<UUID, ByteArray>>(NOTIFICATION_BUFFER_CAPACITY)
    private val disconnectSignal = CgmGattDisconnectSignal()
    private val everConnected = AtomicBoolean(false)

    @Volatile private var connected = false
    private var gatt: BluetoothGatt? = null
    private var connectStartedAtEpochMs: Long? = null
    private var connectStartedElapsedMs: Long? = null
    private val directResultRecorded = AtomicBoolean(false)
    private val closeStarted = AtomicBoolean(false)

    private val debugTracing = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
    private var linkObserver: BroadcastReceiver? = null

    fun traceAuthentication(event: String) {
        if (debugTracing) {
            android.util.Log.d("G7Pairing", "attempt=${ownership.attemptId} generation=${ownership.generation} $event")
        }
    }

    /** Observe only this connection. An absent broadcast is not evidence of an unencrypted link. */
    private fun observeLinkSecurity() {
        if (!debugTracing || Build.VERSION.SDK_INT < 36) return
        val observer =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (closeStarted.get() || !CgmGattGenerationRegistry.isActive(ownership)) return
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                    if (!device.address.equals(sensor.deviceAddress, ignoreCase = true)) return
                    when (intent.action) {
                        BluetoothDevice.ACTION_KEY_MISSING -> traceAuthentication("link key missing")
                        BluetoothDevice.ACTION_PAIRING_REQUEST, BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                            if (Build.VERSION.SDK_INT >= 37) {
                                val pairingContext = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_CONTEXT, -1)
                                val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
                                traceAuthentication("link action=${intent.action} pairingContext=$pairingContext bondState=$bondState")
                            }
                        }
                        BluetoothDevice.ACTION_ENCRYPTION_CHANGE -> {
                            val transport = intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, -1)
                            val status = intent.getIntExtra(BluetoothDevice.EXTRA_ENCRYPTION_STATUS, -1)
                            val enabled = intent.getBooleanExtra(BluetoothDevice.EXTRA_ENCRYPTION_ENABLED, false)
                            traceAuthentication("link encryption transport=$transport status=$status enabled=$enabled")
                        }
                    }
                }
            }
        val filter =
            IntentFilter(BluetoothDevice.ACTION_ENCRYPTION_CHANGE).apply {
                addAction(BluetoothDevice.ACTION_KEY_MISSING)
                if (Build.VERSION.SDK_INT >= 37) {
                    addAction(BluetoothDevice.ACTION_PAIRING_REQUEST)
                    addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                }
            }
        try {
            context.registerReceiver(observer, filter, Context.RECEIVER_EXPORTED)
            linkObserver = observer
        } catch (error: SecurityException) {
            traceAuthentication("link diagnostics unavailable: ${error.javaClass.simpleName}")
        }
    }

    private val callback =
        object : BluetoothGattCallback() {
            override fun onConnectionStateChange(
                gatt: BluetoothGatt,
                status: Int,
                newState: Int,
            ) {
                if (!acceptCallback(gatt, "CONNECTION_STATE") || disconnectSignal.isDisconnected) return
                connected = status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED
                if (connected) everConnected.set(true)
                if (everConnected.get() && (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS)) {
                    disconnectSignal.disconnect(status, newState)
                }
                // Never serialize diagnostics on Android's BLE callback thread. Preserve the
                // actual arrival time and let the collector consume/persist it off that thread.
                connectionEvents.trySend(CgmConnectionCallback(status, newState, System.currentTimeMillis(), SystemClock.elapsedRealtime()))
            }

            override fun onServicesDiscovered(
                gatt: BluetoothGatt,
                status: Int,
            ) {
                if (!acceptCallback(gatt, "SERVICES_DISCOVERED")) return
                serviceEvents.trySend(status)
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int,
            ) {
                if (!acceptCallback(gatt, "DESCRIPTOR_WRITE")) return
                descriptorEvents.trySend(descriptor.characteristic.uuid to status)
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) {
                if (!acceptCallback(gatt, "CHARACTERISTIC_WRITE")) return
                writeEvents.trySend(characteristic.uuid to status)
            }

            @Deprecated("Deprecated in Android 13")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
            ) {
                if (!acceptCallback(gatt, "CHARACTERISTIC_CHANGED_LEGACY")) return
                notifications.trySend(characteristic.uuid to characteristic.copyLegacyCgmNotificationValue())
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                if (!acceptCallback(gatt, "CHARACTERISTIC_CHANGED")) return
                notifications.trySend(characteristic.uuid to copyCgmNotificationValue(value))
            }
        }

    @SuppressLint("MissingPermission")
    suspend fun collect(
        authentication: CgmAuthenticationSession,
        parser: CgmGlucosePacketParser,
        onState: (CgmProtocolState) -> Unit,
        onSharedKey: (ByteArray) -> Unit,
        lastStoredSensorClock: Long?,
        onLiveReading: suspend (SensorProtocolReading) -> Unit,
        historyAnchor: suspend (SensorProtocolReading) -> Long? = { null },
    ): Pair<SensorProtocolReading, CgmBackfillTransfer> {
        requirePermission(Manifest.permission.BLUETOOTH_CONNECT, "G7-BLE-108")
        val address =
            sensor.deviceAddress
                ?: throw CgmBleException("G7-BLE-109", "Sensoradresse fehlt", true)
        val adapter = manager.adapter ?: throw CgmBleException("G7-BLE-102", "Bluetooth ist nicht verfügbar", false)
        val device =
            runCatching { adapter.getRemoteDevice(address) }
                .getOrElse {
                    recordDirectResult(DirectConnectResult.DEVICE_UNAVAILABLE)
                    throw CgmBleException("G7-BLE-110", "Sensoradresse ist ungültig", false, it)
                }

        observeLinkSecurity()
        connectStartedAtEpochMs = System.currentTimeMillis()
        connectStartedElapsedMs = SystemClock.elapsedRealtime()
        gatt =
            try {
                connectCgmGatt(device, context, callback)
            } catch (security: SecurityException) {
                recordDirectResult(DirectConnectResult.SECURITY_ERROR)
                throw security
            }
        // Radio registration must precede preference/JSON work. Otherwise "connect started"
        // measured diagnostic overhead rather than the real Android connectGatt invocation.
        onTelemetry(
            CgmDirectConnectStarted(
                requireNotNull(connectStartedAtEpochMs),
                requireNotNull(connectStartedElapsedMs),
                ownership.attemptId,
                ownership.generation,
            ),
        )
        onState(CgmProtocolState.CONNECTING)
        val event =
            try {
                withTimeout(CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS) { connectionEvents.receive() }
            } catch (timeout: TimeoutCancellationException) {
                recordDirectResult(DirectConnectResult.NO_CALLBACK)
                throw CgmBleException(CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE, "Direkter G7-Connect ohne Callback", true, timeout)
            }
        val connectStatus = event.status
        val connectState = event.state
        recordDirectResult(classifyDirectConnectCallback(connectStatus, connectState), connectStatus, connectState, event.epochMs, event.elapsedMs)
        if (connectStatus != BluetoothGatt.GATT_SUCCESS || connectState != BluetoothProfile.STATE_CONNECTED) {
            if (connectStatus == GATT_ERROR_133) {
                throw CgmBleException(CGM_GATT_133_ERROR_CODE, "Temporärer BLE-Verbindungsfehler (133)", true, gattStatus = connectStatus)
            }
            throw CgmBleException("G7-GATT-201", "Verbindung zum Sensor fehlgeschlagen ($connectStatus)", true, gattStatus = connectStatus)
        }

        onState(CgmProtocolState.DISCOVERING_SERVICES)
        val current = requireNotNull(gatt)
        disconnectSignal.throwIfDisconnected()
        if (!current.discoverServices()) throw CgmBleException("G7-GATT-202", "Dienstsuche konnte nicht gestartet werden", true)
        val discoveryStatus =
            try {
                withTimeout(OPERATION_TIMEOUT_MS) { disconnectSignal.receive(serviceEvents) }
            } catch (timeout: TimeoutCancellationException) {
                throw CgmBleException(CGM_DISCOVERY_CALLBACK_TIMEOUT_ERROR_CODE, "G7-Dienstsuche ohne Callback", true, timeout)
            }
        if (discoveryStatus != BluetoothGatt.GATT_SUCCESS) {
            throw CgmBleException("G7-GATT-203", "G7-Dienste konnten nicht gelesen werden ($discoveryStatus)", true, gattStatus = discoveryStatus)
        }
        val service =
            current.getService(CgmGattProfile.serviceUuid)
                ?: throw CgmBleException("G7-GATT-204", "Dexcom-G7-Dienst fehlt", true)
        val authenticationCharacteristic = service.requireCharacteristic(CgmGattProfile.authenticationUuid, "G7-GATT-205")
        val extraCharacteristic = service.requireCharacteristic(CgmGattProfile.extraDataUuid, "G7-GATT-206")
        val controlCharacteristic = service.requireCharacteristic(CgmGattProfile.controlUuid, "G7-GATT-207")
        val backfillCharacteristic = service.getCharacteristic(CgmGattProfile.backfillUuid)

        onState(CgmProtocolState.ENABLING_NOTIFICATIONS)
        enable(current, extraCharacteristic, indication = false)
        enable(current, authenticationCharacteristic, indication = true)

        onState(CgmProtocolState.AUTHENTICATION_START)
        authentication.connected()
        sendNext(current, authenticationCharacteristic, extraCharacteristic, authentication, onState)

        while (true) {
            val (uuid, payload) =
                withTimeoutOrNull(OPERATION_TIMEOUT_MS) { disconnectSignal.receive(notifications) }
                    ?: throw CgmBleException(CGM_RESPONSE_TIMEOUT_ERROR_CODE, "G7-Antwort ausgeblieben", true)
            when (uuid) {
                CgmGattProfile.extraDataUuid -> {
                    if (runAuthentication("G7-AUTH-202") { authentication.onExtraData(payload) }) {
                        sendNext(current, authenticationCharacteristic, extraCharacteristic, authentication, onState)
                    }
                }

                CgmGattProfile.authenticationUuid -> {
                    val opcode = payload.firstOrNull()?.toInt()?.and(0xff)
                    traceAuthentication("auth opcode=$opcode size=${payload.size}")
                    if (opcode == 5 && payload.size == 3) {
                        traceAuthentication("auth status authenticated=${payload[1].toInt() == 1} bondStatus=${payload[2].toInt() and 0xff}")
                    }
                    if (authentication.shouldBond(payload)) {
                        val key =
                            authentication.sharedKey()
                                ?: throw CgmBleException("G7-AUTH-203", "Sitzungsschlüssel konnte nicht erzeugt werden", true)
                        onSharedKey(key)
                        onState(CgmProtocolState.BONDING)
                        ensureBonded(device)
                        if (!connected) throw CgmBondReconnectRequired(key)
                        enable(current, controlCharacteristic, indication = true)
                        onState(CgmProtocolState.REQUESTING_GLUCOSE)
                        write(current, controlCharacteristic, GLUCOSE_REQUEST, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                    }
                    if (runAuthentication("G7-AUTH-204") { authentication.onAuthenticationData(payload) }) {
                        val next = authentication.next()
                        traceAuthentication("auth nextPackets=${next?.size}")
                        if (next != null && next.size == 1 && next[0]?.contentEquals(GLUCOSE_REQUEST) == true) {
                            authentication.sharedKey()?.let(onSharedKey)
                            enable(current, controlCharacteristic, indication = true)
                            onState(CgmProtocolState.AUTHENTICATED)
                            onState(CgmProtocolState.REQUESTING_GLUCOSE)
                            write(current, controlCharacteristic, GLUCOSE_REQUEST, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                        } else {
                            sendNext(current, authenticationCharacteristic, extraCharacteristic, next, onState)
                        }
                    }
                }

                CgmGattProfile.controlUuid -> {
                    traceAuthentication("control response opcode=${payload.firstOrNull()?.toInt()?.and(0xff)} size=${payload.size}")
                    if (G7CalibrationProtocol.isShortG7Response(payload)) {
                        logCalibration("short_reply_outside_request")
                    }
                    onState(CgmProtocolState.RECEIVING_GLUCOSE)
                    if (payload.firstOrNull() != GLUCOSE_REQUEST.first()) continue
                    val live =
                        runCatching { parser.parse(payload, sensor, System.currentTimeMillis()) }
                            .getOrElse { throw CgmBleException("G7-DATA-301", "Ungültiges Glukosepaket empfangen", true, it) }
                    // Publish the validated live packet before optional history transfer. Pairing
                    // success and the current dashboard must never wait for backfill completion.
                    val knownClock = historyAnchor(live) ?: lastStoredSensorClock
                    return publishCgmLiveBeforeBackfill(live, onLiveReading) {
                        sendPendingCalibration(current, controlCharacteristic, live)
                        val start = CgmCollectorBackfillProtocol.requestedStart(knownClock, live.sensorClockSeconds ?: 0L)
                        if (start == null || backfillCharacteristic == null) return@publishCgmLiveBeforeBackfill CgmBackfillTransfer()

                        onState(CgmProtocolState.BACKFILL)
                        // G7 history ends strictly before LIVE. The preceding cadence can drift.
                        val end =
                            CgmCollectorBackfillProtocol.requestedEnd(requireNotNull(live.sensorClockSeconds))
                                ?: return@publishCgmLiveBeforeBackfill CgmBackfillTransfer()
                        if (start > end) return@publishCgmLiveBeforeBackfill CgmBackfillTransfer()
                        val request = CgmCollectorBackfillProtocol.request(start, end)
                        onTelemetry(
                            CgmBackfillRequestTelemetry(
                                timestampEpochMs = System.currentTimeMillis(),
                                attemptId = ownership.attemptId,
                                gattGeneration = ownership.generation,
                                startSensorClock = start,
                                endSensorClock = end,
                            ),
                        )
                        receiveCgmBackfillTransfer(
                            sensor,
                            live,
                            BACKFILL_TOTAL_TIMEOUT_MS,
                            MAX_BACKFILL_RECORDS,
                            receiveEvent = { withTimeoutOrNull(BACKFILL_IDLE_TIMEOUT_MS) { disconnectSignal.receive(notifications) } },
                            sendRequest = {
                                // Keep the optional subscription out of the first live request.
                                // A descriptor failure here belongs to history, after live publication.
                                enable(current, backfillCharacteristic, indication = false)
                                write(current, controlCharacteristic, request, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                            },
                        )
                    }
                }
            }
        }
    }

    private suspend fun sendPendingCalibration(
        current: BluetoothGatt,
        control: BluetoothGattCharacteristic,
        live: SensorProtocolReading,
    ) {
        val collector = G7CalibrationCollector.instance
        if (!collector.hasPending() || live.displayOnly || live.sensorState != CgmSensorState.ACTIVE) return
        val store = CgmSensorStateStore(context)
        val target = store.calibrationTarget() ?: return
        if (target.sensorId != live.sensorId || target.sessionId != live.sessionId) return
        val clock = live.sensorClockSeconds ?: return
        val request = collector.claim(target) ?: return
        val now = System.currentTimeMillis()
        val calibrationState = G7CalibrationStateStore(context)
        var result = G7CalibrationCollector.Result.NOT_SENT
        try {
            if (!request.measurement.isRecent(now) || store.calibrationTarget() != target || calibrationState.lockRemaining(target, now) > 0) return
            val seconds = G7CalibrationProtocol.sensorSeconds(request.measurement.measuredAt, live.receivedAtEpochMs, clock) ?: return
            val packet = G7CalibrationProtocol.encode(request.measurement.mgDl, seconds)
            result = G7CalibrationCollector.Result.UNKNOWN
            write(current, control, packet, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            result = G7CalibrationCollector.Result.SENT_UNCONFIRMED
            logCalibration("write_confirmed")
            calibrationState.recordSent(live, clock)
            CgmCollectorTileService.requestUpdate(context)
            val reply = withTimeoutOrNull(CALIBRATION_REPLY_TIMEOUT_MS) { receiveCalibrationReply() }
            if (reply == null) logCalibration("reply_window_elapsed_without_decoded_result")
            if (store.calibrationTarget() != target) return
            result =
                when (reply?.resultCode) {
                    0x00 -> G7CalibrationCollector.Result.ACCEPTED
                    0x06 -> G7CalibrationCollector.Result.SECOND_MEASUREMENT
                    0x08, 0x0b, 0x0e -> G7CalibrationCollector.Result.REJECTED
                    0x0d -> G7CalibrationCollector.Result.DUPLICATE
                    else -> G7CalibrationCollector.Result.SENT_UNCONFIRMED
                }
            if (result == G7CalibrationCollector.Result.REJECTED) {
                val deniedAt = System.currentTimeMillis()
                calibrationState.reject(target, deniedAt)
                CgmErrorNotifier.show(
                    context,
                    CgmCollectorError(G7_CALIBRATION_REJECTED_CODE, true, deniedAt, context.getString(R.string.fingerstick_calibration_failure)),
                )
            }
        } catch (error: CgmBleException) {
            // A missing GATT callback does not establish whether the sensor received the request.
            logCalibration("transport_error ${error.errorCode}")
        } finally {
            collector.finish(request, result)
            logCalibration("outcome=$result")
        }
    }

    private suspend fun receiveCalibrationReply(): G7CalibrationProtocol.Reply {
        while (true) {
            val (uuid, packet) = disconnectSignal.receive(notifications)
            if (uuid != CgmGattProfile.controlUuid) continue
            G7CalibrationProtocol.decode(packet)?.let {
                logCalibration("decoded_reply result_code=0x${it.resultCode.toString(16)}")
                return it
            }
            when {
                G7CalibrationProtocol.isShortG7Response(packet) -> logCalibration("short_reply bytes=${packet.toHexString()}")
                G7CalibrationProtocol.hasLegacyReplyOpcode(packet) -> logCalibration("invalid_legacy_reply length=${packet.size}")
            }
        }
    }

    private fun logCalibration(event: String) {
        android.util.Log.i("SugarWearG7Calibration", "generation=${ownership.generation} $event")
    }

    @SuppressLint("MissingPermission")
    private suspend fun ensureBonded(device: BluetoothDevice) {
        val initialBondState = device.bondState
        if (initialBondState == BluetoothDevice.BOND_BONDED) return
        // An existing asynchronous pairing must be observed, not restarted. Samsung's
        // stack can return false for a second createBond() while it is already BONDING.
        if (initialBondState != BluetoothDevice.BOND_BONDING && !device.createBond()) {
            throw CgmBleException("G7-AUTH-206", "Kopplung fehlgeschlagen. Bluetooth prüfen.", false)
        }

        // createBond() is asynchronous. On real Wear OS hardware it can return true a few
        // milliseconds before bondState changes from NONE to BONDING. Treating that initial NONE
        // as a terminal failure closes the GATT client while Android is only just starting SMP.
        var observedBonding = initialBondState == BluetoothDevice.BOND_BONDING
        try {
            withTimeout(BOND_TIMEOUT_MS) {
                while (true) {
                    val bondState = device.bondState
                    when (cgmBondWaitDecision(bondState, observedBonding)) {
                        CgmBondWaitDecision.BONDED, CgmBondWaitDecision.FAILED -> return@withTimeout
                        CgmBondWaitDecision.KEEP_WAITING -> Unit
                    }
                    if (bondState == BluetoothDevice.BOND_BONDING) observedBonding = true
                    delay(BOND_STATE_POLL_MS)
                }
            }
        } catch (_: TimeoutCancellationException) {
            // Converted below into the stable, user-facing authentication error.
        }
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            // The system consent UI is time limited. Missing that UI once must not leave initial
            // setup permanently dead; the normal scheduler may offer it again in a later sensor
            // window without deleting bonds, keys, or application data.
            throw CgmBleException("G7-AUTH-209", "Kopplung offen. Anfrage bestätigen.", true)
        }
    }

    private suspend fun sendNext(
        gatt: BluetoothGatt,
        authCharacteristic: BluetoothGattCharacteristic,
        extraCharacteristic: BluetoothGattCharacteristic,
        authentication: CgmAuthenticationSession,
        onState: (CgmProtocolState) -> Unit,
    ) = sendNext(gatt, authCharacteristic, extraCharacteristic, authentication.next(), onState)

    private suspend fun sendNext(
        gatt: BluetoothGatt,
        authCharacteristic: BluetoothGattCharacteristic,
        extraCharacteristic: BluetoothGattCharacteristic,
        packets: Array<ByteArray?>?,
        onState: (CgmProtocolState) -> Unit,
    ) {
        disconnectSignal.throwIfDisconnected()
        if (packets == null) throw CgmBleException(CGM_AUTH_NEXT_STEP_MISSING, "Authentifizierung lieferte keinen nächsten Schritt", true)
        if (packets.size ==
            3
        ) {
            throw CgmBleException(
                CGM_AUTH_REJECTED,
                "Kopplung abgelehnt",
                false,
            )
        }
        if (packets.size == 1) return
        require(packets.size == 2) { "Unexpected G7 authentication packet count" }
        onState(CgmProtocolState.AUTHENTICATING)
        packets[1]?.let { data ->
            data.asList().chunked(EXTRA_CHUNK_BYTES).forEach { chunk ->
                write(
                    gatt,
                    extraCharacteristic,
                    chunk.toByteArray(),
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
                )
                delay(EXTRA_CHUNK_DELAY_MS)
            }
            delay(EXTRA_SETTLE_DELAY_MS)
        }
        packets[0]?.let { command ->
            write(gatt, authCharacteristic, command, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun enable(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        indication: Boolean,
    ) {
        disconnectSignal.throwIfDisconnected()
        if (!gatt.setCharacteristicNotification(characteristic, true)) {
            throw CgmBleException("G7-GATT-208", "G7-Benachrichtigung konnte nicht aktiviert werden", true)
        }
        val descriptor =
            characteristic.getDescriptor(CgmGattProfile.clientConfigurationUuid)
                ?: throw CgmBleException("G7-GATT-209", "G7-Benachrichtigungsdeskriptor fehlt", true)
        val value = if (indication) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (characteristic.uuid == CgmGattProfile.controlUuid) traceAuthentication("control descriptor submitted")
        if (gatt.writeDescriptor(descriptor, value) != BluetoothStatusCodes.SUCCESS) {
            throw CgmBleException("G7-GATT-210", "G7-Benachrichtigung konnte nicht konfiguriert werden", true)
        }
        val (uuid, status) =
            try {
                withTimeout(OPERATION_TIMEOUT_MS) { disconnectSignal.receive(descriptorEvents) }
            } catch (timeout: TimeoutCancellationException) {
                throw CgmBleException(CGM_DESCRIPTOR_CALLBACK_TIMEOUT_ERROR_CODE, "G7-Descriptor ohne Callback", true, timeout)
            }
        if (characteristic.uuid == CgmGattProfile.controlUuid) traceAuthentication("control descriptor callback status=$status")
        if (uuid != characteristic.uuid || status != BluetoothGatt.GATT_SUCCESS) {
            throw CgmBleException("G7-GATT-211", "G7-Benachrichtigung wurde abgelehnt ($status)", true, gattStatus = status)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun write(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ) {
        disconnectSignal.throwIfDisconnected()
        val writeStatus = gatt.writeCharacteristic(characteristic, value, writeType)
        val glucoseRequest = characteristic.uuid == CgmGattProfile.controlUuid && value.contentEquals(GLUCOSE_REQUEST)
        if (glucoseRequest) traceAuthentication("glucose request submitted status=$writeStatus")
        if (writeStatus != BluetoothStatusCodes.SUCCESS) {
            throw CgmBleException("G7-GATT-212", "G7-Daten konnten nicht gesendet werden · status=$writeStatus · characteristic=${characteristic.uuid} · type=$writeType", true)
        }
        // Android reports completion even for a write without an ATT response.
        // Consume this chunk's callback before submitting the next write.
        try {
            withTimeout(OPERATION_TIMEOUT_MS) {
                while (true) {
                    val (uuid, status) = disconnectSignal.receive(writeEvents)
                    if (glucoseRequest && uuid == characteristic.uuid) traceAuthentication("glucose request callback status=$status")
                    val disposition = classifyCgmWriteCallback(characteristic.uuid, uuid, status)
                    when (disposition) {
                        CgmWriteCallbackDisposition.EXPECTED_SUCCESS -> return@withTimeout
                        else ->
                            if (shouldFailCurrentCgmWrite(disposition)) {
                                throw CgmBleException("G7-GATT-213", "G7-Daten wurden abgelehnt ($status)", true, gattStatus = status)
                            }
                    }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            throw CgmBleException(CGM_WRITE_CALLBACK_TIMEOUT_ERROR_CODE, "G7-Schreibvorgang ohne Callback", true, timeout)
        }
    }

    @SuppressLint("MissingPermission")
    fun close() {
        if (!closeStarted.compareAndSet(false, true)) return
        val current = gatt
        val cleanupStartedAt = System.currentTimeMillis()
        CgmGattGenerationRegistry.invalidate(ownership)
        gatt = null
        connected = false
        runCatching { current?.disconnect() }
        runCatching { current?.close() }
        linkObserver?.let { context.unregisterReceiver(it) }
        linkObserver = null
        onTelemetry(
            CgmGattCleanupTelemetry(
                cleanupStartedAt,
                ownership.attemptId,
                ownership.generation,
                disconnected = current != null,
                started = true,
            ),
        )
        onTelemetry(
            CgmGattCleanupTelemetry(
                System.currentTimeMillis(),
                ownership.attemptId,
                ownership.generation,
                disconnected = current != null,
                started = false,
            ),
        )
        connectionEvents.close()
        serviceEvents.close()
        descriptorEvents.close()
        writeEvents.close()
        notifications.close()
    }

    private fun acceptCallback(
        callbackGatt: BluetoothGatt,
        callbackName: String,
    ): Boolean {
        if (CgmGattGenerationRegistry.isActive(ownership) && (gatt == null || callbackGatt === gatt)) {
            if (gatt == null) gatt = callbackGatt
            return true
        }
        onTelemetry(
            CgmStaleGattCallbackTelemetry(
                System.currentTimeMillis(),
                ownership.attemptId,
                ownership.generation,
                callbackName,
            ),
        )
        return false
    }

    private fun recordDirectResult(
        result: DirectConnectResult,
        status: Int? = null,
        newState: Int? = null,
        epochMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = SystemClock.elapsedRealtime(),
    ) {
        if (!directResultRecorded.compareAndSet(false, true)) return
        val startElapsed = connectStartedElapsedMs ?: SystemClock.elapsedRealtime()
        onTelemetry(
            CgmDirectConnectCompleted(
                timestampEpochMs = epochMs,
                elapsedRealtimeMs = elapsedMs,
                durationMs = (elapsedMs - startElapsed).coerceAtLeast(0L),
                result = result,
                status = status,
                newState = newState,
                attemptId = ownership.attemptId,
                gattGeneration = ownership.generation,
            ),
        )
    }

    private fun requirePermission(
        permission: String,
        code: String,
    ) {
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            throw CgmBleException(code, "Bluetooth-Berechtigung fehlt", false)
        }
    }

    private fun BluetoothGattService.requireCharacteristic(
        uuid: UUID,
        code: String,
    ): BluetoothGattCharacteristic = getCharacteristic(uuid) ?: throw CgmBleException(code, "Erforderliche G7-Eigenschaft fehlt", true)

    private inline fun <T> runAuthentication(
        code: String,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (error: SecurityException) {
            throw authenticationProcessingFailure(code, error)
        } catch (error: IllegalArgumentException) {
            throw authenticationProcessingFailure(code, error)
        }

    private companion object {
        const val CALIBRATION_REPLY_TIMEOUT_MS = 8_000L
        val GLUCOSE_REQUEST = byteArrayOf(0x4e)
        const val BACKFILL_IDLE_TIMEOUT_MS = 10_000L
        const val BACKFILL_TOTAL_TIMEOUT_MS = 45_000L
        const val MAX_BACKFILL_RECORDS = 300
        const val CONTROL_EVENT_BUFFER_CAPACITY = 16
        const val NOTIFICATION_BUFFER_CAPACITY = 512
        const val GATT_ERROR_133 = 133
        const val OPERATION_TIMEOUT_MS = 8_000L
        const val BOND_TIMEOUT_MS = 35_000L
        const val BOND_STATE_POLL_MS = 250L
        const val EXTRA_CHUNK_BYTES = 20
        const val EXTRA_CHUNK_DELAY_MS = 40L
        const val EXTRA_SETTLE_DELAY_MS = 500L
    }
}

internal fun classifyDirectConnectCallback(
    status: Int,
    newState: Int,
): DirectConnectResult =
    when {
        status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED -> DirectConnectResult.SUCCESS
        status == 133 -> DirectConnectResult.STATUS_133
        status == 19 -> DirectConnectResult.STATUS_19
        status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_DISCONNECTED -> DirectConnectResult.DISCONNECTED_EARLY
        else -> DirectConnectResult.OTHER_STATUS
    }

internal fun maxGatt133RetriesForCycle(fallbackSensorConfirmed: Boolean): Int = if (fallbackSensorConfirmed) 2 else 1
