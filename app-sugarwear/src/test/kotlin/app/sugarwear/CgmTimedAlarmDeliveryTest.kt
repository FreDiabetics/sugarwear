package app.sugarwear

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmAuthenticationState
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.sensor.protocol.CgmSessionManager
import app.sugarlicious.sensor.protocol.CollectorAlarmKind
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PausedOverviewCredentialShadow::class])
@Suppress("DEPRECATION") // Robolectric exposes the PendingIntent only through ScheduledAlarm.operation.
class CgmTimedAlarmDeliveryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private var start = 0L

    @Before fun prepare() {
        // Match a watch where the user allowed sensor access and alarm notifications.
        shadowOf(app).grantPermissions(
            android.Manifest.permission.BLUETOOTH_SCAN,
            android.Manifest.permission.BLUETOOTH_CONNECT,
            android.Manifest.permission.POST_NOTIFICATIONS,
        )
        start = System.currentTimeMillis()
        app
            .getSharedPreferences("g7_cgm_alarm_state", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        CgmAlarmPauseStore.clearPause(app)
        CgmAlertPolicyStore.setLocalEnabled(app, true)
        val settings = SugarWearAlarmDefaults.defaultSettings()
        CgmAlarmSettingsStore.write(app, settings.copy(rules = settings.rules.mapValues { (_, rule) -> rule.copy(enabled = rule.type in setOf(SugarWearAlarmType.SIGNAL_LOSS, SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM), durationMinutes = 20, deliveryMode = SugarWearAlertDeliveryMode.SOUND) }))
        save(sample(-1))
        manager.cancelAll()
        drainServices()
    }

    @Test
    fun `verified lifetime deadlines persist across restore until acknowledged or sensor replaced`() {
        val day = 86_400_000L
        val end = start + 2 * day
        val sensor =
            CgmSensor(
                sensorId = "sensor",
                sessionId = "first",
                sensorStartEpochMs = start,
                sensorEndEpochMs = end,
                graceEndEpochMs = end + day / 2,
            )
        val store = CgmSensorStateStore(app)
        val state = CgmPersistedState(sensor = sensor, collectorEnabled = true)
        store.save(state)

        fun notices() = CgmAlarmCoordinator.pendingNotices(app).filter { it.type.isSensorLifetime }

        assertEquals(end - day, CgmAlarmCoordinator.reconcileSensorLifetime(app, end - day - 1))
        assertTrue(notices().isEmpty())
        assertEquals(end, CgmAlarmCoordinator.reconcileSensorLifetime(app, end - day))
        val warning = notices().single()
        assertEquals(SugarWearAlarmType.SENSOR_END_24H, warning.type)
        assertEquals(end - day, warning.triggeredAtEpochMs)
        CgmAlarmCoordinator.restore(app, end - day + 1)
        assertEquals(warning, notices().single())
        assertTrue(CgmAlarmCoordinator.acknowledgeEpisode(app, warning))

        assertNull(CgmAlarmCoordinator.reconcileSensorLifetime(app, end + 1))
        val grace = notices().single()
        assertEquals(SugarWearAlarmType.SENSOR_GRACE_START, grace.type)
        assertEquals(end, grace.triggeredAtEpochMs)
        store.save(state.copy(sensor = sensor.copy(sessionId = "replacement", sensorEndEpochMs = end + 2 * day, graceEndEpochMs = end + 5 * day / 2)))
        assertEquals(end + day, CgmAlarmCoordinator.reconcileSensorLifetime(app, end + 1))
        assertTrue(notices().isEmpty())
    }

    @Test fun `repeated fresh sensor errors trigger sound and notification at the original deadline`() {
        for (minute in listOf(0, 5, 10, 15, 20)) {
            val error = sample(minute, CgmReadingStatus.SENSOR_ERROR)
            save(error)
            CgmAlarmCoordinator.onReading(app, error, start + minute * 60_000L)
            if (minute < 20) assertNull(shadowOf(manager).getNotification(7108))
        }
        assertDelivered(SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM, 7108, CgmAlarmArtwork.SENSOR_ERROR)
    }

    @Test fun `signal loss uses the same notification and alarm audio pipeline as glucose alerts`() {
        val last = sample(0)
        save(last)
        CgmAlarmCoordinator.onReading(app, last, start)
        CgmAlarmCoordinator.onSignalLoss(app, last, start + 20 * 60_000L - 1)
        assertNull(shadowOf(manager).getNotification(7107))
        CgmAlarmCoordinator.onSignalLoss(app, last, start + 20 * 60_000L)
        assertDelivered(SugarWearAlarmType.SIGNAL_LOSS, 7107, CgmAlarmArtwork.SIGNAL_LOSS)
    }

    @Test fun `rejected exact alarm permission retains a scheduled fallback`() {
        val alarms = app.getSystemService(AlarmManager::class.java)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val state = CgmSensorStateStore(app).read()
        val cycle = requireNotNull(CgmReconnectAlarmScheduler.scheduleRecovery(app, state, start))
        assertEquals(CollectorAlarmKind.INEXACT, cycle.alarmKind)
        assertNull(alarms.nextAlarmClock)
        assertTrue(shadowOf(alarms).scheduledAlarms.any { shadowOf(it.operation).savedIntent.component?.className == CgmReconnectReceiver::class.java.name })
        CgmReconnectAlarmScheduler.cancel(app)
    }

    @Test fun `safety scheduling protects both the claimed window and its successor until completion`() {
        val alarms = app.getSystemService(AlarmManager::class.java)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val state = CgmSensorStateStore(app).read()
        val current = requireNotNull(CgmReconnectAlarmScheduler.scheduleRecovery(app, state, start))
        val diagnostics = CgmCollectorDiagnosticStore(app)
        diagnostics.markScheduledAlarmReceived(requireNotNull(current.wakeToken), start + 282_000L)
        val next = requireNotNull(CgmReconnectAlarmScheduler.scheduleSafetyForCycle(app, current, state, start + 282_000L))
        val registered = shadowOf(alarms).scheduledAlarms
        assertEquals(2, registered.count { shadowOf(it.operation).savedIntent.component?.className == CgmSensorWindowWatchdogReceiver::class.java.name })
        assertEquals(1, registered.count { shadowOf(it.operation).savedIntent.component?.className == CgmReconnectReceiver::class.java.name })
        assertEquals(next.requestedReconnectEpoch, alarms.nextAlarmClock?.triggerTime)
        CgmReconnectAlarmScheduler.cancel(app)
        assertTrue(
            shadowOf(alarms).scheduledAlarms.none {
                shadowOf(it.operation).savedIntent.component?.className == CgmSensorWindowWatchdogReceiver::class.java.name
            },
        )
    }

    @Test fun `fresh live packet corrects a safety window that is 46 seconds early`() {
        val store = CgmSensorStateStore(app)
        val state = store.read()
        val expected = start - 46_061L
        val current = CgmReconnectAlarmScheduler.scheduleRequested(app, expected - 18_000L, expected)
        val safety = requireNotNull(CgmReconnectAlarmScheduler.scheduleSafetyForCycle(app, current, state, expected))
        val live = sample(0).copy(timestampEpochMs = expected + 41_061L, receivedAtEpochMs = expected + 46_061L)
        val updated = CgmSessionManager(state).readingReceived(live)
        store.save(updated)

        val next = requireNotNull(CgmReconnectAlarmScheduler.scheduleForState(app, updated))
        val ledger = CgmExpectedWindowLedger(app)
        assertEquals(live.receivedAtEpochMs + 300_000L, next.expectedReadingEpoch)
        assertEquals(live.receivedAtEpochMs + 282_000L, next.requestedReconnectEpoch)
        assertEquals(next, CgmCollectorDiagnosticStore(app).pendingScheduledCycle())
        assertEquals(next.expectedReadingEpoch, ledger.window(next.expectedWindowId)?.expectedAt)
        assertNull(ledger.window(safety.expectedWindowId))
        assertNotNull(ledger.window(current.expectedWindowId))
        assertEquals(2, ledger.snapshot().size)
        assertEquals(next, CgmReconnectAlarmScheduler.confirmFollowUp(app, updated, live.receivedAtEpochMs))
    }

    @Test fun `finishing a cycle restores a missing system alarm without shifting the next window`() {
        val alarms = app.getSystemService(AlarmManager::class.java)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val state = CgmSensorStateStore(app).read()
        val cycle = requireNotNull(CgmReconnectAlarmScheduler.scheduleRecovery(app, state, start))
        val diagnostics = CgmCollectorDiagnosticStore(app)

        fun primary() =
            shadowOf(alarms).scheduledAlarms.filter {
                shadowOf(it.operation).savedIntent.component?.className == CgmReconnectReceiver::class.java.name
            }
        alarms.cancel(requireNotNull(primary().single().operation))
        assertNull(alarms.nextAlarmClock)

        repeat(2) { CgmReconnectAlarmScheduler.confirmFollowUp(app, state, start) }
        assertEquals(cycle.requestedReconnectEpoch, alarms.nextAlarmClock?.triggerTime)
        assertEquals(cycle, diagnostics.pendingScheduledCycle())
        assertEquals(cycle.wakeToken, shadowOf(primary().single().operation).savedIntent.getStringExtra(CgmReconnectAlarmScheduler.EXTRA_WAKE_TOKEN))

        diagnostics.markScheduledAlarmReceived(requireNotNull(cycle.wakeToken), start + 1L)
        alarms.cancel(requireNotNull(primary().single().operation))
        CgmReconnectAlarmScheduler.confirmFollowUp(app, state, start + 1L)
        assertTrue(primary().isEmpty())
    }

    @Test fun `regular sensor window uses the system alarm clock and cancels it on pause`() {
        val alarms = app.getSystemService(AlarmManager::class.java)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        val state = CgmSensorStateStore(app).read()
        val cycle = requireNotNull(CgmReconnectAlarmScheduler.scheduleRecovery(app, state, start))
        assertEquals(state.lastReading!!.receivedAtEpochMs + 282_000L, cycle.requestedReconnectEpoch)
        assertEquals(cycle.requestedReconnectEpoch, alarms.nextAlarmClock?.triggerTime)
        assertNotNull(alarms.nextAlarmClock?.showIntent)
        CgmReconnectAlarmScheduler.cancel(app)
        assertNull(alarms.nextAlarmClock)
    }

    @Test fun `a delayed collector wake delivers signal loss without opening the watch activity`() {
        val last = sample(0)
        save(last)
        CgmAlarmCoordinator.onReading(app, last, start)
        val now = start + 455 * 60_000L
        val missed = CgmReconnectAlarmScheduler.scheduleRequested(app, start + 290_000L, start + 300_000L)
        CgmRuntimeReconciler.checkAfterSystemWake(app, start + 290_001L)
        assertEquals(missed.wakeToken, CgmCollectorDiagnosticStore(app).pendingScheduledCycle()?.wakeToken)
        CgmRuntimeReconciler.checkAfterSystemWake(app, now)
        assertTrue(requireNotNull(CgmCollectorDiagnosticStore(app).pendingScheduledCycle()?.requestedReconnectEpoch) > now)
        assertDelivered(SugarWearAlarmType.SIGNAL_LOSS, 7107, CgmAlarmArtwork.SIGNAL_LOSS)
        val wakes = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertTrue(wakes.any { shadowOf(it.operation).savedIntent.component?.className == CgmSignalLossReceiver::class.java.name })
    }

    @Test fun `opening SugarWear delivers an overdue enabled signal loss without waiting for the collector`() {
        val last = sample(0)
        save(last)
        CgmAlarmCoordinator.onReading(app, last, start)
        val deadline = start + 20 * 60_000L

        CgmSignalLossMonitor.refreshFromAppStart(app, deadline - 1)
        assertNull(shadowOf(manager).getNotification(7107))

        CgmSignalLossMonitor.refreshFromAppStart(app, deadline)
        assertDelivered(SugarWearAlarmType.SIGNAL_LOSS, 7107, CgmAlarmArtwork.SIGNAL_LOSS)
    }

    @Test fun `signal loss sounds every fifteen minutes even after acknowledgement and until fresh contact`() {
        val type = SugarWearAlarmType.SIGNAL_LOSS
        val settings = CgmAlarmSettingsStore.read(app)
        val rule = settings.ruleFor(type).copy(snoozeEnabled = false, snoozeMinutes = 60)
        CgmAlarmSettingsStore.write(app, settings.copy(rules = settings.rules + (type to rule)))
        val last = sample(0)
        save(last)
        val first = start + 20 * 60_000L
        val interval = 15 * 60_000L
        CgmAlarmCoordinator.onSignalLoss(app, last, first)
        assertTrue(drainServices().any { it.getStringExtra("type") == type.name })
        val repeat =
            shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single {
                shadowOf(it.operation).savedIntent.getStringExtra(CgmAlarmRepeatReceiver.EXTRA_TYPE) == type.name
            }
        assertEquals(first + interval, repeat.triggerAtMs)

        CgmAlarmCoordinator.repeatActive(app, type, first + interval - 1)
        assertFalse(drainServices().any { it.getStringExtra("type") == type.name })
        CgmAlarmCoordinator.repeatActive(app, type, first + interval)
        assertTrue(drainServices().any { it.getStringExtra("type") == type.name })

        val acknowledgedAt = first + interval + 1
        CgmAlarmCoordinator.acknowledge(app, type, acknowledgedAt)
        assertFalse(CgmAlarmCoordinator.isVisible(app, type))
        CgmAlarmCoordinator.restore(app, acknowledgedAt + 1)
        CgmAlarmCoordinator.repeatActive(app, type, acknowledgedAt + interval)
        assertTrue(drainServices().any { it.getStringExtra("type") == type.name })
        assertTrue(CgmAlarmCoordinator.isVisible(app, type))

        save(sample(64))
        CgmAlarmCoordinator.repeatActive(app, type, acknowledgedAt + 2 * interval)
        assertFalse(drainServices().any { it.getStringExtra("type") == type.name })
        assertFalse(CgmAlarmCoordinator.isActive(app, type))
    }

    @Test fun `opening SugarWear evaluates a fresh urgent low once and ignores an old reading`() {
        val low = sample(0).copy(glucoseMgDl = 50.0)
        save(low)
        CgmSignalLossMonitor.refreshFromAppStart(app, start + 10 * 60_000L)
        assertFalse(CgmAlarmCoordinator.pendingNotices(app).any { it.type == SugarWearAlarmType.URGENT_LOW })

        val fresh = sample(11).copy(glucoseMgDl = 50.0)
        save(fresh)
        CgmSignalLossMonitor.refreshFromAppStart(app, fresh.timestampEpochMs)
        assertTrue(CgmAlarmCoordinator.pendingNotices(app).any { it.type == SugarWearAlarmType.URGENT_LOW })
        val audio = CgmAlarmAudioService::class.java.name
        assertEquals(1, drainServices().count { it.component?.className == audio })
        CgmSignalLossMonitor.refreshFromAppStart(app, fresh.timestampEpochMs + 1)
        assertTrue(drainServices().none { it.component?.className == audio })
    }

    @Test fun `the startup alarm wake is independent of normal monitoring`() {
        CgmSignalLossMonitor.scheduleStartupRecovery(app)
        CgmSignalLossMonitor.scheduleFromState(app, CgmSensorStateStore(app).read())

        val scheduled = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        val wakes =
            scheduled.map { shadowOf(it.operation).savedIntent }.filter {
                it.component?.className == CgmSignalLossReceiver::class.java.name
            }
        assertEquals(setOf(null, CgmSignalLossMonitor.ACTION_STARTUP_ALARM_RECOVERY), wakes.map { it.action }.toSet())
    }

    @Test fun `a newly received sensor error counts as contact during the same evaluation`() {
        val error = sample(0, CgmReadingStatus.SENSOR_ERROR).copy(receivedAtEpochMs = start + 20 * 60_000L)
        save(error)
        CgmAlarmCoordinator.onReading(app, error, error.receivedAtEpochMs)

        assertNull(shadowOf(manager).getNotification(7107))
        assertDelivered(SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM, 7108, CgmAlarmArtwork.SENSOR_ERROR)
    }

    @Test fun `error deadline survives restoring before another fresh error packet`() {
        val first = sample(0, CgmReadingStatus.SENSOR_ERROR)
        save(first)
        CgmAlarmCoordinator.onReading(app, first, start)
        CgmAlarmCoordinator.restore(app, start + 10 * 60_000L)
        val next = sample(20, CgmReadingStatus.SENSOR_ERROR)
        save(next)
        CgmAlarmCoordinator.onReading(app, next, start + 20 * 60_000L)
        assertDelivered(SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM, 7108, CgmAlarmArtwork.SENSOR_ERROR)
    }

    @Test fun `valid recovery starts a new full error interval`() {
        for ((minute, status) in listOf(0 to CgmReadingStatus.SENSOR_ERROR, 15 to CgmReadingStatus.VALID, 20 to CgmReadingStatus.SENSOR_ERROR, 35 to CgmReadingStatus.SENSOR_ERROR)) {
            val value = sample(minute, status)
            save(value)
            CgmAlarmCoordinator.onReading(app, value, start + minute * 60_000L)
            assertNull(shadowOf(manager).getNotification(7108))
        }
        val next = sample(40, CgmReadingStatus.SENSOR_ERROR)
        save(next)
        CgmAlarmCoordinator.onReading(app, next, start + 40 * 60_000L)
        assertNotNull(shadowOf(manager).getNotification(7108))
    }

    @Test fun `replacement session cannot inherit the previous sensor error interval`() {
        val first = sample(0, CgmReadingStatus.SENSOR_ERROR)
        save(first)
        CgmAlarmCoordinator.onReading(app, first, start)
        val replacement = sample(20, CgmReadingStatus.SENSOR_ERROR).copy(sessionId = "replacement")
        save(replacement)
        CgmAlarmCoordinator.onReading(app, replacement, start + 20 * 60_000L)
        assertNull(shadowOf(manager).getNotification(7108))
    }

    @Test fun `monitor schedules a twenty minute alarm rather than waiting until minute thirty one`() {
        val last = sample(0)
        save(last)
        CgmAlarmCoordinator.onReading(app, last, start)
        CgmSignalLossMonitor.scheduleFromState(app, CgmSensorStateStore(app).read(), start + 16 * 60_000L)
        val scheduled = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single { shadowOf(it.operation).savedIntent.component?.className == CgmSignalLossReceiver::class.java.name }
        assertEquals(android.os.SystemClock.elapsedRealtime() + 4 * 60_000L, scheduled.triggerAtMs)
    }

    @Test fun `five minute sensor error deadline precedes the signal loss status boundary`() {
        val settings = CgmAlarmSettingsStore.read(app)
        val type = SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM
        CgmAlarmSettingsStore.write(app, settings.copy(rules = settings.rules + (type to settings.ruleFor(type).copy(durationMinutes = 5))))
        val first = sample(0, CgmReadingStatus.SENSOR_ERROR)
        save(first)
        CgmAlarmCoordinator.onReading(app, first, start)
        val next = sample(4, CgmReadingStatus.SENSOR_ERROR)
        save(next)
        CgmAlarmCoordinator.onReading(app, next, start + 4 * 60_000L)
        CgmSignalLossMonitor.scheduleFromState(app, CgmSensorStateStore(app).read(), start + 4 * 60_000L)
        val scheduled = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single { shadowOf(it.operation).savedIntent.component?.className == CgmSignalLossReceiver::class.java.name }
        assertEquals(android.os.SystemClock.elapsedRealtime() + 60_000L, scheduled.triggerAtMs)
    }

    @Test fun `an open watch activity still receives sensor fault notification and sound without an automatic alarm activity`() {
        app
            .getSharedPreferences("g7_setup", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("complete", true)
            .commit()
        shadowOf(app).grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.POST_NOTIFICATIONS)
        val controller =
            org.robolectric.Robolectric
                .buildActivity(CgmWatchActivity::class.java)
                .setup()
                .visible()
        try {
            while (shadowOf(app).nextStartedActivity != null) { /* discard startup destinations */ }
            for (minute in listOf(0, 20)) {
                val error = sample(minute, CgmReadingStatus.SENSOR_ERROR)
                save(error)
                CgmAlarmCoordinator.onReading(app, error, start + minute * 60_000L)
            }
            assertDelivered(SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM, 7108, CgmAlarmArtwork.SENSOR_ERROR)
            val recovered = sample(20)
            save(recovered)
            CgmAlarmCoordinator.onReading(app, recovered, start + 20 * 60_000L)
            CgmAlarmCoordinator.onSignalLoss(app, recovered, start + 40 * 60_000L)
            assertDelivered(SugarWearAlarmType.SIGNAL_LOSS, 7107, CgmAlarmArtwork.SIGNAL_LOSS)
            var next = shadowOf(app).nextStartedActivity
            while (next != null) {
                assertFalse(next.component?.className == CgmAlarmActivity::class.java.name)
                next = shadowOf(app).nextStartedActivity
            }
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test fun `broadcast evaluates a due sensor error before sixteen minutes even without another packet`() {
        start = System.currentTimeMillis() - 5 * 60_000L
        save(sample(-1))
        val settings = CgmAlarmSettingsStore.read(app)
        val type = SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM
        CgmAlarmSettingsStore.write(app, settings.copy(rules = settings.rules + (type to settings.ruleFor(type).copy(durationMinutes = 5))))
        val first = sample(0, CgmReadingStatus.SENSOR_ERROR)
        save(first)
        CgmAlarmCoordinator.onReading(app, first, start)
        app.sendBroadcast(android.content.Intent(app, CgmSignalLossReceiver::class.java))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val finished = java.util.concurrent.CountDownLatch(1)
        CgmReceiverWork.dispatcher { _, _ -> }.dispatch(app, "test-barrier", onFinished = { finished.countDown() })
        assertTrue("Existing receiver worker must finish", finished.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertDelivered(type, 7108, CgmAlarmArtwork.SENSOR_ERROR)
    }

    @Test fun `an already delivered error does not rearm an immediate monitor loop`() {
        for (minute in listOf(0, 20)) {
            val error = sample(minute, CgmReadingStatus.SENSOR_ERROR)
            save(error)
            CgmAlarmCoordinator.onReading(app, error, start + minute * 60_000L)
        }
        CgmSignalLossMonitor.scheduleFromState(app, CgmSensorStateStore(app).read(), start + 20 * 60_000L)
        val scheduled = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single { shadowOf(it.operation).savedIntent.component?.className == CgmSignalLossReceiver::class.java.name }
        assertTrue(scheduled.triggerAtMs >= android.os.SystemClock.elapsedRealtime() + 60_000L)
    }

    @Test fun `disabled technical alarm and intentional sensor pause remain silent`() {
        val settings = CgmAlarmSettingsStore.read(app)
        val type = SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM
        CgmAlarmSettingsStore.write(app, settings.copy(rules = settings.rules + (type to settings.ruleFor(type).copy(enabled = false))))
        for (minute in listOf(0, 20)) {
            val error = sample(minute, CgmReadingStatus.SENSOR_ERROR)
            save(error)
            CgmAlarmCoordinator.onReading(app, error, start + minute * 60_000L)
        }
        assertNull(shadowOf(manager).getNotification(7108))
        assertFalse(CgmAlarmSettingsStore.read(app).ruleFor(type).enabled)
        val state = CgmSensorStateStore(app).read()
        CgmSensorStateStore(app).save(state.copy(collectorEnabled = false))
        CgmAlarmCoordinator.onSignalLoss(app, state.lastReading, start + 40 * 60_000L)
        assertNull(shadowOf(manager).getNotification(7107))
        assertTrue(drainServices().none { it.component?.className == CgmAlarmAudioService::class.java.name })
    }

    @Test fun `explicit configured snooze uses the alarm rule instead of the quick snooze option`() {
        val type = SugarWearAlarmType.LOW
        val settings = CgmAlarmSettingsStore.read(app)
        val rule = settings.ruleFor(type).copy(enabled = true, snoozeEnabled = true, snoozeMinutes = 25)
        CgmAlarmSettingsStore.write(app, settings.copy(rules = settings.rules + (type to rule)))
        CgmAlarmDelivery.setSnoozeMinutes(app, type, 10)
        val reading = sample(0).copy(glucoseMgDl = 65.0)
        save(reading)
        CgmAlarmCoordinator.onReading(app, reading, start)
        val beforeScheduling = System.currentTimeMillis()
        CgmAlarmDelivery.perform(app, type, "snooze_configured")
        val afterScheduling = System.currentTimeMillis()

        val repeat =
            shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.single {
                shadowOf(it.operation).savedIntent.getStringExtra(CgmAlarmRepeatReceiver.EXTRA_TYPE) == type.name
            }
        val interval = 25 * 60_000L
        assertTrue(repeat.triggerAtMs in (beforeScheduling + interval)..(afterScheduling + interval))
    }

    @Test fun `scheduled profile discards old high delay and checks the first new measurement`() {
        start =
            LocalDate
                .of(2026, 11, 18)
                .atTime(21, 50)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        val type = SugarWearAlarmType.HIGH
        val settings = CgmAlarmSettingsStore.read(app)
        val day = settings.ruleFor(type).copy(enabled = true, thresholdMgDl = 180.0, highDelayMinutes = 15)
        val night = day.copy(thresholdMgDl = 220.0, highDelayMinutes = 0)
        SugarWearAlarmMigration.writeSettings(
            app,
            settings.copy(rules = settings.rules + (type to day), nightRules = settings.rules + (type to night), scheduleEnabled = true),
        )

        fun deliver(minute: Int, glucose: Double) {
            val reading = sample(minute).copy(glucoseMgDl = glucose)
            save(reading)
            CgmAlarmCoordinator.onReading(app, reading, start + minute * 60_000L)
        }

        deliver(0, 230.0)
        deliver(5, 230.0)
        assertNull(shadowOf(manager).getNotification(7104))

        val boundary = start + 10 * 60_000L
        val current = CgmSensorStateStore(app).read()
        assertEquals(boundary, CgmAlarmCoordinator.nextTimedEvaluationAt(app, current, start + 5 * 60_000L))
        CgmAlarmCoordinator.restore(app, boundary)
        CgmAlarmCoordinator.onSignalLoss(app, CgmSensorStateStore(app).read().lastReading, boundary)
        assertNull(shadowOf(manager).getNotification(7104))

        deliver(10, 200.0)
        assertNull(shadowOf(manager).getNotification(7104))
        deliver(15, 230.0)
        assertDelivered(type, 7104, CgmAlarmArtwork.HIGH)
        deliver(20, 240.0)
        val text =
            shadowOf(manager)
                .getNotification(7104)
                .extras
                .getCharSequence(android.app.Notification.EXTRA_TEXT)
                ?.toString()
        assertTrue(text.orEmpty().contains("240 mg/dL"))
        assertFalse(text.orEmpty().contains("230 mg/dL"))
    }

    private fun sample(minute: Int, status: CgmReadingStatus = CgmReadingStatus.VALID) = CgmReading("reading-$minute-$status", DataSourceId.DEXCOM_G7_WATCH, "sensor", "session", 120.0, start + minute * 60_000L, start + minute * 60_000L, status = status)

    private fun save(reading: CgmReading) {
        val existing = CgmSensorStateStore(app).read()
        val validReading = if (reading.status == CgmReadingStatus.VALID) reading else existing.lastReading?.takeIf { it.status == CgmReadingStatus.VALID }
        val sensorState = if (reading.status == CgmReadingStatus.SENSOR_ERROR) CgmSensorState.ERROR else CgmSensorState.ACTIVE
        CgmSensorStateStore(app).save(
            CgmPersistedState(
                sensor = CgmSensor(reading.sensorId, reading.sessionId, deviceAddress = "AA:BB:CC:DD:EE:FF", state = sensorState),
                collectorEnabled = true,
                authenticationState = CgmAuthenticationState.AUTHENTICATED,
                lastReading = validReading,
            ),
        )
    }

    private fun drainServices(): List<android.content.Intent> {
        val services = mutableListOf<android.content.Intent>()
        while (true) services += shadowOf(app).nextStartedService ?: break
        return services
    }

    private fun assertDelivered(type: SugarWearAlarmType, notificationId: Int, artwork: CgmAlarmArtwork) {
        val notification = shadowOf(manager).getNotification(notificationId)
        assertNotNull("$type must post its notification", notification)
        val intent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(CgmWatchActivity::class.java.name, intent.component?.className)
        val snooze = shadowOf(notification.actions.first().actionIntent).savedIntent
        assertEquals(CgmAlarmAcknowledgeReceiver::class.java.name, snooze.component?.className)
        assertEquals(type.name, snooze.getStringExtra(CgmAlarmAcknowledgeReceiver.EXTRA_TYPE))
        assertNotNull(intent.getStringExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE))
        assertEquals(snooze.getStringExtra("episode"), intent.getStringExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE))
        assertEquals(artwork, cgmAlarmArtwork(type))
        assertTrue("$type must request its bundled alarm sound", drainServices().any { it.component?.className == CgmAlarmAudioService::class.java.name && it.getStringExtra("type") == type.name })
    }
}
