package app.sugarwear

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import app.sugarlicious.sensor.protocol.CgmCollectorHealth
import app.sugarlicious.sensor.protocol.CgmFailureClass
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CollectorCycleClassification
import app.sugarlicious.sensor.protocol.CollectorCycleTiming
import app.sugarlicious.sensor.protocol.CollectorDiagnosticAttempt
import app.sugarlicious.sensor.protocol.DirectConnectResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class CgmBlePolicyTest {
    @Test fun `rotated address requires a fresh packet from the established sensor lifetime`() {
        assertTrue(canAdoptCgmAddress(1_000_000L, 1_003_000L, true))
        assertFalse(canAdoptCgmAddress(1_000_000L, 1_003_000L, false))
        assertFalse(canAdoptCgmAddress(1_000_000L, 1_100_000L, true))
        assertFalse(canAdoptCgmAddress(null, 1_003_000L, true))
        assertFalse(canAdoptCgmAddress(1_000_000L, null, true))
    }

    @Test fun `returning to a bonded watch retries the recorded sensor once without its old key`() {
        val address = "AA:BB:CC:DD:EE:FF"
        val bonded = BluetoothDevice.BOND_BONDED
        val missing = CGM_AUTH_NEXT_STEP_MISSING
        assertTrue(shouldRestartCgmAuthentication(address, address.lowercase(), bonded, true, missing, false))
        assertTrue(shouldRestartCgmAuthentication(address, address, bonded, true, CGM_AUTH_REJECTED, false))
        assertFalse(shouldRestartCgmAuthentication(address, address, bonded, true, missing, true))
        assertFalse(shouldRestartCgmAuthentication(address, address, bonded, false, missing, false))
        assertFalse(shouldRestartCgmAuthentication(null, address, bonded, true, missing, false))
        assertFalse(shouldRestartCgmAuthentication(address, "AA:BB:CC:DD:EE:00", bonded, true, missing, false))
        assertFalse(shouldRestartCgmAuthentication(address, address, null, true, missing, false))
        assertFalse(shouldRestartCgmAuthentication(address, address, BluetoothDevice.BOND_BONDING, true, missing, false))
        assertFalse(shouldRestartCgmAuthentication(address, address, BluetoothDevice.BOND_NONE, true, missing, false))
        assertFalse(shouldRestartCgmAuthentication(address, address, bonded, true, "G7-AUTH-MISMATCH", false))
        assertFalse(shouldRestartCgmAuthentication(address, address, bonded, true, "G7-GATT-133", false))
    }

    @Test fun `unconfirmed address cannot suspend the established sensor after an auth rejection`() {
        val rejected = CgmBleException("G7-AUTH-211", "other peer", false)
        val candidate = unconfirmedCgmAddressFailure(rejected)
        assertTrue(candidate.recoverable)
        assertFalse(candidate.errorCode.startsWith("G7-AUTH-"))
        val transient = CgmBleException("G7-GATT-133", "radio", true, gattStatus = 133)
        assertEquals(transient, unconfirmedCgmAddressFailure(transient))
    }

    @Test fun `fast retry requires enough time for a complete connection and stops at four attempts`() {
        val deadline = 45_000L
        for (status in listOf(8, 19, 133)) {
            val error = CgmBleException("G7-GATT-201", "failure", true, gattStatus = status)
            assertTrue(canRetryCgmGatt(error, 3, deadline, 36_600L))
            assertFalse(canRetryCgmGatt(error, 3, deadline, 36_601L))
            assertFalse(canRetryCgmGatt(error, 4, deadline, 20_000L))
        }
        assertFalse(canRetryCgmGatt(CgmBleException("G7-AUTH-211", "rejected", false), 1, deadline, 0L))
    }

    @Test fun `a sixth scan must wait for the oldest start to leave the rolling window`() {
        val budget = CgmScanBudget()
        repeat(5) { assertTrue(budget.tryStart(1_000L + it * 100L)) }
        assertFalse(budget.tryStart(30_999L))
        assertTrue(budget.tryStart(31_000L))
        assertFalse(budget.tryStart(31_001L))
        budget.onThrottled(32_000L)
        assertFalse(budget.tryStart(61_999L))
        assertTrue(budget.tryStart(62_000L))
    }

    @Test fun `exhausted 133 recovery requires a fresh advertisement and remaining connection budget`() =
        runTest {
            var scans = 0
            val windowDeadline = testScheduler.currentTime + 40_000L
            val result =
                probeCgmGattSameWindow(windowDeadline, { testScheduler.currentTime }) {
                    scans++
                    assertTrue(it in 1L..6_000L)
                    true
                }
            assertEquals(CgmGatt133ExtraOutcome.STARTED, result)
            assertEquals(1, scans)
        }

    @Test fun `133 recovery without a new advertisement does not connect`() =
        runTest {
            val result = probeCgmGattSameWindow(40_000L, { testScheduler.currentTime }) { false }
            assertEquals(CgmGatt133ExtraOutcome.NO_FRESH_ADVERTISEMENT, result)
        }

    @Test fun `expired 133 retry budget skips the recovery scan`() =
        runTest {
            val result =
                probeCgmGattSameWindow(8_000L, { testScheduler.currentTime }) {
                    error("a scan would rely on time reserved for the connection")
                }
            assertEquals(CgmGatt133ExtraOutcome.BUDGET_EXPIRED, result)
        }

    @Test fun `absent bond recovery is bounded and handles a fresh setup without a recorded peer`() {
        val address = "AA:BB:CC:DD:EE:FF"
        assertTrue(shouldRetryAbsentCgmBond(address, address.lowercase(), BluetoothDevice.BOND_NONE, "G7-AUTH-211", false))
        assertFalse(shouldRetryAbsentCgmBond(address, address, BluetoothDevice.BOND_NONE, "G7-AUTH-211", true))
        assertTrue(shouldRetryAbsentCgmBond(null, address, BluetoothDevice.BOND_NONE, "G7-AUTH-211", false))
        assertFalse(shouldRetryAbsentCgmBond(null, address, BluetoothDevice.BOND_NONE, "G7-AUTH-211", true))
        assertFalse(shouldRetryAbsentCgmBond(null, null, BluetoothDevice.BOND_NONE, "G7-AUTH-211", false))
        assertFalse(shouldRetryAbsentCgmBond(address, "AA:BB:CC:DD:EE:00", BluetoothDevice.BOND_NONE, "G7-AUTH-211", false))
        assertFalse(shouldRetryAbsentCgmBond(address, address, null, "G7-AUTH-211", false))
        assertFalse(shouldRetryAbsentCgmBond(address, address, BluetoothDevice.BOND_BONDED, "G7-AUTH-211", false))
        assertFalse(shouldRetryAbsentCgmBond(address, address, BluetoothDevice.BOND_BONDING, "G7-AUTH-211", false))
        assertFalse(shouldRetryAbsentCgmBond(address, address, BluetoothDevice.BOND_NONE, "G7-AUTH-MISMATCH", false))
    }

    @Test fun `manual unpair instruction is conditional on confirmed existing bond`() {
        assertTrue(cgmBondRepairFailureMessage(BluetoothDevice.BOND_BONDED).contains("entkoppeln"))
        assertFalse(cgmBondRepairFailureMessage(BluetoothDevice.BOND_NONE).contains("entkoppeln"))
        assertFalse(cgmBondRepairFailureMessage(BluetoothDevice.BOND_BONDING).contains("entkoppeln"))
        assertFalse(cgmBondRepairFailureMessage(null).contains("entkoppeln"))
        assertFalse(cgmAuthenticationRejectionMessage(BluetoothDevice.BOND_NONE).contains("entkoppeln"))
        assertFalse(cgmAuthenticationRejectionMessage(null).contains("entkoppeln"))
    }

    @Test fun `interrupted initial bond searches across next sensor window within remaining budget`() {
        val sensor = CgmSensor("setup", deviceAddress = "AA:BB:CC:DD:EE:FF")
        val remaining = 12L * 60_000L
        assertEquals(remaining, cgmDiscoveryScanTimeoutMs(sensor, remaining, pairingRecoveryRequired = true, fallbackUsed = false))
        assertEquals(20_000L, cgmDiscoveryScanTimeoutMs(sensor, 20_000L, pairingRecoveryRequired = true, fallbackUsed = false))
    }

    @Test fun `normal known sensor scans and fallback remain short`() {
        val sensor = CgmSensor("established", deviceAddress = "AA:BB:CC:DD:EE:FF")
        assertEquals(CGM_RECONNECT_SCAN_TIMEOUT_MS, cgmDiscoveryScanTimeoutMs(sensor, 12L * 60_000L, false, false))
        assertEquals(CGM_FALLBACK_SCAN_TIMEOUT_MS, cgmDiscoveryScanTimeoutMs(sensor, null, false, true))
        assertEquals(CGM_RECONNECT_SCAN_TIMEOUT_MS, cgmDiscoveryScanTimeoutMs(sensor, null, false, false))
    }

    @Test fun `no callback remains the failure cause when the late fallback scan is empty`() {
        val failure = cgmFailureClass("G7-BLE-FALLBACK-107", false, false, DirectConnectResult.NO_CALLBACK)
        assertEquals(CgmFailureClass.DIRECT_NO_CALLBACK, failure)
        val health = CgmCollectorHealth(consecutiveFailures = 1, lastFailureClass = failure)
        assertEquals(CgmReconnectStrategy.BOUNDED_SCAN, effectiveCgmReconnectStrategy(CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT, health))
    }

    @Test fun `fallback does not replace an authentication failure with a prior radio failure`() {
        assertEquals(CgmFailureClass.AUTH_FAILURE, cgmFailureClass("G7-AUTH-204", true, false, DirectConnectResult.NO_CALLBACK))
    }

    @Test fun `notification payload is copied before asynchronous delivery`() {
        val platformBuffer = byteArrayOf(1, 2, 3)

        val delivered = copyCgmNotificationValue(platformBuffer)
        platformBuffer[0] = 9

        assertTrue(delivered.contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test fun `registry permits exactly one active GATT generation`() {
        CgmGattGenerationRegistry.resetForTest()
        val first = CgmGattGenerationRegistry.acquire(1)
        val second = CgmGattGenerationRegistry.acquire(2)
        assertFalse(CgmGattGenerationRegistry.isActive(first))
        assertTrue(CgmGattGenerationRegistry.isActive(second))
        assertTrue(second.generation > first.generation)
        CgmGattGenerationRegistry.invalidate(second)
    }

    @Test fun `known candidate without first reading retains initial pairing deadline`() {
        val state =
            CgmPersistedState(
                sensor = CgmSensor("new-sensor", deviceAddress = "AA:BB:CC:DD:EE:FF"),
            )

        assertEquals(
            CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS + 2L * 60_000L,
            collectorAttemptDeadlineMs(state),
        )
    }

    @Test fun `stored key is not replayed when Android bond is absent`() {
        val key = byteArrayOf(1, 2, 3)

        assertEquals(null, usableCgmSharedKey(key, BluetoothDevice.BOND_NONE))
        assertTrue(usableCgmSharedKey(key, BluetoothDevice.BOND_BONDING)!!.contentEquals(key))
        assertTrue(usableCgmSharedKey(key, BluetoothDevice.BOND_BONDED)!!.contentEquals(key))
        assertTrue(usableCgmSharedKey(key, null)!!.contentEquals(key))
        assertEquals(null, usableCgmSharedKey(null, BluetoothDevice.BOND_NONE))
        assertTrue(shouldResumeCgmPairing(key, BluetoothDevice.BOND_NONE))
        assertFalse(shouldResumeCgmPairing(key, BluetoothDevice.BOND_BONDING))
        assertFalse(shouldResumeCgmPairing(key, BluetoothDevice.BOND_BONDED))
        assertFalse(shouldResumeCgmPairing(null, BluetoothDevice.BOND_NONE))
    }

    @Test fun `gatt disconnect or auth error never removes platform bond`() {
        assertFalse(shouldUseFallbackDiscovery(CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT, "AA:BB:CC:DD:EE:FF", fallbackUsed = true, recoverable = true))
    }

    @Test fun `unconfirmed candidate address is not saved as confirmed sensor identity`() {
        val unconfirmedState = CgmPersistedState(sensor = CgmSensor("s1"), unconfirmedCandidateAddress = "AA:BB:CC:DD:EE:FF")
        assertFalse(hasEstablishedCgmSensorSession(unconfirmedState))
        assertNull(unconfirmedState.sensor?.deviceAddress)
    }

    @Test fun `authenticated address anchors an addressless sensor change`() {
        val sensor = CgmSensor("new-sensor", sessionId = "new-session")

        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            restoreAuthenticatedCgmAddress(sensor, "AA:BB:CC:DD:EE:FF").deviceAddress,
        )
    }

    @Test fun `authenticated address never replaces an established sensor address`() {
        val sensor =
            CgmSensor(
                "active-sensor",
                sessionId = "active-session",
                deviceAddress = "11:22:33:44:55:66",
            )

        assertEquals(
            "11:22:33:44:55:66",
            restoreAuthenticatedCgmAddress(sensor, "AA:BB:CC:DD:EE:FF").deviceAddress,
        )
    }

    @Test fun `missing authenticated address leaves sensor discovery open`() {
        val sensor = CgmSensor("new-sensor", sessionId = "new-session")

        assertEquals(sensor, restoreAuthenticatedCgmAddress(sensor, null))
        assertEquals(sensor, restoreAuthenticatedCgmAddress(sensor, ""))
    }

    @Test fun `bonding waits through asynchronous initial bond none state`() {
        assertEquals(
            CgmBondWaitDecision.KEEP_WAITING,
            cgmBondWaitDecision(BluetoothDevice.BOND_NONE, observedBonding = false),
        )
        assertEquals(
            CgmBondWaitDecision.KEEP_WAITING,
            cgmBondWaitDecision(BluetoothDevice.BOND_BONDING, observedBonding = false),
        )
        assertEquals(
            CgmBondWaitDecision.BONDED,
            cgmBondWaitDecision(BluetoothDevice.BOND_BONDED, observedBonding = true),
        )
    }

    @Test fun `bonding none is terminal only after bonding was observed`() {
        assertEquals(
            CgmBondWaitDecision.FAILED,
            cgmBondWaitDecision(BluetoothDevice.BOND_NONE, observedBonding = true),
        )
    }

    @Test fun `direct connect callbacks retain actionable platform outcomes`() {
        assertEquals(
            DirectConnectResult.SUCCESS,
            classifyDirectConnectCallback(BluetoothGatt.GATT_SUCCESS, android.bluetooth.BluetoothProfile.STATE_CONNECTED),
        )
        assertEquals(
            DirectConnectResult.STATUS_133,
            classifyDirectConnectCallback(133, android.bluetooth.BluetoothProfile.STATE_DISCONNECTED),
        )
        assertEquals(
            DirectConnectResult.STATUS_19,
            classifyDirectConnectCallback(19, android.bluetooth.BluetoothProfile.STATE_DISCONNECTED),
        )
        assertEquals(
            DirectConnectResult.DISCONNECTED_EARLY,
            classifyDirectConnectCallback(BluetoothGatt.GATT_SUCCESS, android.bluetooth.BluetoothProfile.STATE_DISCONNECTED),
        )
        assertEquals(
            DirectConnectResult.OTHER_STATUS,
            classifyDirectConnectCallback(8, android.bluetooth.BluetoothProfile.STATE_DISCONNECTED),
        )
    }

    @Test fun `radio degraded mode starts only with third consecutive complete fallback miss`() {
        val attempts =
            listOf(
                CollectorDiagnosticAttempt(3, 3, classification = CollectorCycleClassification.FALLBACK_SCAN_FAILED),
                CollectorDiagnosticAttempt(2, 2, classification = CollectorCycleClassification.FALLBACK_SCAN_FAILED),
                CollectorDiagnosticAttempt(1, 1, classification = CollectorCycleClassification.SUCCESS_FRESH),
            )
        assertEquals(2, consecutiveRadioFailures(attempts, 4))
        assertEquals(RADIO_DEGRADED_CLUSTER_THRESHOLD, 1 + consecutiveRadioFailures(attempts, 4))
        assertEquals(0, consecutiveRadioFailures(attempts, 2))
    }

    @Test fun `confirmed no callback radio cluster requests one bounded runtime recycle`() {
        val cycle =
            CollectorCycleTiming(
                directConnectResult = DirectConnectResult.NO_CALLBACK,
                fallbackScanUsed = true,
                scanTotalResults = 0,
            )

        assertTrue(
            shouldRecycleCgmRuntime(
                cycle = cycle,
                radioFailureStreak = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                lastRecycleAtEpochMs = null,
                nowEpochMs = 2_000_000L,
            ),
        )
        assertFalse(
            shouldRecycleCgmRuntime(
                cycle = cycle,
                radioFailureStreak = RADIO_DEGRADED_CLUSTER_THRESHOLD + 1,
                lastRecycleAtEpochMs = 1_999_000L,
                nowEpochMs = 2_000_000L,
            ),
        )
    }

    @Test fun `runtime recycle is not used for an ordinary sensor miss`() {
        assertFalse(
            shouldRecycleCgmRuntime(
                cycle =
                    CollectorCycleTiming(
                        directConnectResult = DirectConnectResult.DEVICE_UNAVAILABLE,
                        fallbackScanUsed = true,
                        scanTotalResults = 0,
                    ),
                radioFailureStreak = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                lastRecycleAtEpochMs = null,
                nowEpochMs = 2_000_000L,
            ),
        )
    }

    @Test fun `unrelated scan traffic does not suppress recycle when paired sensor is absent`() {
        val cycle =
            CollectorCycleTiming(
                directConnectResult = DirectConnectResult.NO_CALLBACK,
                fallbackScanUsed = true,
                scanTotalResults = 755,
                scanExactAddressResults = 0,
            )

        assertTrue(
            shouldRecycleCgmRuntime(
                cycle = cycle,
                radioFailureStreak = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                lastRecycleAtEpochMs = null,
                nowEpochMs = 2_000_000L,
            ),
        )
    }

    @Test fun `no callback streak uses durable health instead of alternating attempt shapes`() {
        val health =
            CgmCollectorHealth(
                consecutiveFailures = 8,
                lastFailureClass = CgmFailureClass.DIRECT_NO_CALLBACK,
            )

        assertEquals(9, nextRadioFailureStreak(health, CgmFailureClass.SCAN_RADIO_FAILURE))
    }

    @Test fun `non radio failure starts a new radio streak`() {
        val health =
            CgmCollectorHealth(
                consecutiveFailures = 8,
                lastFailureClass = CgmFailureClass.AUTH_FAILURE,
            )

        assertEquals(1, nextRadioFailureStreak(health, CgmFailureClass.DIRECT_NO_CALLBACK))
    }

    @Test fun `confirmed fallback sensor permits one final bounded status 133 retry`() {
        assertEquals(1, maxGatt133RetriesForCycle(fallbackSensorConfirmed = false))
        assertEquals(2, maxGatt133RetriesForCycle(fallbackSensorConfirmed = true))
    }

    @Test fun `gatt failure after fallback discovery remains part of radio failure cluster`() {
        val attempts =
            listOf(
                CollectorDiagnosticAttempt(
                    attemptId = 3,
                    startedAtEpochMs = 3,
                    classification = CollectorCycleClassification.GATT_CONNECT_FAILED,
                    cycle = CollectorCycleTiming(fallbackScanUsed = true),
                ),
                CollectorDiagnosticAttempt(
                    attemptId = 2,
                    startedAtEpochMs = 2,
                    classification = CollectorCycleClassification.FALLBACK_SCAN_FAILED,
                ),
            )

        assertEquals(2, consecutiveRadioFailures(attempts, currentAttemptId = 4))
    }

    @Test fun `completed scan only miss remains part of degraded radio cluster`() {
        assertTrue(
            isCompleteRadioFailure(
                classification = CollectorCycleClassification.NO_ADVERTISEMENT,
                cycle =
                    CollectorCycleTiming(
                        scanStartedAt = 1_000L,
                        scanEndedAt = 61_000L,
                        scanExactAddressResults = 0,
                    ),
            ),
        )
    }

    @Test fun `initial pairing keeps scanning for up to thirty minutes`() {
        assertEquals(
            CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS,
            cgmScanTimeoutMs(CgmSensor("new-sensor")),
        )
    }

    @Test fun `known sensor reconnect uses shorter targeted scan`() {
        assertEquals(60_000L, CGM_RECONNECT_SCAN_TIMEOUT_MS)
        assertEquals(
            CGM_RECONNECT_SCAN_TIMEOUT_MS,
            cgmScanTimeoutMs(CgmSensor("known-sensor", deviceAddress = "AA:BB:CC:DD:EE:FF")),
        )
    }

    @Test fun `known address direct reconnect is default fast path`() {
        assertTrue(shouldUseDirectReconnect(CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT, "AA:BB:CC:DD:EE:FF"))
        assertFalse(shouldUseDirectReconnect(CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT, null))
        assertFalse(shouldUseDirectReconnect(CgmReconnectStrategy.BOUNDED_SCAN, "AA:BB:CC:DD:EE:FF"))
        assertEquals(15_000L, CGM_FALLBACK_SCAN_TIMEOUT_MS)
    }

    @Test fun `recoverable direct timeout enters fallback discovery only once`() {
        assertTrue(
            shouldUseFallbackDiscovery(
                CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
                "AA:BB:CC:DD:EE:FF",
                fallbackUsed = false,
                recoverable = true,
            ),
        )
        assertFalse(
            shouldUseFallbackDiscovery(
                CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
                "AA:BB:CC:DD:EE:FF",
                fallbackUsed = true,
                recoverable = true,
            ),
        )
        assertFalse(
            shouldUseFallbackDiscovery(
                CgmReconnectStrategy.BOUNDED_SCAN,
                "AA:BB:CC:DD:EE:FF",
                fallbackUsed = false,
                recoverable = true,
            ),
        )
    }

    @Test fun `connect callback timeout enters fallback without wasting another sensor window`() {
        assertFalse(shouldRetryNoCallbackDirectly(CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE, 0, fallbackUsed = false))
        assertFalse(shouldRetryNoCallbackDirectly(CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE, 1, fallbackUsed = false))
        assertFalse(shouldRetryNoCallbackDirectly(CGM_DIRECT_CONNECT_TIMEOUT_ERROR_CODE, 0, fallbackUsed = true))
        assertFalse(shouldRetryNoCallbackDirectly(CGM_GATT_133_ERROR_CODE, 0, fallbackUsed = false))
    }

    @Test fun `operation callback timeout still receives one clean direct retry`() {
        assertTrue(shouldRetryNoCallbackDirectly(CGM_DISCOVERY_CALLBACK_TIMEOUT_ERROR_CODE, 0, fallbackUsed = false))
        assertFalse(shouldRetryNoCallbackDirectly(CGM_DISCOVERY_CALLBACK_TIMEOUT_ERROR_CODE, 1, fallbackUsed = false))
    }

    @Test fun `repeated radio failures temporarily switch known sensor to bounded scan`() {
        val degraded =
            CgmCollectorHealth(
                consecutiveFailures = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                lastFailureClass = CgmFailureClass.DIRECT_NO_CALLBACK,
            )

        assertEquals(
            CgmReconnectStrategy.BOUNDED_SCAN,
            effectiveCgmReconnectStrategy(CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT, degraded),
        )
    }

    @Test fun `known sensor gets a direct probe after three degraded scan windows`() {
        val strategies =
            (RADIO_DEGRADED_CLUSTER_THRESHOLD..RADIO_DEGRADED_CLUSTER_THRESHOLD + 4).map { failures ->
                effectiveCgmReconnectStrategy(
                    CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
                    CgmCollectorHealth(
                        consecutiveFailures = failures,
                        lastFailureClass = CgmFailureClass.SENSOR_NOT_ADVERTISING,
                    ),
                )
            }

        assertEquals(
            listOf(
                CgmReconnectStrategy.BOUNDED_SCAN,
                CgmReconnectStrategy.BOUNDED_SCAN,
                CgmReconnectStrategy.BOUNDED_SCAN,
                CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
                CgmReconnectStrategy.BOUNDED_SCAN,
            ),
            strategies,
        )
    }

    @Test fun `degraded known sensor scan miss can recycle runtime without a direct callback`() {
        val scanOnlyMiss =
            CollectorCycleTiming(
                scanStartedAt = 1_000L,
                scanEndedAt = 61_000L,
                scanTotalResults = 755,
                scanExactAddressResults = 0,
                radioDegradedCluster = true,
            )

        assertTrue(
            shouldRecycleCgmRuntime(
                cycle = scanOnlyMiss,
                radioFailureStreak = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                knownSensorAddress = true,
                lastRecycleAtEpochMs = null,
                nowEpochMs = 2_000_000L,
            ),
        )
        assertFalse(
            shouldRecycleCgmRuntime(
                cycle = scanOnlyMiss.copy(radioDegradedCluster = false),
                radioFailureStreak = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                knownSensorAddress = false,
                lastRecycleAtEpochMs = null,
                nowEpochMs = 2_000_000L,
            ),
        )
    }

    @Test fun `status 133 cluster can recycle runtime after paired sensor fallback miss`() {
        val status133Miss =
            CollectorCycleTiming(
                directConnectResult = DirectConnectResult.STATUS_133,
                fallbackScanUsed = true,
                scanEndedAt = 16_000L,
                scanExactAddressResults = 0,
            )

        assertTrue(
            shouldRecycleCgmRuntime(
                cycle = status133Miss,
                radioFailureStreak = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                lastRecycleAtEpochMs = null,
                nowEpochMs = 2_000_000L,
            ),
        )
    }

    @Test fun `healthy and non radio failures retain configured direct strategy`() {
        assertEquals(
            CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
            effectiveCgmReconnectStrategy(CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT, CgmCollectorHealth()),
        )
        assertEquals(
            CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
            effectiveCgmReconnectStrategy(
                CgmReconnectStrategy.KNOWN_ADDRESS_DIRECT,
                CgmCollectorHealth(
                    consecutiveFailures = RADIO_DEGRADED_CLUSTER_THRESHOLD,
                    lastFailureClass = CgmFailureClass.AUTH_FAILURE,
                ),
            ),
        )
    }

    @Test fun `explicit bounded scan strategy is never overridden`() {
        assertEquals(
            CgmReconnectStrategy.BOUNDED_SCAN,
            effectiveCgmReconnectStrategy(CgmReconnectStrategy.BOUNDED_SCAN, CgmCollectorHealth()),
        )
    }

    @Test fun `known sensor address rejects a different nearby G7`() {
        assertFalse(knownCgmAddressMatches("AA:BB:CC:DD:EE:FF", "11:22:33:44:55:66")!!)
        assertTrue(knownCgmAddressMatches("AA:BB:CC:DD:EE:FF", "aa:bb:cc:dd:ee:ff")!!)
    }

    @Test fun `missing known address leaves initial candidate selection open`() {
        assertEquals(null, knownCgmAddressMatches(null, "11:22:33:44:55:66"))
    }

    @Test fun `non connectable advertisement is never used for GATT`() {
        assertFalse(isConnectableCgmAdvertisement(false))
        assertTrue(isConnectableCgmAdvertisement(true))
    }

    @Test fun `successful stale write callback is ignored instead of rejected`() {
        val expected = UUID.fromString("f8083535-849e-531c-c594-30f1f86a4ea5")
        val stale = UUID.fromString("f8083534-849e-531c-c594-30f1f86a4ea5")

        assertEquals(
            CgmWriteCallbackDisposition.STALE_SUCCESS,
            classifyCgmWriteCallback(expected, stale, BluetoothGatt.GATT_SUCCESS),
        )
    }

    @Test fun `successful callback for expected characteristic completes write`() {
        val expected = UUID.fromString("f8083535-849e-531c-c594-30f1f86a4ea5")

        assertEquals(
            CgmWriteCallbackDisposition.EXPECTED_SUCCESS,
            classifyCgmWriteCallback(expected, expected, BluetoothGatt.GATT_SUCCESS),
        )
    }

    @Test fun `failed callback for expected characteristic is rejected`() {
        val expected = UUID.fromString("f8083535-849e-531c-c594-30f1f86a4ea5")

        assertEquals(
            CgmWriteCallbackDisposition.EXPECTED_FAILURE,
            classifyCgmWriteCallback(expected, expected, BluetoothGatt.GATT_FAILURE),
        )
    }

    @Test fun `failed callback for stale characteristic cannot fail current write`() {
        val expected = UUID.fromString("f8083535-849e-531c-c594-30f1f86a4ea5")
        val stale = UUID.fromString("f8083534-849e-531c-c594-30f1f86a4ea5")

        assertFalse(
            shouldFailCurrentCgmWrite(
                classifyCgmWriteCallback(expected, stale, BluetoothGatt.GATT_FAILURE),
            ),
        )
        assertTrue(
            shouldFailCurrentCgmWrite(
                classifyCgmWriteCallback(expected, expected, BluetoothGatt.GATT_FAILURE),
            ),
        )
    }
}
