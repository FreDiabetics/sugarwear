package app.sugarwear

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.sensor.protocol.CgmAuthenticationSession
import app.sugarlicious.sensor.protocol.CgmDefaultGKey
import app.sugarlicious.sensor.protocol.CgmGlucosePacketParser
import app.sugarlicious.sensor.protocol.CgmSensor
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class CgmGattCriticalPathTest {
    @Before fun resetScanBudget() = cgmScanBudget.resetForTest()

    @Test fun `known address timeout switches to service discovery without adopting an unverified peer`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:19")
            val scanner = shadowOf(adapter.bluetoothLeScanner)
            val collecting =
                async {
                    runCatching {
                        CgmHardwareCollector(context).collect(
                            initialSensor = CgmSensor("sensor", deviceAddress = device.address),
                            credentials = StoredCgmCredentials("1234", null, null, CgmDefaultGKey.parts, null, null),
                            onState = {},
                            reconnectStrategy = CgmReconnectStrategy.BOUNDED_SCAN,
                            expectedWindowElapsedMs = SystemClock.elapsedRealtime() + 18_000L,
                        )
                    }
                }
            runCurrent()
            val original = scanner.scanCallbacks.single()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24_000L))
            advanceTimeBy(24_000L)
            runCurrent()
            assertTrue(scanner.scanCallbacks.single() !== original)
            assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
            collecting.cancelAndJoin()
            assertTrue(scanner.scanCallbacks.isEmpty())
        }

    @Test fun `late wake starts listening before the predicted packet instead of spending the lead on a blind connect`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:20")
            val collecting =
                async {
                    runCatching {
                        CgmHardwareCollector(context).collect(
                            initialSensor = CgmSensor("sensor", deviceAddress = device.address),
                            credentials = StoredCgmCredentials("1234", null, null, CgmDefaultGKey.parts, null, null),
                            onState = {},
                            expectedWindowElapsedMs = SystemClock.elapsedRealtime() + 6_172L,
                        )
                    }
                }
            runCurrent()
            assertEquals(1, shadowOf(adapter.bluetoothLeScanner).scanCallbacks.size)
            assertTrue(shadowOf(device).bluetoothGatts.isEmpty())
            collecting.cancelAndJoin()
            assertTrue(shadowOf(adapter.bluetoothLeScanner).scanCallbacks.isEmpty())
        }

    @Test fun `missing connect callback closes the socket and keeps scanning through the expected transmission`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:18")
            val collecting =
                async {
                    runCatching {
                        CgmHardwareCollector(context).collect(
                            initialSensor = CgmSensor("sensor", deviceAddress = device.address),
                            credentials = StoredCgmCredentials("1234", null, null, CgmDefaultGKey.parts, null, null),
                            onState = {},
                            allowFallbackScan = false, // Degraded cadence must still permit the active window retry.
                            expectedWindowElapsedMs = SystemClock.elapsedRealtime() + 18_000L,
                        )
                    }
                }
            runCurrent()
            val first = shadowOf(device).bluetoothGatts.single()
            advanceTimeBy(8_000L)
            runCurrent()
            assertTrue(shadowOf(first).isClosed)
            advanceTimeBy(400L)
            runCurrent()
            assertEquals(1, shadowOf(adapter.bluetoothLeScanner).scanCallbacks.size)
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(1, shadowOf(adapter.bluetoothLeScanner).scanCallbacks.size)
            collecting.cancelAndJoin()
            assertTrue(shadowOf(adapter.bluetoothLeScanner).scanCallbacks.isEmpty())
        }

    @Test fun `transient connection statuses retry after cleanup and 400 ms`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:17")
            val collecting =
                async {
                    runCatching {
                        CgmHardwareCollector(context).collect(
                            initialSensor = CgmSensor("sensor", deviceAddress = device.address),
                            credentials = StoredCgmCredentials("1234", null, null, CgmDefaultGKey.parts, null, null),
                            onState = {},
                            expectedWindowElapsedMs = SystemClock.elapsedRealtime(),
                        )
                    }
                }
            runCurrent()
            for ((index, status) in listOf(8, 19, 133).withIndex()) {
                val gatt = shadowOf(device).bluetoothGatts.last()
                shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, status, BluetoothProfile.STATE_DISCONNECTED)
                runCurrent()
                assertTrue(shadowOf(gatt).isClosed)
                advanceTimeBy(399L)
                runCurrent()
                assertEquals(index + 1, shadowOf(device).bluetoothGatts.size)
                advanceTimeBy(1L)
                runCurrent()
                assertEquals(index + 2, shadowOf(device).bluetoothGatts.size)
            }
            collecting.cancelAndJoin()
            assertTrue(shadowOf(device).bluetoothGatts.all { shadowOf(it).isClosed })
        }

    @Test fun `early advertisement followed by status 133 can still reconnect at the expected reading`() =
        runTest { assertEarlyScanRetriesAtMeasurement(firstConnectStatus = 133) }

    @Test fun `early advertisement without a connection callback can still reconnect at the expected reading`() =
        runTest { assertEarlyScanRetriesAtMeasurement(firstConnectStatus = null) }

    private suspend fun TestScope.assertEarlyScanRetriesAtMeasurement(firstConnectStatus: Int?) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:13")
        val scanner = shadowOf(adapter.bluetoothLeScanner)
        val measuredAtElapsedMs = SystemClock.elapsedRealtime() + 55_000L
        val collect =
            async {
                runCatching {
                    CgmHardwareCollector(context).collect(
                        initialSensor = CgmSensor("sensor", deviceAddress = device.address),
                        credentials = StoredCgmCredentials("1234", null, null, CgmDefaultGKey.parts, null, null),
                        onState = {},
                        reconnectStrategy = CgmReconnectStrategy.BOUNDED_SCAN,
                        expectedWindowElapsedMs = measuredAtElapsedMs,
                    )
                }
            }

        @Suppress("DEPRECATION")
        fun advertise(atNanos: Long = SystemClock.elapsedRealtimeNanos()) {
            scanner.scanCallbacks.single().onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, ScanResult(device, null, -72, atNanos))
            runCurrent()
        }

        fun advanceClocks(ms: Long) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            advanceTimeBy(ms)
            runCurrent()
        }

        runCurrent()
        advertise()
        val firstGatt = shadowOf(device).bluetoothGatts.single()
        if (firstConnectStatus != null) {
            shadowOf(firstGatt).gattCallback.onConnectionStateChange(firstGatt, firstConnectStatus, BluetoothProfile.STATE_DISCONNECTED)
            runCurrent()
        } else {
            advanceClocks(CGM_DIRECT_CONNECT_CALLBACK_TIMEOUT_MS)
        }
        assertTrue(shadowOf(firstGatt).isClosed)

        val scanStartMs = measuredAtElapsedMs - CGM_DIRECT_PRECONNECT_LEAD_MS
        advanceClocks(scanStartMs - SystemClock.elapsedRealtime())
        assertEquals("Recovery must still be scanning as the measurement approaches", 1, scanner.scanCallbacks.size)
        advanceClocks(measuredAtElapsedMs - SystemClock.elapsedRealtime())
        advertise(scanStartMs * 1_000_000L - 1L)
        assertEquals(1, shadowOf(device).bluetoothGatts.size)
        advertise()
        assertEquals(2, shadowOf(device).bluetoothGatts.size)
        collect.cancelAndJoin()
        assertTrue(shadowOf(device).bluetoothGatts.all { shadowOf(it).isClosed })
        assertTrue(scanner.scanCallbacks.isEmpty())
    }

    @Test fun `four 133 attempts are bounded and scanned retries require a fresh advertisement`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:12")
            val sensor = CgmSensor("sensor", sessionId = "session", deviceAddress = device.address)
            val credentials = StoredCgmCredentials("1234", null, null, CgmDefaultGKey.parts, null, null)
            val statuses = mutableListOf<CgmGatt133ExtraOutcome>()
            val collect =
                async {
                    runCatching {
                        CgmHardwareCollector(context).collect(
                            initialSensor = sensor,
                            credentials = credentials,
                            onState = {},
                            onTelemetry = { if (it is CgmGatt133ExtraTelemetry) statuses += it.outcome },
                            expectedWindowElapsedMs = SystemClock.elapsedRealtime(),
                        )
                    }
                }

            fun failNewestGatt() {
                val gatt = shadowOf(device).bluetoothGatts.last()
                shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, 133, BluetoothProfile.STATE_DISCONNECTED)
                runCurrent()
                assertTrue(shadowOf(gatt).isClosed)
            }

            @Suppress("DEPRECATION")
            fun advertise(atNanos: Long) {
                val callback = shadowOf(adapter.bluetoothLeScanner).scanCallbacks.single()
                callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, ScanResult(device, null, -50, atNanos))
                runCurrent()
            }

            runCurrent()
            failNewestGatt()
            advanceTimeBy(400L)
            runCurrent()
            failNewestGatt()
            advanceTimeBy(400L)
            runCurrent()
            advertise(SystemClock.elapsedRealtimeNanos())
            failNewestGatt()
            val attemptsBeforeFreshScan = shadowOf(device).bluetoothGatts.size
            assertEquals(3, attemptsBeforeFreshScan)
            advanceTimeBy(400L)
            runCurrent()
            advertise(SystemClock.elapsedRealtimeNanos() - 1L)
            assertEquals(attemptsBeforeFreshScan, shadowOf(device).bluetoothGatts.size)
            assertTrue(statuses.isEmpty())
            advertise(SystemClock.elapsedRealtimeNanos())
            assertEquals(4, shadowOf(device).bluetoothGatts.size)
            assertEquals(listOf(CgmGatt133ExtraOutcome.STARTED), statuses)
            failNewestGatt()
            assertTrue(shadowOf(adapter.bluetoothLeScanner).scanCallbacks.isEmpty())
            assertEquals(CGM_GATT_133_ERROR_CODE, (collect.await().exceptionOrNull() as CgmBleException).errorCode)
            assertEquals(listOf(CgmGatt133ExtraOutcome.STARTED, CgmGatt133ExtraOutcome.FAILED), statuses)
        }

    @Test fun `scan callback releases its result before diagnostics are flushed on collector`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val device = adapter.getRemoteDevice("AA:BB:CC:DD:EE:02")
            val sensor = CgmSensor("sensor", deviceAddress = device.address)
            val scanner = SensorScanner(context)
            var persisted = 0
            scanner.telemetryListener = { persisted++ }
            val result = async(start = CoroutineStart.UNDISPATCHED) { scanner.findKnownSensor(sensor, 60_000L) }
            val platformScanner = adapter.bluetoothLeScanner
            val callback = shadowOf(platformScanner).scanCallbacks.single()

            @Suppress("DEPRECATION")
            val advertisement = ScanResult(device, null, -50, 0L)
            callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, advertisement)
            assertEquals(0, persisted)
            assertEquals(device.address, result.await()?.deviceAddress)
            assertTrue(shadowOf(platformScanner).scanCallbacks.isEmpty())
            scanner.flushTelemetry(CgmStaleGattCallbackTelemetry(0L, 1L, 1L, "CONNECTION_STATE"))
            assertEquals(0, persisted)
            scanner.flushTelemetry(CgmDirectConnectStarted(0L, 0L, 1L, 2L))
            scanner.flushTelemetry()
            assertEquals(1, persisted)
        }

    @Test fun `addressless replacement scan waits for a new peer despite advertisements from the previous sensor`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val previous = adapter.getRemoteDevice("AA:BB:CC:DD:EE:16")
            val replacement = adapter.getRemoteDevice("AA:BB:CC:DD:EE:17")
            CgmHistoryIdentityStore(context).rememberAuthenticated(previous.address, 1_800_000_000_000L, "old", "session")
            val scanner = SensorScanner(context, CgmDeviceMatcher { _, _, _ -> true })
            scanner.prepareDiscovery(freshSetup = true, discoveryBudgetMs = CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS)
            val result = async(start = CoroutineStart.UNDISPATCHED) { scanner.findKnownSensor(CgmSensor("setup"), 60_000L) }
            val callback = shadowOf(adapter.bluetoothLeScanner).scanCallbacks.single()

            @Suppress("DEPRECATION")
            fun advertise(device: android.bluetooth.BluetoothDevice) {
                callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, ScanResult(device, null, -50, 0L))
            }

            advertise(previous)
            assertFalse(result.isCompleted)
            advertise(replacement)
            assertEquals(replacement.address, result.await()?.deviceAddress)
            assertTrue(shadowOf(adapter.bluetoothLeScanner).scanCallbacks.isEmpty())
        }

    @Test fun `a renewed setup scan retains rejected candidates and permits the previous peer after the initial window`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
            val previous = adapter.getRemoteDevice("AA:BB:CC:DD:EE:16")
            val rejected = adapter.getRemoteDevice("AA:BB:CC:DD:EE:17")
            CgmHistoryIdentityStore(context).rememberAuthenticated(previous.address, 1_800_000_000_000L, "old", "session")
            val scanner = SensorScanner(context, CgmDeviceMatcher { _, _, _ -> true })
            scanner.prepareDiscovery(freshSetup = true, discoveryBudgetMs = CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS, pairingElapsedMs = CGM_SLOT_INTERVAL_MS)
            scanner.rejectCandidate(rejected.address)
            val result = async(start = CoroutineStart.UNDISPATCHED) { scanner.findKnownSensor(CgmSensor("setup"), CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS) }
            val platform = shadowOf(adapter.bluetoothLeScanner)
            val first = platform.scanCallbacks.single()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CGM_DISCOVERY_SEGMENT_MS))
            runCurrent()
            val renewed = platform.scanCallbacks.single()
            assertTrue(first !== renewed)

            @Suppress("DEPRECATION")
            fun advertise(device: android.bluetooth.BluetoothDevice) {
                renewed.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, ScanResult(device, null, -50, 0L))
            }
            advertise(rejected)
            assertFalse(result.isCompleted)
            advertise(previous)
            assertEquals(previous.address, result.await()?.deviceAddress)
            assertTrue(platform.scanCallbacks.isEmpty())
        }

    @Test fun `radio starts before diagnostic persistence and callback returns without persistence`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Application>()
            shadowOf(context).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
            val device = context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("AA:BB:CC:DD:EE:01")
            var insideCallback = false
            var completed = false
            val connection =
                CgmGattConnection(context, CgmSensor("sensor", deviceAddress = device.address), { event ->
                    when (event) {
                        is CgmDirectConnectStarted -> assertTrue(shadowOf(device).bluetoothGatts.isNotEmpty())
                        is CgmDirectConnectCompleted -> {
                            assertFalse(insideCallback)
                            completed = true
                        }
                        is CgmGattCleanupTelemetry -> assertTrue(shadowOf(shadowOf(device).bluetoothGatts.single()).isClosed)
                        else -> Unit
                    }
                }, CgmGattGenerationRegistry.acquire(900))
            val result =
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching {
                        connection.collect(CgmAuthenticationSession("1234", CgmDefaultGKey.parts, null), CgmGlucosePacketParser(), {}, {}, null, {})
                    }
                }
            try {
                val gatt = shadowOf(device).bluetoothGatts.single()
                insideCallback = true
                shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, BluetoothGatt.GATT_FAILURE, BluetoothProfile.STATE_DISCONNECTED)
                insideCallback = false
                assertTrue(result.await().isFailure)
                assertTrue(completed)
            } finally {
                insideCallback = false
                connection.close()
            }
        }
}
