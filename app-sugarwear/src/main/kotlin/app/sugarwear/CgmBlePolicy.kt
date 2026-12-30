package app.sugarwear

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import app.sugarlicious.sensor.protocol.CgmSensor
import java.util.UUID

internal enum class CgmReconnectStrategy { BOUNDED_SCAN, KNOWN_ADDRESS_DIRECT }

internal const val CGM_AUTH_REJECTED = "G7-AUTH-211"
internal const val CGM_AUTH_NEXT_STEP_MISSING = "G7-AUTH-NEXT-STEP"
internal const val CGM_GATT_RETRY_DELAY_MS = 400L
internal const val CGM_MAX_GATT_ATTEMPTS = 4

internal fun canRetryCgmGatt(error: CgmBleException, attempts: Int, deadlineMs: Long, nowMs: Long): Boolean =
    error.recoverable &&
        attempts < CGM_MAX_GATT_ATTEMPTS &&
        deadlineMs - nowMs >= CGM_GATT_RETRY_DELAY_MS + CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS &&
        isCgmTransientGattFailure(error)

internal fun isCgmTransientGattFailure(error: CgmBleException): Boolean =
    error.gattStatus in TRANSIENT_GATT_STATUSES || error.errorCode in GATT_STEP_TIMEOUT_CODES

private val TRANSIENT_GATT_STATUSES = setOf(8, 19, 133)
private val GATT_STEP_TIMEOUT_CODES =
    setOf(
        CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE,
        CGM_DISCOVERY_CALLBACK_TIMEOUT_ERROR_CODE,
        CGM_DESCRIPTOR_CALLBACK_TIMEOUT_ERROR_CODE,
        CGM_WRITE_CALLBACK_TIMEOUT_ERROR_CODE,
        CGM_RESPONSE_TIMEOUT_ERROR_CODE,
    )

/** Shared by the PendingIntent registration and all callback scans in this process. */
internal class CgmScanBudget {
    private val starts = ArrayDeque<Long>()
    private var blockedUntil = 0L

    @Synchronized
    fun tryStart(now: Long): Boolean {
        while (starts.isNotEmpty() && now - starts.first() >= WINDOW_MS) starts.removeFirst()
        if (now < blockedUntil || starts.size >= MAX_STARTS) return false
        starts.addLast(now)
        return true
    }

    @Synchronized
    fun resetForTest() {
        starts.clear()
        blockedUntil = 0L
    }

    @Synchronized
    fun onThrottled(now: Long) {
        blockedUntil = now + WINDOW_MS
    }

    private companion object {
        const val MAX_STARTS = 5
        const val WINDOW_MS = 30_000L
    }
}

internal val cgmScanBudget = CgmScanBudget()

internal fun canAdoptCgmAddress(
    previousStartMs: Long?,
    receivedStartMs: Long?,
    freshLive: Boolean,
): Boolean =
    freshLive &&
        previousStartMs != null &&
        receivedStartMs != null &&
        kotlin.math.abs(previousStartMs - receivedStartMs) <= CGM_READING_IDENTITY_TOLERANCE_MS

internal fun unconfirmedCgmAddressFailure(error: CgmBleException): CgmBleException =
    if (error.errorCode.startsWith("G7-AUTH-")) {
        CgmBleException("G7-BLE-ROTATION", "Neue Sensoradresse konnte nicht bestätigt werden", true, error)
    } else {
        error
    }

internal fun shouldUseDirectReconnect(strategy: CgmReconnectStrategy, address: String?): Boolean =
    strategy == CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT && !address.isNullOrBlank()

internal fun shouldUseFallbackDiscovery(
    strategy: CgmReconnectStrategy,
    address: String?,
    fallbackUsed: Boolean,
    recoverable: Boolean,
): Boolean = !fallbackUsed && recoverable && shouldUseDirectReconnect(strategy, address)

internal fun shouldRetryNoCallbackDirectly(errorCode: String, retriesUsed: Int, fallbackUsed: Boolean): Boolean =
    errorCode in
        setOf(
            CGM_DISCOVERY_CALLBACK_TIMEOUT_ERROR_CODE,
            CGM_DESCRIPTOR_CALLBACK_TIMEOUT_ERROR_CODE,
            CGM_WRITE_CALLBACK_TIMEOUT_ERROR_CODE,
        ) &&
        retriesUsed < 1 &&
        !fallbackUsed

internal fun cgmScanTimeoutMs(sensor: CgmSensor): Long =
    if (sensor.deviceAddress.isNullOrBlank()) CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS else CGM_RECONNECT_SCAN_TIMEOUT_MS

internal fun knownCgmAddressMatches(knownAddress: String?, candidateAddress: String): Boolean? =
    knownAddress?.takeIf { it.isNotBlank() }?.equals(candidateAddress, ignoreCase = true)

internal fun isConnectableCgmAdvertisement(connectable: Boolean): Boolean = connectable

internal fun canUseCgmSetupAdvertisement(address: String?, seenAt: Long?, now: Long): Boolean =
    !address.isNullOrBlank() && seenAt != null && now - seenAt in 0L..CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS

internal fun usableCgmSharedKey(sharedKey: ByteArray?, bondState: Int?): ByteArray? =
    if (sharedKey != null && bondState == BluetoothDevice.BOND_NONE) null else sharedKey

internal fun shouldResumeCgmPairing(sharedKey: ByteArray?, bondState: Int?): Boolean =
    sharedKey != null && bondState == BluetoothDevice.BOND_NONE

internal enum class CgmWriteCallbackDisposition {
    EXPECTED_SUCCESS,
    EXPECTED_FAILURE,
    STALE_SUCCESS,
    STALE_FAILURE,
}

internal fun classifyCgmWriteCallback(expectedUuid: UUID, actualUuid: UUID, status: Int): CgmWriteCallbackDisposition =
    when {
        actualUuid == expectedUuid && status == BluetoothGatt.GATT_SUCCESS -> CgmWriteCallbackDisposition.EXPECTED_SUCCESS
        actualUuid == expectedUuid -> CgmWriteCallbackDisposition.EXPECTED_FAILURE
        status == BluetoothGatt.GATT_SUCCESS -> CgmWriteCallbackDisposition.STALE_SUCCESS
        else -> CgmWriteCallbackDisposition.STALE_FAILURE
    }

internal fun shouldFailCurrentCgmWrite(disposition: CgmWriteCallbackDisposition): Boolean =
    disposition == CgmWriteCallbackDisposition.EXPECTED_FAILURE

internal fun copyCgmNotificationValue(value: ByteArray): ByteArray = value.copyOf()

internal fun cgmDiscoveryScanTimeoutMs(
    sensor: CgmSensor,
    overrideMs: Long?,
    pairingRecoveryRequired: Boolean,
    fallbackUsed: Boolean,
    widenRecoveryScan: Boolean = false,
): Long =
    when {
        // A saved address/key can precede Android consent. Until that bond completes,
        // short known-peer scans can repeatedly miss the actual five-minute radio window.
        // The caller's original pairing deadline still bounds the entire collection call.
        overrideMs != null && pairingRecoveryRequired -> overrideMs.coerceIn(1L, CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS)
        widenRecoveryScan && !pairingRecoveryRequired && !fallbackUsed -> CGM_RECOVERY_SCAN_TIMEOUT_MS
        overrideMs != null -> overrideMs.coerceIn(5_000L, cgmScanTimeoutMs(sensor))
        pairingRecoveryRequired -> CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS
        fallbackUsed -> CGM_FALLBACK_SCAN_TIMEOUT_MS
        else -> cgmScanTimeoutMs(sensor)
    }

/** A watch can retain its Android bond after another watch takes over the receiver slot. */
internal fun shouldRestartCgmAuthentication(
    recordedAddress: String?,
    candidateAddress: String?,
    bondState: Int?,
    usedSessionKey: Boolean,
    errorCode: String,
    recoveryAlreadyAttempted: Boolean,
): Boolean =
    !recoveryAlreadyAttempted &&
        usedSessionKey &&
        !recordedAddress.isNullOrBlank() &&
        recordedAddress.equals(candidateAddress, ignoreCase = true) &&
        bondState == BluetoothDevice.BOND_BONDED &&
        (errorCode == CGM_AUTH_NEXT_STEP_MISSING || errorCode == CGM_AUTH_REJECTED)

/** Retry the current peer without deleting an OS bond; fresh setups have no recorded address yet. */
internal fun shouldRetryAbsentCgmBond(
    initialAddress: String?,
    candidateAddress: String?,
    bondState: Int?,
    errorCode: String,
    recoveryAlreadyAttempted: Boolean,
): Boolean =
    !recoveryAlreadyAttempted &&
        !candidateAddress.isNullOrBlank() &&
        (initialAddress.isNullOrBlank() || initialAddress.equals(candidateAddress, ignoreCase = true)) &&
        bondState == BluetoothDevice.BOND_NONE &&
        errorCode == CGM_AUTH_REJECTED

internal fun cgmBondRepairFailureMessage(bondState: Int?): String =
    when (bondState) {
        BluetoothDevice.BOND_BONDED -> "Kopplung gestört. Sensor entkoppeln."
        BluetoothDevice.BOND_NONE -> "Keine Kopplung. Erneut versuchen."
        BluetoothDevice.BOND_BONDING -> "Kopplung läuft. Bitte warten."
        else -> "Kopplung unklar. Bluetooth prüfen."
    }

internal fun cgmAuthenticationRejectionMessage(bondState: Int?): String =
    if (bondState == BluetoothDevice.BOND_NONE) {
        "Kopplung abgelehnt. Sensorcode prüfen."
    } else {
        cgmBondRepairFailureMessage(bondState)
    }
