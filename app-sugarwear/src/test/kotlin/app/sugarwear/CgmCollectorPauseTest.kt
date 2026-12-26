package app.sugarwear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSessionManager
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmCollectorPauseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store by lazy { CgmSensorStateStore(context) }
    private val active =
        CgmPersistedState(
            sensor = CgmSensor("sensor-a", "session-a", "DXCM12", deviceAddress = "AA:BB:CC:DD:EE:FF"),
            collectorEnabled = true,
            nextReconnectEpochMs = 2_000_000L,
        )

    @Before fun reset() {
        store.save(active)
        CgmAlertPolicyStore.setLocalEnabled(context, false)
    }

    @Test fun `late collector snapshots cannot reactivate paused sensor`() {
        val beforePause = store.read()
        val paused = CgmSessionManager(beforePause).stop()
        store.save(paused)
        assertFalse(CgmSensorStateStore(context).saveFromCollector(beforePause))
        assertEquals(paused, store.read())
        assertEquals(beforePause.sensor, store.read().sensor)
        assertEquals(beforePause.lastReading, store.read().lastReading)
        assertEquals(beforePause.authenticationState, store.read().authenticationState)
        assertNull(store.read().nextReconnectEpochMs)
    }

    @Test fun `pre pause callback cannot write after an explicit resume`() {
        val beforePause = store.read()
        val oldGeneration = store.collectorGeneration()
        store.save(CgmSessionManager(beforePause).stop())
        val resumed = CgmSessionManager(store.read()).startCollector()
        store.save(resumed)
        assertTrue(store.read().collectorEnabled)
        assertFalse(store.saveFromCollector(beforePause, oldGeneration))
        assertEquals(resumed, store.read())
        assertTrue(store.saveFromCollector(resumed, store.collectorGeneration()))
    }

    @Test fun `unlink from pause or scheduled reconnect rejects old callbacks after replacement`() {
        for (before in listOf(active, CgmSessionManager(active).stop())) {
            store.save(before)
            val oldGeneration = store.collectorGeneration()
            val result = unlinkCgmSensor(context, CgmBondRemover { _, _ -> CgmBondRemovalStatus.FAILED })
            assertTrue(result.detached)
            val reopened = CgmSensorStateStore(context)
            CgmCollectorService.resumeEnabled(context, restoringAfterBoot = true)
            assertNull(reopened.read().sensor)
            assertNull(reopened.read().nextReconnectEpochMs)
            val replacement = moveCgmSensorToThisWatch(context, "5678", saveSetup = {})
            reopened.save(CgmSessionManager(reopened.read()).startCollector())
            assertFalse(reopened.saveFromCollector(before, oldGeneration))
            assertEquals(replacement.sessionId, reopened.read().sensor?.sessionId)
        }
    }

    @Test fun `automatic source and recovery cannot enable intentional pause`() {
        val now = System.currentTimeMillis()
        val reading =
            CgmReading(
                id = "last-valid-reading",
                source = DataSourceId.DEXCOM_G7_WATCH,
                sensorId = "sensor-a",
                sessionId = "session-a",
                glucoseMgDl = 110.0,
                timestampEpochMs = now,
                receivedAtEpochMs = now,
            )
        store.save(CgmSessionManager(active.copy(lastReading = reading)).stop())
        CgmCollectorService.resumeEnabled(context, restoringAfterBoot = true)
        assertFalse(store.read().collectorEnabled)
        assertEquals(CgmStatusPillState.PAUSED, deriveCgmStatusPillState(store.read(), true))
        org.junit.Assert.assertNull(initialCgmPairingScreenStep(store.read()))
    }

    @Test fun `rejected authentication cancels staged recovery and survives automatic restarts`() {
        val now = System.currentTimeMillis()
        val reading = CgmReading("live", DataSourceId.DEXCOM_G7_WATCH, "sensor-a", "session-a", 110.0, now, now)
        val connected = active.copy(lastReading = reading)
        store.save(connected)
        CgmReconnectAlarmScheduler.scheduleRequested(context, now + 60_000L)
        val rejected = CgmSessionManager(connected).failure(CgmCollectorError("G7-AUTH-211", false, now, "rejected"))
        store.save(rejected)

        val held = enforceCgmCollectorEligibility(context, now, credentialsPresent = true)
        CgmCollectorService.resumeEnabled(context, restoringAfterBoot = true)
        assertTrue(held.collectorEnabled)
        assertEquals(rejected, store.read())
        assertNull(CgmCollectorDiagnosticStore(context).pendingScheduledCycle())
        assertNull(CgmReconnectAlarmScheduler.ensureCollectorSchedule(context, held, now))
        assertEquals(CgmRuntimeHealth.INACTIVE, assessCgmRuntime(held, null, null, false, true, now).health)
        assertTrue(CgmSessionManager(held).stop().let { CgmSessionManager(it).startCollector() }.canAutoCollect())
    }

    @Test fun `repeated missing bond confirmation stops automatic attempts at the recovery limit`() {
        val now = System.currentTimeMillis()
        val manager = CgmSessionManager(active)
        val error = CgmCollectorError("G7-AUTH-209", true, now, "bond not confirmed")
        repeat(9) { assertTrue(manager.failure(error).canAutoCollect()) }
        val held = manager.failure(error)
        assertFalse(held.canAutoCollect())
        assertNull(held.nextReconnectEpochMs)
        assertTrue(manager.failure(error.copy(code = "G7-GATT-133")).canAutoCollect())
    }

    @Test fun `late scheduling is rejected while paused`() {
        store.save(CgmSessionManager(active).stop())
        var cancelled = false
        try {
            CgmReconnectAlarmScheduler.scheduleRequested(context, System.currentTimeMillis() + 60_000L)
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertFalse(store.read().collectorEnabled)
    }

    @Test fun `source alarm policy cannot restore alarms while paused`() {
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        assertTrue(CgmAlertPolicyStore.alarmsEnabled(context))
        store.save(CgmSessionManager(active).stop())
        assertFalse(CgmAlertPolicyStore.alarmsEnabled(context))
        store.save(CgmSessionManager(store.read()).startCollector())
        assertTrue(CgmAlertPolicyStore.alarmsEnabled(context))
    }
}
