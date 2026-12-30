package app.sugarwear

import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmAuthenticationState
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CgmPairingViewModelTest {
    @Test fun `external detach clears old pairing and waits for explicit connect`() =
        runTest {
            val vm = SensorConnectionViewModel(Commands(), scope = backgroundScope)
            vm.open(CgmPairingScreenStep.CONNECTING)
            vm.editCode("0123")
            vm.requestOpen()

            vm.resetAfterExternalUnlink()
            vm.sensorChanged(CgmPersistedState())
            assertEquals(CgmPairingUiState(), vm.state.value)

            vm.requestOpen()
            vm.sensorChanged(CgmPersistedState())
            assertEquals(CgmPairingScreenStep.ENTER_CODE, vm.state.value.step)
        }

    @Test fun `failed code correction never presents a fresh search as detached`() =
        runTest {
            val commands =
                object : CgmPairingCommands {
                    override suspend fun releaseOwnership() = Unit

                    override suspend fun connect(code: String) = Unit

                    override suspend fun unlink(removeBond: Boolean) = false
                }
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open(CgmPairingScreenStep.CONNECTING)
            vm.correctCode()
            runCurrent()
            assertNull(vm.state.value.effect)
            assertTrue(vm.state.value.unlinkFailed)
            assertFalse(vm.state.value.offerStop)
            assertEquals(CgmPairingScreenStep.CONNECTING, vm.state.value.step)
            assertFalse(vm.start("5678"))
        }

    @Test fun `correcting code invalidates old consent and waits for confirmed unlink`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open()
            vm.start("0123")
            runCurrent()
            val oldToken = checkNotNull(vm.state.value.effect).token
            vm.correctCode()
            runCurrent()
            vm.accessReady(oldToken)
            assertNull(vm.state.value.effect)
            runCurrent()
            assertEquals(listOf("release", "unlink"), commands.calls)
            assertEquals(listOf(false), commands.removeBondRequests)
            assertEquals(CgmPairingScreenStep.ENTER_CODE, vm.state.value.step)
            assertEquals("", vm.state.value.draft)
            assertFalse(vm.state.value.offerStop)
            assertTrue(vm.start("5678"))
        }

    @Test fun `submitted code remains visible after connect command completes`() =
        runTest {
            val vm = SensorConnectionViewModel(Commands(), scope = backgroundScope)
            vm.open()
            vm.start("0123")
            runCurrent()
            vm.accessReady(checkNotNull(vm.state.value.effect).token)
            runCurrent()
            assertEquals("0123", vm.state.value.draft)
        }

    @Test fun `restored success retains existing three second dismissal`() =
        runTest {
            val vm = SensorConnectionViewModel(Commands(), scope = backgroundScope)
            vm.open(CgmPairingScreenStep.CONNECTED)
            runCurrent()
            advanceTimeBy(3_000)
            runCurrent()
            assertNull(vm.state.value.step)
        }

    @Test fun `presentation clock stops while window is not visible`() =
        runTest {
            val vm = SensorConnectionViewModel(Commands(), scope = backgroundScope, clock = { testScheduler.currentTime })
            vm.open(CgmPairingScreenStep.CONNECTING, 0L)
            vm.setVisible(true)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(1_000L, vm.state.value.now)
            vm.setVisible(false)
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(1_000L, vm.state.value.now)
        }

    @Test fun `start is single flight and consent precedes connect`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope, clock = { testScheduler.currentTime }, sdkInt = 36)
            vm.open()
            vm.start("1234")
            vm.start("1234")
            runCurrent()
            assertEquals(listOf("release"), commands.calls)
            val effect = vm.state.value.effect as CgmPairingEffect.Access
            vm.accessReady(effect.token)
            runCurrent()
            assertEquals(listOf("release", "connect"), commands.calls)
            assertEquals(CgmPairingScreenStep.CONNECTING, vm.state.value.step)
            assertFalse(vm.state.value.startInFlight)
        }

    @Test fun `cancelled consent cannot start collector through late callbacks`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open()
            vm.start("1234")
            runCurrent()
            val token = checkNotNull(vm.state.value.effect).token
            vm.cancelPendingAccess()
            vm.accessReady(token)
            vm.accessFailed(token, "late")
            runCurrent()
            assertEquals(CgmPairingScreenStep.ENTER_CODE, vm.state.value.step)
            assertEquals("", vm.state.value.draft)
            assertEquals(listOf("release"), commands.calls)
            assertNull(vm.state.value.failureMessage)
        }

    @Test fun `platform recreation invalidates old callbacks and retains pending request`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open()
            vm.start("1234")
            runCurrent()
            val old = checkNotNull(vm.state.value.effect).token
            vm.platformDetached()
            val current = checkNotNull(vm.state.value.effect).token
            assertNotEquals(old, current)
            vm.accessFailed(old, "old window")
            assertNull(vm.state.value.failureMessage)
            vm.accessReady(current)
            runCurrent()
            assertEquals(listOf("release", "connect"), commands.calls)
        }

    @Test fun `validated live value completes pairing without redundant bond gate`() =
        runTest {
            val vm =
                SensorConnectionViewModel(
                    Commands(),
                    scope = backgroundScope,
                    clock = { testScheduler.currentTime },
                    sdkInt = 36,
                )
            vm.open(CgmPairingScreenStep.CONNECTING, 0L)
            vm.sensorChanged(connected())
            runCurrent()

            assertEquals(CgmPairingScreenStep.CONNECTED, vm.state.value.step)
            assertNull(vm.state.value.effect)
            assertTrue(vm.state.value.bondReady)

            advanceTimeBy(2_999)
            runCurrent()
            assertEquals(CgmPairingScreenStep.CONNECTED, vm.state.value.step)
            advanceTimeBy(1)
            runCurrent()
            assertNull(vm.state.value.step)
        }

    @Test fun `only the first authenticated live reading requests a removal association without blocking success`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope, sdkInt = 37)
            vm.open(CgmPairingScreenStep.CONNECTING)
            val sensor = connected().copy(collectorEnabled = true, authenticationState = CgmAuthenticationState.AUTHENTICATED)
            vm.sensorChanged(sensor.copy(lastReading = null))
            assertNull(vm.state.value.effect)
            vm.sensorChanged(sensor)
            val request = vm.state.value.effect as CgmPairingEffect.AssociateSensor
            assertEquals(sensor.sensor?.deviceAddress, request.address)
            assertEquals(CgmPairingScreenStep.CONNECTED, vm.state.value.step)
            vm.sensorChanged(sensor)
            assertEquals(request, vm.state.value.effect)
            vm.associationFinished(request.token)
            vm.sensorChanged(sensor)
            assertNull(vm.state.value.effect)
            assertEquals(CgmPairingScreenStep.CONNECTED, vm.state.value.step)
            assertTrue(commands.calls.isEmpty())
        }

    @Test fun `access denial returns to code without running connect`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open()
            vm.start("1234")
            runCurrent()
            vm.accessFailed(checkNotNull(vm.state.value.effect).token, "denied")
            assertEquals(CgmPairingScreenStep.ENTER_CODE, vm.state.value.step)
            assertEquals("denied", vm.state.value.failureMessage)
            assertEquals(listOf("release"), commands.calls)
        }

    @Test fun `failed disconnect stays visible when the caller requested close`() =
        runTest {
            val commands =
                object : CgmPairingCommands {
                    override suspend fun releaseOwnership() = Unit

                    override suspend fun connect(code: String) = Unit

                    override suspend fun unlink(removeBond: Boolean): Boolean = false
                }
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open()
            vm.unlink(closePairing = true)
            runCurrent()
            assertNull(vm.state.value.effect)
            assertTrue(vm.state.value.unlinkFailed)
            assertNotNull(vm.state.value.step)
        }

    @Test fun `unlink is single flight and result is explicit`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.unlink()
            vm.unlink()
            runCurrent()
            assertNull(vm.state.value.effect)
            assertTrue(vm.state.value.unlinkCompleted)
            assertEquals(listOf("unlink"), commands.calls)
            assertEquals(listOf(true), commands.removeBondRequests)
            assertFalse(vm.state.value.unlinkInFlight)
            assertFalse(vm.state.value.unlinkFailed)
        }

    @Test fun `retry detaches failed setup before reconnecting with submitted code`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open()
            vm.start("1234")
            runCurrent()
            vm.accessReady(checkNotNull(vm.state.value.effect).token)
            runCurrent()
            vm.sensorChanged(CgmPersistedState(sensor = CgmSensor("failed-setup")))
            vm.retry()
            runCurrent()
            assertEquals(listOf("release", "connect", "unlink", "release"), commands.calls)
            assertEquals(listOf(false), commands.removeBondRequests)
            vm.accessReady(checkNotNull(vm.state.value.effect).token)
            runCurrent()
            assertEquals(listOf("release", "connect", "unlink", "release", "connect"), commands.calls)
            assertEquals("1234", vm.state.value.draft)
        }

    @Test fun `retry after recreation clears failed setup before accepting code`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open(CgmPairingScreenStep.CONNECTING)
            vm.sensorChanged(CgmPersistedState(sensor = CgmSensor("failed-setup")))
            vm.retry()
            runCurrent()
            assertEquals(listOf("unlink"), commands.calls)
            assertEquals(CgmPairingScreenStep.ENTER_CODE, vm.state.value.step)
            assertTrue(vm.start("1234"))
        }

    @Test fun `retry must not detach a sensor with a valid live session`() =
        runTest {
            val commands = Commands()
            val vm = SensorConnectionViewModel(commands, scope = backgroundScope)
            vm.open(CgmPairingScreenStep.CONNECTING)
            vm.sensorChanged(connected())
            vm.retry()
            runCurrent()
            assertTrue(commands.calls.isEmpty())
        }

    private class Commands : CgmPairingCommands {
        val calls = mutableListOf<String>()
        val removeBondRequests = mutableListOf<Boolean>()

        override suspend fun releaseOwnership() {
            calls += "release"
        }

        override suspend fun connect(code: String) {
            calls += "connect"
        }

        override suspend fun unlink(removeBond: Boolean): Boolean {
            calls += "unlink"
            removeBondRequests += removeBond
            return true
        }
    }

    private fun connected() =
        CgmPersistedState(
            sensor = CgmSensor("sensor", deviceAddress = "AA:BB:CC:DD:EE:FF"),
            lastReading =
                CgmReading(
                    id = "sample",
                    source = DataSourceId.DEXCOM_G7_WATCH,
                    sensorId = "sensor",
                    sessionId = "sensor",
                    glucoseMgDl = 120.0,
                    timestampEpochMs = 1,
                    receivedAtEpochMs = 1,
                    status = CgmReadingStatus.VALID,
                ),
        )
}
