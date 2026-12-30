package app.sugarwear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmSensorUnlinkTest {
    @Test
    @Config(sdk = [35, 36])
    fun `disabled Bluetooth permits local detach and immediate replacement setup`() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        setup(context)
        org.robolectric.Shadows
            .shadowOf(context)
            .grantPermissions(android.Manifest.permission.BLUETOOTH_CONNECT)
        val adapter = context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
        org.robolectric.Shadows
            .shadowOf(adapter)
            .setState(android.bluetooth.BluetoothAdapter.STATE_OFF)

        val result = unlinkCgmSensor(context)

        assertTrue(result.detached)
        assertEquals(CgmBondRemovalStatus.FAILED, result.bondRemovalStatus)
        assertNull(CgmSensorStateStore(context).read().sensor)
        assertFalse(CgmCredentialStore(context).hasSetupMaterial())
        assertNull(moveCgmSensorToThisWatch(context, "4321", saveSetup = {}).deviceAddress)
    }

    @Test
    fun `local detach with stale Bluetooth bond permits entering a replacement setup`() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        setup(context)
        val adapter = context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
        org.robolectric.Shadows
            .shadowOf(context)
            .grantPermissions(android.Manifest.permission.BLUETOOTH_CONNECT)
        val oldDevice = adapter.getRemoteDevice(target)
        org.robolectric.Shadows
            .shadowOf(adapter)
            .setBondedDevices(setOf(oldDevice))

        val result = detachCgmSensorLocally(context)

        assertTrue(result.detached)
        assertEquals(CgmBondRemovalStatus.NOT_REQUIRED, result.bondRemovalStatus)
        assertTrue(adapter.bondedDevices.contains(oldDevice))
        assertFalse(CgmSensorStateStore(context).read().collectorEnabled)
        assertNull(CgmSensorStateStore(context).read().sensor)
        assertFalse(CgmCredentialStore(context).hasSetupMaterial())
        assertNull(moveCgmSensorToThisWatch(context, "4321", saveSetup = {}).deviceAddress)
    }

    private val target = "AA:BB:CC:DD:EE:11"
    private val unrelated = "AA:BB:CC:DD:EE:22"

    private fun preferences(context: Context, name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun setup(context: Context) {
        CgmSensorStateStore(context).save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-11", sessionId = "session-11", deviceAddress = target),
                collectorEnabled = true,
            ),
        )
        val credentials = preferences(context, CGM_CREDENTIAL_PREFERENCES).edit()
        credentials.putString("shared_address", target)
        credentials.putString("pairing_code", "encrypted-placeholder")
        assertTrue(credentials.commit())
    }

    private fun addHistory(context: Context) {
        CgmReadingDatabase(context).use { database ->
            database.writableDatabase.execSQL(
                "INSERT INTO readings (id, sensor_id, session_id, glucose, measured_at, received_at, trend, status) VALUES ('historical', 'sensor-11', 'session-11', 123, ?, ?, 'UNKNOWN', 'VALID')",
                arrayOf(System.currentTimeMillis() - 300_000L, System.currentTimeMillis()),
            )
        }
    }

    @Test
    fun `full disconnect through pairing commands preserves the paused sensor when the radio is off`() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        setup(context)
        val store = CgmSensorStateStore(context)
        store.save(store.read().copy(collectorEnabled = true))
        val adapter = context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
        org.robolectric.Shadows
            .shadowOf(adapter)
            .setState(android.bluetooth.BluetoothAdapter.STATE_OFF)
        val commands = AndroidCgmPairingCommands(context)

        assertFalse(kotlinx.coroutines.runBlocking { commands.unlink(removeBond = true) })
        assertFalse(store.read().collectorEnabled)
        assertEquals(target, store.read().sensor?.deviceAddress)
        assertTrue(CgmCredentialStore(context).hasSetupMaterial())
        assertTrue(commands.unlinkWarning.orEmpty().contains("Entkopplung"))
    }

    @Test fun `confirmed full unlink keeps association and credentials when Android refuses exact bond removal`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        setup(context)
        val store = CgmSensorStateStore(context)
        store.save(store.read().copy(collectorEnabled = false))
        val before = store.read().sensor
        val removed = mutableListOf<String?>()

        val result =
            unlinkCgmSensor(
                context,
                CgmBondRemover { _, address ->
                    removed.add(address)
                    CgmBondRemovalStatus.FAILED
                },
                requireBondRemoval = true,
                confirmedAddress = target,
            )

        assertFalse(result.detached)
        assertEquals(listOf(target), removed)
        assertEquals(before, store.read().sensor)
        assertTrue(CgmCredentialStore(context).hasSetupMaterial())
    }

    @Test fun `confirmed explicit unlink removes only recorded sensor metadata and keeps glucose history`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        setup(context)
        addHistory(context)
        CgmRetiredSensors(context).retire(setOf(unrelated))
        preferences(context, "g7_collector_attempt_history").edit().apply { putString("attempts_v2", "old") }.commit()
        preferences(context, "g7_expected_window_ledger").edit().apply { putString("windows_v1", "old") }.commit()
        preferences(context, "g7_runtime_recovery").edit().apply { putLong("last_runtime_recycle_at", 5L) }.commit()
        val removed = mutableListOf<String?>()

        val result =
            unlinkCgmSensor(
                context,
                CgmBondRemover { _, address ->
                    removed.add(address)
                    CgmBondRemovalStatus.REMOVED
                },
                requireBondRemoval = true,
                confirmedAddress = target,
            )

        assertTrue(result.detached)
        assertEquals(listOf(target), removed)
        assertNull(CgmSensorStateStore(context).read().sensor)
        assertTrue(preferences(context, "g7_collector_state").all.filterKeys { it != "lifecycle_generation" }.isEmpty())
        assertFalse(CgmCredentialStore(context).hasSetupMaterial())
        assertTrue(preferences(context, "g7_collector_attempt_history").all.isEmpty())
        assertTrue(preferences(context, "g7_expected_window_ledger").all.isEmpty())
        assertTrue(preferences(context, "g7_runtime_recovery").all.isEmpty())
        assertTrue(preferences(context, "g7_retired_addresses").all.isEmpty())
        CgmReadingDatabase(context).use { database ->
            database.readableDatabase.rawQuery("SELECT COUNT(*) FROM readings", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
        val provider =
            Robolectric
                .buildContentProvider(CgmReadingProvider::class.java)
                .create()
                .get()
        val latest =
            CgmReadingProvider.CONTENT_URI
                .buildUpon()
                .appendPath("latest")
                .build()
        provider.query(latest, null, null, null, null).use { cursor ->
            assertEquals(0, cursor.count)
        }
        provider.query(CgmReadingProvider.CONTENT_URI, null, null, null, null).use { cursor ->
            assertEquals(1, cursor.count)
        }
    }

    @Test fun `unconfirmed OS bond does not retain an active local identity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        setup(context)
        val result =
            unlinkCgmSensor(
                context,
                CgmBondRemover { _, address ->
                    assertEquals(target, address)
                    CgmBondRemovalStatus.FAILED
                },
            )
        assertTrue(result.detached)
        assertEquals(CgmBondRemovalStatus.FAILED, result.bondRemovalStatus)
        assertTrue(result.failureReason.orEmpty().contains("Bluetooth-Kopplung nicht bestätigt"))
        assertNull(CgmSensorStateStore(context).read().sensor)
        assertFalse(CgmSensorStateStore(context).read().collectorEnabled)
        assertFalse(CgmCredentialStore(context).hasSetupMaterial())
    }

    @Test fun `mismatched recorded addresses fail closed without touching another sensor`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        setup(context)
        val credentials = preferences(context, CGM_CREDENTIAL_PREFERENCES)
        assertTrue(credentials.edit().putString("shared_address", unrelated).commit())
        var removals = 0
        val result =
            unlinkCgmSensor(
                context,
                CgmBondRemover { _, _ ->
                    removals++
                    CgmBondRemovalStatus.REMOVED
                },
            )
        assertTrue(result.detached)
        assertEquals(0, removals)
        assertEquals(CgmBondRemovalStatus.FAILED, result.bondRemovalStatus)
        assertNull(CgmSensorStateStore(context).read().sensor)
    }

    @Test fun `new sensor setup must not silently erase previous session`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        setup(context)
        val result =
            runCatching {
                moveCgmSensorToThisWatch(
                    context,
                    "1234",
                    saveSetup = { error("must not replace old code") },
                )
            }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(target, CgmSensorStateStore(context).read().sensor?.deviceAddress)
    }
}
