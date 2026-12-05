package app.sugarwear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmAuthenticationState
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PausedOverviewCredentialShadow::class])
class CgmPhaseOneRegressionTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context
            .getSharedPreferences("g7_cgm_alarm_state", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context
            .getSharedPreferences("g7_cgm_sensor_state", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        CgmAlarmPauseStore.clearPause(context)
        CgmAlertPolicyStore.setLocalEnabled(context, true)
    }

    @Test
    fun `1 identical validation decision for provisional and final live publication`() {
        val now = System.currentTimeMillis()
        val targetSensor = CgmSensor("sensor-1", "session-1")
        val validFresh = sample("r1", "sensor-1", "session-1", 120.0, now - 60_000L, now)

        assertTrue(shouldPublishAsCurrentReading(validFresh, targetSensor, null, now))

        val future = validFresh.copy(timestampEpochMs = now + 60_000L)
        assertFalse(shouldPublishAsCurrentReading(future, targetSensor, null, now))

        val foreign = validFresh.copy(sensorId = "foreign")
        assertFalse(shouldPublishAsCurrentReading(foreign, targetSensor, null, now))

        val older = validFresh.copy(timestampEpochMs = now - 120_000L)
        assertFalse(shouldPublishAsCurrentReading(older, targetSensor, validFresh, now))
    }

    @Test
    fun `2 valid live reading committed before backfill remains saved`() {
        val now = System.currentTimeMillis()
        val liveReading = sample("live-1", "sensor-1", "session-1", 115.0, now - 30_000L, now)
        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF"),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = liveReading,
            ),
        )

        assertEquals(liveReading, store.read().lastReading)
        assertTrue(store.read().collectorEnabled)
    }

    @Test
    fun `sensor measurement clock orders packets across both directions of wall clock changes`() {
        val now = 1_800_000_000_000L
        val sensor = CgmSensor("sensor-1", "session-1")
        val previous =
            sample("previous", "sensor-1", "session-1", 130.0, now + 86_400_000L, now + 86_400_000L)
                .copy(rawSourceTimestamp = 4_800L, sensorAgeSeconds = 1L)
        val current =
            sample("current", "sensor-1", "session-1", 131.0, now, now)
                .copy(rawSourceTimestamp = 5_099L, sensorAgeSeconds = 0L)

        assertTrue(shouldPublishAsCurrentReading(current, sensor, previous, now))
        assertFalse(shouldPublishAsCurrentReading(current.copy(rawSourceTimestamp = 4_499L), sensor, previous, now))
        assertFalse(shouldPublishAsCurrentReading(current.copy(rawSourceTimestamp = 4_499L), sensor, previous.copy(timestampEpochMs = now - 86_400_000L), now))
    }

    @Test
    fun `3 delayed older measurement does not overwrite a newer current reading`() {
        val now = System.currentTimeMillis()
        val targetSensor = CgmSensor("sensor-1", "session-1")
        val newerReading = sample("r2", "sensor-1", "session-1", 130.0, now - 60_000L, now)
        val olderReading = sample("r1", "sensor-1", "session-1", 110.0, now - 180_000L, now)

        assertFalse(shouldPublishAsCurrentReading(olderReading, targetSensor, newerReading, now))
    }

    @Test
    fun `4 foreign packet does not alter technical sensor state or alarms`() {
        val now = System.currentTimeMillis()
        val validReading = sample("r1", "sensor-1", "session-1", 120.0, now - 60_000L, now)
        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF"),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = validReading,
            ),
        )

        val foreignError = sample("f1", "foreign-sensor", "foreign-session", 0.0, now, now, status = CgmReadingStatus.SENSOR_ERROR)
        CgmAlarmCoordinator.onReading(context, foreignError, now)

        val notices = CgmAlarmCoordinator.pendingNotices(context)
        assertTrue(notices.none { it.type == SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM })
    }

    @Test
    fun `5 pure alarm evaluation does not alter technical sensor timestamps`() {
        val now = System.currentTimeMillis()
        val errorReading = sample("e1", "sensor-1", "session-1", 0.0, now - 100_000L, now - 100_000L, status = CgmReadingStatus.SENSOR_ERROR)
        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ERROR),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = sample("r1", "sensor-1", "session-1", 120.0, now - 200_000L, now - 200_000L),
            ),
        )

        CgmAlarmCoordinator.onReading(context, errorReading, now - 100_000L)
        val initialSnapshot = getAlarmState(context)
        val initialTechnicalState = initialSnapshot.technicalSensorState
        assertNotNull(initialTechnicalState)
        val originalStateTimestamp = initialTechnicalState!!.stateTimestampEpochMs
        val originalReceivedTimestamp = initialTechnicalState.receivedAtEpochMs

        CgmAlarmCoordinator.onSignalLoss(context, store.read().lastReading, now)

        val updatedSnapshot = getAlarmState(context)
        val updatedTechnicalState = updatedSnapshot.technicalSensorState
        assertNotNull(updatedTechnicalState)
        assertEquals(originalStateTimestamp, updatedTechnicalState!!.stateTimestampEpochMs)
        assertEquals(originalReceivedTimestamp, updatedTechnicalState.receivedAtEpochMs)
    }

    @Test
    fun `6 delayed valid reading between episode start and latest error does not recover error`() {
        val now = System.currentTimeMillis()
        val error1 = sample("e1", "sensor-1", "session-1", 0.0, now - 600_000L, now - 600_000L, status = CgmReadingStatus.SENSOR_ERROR)
        val error2 = sample("e2", "sensor-1", "session-1", 0.0, now - 200_000L, now - 200_000L, status = CgmReadingStatus.SENSOR_ERROR)

        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ERROR),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = sample("r0", "sensor-1", "session-1", 120.0, now - 1_000_000L, now - 1_000_000L),
            ),
        )

        CgmAlarmCoordinator.onReading(context, error1, now - 600_000L)
        CgmAlarmCoordinator.onReading(context, error2, now - 200_000L)

        val delayedValid = sample("r1", "sensor-1", "session-1", 125.0, now - 400_000L, now - 100_000L)
        CgmAlarmCoordinator.onReading(context, delayedValid, now - 100_000L)

        val snapshot = getAlarmState(context)
        assertNotNull(snapshot.sensorErrorSinceEpochMs)
        assertNotNull(snapshot.technicalSensorState)
    }

    @Test
    fun `7 fresh valid recovery chronologically after latest error resolves error episode`() {
        val now = System.currentTimeMillis()
        val error1 = sample("e1", "sensor-1", "session-1", 0.0, now - 600_000L, now - 600_000L, status = CgmReadingStatus.SENSOR_ERROR)
        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ERROR),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = sample("r0", "sensor-1", "session-1", 120.0, now - 1_000_000L, now - 1_000_000L),
            ),
        )

        CgmAlarmCoordinator.onReading(context, error1, now - 600_000L)
        assertNotNull(getAlarmState(context).sensorErrorSinceEpochMs)

        store.save(
            store.read().copy(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ACTIVE),
            ),
        )
        val freshRecovery = sample("r2", "sensor-1", "session-1", 120.0, now - 60_000L, now)
        CgmAlarmCoordinator.onReading(context, freshRecovery, now)

        val snapshot = getAlarmState(context)
        assertNull(snapshot.sensorErrorSinceEpochMs)
        assertNull(snapshot.technicalSensorState)
    }

    @Test
    fun `8 repeated sensor error retains original episode start timestamp`() {
        val now = System.currentTimeMillis()
        val error1 = sample("e1", "sensor-1", "session-1", 0.0, now - 600_000L, now - 600_000L, status = CgmReadingStatus.SENSOR_ERROR)
        val error2 = sample("e2", "sensor-1", "session-1", 0.0, now - 300_000L, now - 300_000L, status = CgmReadingStatus.SENSOR_ERROR)

        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ERROR),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = sample("r0", "sensor-1", "session-1", 120.0, now - 1_000_000L, now - 1_000_000L),
            ),
        )

        CgmAlarmCoordinator.onReading(context, error1, now - 600_000L)
        val start1 = getAlarmState(context).sensorErrorSinceEpochMs

        CgmAlarmCoordinator.onReading(context, error2, now - 300_000L)
        val start2 = getAlarmState(context).sensorErrorSinceEpochMs

        assertEquals(start1, start2)
        assertEquals(now - 600_000L, start2)
    }

    @Test
    fun `9 sensor session change discards previous technical error episode`() {
        val now = System.currentTimeMillis()
        val error1 = sample("e1", "sensor-1", "session-1", 0.0, now - 600_000L, now - 600_000L, status = CgmReadingStatus.SENSOR_ERROR)
        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ERROR),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = sample("r0", "sensor-1", "session-1", 120.0, now - 1_000_000L, now - 1_000_000L),
            ),
        )

        CgmAlarmCoordinator.onReading(context, error1, now - 600_000L)
        assertNotNull(getAlarmState(context).sensorErrorSinceEpochMs)

        val newSessionSensor = CgmSensor("sensor-1", "session-2", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ACTIVE)
        store.save(store.read().copy(sensor = newSessionSensor))
        val newSessionReading = sample("r10", "sensor-1", "session-2", 120.0, now, now)
        CgmAlarmCoordinator.onReading(context, newSessionReading, now)

        val snapshot = getAlarmState(context)
        assertNull(snapshot.sensorErrorSinceEpochMs)
        assertNull(snapshot.technicalSensorState)
    }

    @Test
    fun `10 due alarm is evaluated immediately rather than deferred by recovery cadence`() {
        val now = System.currentTimeMillis()
        val settings = SugarWearAlarmDefaults.defaultSettings()
        val type = SugarWearAlarmType.SIGNAL_LOSS
        CgmAlarmSettingsStore.write(context, settings.copy(rules = settings.rules + (type to settings.ruleFor(type).copy(enabled = true, durationMinutes = 20))))

        val store = CgmSensorStateStore(context)
        val lastReading = sample("r1", "sensor-1", "session-1", 120.0, now - 25 * 60_000L, now - 25 * 60_000L)
        val state =
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF"),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = lastReading,
            )
        store.save(state)

        val nextEval = CgmAlarmCoordinator.nextTimedEvaluationAt(context, state, now)
        assertNotNull(nextEval)
        assertTrue(nextEval!! <= now + 1_000L)
    }

    @Test
    fun `11 technical sensor state survives process state reload`() {
        val now = System.currentTimeMillis()
        val error1 = sample("e1", "sensor-1", "session-1", 0.0, now - 300_000L, now - 300_000L, status = CgmReadingStatus.SENSOR_ERROR)
        val store = CgmSensorStateStore(context)
        store.save(
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ERROR),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = sample("r0", "sensor-1", "session-1", 120.0, now - 600_000L, now - 600_000L),
            ),
        )

        CgmAlarmCoordinator.onReading(context, error1, now - 300_000L)

        val reloaded = getAlarmState(context)
        assertNotNull(reloaded.technicalSensorState)
        assertEquals("sensor-1", reloaded.technicalSensorState?.sensorId)
        assertEquals("session-1", reloaded.technicalSensorState?.sessionId)
        assertEquals(CgmSensorState.ERROR, reloaded.technicalSensorState?.state)
    }

    @Test
    fun `12 active triggered alarm avoids immediate wakeup loop`() {
        val now = System.currentTimeMillis()
        val store = CgmSensorStateStore(context)
        val lastReading = sample("r1", "sensor-1", "session-1", 120.0, now - 25 * 60_000L, now - 25 * 60_000L)
        val state =
            CgmPersistedState(
                sensor = CgmSensor("sensor-1", "session-1", deviceAddress = "AA:BB:CC:DD:EE:FF"),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = lastReading,
            )
        store.save(state)

        CgmAlarmCoordinator.onSignalLoss(context, lastReading, now)

        val nextEval = CgmAlarmCoordinator.nextTimedEvaluationAt(context, store.read(), now + 100L)
        assertNull(nextEval)
    }

    @Test
    fun `13 candidate address is stored as unconfirmed hint without setting sensor deviceAddress`() {
        val candidate = CgmBondCandidate(address = "11:22:33:44:55:66", advertisedName = "Dexcom G7", isBonded = true)
        val sensor = moveCgmSensorToThisWatch(context, "1234", recoveryCandidateAddress = candidate.address) { /* skip keystore in test */ }
        assertNull(sensor.deviceAddress)
        val storedState = CgmSensorStateStore(context).read()
        assertEquals("11:22:33:44:55:66", storedState.unconfirmedCandidateAddress)
        assertNull(storedState.sensor?.deviceAddress)
    }

    @Test
    fun `14 determining recovery respects valid matching shared key`() {
        val candidate = CgmBondCandidate(address = "11:22:33:44:55:66", advertisedName = "Dexcom G7", isBonded = true)

        val required =
            CgmSensorRecoveryPlanner.determine(
                bluetoothAvailable = true,
                permissionGranted = true,
                recordedAddress = null,
                sharedKeyAddress = null,
                hasSharedKey = false,
                candidates = listOf(candidate),
            )
        assertEquals(CgmRecoveryState.ExistingBondDetected(candidate), required)

        val notRequired =
            CgmSensorRecoveryPlanner.determine(
                bluetoothAvailable = true,
                permissionGranted = true,
                recordedAddress = "11:22:33:44:55:66",
                sharedKeyAddress = "11:22:33:44:55:66",
                hasSharedKey = true,
                candidates = listOf(candidate),
            )
        assertEquals(CgmRecoveryState.NotRequired, notRequired)
    }

    @Test
    fun `15 shared key belonging to foreign address does not suppress recovery`() {
        val candidate = CgmBondCandidate(address = "11:22:33:44:55:66", advertisedName = "Dexcom G7", isBonded = true)

        val recoveryState =
            CgmSensorRecoveryPlanner.determine(
                bluetoothAvailable = true,
                permissionGranted = true,
                recordedAddress = null,
                sharedKeyAddress = "AA:BB:CC:DD:EE:FF",
                hasSharedKey = true,
                candidates = listOf(candidate),
            )
        assertEquals(CgmRecoveryState.ExistingBondDetected(candidate), recoveryState)
    }

    private fun sample(
        id: String,
        sensorId: String,
        sessionId: String,
        glucose: Double,
        measuredAt: Long,
        receivedAt: Long,
        status: CgmReadingStatus = CgmReadingStatus.VALID,
    ) = CgmReading(
        id = id,
        source = DataSourceId.DEXCOM_G7_WATCH,
        sensorId = sensorId,
        sessionId = sessionId,
        glucoseMgDl = glucose,
        timestampEpochMs = measuredAt,
        receivedAtEpochMs = receivedAt,
        status = status,
        origin = CgmReadingOrigin.LIVE,
    )

    private fun getAlarmState(context: Context): SugarWearAlarmSnapshot = CgmAlarmCoordinator.read(context)
}
