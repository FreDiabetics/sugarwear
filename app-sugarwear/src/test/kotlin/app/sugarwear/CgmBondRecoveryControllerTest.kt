package app.sugarwear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmBondRecoveryControllerTest {
    @Test
    fun `reconnect fails with invalid pairing code`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val controller = CgmBondRecoveryController(context)
            val candidate = CgmBondCandidate("AA:BB:CC:DD:EE:FF", "DXCM1234", isBonded = true)
            val result = controller.reconnect(candidate, "invalid")
            assertTrue(result is CgmRecoveryResult.Failed)
        }

    @Test
    fun `repair bond fails when user confirmation is false`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val controller = CgmBondRecoveryController(context)
            val candidate = CgmBondCandidate("AA:BB:CC:DD:EE:FF", "DXCM1234", isBonded = true)
            val result = controller.releaseForOtherWatch(candidate, userConfirmed = false)
            assertTrue(result is CgmRecoveryResult.Failed)
        }

    @Test
    fun `inspection requests permission before accessing Bluetooth`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            org.robolectric.Shadows
                .shadowOf(context as android.app.Application)
                .denyPermissions(android.Manifest.permission.BLUETOOTH_CONNECT)
            assertEquals(CgmRecoveryState.PermissionRequired, CgmBondRecoveryController(context).inspect())
        }

    @Test
    fun `repair without Bluetooth permission preserves collector ownership`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            org.robolectric.Shadows
                .shadowOf(context as android.app.Application)
                .denyPermissions(android.Manifest.permission.BLUETOOTH_CONNECT)
            val store = CgmSensorStateStore(context)
            val before = store.read().copy(collectorEnabled = true)
            store.save(before)
            val candidate = CgmBondCandidate("AA:BB:CC:DD:EE:FF", "DXCM1234", isBonded = true)
            val result = CgmBondRecoveryController(context).releaseForOtherWatch(candidate, userConfirmed = true)
            assertTrue(result is CgmRecoveryResult.Failed)
            assertEquals(before, store.read())
        }

    @Test
    @Config(shadows = [HandoffCredentials::class])
    fun `confirmed handoff stays paused when Android cannot remove the bond`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<android.app.Application>()
            org.robolectric.Shadows.shadowOf(context).grantPermissions(
                android.Manifest.permission.BLUETOOTH_CONNECT,
                android.Manifest.permission.BLUETOOTH_SCAN,
            )
            val adapter = context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
            val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:FF")
            org.robolectric.Shadows
                .shadowOf(device)
                .setName("DXCM1234")
            org.robolectric.Shadows
                .shadowOf(adapter)
                .setState(android.bluetooth.BluetoothAdapter.STATE_ON)
            org.robolectric.Shadows
                .shadowOf(adapter)
                .setBondedDevices(setOf(device))
            val store = CgmSensorStateStore(context)
            val sensor =
                app.sugarlicious.sensor.protocol
                    .CgmSensor("sensor", sessionId = "session", deviceAddress = device.address)
            store.save(store.read().copy(sensor = sensor, collectorEnabled = true))
            val controller = CgmBondRecoveryController(context)
            val candidate = checkNotNull(controller.repairTarget())

            assertEquals(CgmRecoveryResult.SystemSettingsRequired, controller.releaseForOtherWatch(candidate, userConfirmed = true))
            assertFalse(store.read().collectorEnabled)
            assertEquals(sensor, store.read().sensor)
            assertTrue(adapter.bondedDevices.contains(device))
        }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    @Config(shadows = [CancelledRecoveryCredentials::class])
    fun `reconnect preserves coroutine cancellation`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            CgmSensorStateStore(context).save(
                app.sugarlicious.sensor.protocol
                    .CgmPersistedState(),
            )
            val candidate = CgmBondCandidate("AA:BB:CC:DD:EE:FF", "DXCM1234", isBonded = true)
            CgmBondRecoveryController(context).reconnect(candidate, "1234")
        }
}

@org.robolectric.annotation.Implements(CgmCredentialStore::class, isInAndroidSdk = false)
internal class CancelledRecoveryCredentials {
    @org.robolectric.annotation.Implementation
    fun hasSetupMaterial(): Boolean = throw kotlinx.coroutines.CancellationException("Recovery cancelled")
}

@org.robolectric.annotation.Implements(CgmCredentialStore::class, isInAndroidSdk = false)
internal class HandoffCredentials {
    @org.robolectric.annotation.Implementation
    fun read() = StoredCgmCredentials("1234", null, null, app.sugarlicious.sensor.protocol.CgmDefaultGKey.parts, null, null)
}
