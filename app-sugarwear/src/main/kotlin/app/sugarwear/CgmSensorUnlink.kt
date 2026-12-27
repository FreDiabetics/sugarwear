package app.sugarwear

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSessionManager
import app.sugarlicious.sensor.protocol.CgmSetupPayload
import app.sugarlicious.storage.DiagnosticEventStore

internal data class CgmUnlinkResult(
    val bondRemovalStatus: CgmBondRemovalStatus,
    val localAssociationCleared: Boolean = bondRemovalStatus != CgmBondRemovalStatus.FAILED,
    val failureReason: String? = null,
) {
    val bondRemovalAttempted: Boolean get() = bondRemovalStatus != CgmBondRemovalStatus.NOT_REQUIRED
    val bondRemovalRequested: Boolean get() = bondRemovalStatus == CgmBondRemovalStatus.REMOVED
    val detached: Boolean get() = localAssociationCleared
}

internal enum class CgmBondRemovalStatus { NOT_REQUIRED, REMOVED, FAILED }

internal fun interface CgmBondRemover {
    fun remove(
        context: Context,
        address: String?,
    ): CgmBondRemovalStatus
}

internal data class CgmDetachSemantics(
    val stopsCollector: Boolean = true,
    val clearsLocalSession: Boolean = true,
    val preservesHistory: Boolean = true,
    val sendsSensorEndCommand: Boolean = false,
)

internal fun cgmDetachSemantics() = CgmDetachSemantics()

/** Stops this watch as BLE owner without deleting sensor identity, credentials or history. */
internal fun releaseCgmCollectorOwnership(context: Context) {
    val app = context.applicationContext
    val stateStore = CgmSensorStateStore(app)
    synchronized(CgmSensorStateStore.lifecycleLock) {
        val current = stateStore.read()
        stateStore.save(current.copy(collectorEnabled = false, health = CgmCollectorReliability.releasePending(current.health, System.currentTimeMillis())))
    }
    CgmCollectorRuntimeRegistry.cancelLiveCycle()
    SensorScanner.forceCleanup()
    CgmCollectorService.stop(app)
}

/**
 * Prepares this watch to take over the receiver slot. The previous watch still has to release its
 * own bond locally; watches paired to different phones cannot modify each other's Bluetooth store.
 * Collection stays disabled until the user explicitly starts reception.
 */
internal fun moveCgmSensorToThisWatch(
    context: Context,
    pairingCode: String,
    recoveryCandidateAddress: String? = null,
    saveSetup: (CgmSetupPayload) -> Unit = { CgmCredentialStore(context.applicationContext).saveSetup(it) },
): CgmSensor {
    val payload = CgmSetupPayload(pairingCode)
    // A new setup requires an empty local association. Android can retain unrelated bonds.
    val previous = CgmSensorStateStore(context.applicationContext).read()
    check(previous.sensor == null && !CgmCredentialStore(context.applicationContext).hasSetupMaterial()) {
        "Bitte den bisherigen Sensor zuerst über 'Sensor vollständig trennen' entkoppeln"
    }
    saveSetup(payload)
    val sensorId = "G7-${java.util.UUID.randomUUID().toString().take(8)}"
    val sensor = CgmSensor(sensorId = sensorId, sessionId = sensorId, deviceName = "Dexcom G7", deviceAddress = null)
    val stateStore = CgmSensorStateStore(context.applicationContext)
    val initial = CgmSessionManager(stateStore.read()).prepareInitialSetup(sensor)
    stateStore.save(initial.copy(unconfirmedCandidateAddress = recoveryCandidateAddress))
    return sensor
}

/** The explicit Connect action prepares the association before enabling reception. */
internal fun connectCgmSensorToThisWatch(
    context: Context,
    pairingCode: String,
    prepare: (Context, String) -> CgmSensor = { app, code -> moveCgmSensorToThisWatch(app, code) },
    start: (Context) -> Unit = { CgmCollectorService.start(it) },
): CgmSensor {
    val sensor = prepare(context, pairingCode)
    CgmCollectorUiTransitionStore.record(context, CgmUiSensorAction.PAIR)
    start(context)
    return sensor
}

/** Removes the local receiver setup without contacting Android's bond manager. */
internal fun detachCgmSensorLocally(context: Context): CgmUnlinkResult =
    unlinkCgmSensor(context, bondRemover = CgmBondRemover { _, _ -> CgmBondRemovalStatus.NOT_REQUIRED })

/** Destructive only for the explicit sensor/auth association; history and user settings remain. */
internal fun unlinkCgmSensor(
    context: Context,
    bondRemover: CgmBondRemover = CgmBondRemover { app, address -> removeCgmBond(app, address) },
    requireBondRemoval: Boolean = false,
    confirmedAddress: String? = null,
): CgmUnlinkResult {
    val app = context.applicationContext
    val stateStore = CgmSensorStateStore(app)
    val addresses = cgmRecordedSensorAddresses(app)
    val historical = stateStore.read()
    // A disconnect request stops reception even when the recorded identities conflict.
    releaseCgmCollectorOwnership(app)
    android.util.Log.i("SugarWearUnlink", "Collector stopped and live BLE cycle cancelled")
    CgmCollectorDiagnosticStore(app).discardScheduledCycle()
    val targetAddress =
        if (requireBondRemoval) {
            // A discovery hint is not an authenticated sensor identity.
            val currentAddress = addresses.singleOrNull()
            if (addresses.size > 1 || !currentAddress.equals(confirmedAddress, ignoreCase = true)) {
                return CgmUnlinkResult(
                    CgmBondRemovalStatus.FAILED,
                    localAssociationCleared = false,
                    failureReason = "Die Sensoradresse ist nicht eindeutig. Der Empfang ist pausiert.",
                )
            }
            currentAddress
        } else {
            addresses.singleOrNull()
        }
    val historicalSensor = historical.sensor
    val historicalReading = historical.lastReading
    val historicalAddress = historicalSensor?.deviceAddress
    val historicalStart = historicalReading?.sensorStartEpochMs
    if (historicalAddress != null && historicalStart != null && historicalReading.status == CgmReadingStatus.VALID) {
        CgmHistoryIdentityStore(app).rememberAuthenticated(historicalAddress, historicalStart, historicalReading.sensorId, historicalReading.sessionId)
    }
    // Full disconnection requires confirmation before discarding the only
    // recorded address. Local cancellation can still clear an unfinished setup.
    val bondRemovalStatus =
        if (addresses.size > 1) CgmBondRemovalStatus.FAILED else bondRemover.remove(app, targetAddress)

    android.util.Log.i("SugarWearUnlink", "Bluetooth bond removal: $bondRemovalStatus")
    if (requireBondRemoval && bondRemovalStatus == CgmBondRemovalStatus.FAILED) {
        return CgmUnlinkResult(
            bondRemovalStatus,
            localAssociationCleared = false,
            failureReason = "Android hat die Entkopplung nicht bestätigt. Der Empfang ist pausiert.",
        )
    }

    // Never touch g7_readings.db: history is retained across sensor changes.
    CgmCredentialStore(app).clearAll()
    stateStore.reset()
    CgmAlarmCoordinator.clearForSensorRemoval(app)
    CgmCollectorDiagnosticStore(app).clearAll()
    CgmExpectedWindowLedger(app).clearAll()
    CgmRetiredSensors(app).clearAll()
    // The general diagnostic stream can also contain prior G7 session identifiers;
    // it is not historical glucose data and must not survive explicit unlink.
    kotlinx.coroutines.runBlocking {
        DiagnosticEventStore(app).clear()
    }
    val runtimePreferences = app.getSharedPreferences("g7_runtime_recovery", Context.MODE_PRIVATE)
    runtimePreferences.clearSynchronously("G7 runtime recovery cleanup failed")
    // A detached sensor's retained readings must not be displayed as current.
    app.contentResolver.notifyChange(CgmReadingProvider.STATE_URI, null)
    app.contentResolver.notifyChange(CgmReadingProvider.CONTENT_URI, null)
    android.util.Log.i("SugarWearUnlink", "Local sensor assignment and alarm state cleared; history retained")
    val warning =
        if (bondRemovalStatus == CgmBondRemovalStatus.FAILED) {
            "Der Empfang wurde beendet und die Sensorzuordnung in SugarWear gelöscht. Android hat das Entfernen der Bluetooth-Kopplung nicht bestätigt. Du kannst einen neuen Sensor verbinden."
        } else {
            null
        }
    return CgmUnlinkResult(bondRemovalStatus, localAssociationCleared = true, failureReason = warning)
}

@SuppressLint("MissingPermission")
internal fun cgmBondedSensorAddresses(context: Context): Set<String> =
    context
        .getSystemService(BluetoothManager::class.java)
        ?.adapter
        ?.bondedDevices
        .orEmpty()
        .filter { isCgmAdvertisedName(it.name) }
        .map { it.address }
        .toSet()

/** Only the recorded sensor identity is eligible for automatic Bluetooth unpairing. */
internal fun cgmRecordedSensorAddresses(context: Context): Set<String> =
    cgmSensorUnlinkAddresses(context)

/** Never unpair all G7 devices seen in the global Bluetooth bond list. */
internal fun cgmSensorUnlinkAddresses(context: Context): Set<String> =
    listOfNotNull(
        CgmSensorStateStore(context).read().sensor?.deviceAddress,
        context.getSharedPreferences(CGM_CREDENTIAL_PREFERENCES, Context.MODE_PRIVATE).getString("shared_address", null),
    ).filter(String::isNotBlank)
        .distinctBy { it.uppercase(java.util.Locale.ROOT) }
        .toSet()

@SuppressLint("MissingPermission")
internal fun removeCgmBond(
    context: Context,
    address: String?,
    keepAssociation: Boolean = false,
): CgmBondRemovalStatus {
    if (address.isNullOrBlank()) return CgmBondRemovalStatus.NOT_REQUIRED
    if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
        return CgmBondRemovalStatus.FAILED
    }
    return runCatching {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter ?: return@runCatching CgmBondRemovalStatus.FAILED
        if (adapter.state != BluetoothAdapter.STATE_ON) return@runCatching CgmBondRemovalStatus.FAILED
        val bonded = adapter.bondedDevices ?: return@runCatching CgmBondRemovalStatus.FAILED
        val device = bonded.firstOrNull { it.address.equals(address, ignoreCase = true) } ?: adapter.getRemoteDevice(address)

        if (Build.VERSION.SDK_INT >= 36) {
            val ownsAssociation =
                context
                    .getSystemService(android.companion.CompanionDeviceManager::class.java)
                    ?.myAssociations
                    .orEmpty()
                    .any { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }
            if (ownsAssociation) {
                return@runCatching removeCgmBondThroughCompanion(context, address, device, keepAssociation)
            }
        }
        val after = readableCgmBondState({ adapter.state }, { device.bondState })
        if (after == BluetoothDevice.BOND_NONE && bonded.none { it.address.equals(address, ignoreCase = true) }) {
            CgmBondRemovalStatus.REMOVED
        } else {
            CgmBondRemovalStatus.FAILED
        }
    }.getOrElse { error ->
        android.util.Log.w("G7BondRemoval", "platform_failure=${error.javaClass.simpleName}")
        CgmBondRemovalStatus.FAILED
    }
}

/** Android can return BOND_NONE merely because its radio service is unavailable. */
internal fun readableCgmBondState(readAdapterState: () -> Int, readBondState: () -> Int): Int? {
    if (readAdapterState() != BluetoothAdapter.STATE_ON) return null
    val state = readBondState()
    return state.takeIf { readAdapterState() == BluetoothAdapter.STATE_ON }
}

internal fun awaitCgmBondRemoval(
    timeoutMs: Long = 5_000L,
    pollMs: Long = 100L,
    readBondState: () -> Int?,
    sleep: (Long) -> Unit = Thread::sleep,
): Boolean {
    require(timeoutMs >= 0L)
    require(pollMs > 0L)
    var elapsed = 0L
    while (true) {
        val state = readBondState() ?: return false
        if (state == BluetoothDevice.BOND_NONE) return true
        if (elapsed >= timeoutMs) return false
        val delay = minOf(pollMs, timeoutMs - elapsed)
        sleep(delay)
        elapsed += delay
    }
}
