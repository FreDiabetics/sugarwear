package app.sugarwear

import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmAuthenticationState
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.sensor.protocol.CgmSessionState
import app.sugarlicious.sensor.protocol.CollectorCycleTiming
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CgmPairingBudgetTest {
    private val setup = CgmPersistedState(collectorEnabled = true, sensor = CgmSensor("setup"), pairingDeadlineEpochMs = 1_020L)

    @Test fun `candidate found just before deadline cannot finish authentication after it`() =
        runBlocking {
            var authenticated = false
            val result =
                runCatching {
                    withinCgmInitialPairingBudget(setup, 1_000L) {
                        delay(80L)
                        authenticated = true
                    }
                }
            assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
            assertFalse(authenticated)
        }

    @Test fun `expired setup does not start GATT work`() =
        runBlocking {
            var started = false
            val result = runCatching { withinCgmInitialPairingBudget(setup, 1_020L) { started = true } }
            assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
            assertFalse(started)
        }

    @Test fun `authentication without a validated live value remains inside the setup deadline`() =
        runBlocking {
            val authenticated =
                setup.copy(
                    sensor = CgmSensor("setup", deviceAddress = "AA:BB:CC:DD:EE:01"),
                    authenticationState = CgmAuthenticationState.AUTHENTICATED,
                )
            var received = false
            val result =
                runCatching {
                    withinCgmInitialPairingBudget(authenticated, 2_000L) {
                        received = true
                    }
                }
            assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
            assertFalse(received)
        }

    @Test fun `validated live session is not timed out by an old setup deadline`() =
        runBlocking {
            val paired = establishedSession()
            var received = false
            withinCgmInitialPairingBudget(paired, 2_000L) {
                delay(30L)
                received = true
            }
            assertTrue(received)
        }

    @Test fun `late authentication and key callbacks are rejected even before timeout timer dispatches`() {
        var committed = false
        val result =
            runCatching {
                requireCgmInitialPairingBudget(setup, 1_020L)
                committed = true
            }
        assertFalse(committed)
        val error = result.exceptionOrNull() as CgmBleException
        assertTrue(error.errorCode == CGM_PAIRING_TIMEOUT_ERROR_CODE && !error.recoverable)
        val authenticated =
            setup.copy(
                sensor = CgmSensor("setup", deviceAddress = "AA:BB:CC:DD:EE:01"),
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
            )
        assertTrue(runCatching { requireCgmInitialPairingBudget(authenticated, 2_000L) }.exceptionOrNull() is CgmBleException)
        requireCgmInitialPairingBudget(establishedSession(), 2_000L)
    }

    @Test fun `reported warmup allows a first reading and one retry past the regular pairing budget`() {
        val start = 1_800_000_000_000L
        val pairingStart = start + 5 * 60_000L
        val regularDeadline = pairingStart + CGM_INITIAL_PAIRING_SCAN_TIMEOUT_MS
        val warmingUp =
            setup.copy(
                pairingStartedAtEpochMs = pairingStart,
                pairingDeadlineEpochMs = regularDeadline,
                sensor = CgmSensor("setup", deviceAddress = "AA:BB:CC:DD:EE:01", sensorStartEpochMs = start, state = CgmSensorState.WARMUP),
            )
        val deadline = start + 40 * 60_000L
        assertEquals(deadline, cgmInitialPairingDeadline(warmingUp))
        requireCgmInitialPairingBudget(ensureCgmPairingAttempt(warmingUp, regularDeadline), regularDeadline)
        assertFalse(ensureCgmPairingAttempt(warmingUp, deadline).collectorEnabled)
    }

    @Test fun `unbonded rejection waits for the next broadcast only once even after process restart`() {
        val pairing = startCgmPairingAttempt(setup, 1_000L)
        val rejection = CgmCollectorError(CGM_AUTH_REJECTED, true, 12_000L, "Kopplung abgelehnt. Sensorcode prüfen.")
        val waiting = cgmCollectorFailureState(pairing, rejection, advertisementFoundAt = 2_000L)
        assertEquals(284_000L, waiting.nextReconnectEpochMs)
        assertEquals(pairing.pairingDeadlineEpochMs, waiting.pairingDeadlineEpochMs)
        assertTrue(waiting.canAutoCollect())
        assertFalse(isTerminalCgmPairingFailure(waiting, 1_000L, 12_000L))
        assertFalse(shouldPostImmediateCollectorAlert(true, requireNotNull(waiting.lastError), waiting.sessionState))
        val progress = cgmPairingProgress(waiting, 1_000L, overviewPairing = true)
        assertTrue(progress.message.startsWith("Kopplung abgelehnt. Neuer Versuch "))
        assertFalse(progress.animate)

        val restored = Json.decodeFromString(CgmPersistedState.serializer(), Json.encodeToString(CgmPersistedState.serializer(), waiting))
        val pending =
            CollectorCycleTiming(
                expectedWindowId = expectedWindowId("setup", "setup", 302_000L),
                expectedReadingEpoch = 302_000L,
                requestedReconnectEpoch = 284_000L,
            )
        assertEquals(pending, cgmStartupSensorWindow(restored, pending, 15_000L, restoringAfterBoot = true))
        val rejectedAgain = cgmCollectorFailureState(restored, rejection.copy(occurredAtEpochMs = 312_000L), 302_000L)
        assertEquals(CgmSessionState.USER_INTERVENTION_REQUIRED, rejectedAgain.sessionState)
        assertFalse(rejectedAgain.canAutoCollect())
        assertEquals(null, rejectedAgain.nextReconnectEpochMs)
        assertEquals(rejection.safeMessage, cgmPairingProgress(rejectedAgain, 1_000L).message)
        assertFalse(startCgmPairingAttempt(rejectedAgain, 320_000L).pairingAuthRetryUsed)
    }

    @Test fun `no extra window for an established sensor a bonded peer or an expired budget`() {
        val pairing = startCgmPairingAttempt(setup, 1_000L)
        val rejection = CgmCollectorError(CGM_AUTH_REJECTED, true, 12_000L, "Kopplung abgelehnt. Sensorcode prüfen.")
        val established = establishedSession().copy(pairingAttemptId = pairing.pairingAttemptId, pairingDeadlineEpochMs = pairing.pairingDeadlineEpochMs)
        assertFalse(cgmCollectorFailureState(established, rejection, 2_000L).canAutoCollect())
        assertFalse(cgmCollectorFailureState(pairing, rejection.copy(recoverable = false), 2_000L).canAutoCollect())
        assertFalse(cgmCollectorFailureState(pairing.copy(pairingDeadlineEpochMs = 302_000L), rejection, 2_000L).canAutoCollect())
        assertFalse(cgmCollectorFailureState(pairing.copy(pairingAttemptId = null), rejection, 2_000L).canAutoCollect())
    }

    private fun establishedSession(): CgmPersistedState =
        setup.copy(
            sensor = CgmSensor("setup", "setup", deviceAddress = "AA:BB:CC:DD:EE:01"),
            authenticationState = CgmAuthenticationState.AUTHENTICATED,
            lastReading =
                CgmReading(
                    id = "live",
                    source = DataSourceId.DEXCOM_G7_WATCH,
                    sensorId = "setup",
                    sessionId = "setup",
                    glucoseMgDl = 123.0,
                    timestampEpochMs = 1_500L,
                    receivedAtEpochMs = 1_500L,
                    status = CgmReadingStatus.VALID,
                ),
        )
}
