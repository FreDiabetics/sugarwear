package app.sugarwear

import android.Manifest
import android.bluetooth.BluetoothManager
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import app.sugarlicious.sensor.protocol.CgmAuthenticationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface CgmRecoveryResult {
    data object Connected : CgmRecoveryResult

    data object AwaitingAuthentication : CgmRecoveryResult

    data object ReleasedForOtherWatch : CgmRecoveryResult

    data object AwaitingSystemConsent : CgmRecoveryResult

    data object SystemSettingsRequired : CgmRecoveryResult

    data class Failed(
        val reason: String,
    ) : CgmRecoveryResult
}

internal class CgmBondRecoveryController(
    context: Context,
) {
    private val app = context.applicationContext

    suspend fun inspect(): CgmRecoveryState =
        withContext(Dispatchers.IO) {
            if (!hasBluetoothPermissions()) return@withContext CgmRecoveryState.PermissionRequired

            try {
                val adapter =
                    app.getSystemService(BluetoothManager::class.java)?.adapter
                        ?: return@withContext CgmRecoveryState.BluetoothUnavailable
                if (!adapter.isEnabled) return@withContext CgmRecoveryState.BluetoothUnavailable

                val associations = app.getSystemService(CompanionDeviceManager::class.java)?.myAssociations.orEmpty()
                val candidates =
                    adapter.bondedDevices
                        .orEmpty()
                        .filter { isCgmAdvertisedName(it.name) }
                        .map { device ->
                            CgmBondCandidate(
                                address = device.address,
                                advertisedName = device.name,
                                isBonded = true,
                                companionAssociationId =
                                    associations
                                        .firstOrNull {
                                            it.deviceMacAddress?.toString().equals(device.address, ignoreCase = true)
                                        }?.id,
                            )
                        }
                val store = CgmCredentialStore(app)
                val credentials = store.read()
                val hasSharedKey = credentials?.sharedKey != null
                val sharedKeyAddress = credentials?.sharedKeyAddress
                CgmSensorRecoveryPlanner.determine(
                    bluetoothAvailable = true,
                    permissionGranted = true,
                    recordedAddress = cgmRecordedSensorAddresses(app).firstOrNull(),
                    sharedKeyAddress = sharedKeyAddress,
                    hasSharedKey = hasSharedKey,
                    candidates = candidates,
                )
            } catch (error: SecurityException) {
                recordPlatformFailure("inspect", error)
                CgmRecoveryState.PermissionRequired
            }
        }

    suspend fun reconnect(
        candidate: CgmBondCandidate,
        pairingCode: String,
    ): CgmRecoveryResult =
        withContext(Dispatchers.IO) {
            if (!isValidCgmPairingCode(pairingCode)) {
                return@withContext CgmRecoveryResult.Failed("Ungültiger G7-Pairing-Code")
            }
            if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(candidate.address)) {
                return@withContext CgmRecoveryResult.Failed("Ungültige Sensoradresse")
            }

            val sensor =
                try {
                    connectCgmSensorToThisWatch(
                        context = app,
                        pairingCode = pairingCode,
                        prepare = { ctx, code -> moveCgmSensorToThisWatch(ctx, code, recoveryCandidateAddress = candidate.address) },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: SecurityException) {
                    recordPlatformFailure("reconnect", error)
                    return@withContext CgmRecoveryResult.Failed("Bluetooth-Berechtigung fehlt")
                } catch (error: IllegalStateException) {
                    recordPlatformFailure("reconnect", error)
                    return@withContext CgmRecoveryResult.Failed("Sensorverbindung konnte nicht vorbereitet werden")
                } catch (error: java.security.GeneralSecurityException) {
                    recordPlatformFailure("reconnect", error)
                    return@withContext CgmRecoveryResult.Failed("Sensor-Zugangsdaten konnten nicht gelesen werden")
                }

            if (sensor.deviceAddress != null) CgmRecoveryResult.Connected else CgmRecoveryResult.AwaitingAuthentication
        }

    suspend fun repairTarget(): CgmBondCandidate? =
        withContext(Dispatchers.IO) {
            if (!hasBluetoothPermissions()) return@withContext null
            try {
                val address = currentRepairAddress() ?: return@withContext null
                val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return@withContext null
                if (!adapter.isEnabled) return@withContext null
                val device =
                    adapter.bondedDevices.firstOrNull {
                        it.address.equals(address, ignoreCase = true) && isCgmAdvertisedName(it.name)
                    } ?: return@withContext null
                CgmBondCandidate(device.address, device.name, isBonded = true)
            } catch (error: SecurityException) {
                recordPlatformFailure("repairTarget", error)
                null
            }
        }

    fun currentRepairAddress(): String? {
        val state = CgmSensorStateStore(app).read()
        if (state.sensor == null) return null
        return cgmBondRepairAddress(cgmRecordedSensorAddresses(app), state.unconfirmedCandidateAddress)
    }

    suspend fun releaseForOtherWatch(
        candidate: CgmBondCandidate,
        userConfirmed: Boolean,
    ): CgmRecoveryResult =
        withContext(Dispatchers.IO) {
            if (!userConfirmed) return@withContext CgmRecoveryResult.Failed("Reparatur vom Benutzer nicht bestätigt")
            if (!hasBluetoothPermissions()) return@withContext CgmRecoveryResult.Failed("Bluetooth-Berechtigung fehlt")
            if (!candidate.address.equals(repairTarget()?.address, ignoreCase = true)) {
                return@withContext CgmRecoveryResult.Failed("Der zugeordnete G7 hat sich geändert oder ist nicht eindeutig")
            }
            if (Build.VERSION.SDK_INT < 36) return@withContext CgmRecoveryResult.SystemSettingsRequired
            val manager =
                app.getSystemService(CompanionDeviceManager::class.java)
                    ?: return@withContext CgmRecoveryResult.SystemSettingsRequired
            if (manager.myAssociations.none { it.deviceMacAddress?.toString().equals(candidate.address, ignoreCase = true) }) {
                return@withContext CgmRecoveryResult.SystemSettingsRequired
            }

            val store = CgmSensorStateStore(app)
            val credentials = CgmCredentialStore(app)
            val before = store.read()
            if (credentials.read() == null) return@withContext CgmRecoveryResult.Failed("Sensor-Zugangsdaten fehlen")
            releaseCgmCollectorOwnership(app)
            val generation = store.collectorGeneration()
            var removed = false
            try {
                removed = removeCgmBond(app, candidate.address, keepAssociation = true) == CgmBondRemovalStatus.REMOVED
                if (removed) CgmRecoveryResult.ReleasedForOtherWatch else CgmRecoveryResult.SystemSettingsRequired
            } finally {
                synchronized(CgmSensorStateStore.lifecycleLock) {
                    val current = store.read()
                    if (store.collectorGeneration() == generation && current.sensor == before.sensor) {
                        if (removed) {
                            credentials.clearSessionKey()
                            store.save(
                                resetCgmRuntimeForRestart(current).copy(
                                    authenticationState = CgmAuthenticationState.REQUIRED,
                                ),
                            )
                        }
                        if (!removed && before.collectorEnabled) CgmCollectorService.start(app)
                    }
                }
            }
        }

    private fun hasBluetoothPermissions(): Boolean =
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun recordPlatformFailure(operation: String, error: Exception) {
        // Exception messages can include sensor addresses; only record the failure category.
        Log.w("CgmBondRecovery", "$operation failed: ${error.javaClass.simpleName}")
    }
}
