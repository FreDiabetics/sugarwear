package app.sugarwear

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.SensorProtocolReading
import app.sugarlicious.sensor.protocol.toCgm
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CgmAlarmsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notificationManager by lazy { context.getSystemService(NotificationManager::class.java) }

    @Suppress("DEPRECATION")
    @Test
    fun `alarm routes bundled sound to own service without system notification chime`() {
        val app = shadowOf(context as android.app.Application)
        while (app.nextStartedService != null) { /* drain prior requests */ }
        val settings = CgmAlarmSettingsStore.read(context)
        CgmAlarmNotifier.showTest(context, SugarWearAlarmType.URGENT_LOW, settings)
        val service = app.nextStartedService
        assertEquals(CgmAlarmAudioService::class.java.name, service.component?.className)
        assertEquals(SugarWearAlarmType.URGENT_LOW.name, service.getStringExtra("type"))
        assertTrue(service.getBooleanExtra("test", false))
        val notification = shadowOf(notificationManager).getNotification(CgmAlarmNotifier.testNotificationId(SugarWearAlarmType.URGENT_LOW))
        assertNull(notification.sound)
        assertNull(notificationManager.getNotificationChannel(notification.channelId).sound)
    }

    @Test
    fun `test tone uses edited profile and shared tone takes precedence`() {
        val app = shadowOf(context as android.app.Application)
        while (app.nextStartedService != null) { /* drain prior requests */ }
        val type = SugarWearAlarmType.HIGH
        val settings =
            applyCgmAlarmSettingsEdit(
                CgmAlarmSettingsStore.read(context),
                CgmAlarmSettingsEdit.SoundLevel(type, SugarWearAlarmSoundLevel.SOFT),
                SugarWearAlarmProfile.NIGHT,
            )
        CgmAlarmSettingsStore.write(context, settings)
        val repository = CgmSettingsAccessRepository(context)
        repository.test(type, SugarWearAlarmProfile.NIGHT)
        assertEquals("SOFT", app.nextStartedService.getStringExtra("sound_level"))

        repository.edit(CgmAlarmSettingsEdit.GlobalSoundLevel(SugarWearAlarmSoundLevel.LOUD), SugarWearAlarmProfile.DAY)
        repository.test(type, SugarWearAlarmProfile.NIGHT)
        assertEquals("LOUD", app.nextStartedService.getStringExtra("sound_level"))
    }

    @Test
    fun `every collector alarm keeps its dedicated bundled asset`() {
        val expected =
            mapOf(
                SugarWearAlarmType.URGENT_LOW to "alarms/alerts_sounds_urgent_low_alarm.mp4",
                SugarWearAlarmType.URGENT_LOW_SOON to "alarms/alerts_sounds_urgent_low_alarm.mp4",
                SugarWearAlarmType.LOW to "alarms/alerts_sounds_low.mp4",
                SugarWearAlarmType.HIGH to "alarms/high_alert.mp4",
                SugarWearAlarmType.RAPID_RISE to "alarms/alerts_sounds_rise_rate.mp4",
                SugarWearAlarmType.RAPID_FALL to "alarms/alerts_sounds_fall_rate.mp4",
                SugarWearAlarmType.SIGNAL_LOSS to "alarms/alerts_sounds_signal_loss_alert.mp4",
                SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM to "alarms/alerts_sounds_beep.mp4",
                SugarWearAlarmType.TECHNICAL_WARNING to "alarms/alerts_sounds_beep.mp4",
                SugarWearAlarmType.SENSOR_END_24H to "alarms/alerts_sounds_beep.mp4",
                SugarWearAlarmType.SENSOR_GRACE_START to "alarms/alerts_sounds_beep.mp4",
            )
        assertEquals(expected, SugarWearAlarmType.entries.associateWith(::cgmAlarmSoundAsset))
        expected.values.forEach { asset ->
            context.assets.openFd(asset).use { descriptor -> assertTrue(descriptor.length > 0L) }
        }
    }

    @Test
    fun `settings preparation registers channels without posting or changing alarm preferences`() {
        val settings = CgmAlarmSettingsStore.read(context)

        CgmAlarmNotifier.prepareCurrentChannels(context)

        val channelIds = SugarWearAlarmType.entries.map { CgmAlarmNotifier.channelId(context, it, settings) }
        channelIds.forEach { id ->
            val channel = notificationManager.getNotificationChannel(id)
            assertNotNull(channel)
            assertFalse(channel.shouldVibrate())
            assertNull(channel.sound)
        }
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    @Test
    fun `legacy collector error channel stays silent to prevent duplicate technical sounds`() {
        CgmErrorNotifier.ensureChannel(context)
        val channel = notificationManager.getNotificationChannel(CgmErrorNotifier.channelId(context))
        assertNotNull(channel)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
    }

    @Test
    fun `all alarm channels are silent because the alarm service owns sound`() {
        val settings = CgmAlarmSettingsStore.read(context)
        CgmAlarmNotifier.ensureAllChannels(context, settings)

        SugarWearAlarmType.entries.forEach { type ->
            val channel = notificationManager.getNotificationChannel(CgmAlarmNotifier.channelId(context, type, settings))
            assertNotNull(channel)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
            assertFalse(channel.shouldVibrate())
            assertNull(channel.sound)
            assertEquals(AudioAttributes.USAGE_ALARM, channel.audioAttributes.usage)
        }
        assertEquals(SugarWearAlarmType.entries.size, notificationManager.notificationChannels.count { it.id.startsWith("sugarwear_alarm_v9_") })
    }

    @Test
    fun `alarm sound provider exposes every bundled sound to the notification service`() {
        SugarWearAlarmType.entries.forEach { type ->
            context.contentResolver.openAssetFileDescriptor(cgmAlarmSoundUri(context, type), "r")!!.use {
                assertTrue(it.length > 0L)
            }
        }
    }

    @Test
    fun `test alarm uses dedicated notification without mutating real alarm state`() {
        val statePreferences = context.getSharedPreferences("g7_cgm_alarm_state", Context.MODE_PRIVATE)
        val before = statePreferences.all.toMap()
        val settings = CgmAlarmSettingsStore.read(context)

        CgmAlarmNotifier.showTest(context, SugarWearAlarmType.RAPID_FALL, settings)

        assertNotNull(shadowOf(notificationManager).getNotification(CgmAlarmNotifier.testNotificationId(SugarWearAlarmType.RAPID_FALL)))
        assertEquals(before, statePreferences.all.toMap())
    }

    @Before
    fun setUp() {
        // Real alarm delivery requires POST_NOTIFICATIONS on API 33+.
        // Denied-permission behavior is covered by its own explicit test.
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        CgmSensorStateStore(context).save(
            CgmPersistedState(sensor = CgmSensor("sensor-a", "session-a"), collectorEnabled = true),
        )
        context
            .getSharedPreferences("g7_cgm_alarm_state", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        notificationManager.cancelAll()
    }

    @After
    fun tearDown() {
        CgmAlarmCoordinator.clearSuppressed(context)
        CgmAlertPolicyStore.setLocalEnabled(context, false)
    }

    @Test
    fun `new and restored alarm use ongoing Wear notification without unsupported fullscreen intent`() {
        val settings = CgmAlarmSettingsStore.read(context).copy(globalMuteAll = true)
        val alarm =
            SugarWearAlarmInstance(
                type = SugarWearAlarmType.LOW,
                state = SugarWearAlarmState.ACTIVE,
                triggeredAtEpochMs = NOW,
            )

        CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = false)
        val fresh = shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID)
        assertNotNull(fresh)
        assertNull(fresh.fullScreenIntent)
        assertNotNull(fresh.contentIntent)
        assertEquals(android.app.Notification.CATEGORY_ALARM, fresh.category)
        assertTrue(fresh.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)

        CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = true)
        val restored = shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID)
        assertNotNull(restored)
        assertNull(restored.fullScreenIntent)
        assertNotNull(restored.contentIntent)
    }

    @Test
    fun `denied notification permission retains the alarm for restoration`() {
        val application = context as android.app.Application
        val shadow = shadowOf(application)
        shadow.denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        try {
            CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
            assertTrue(CgmAlarmCoordinator.isActive(context, SugarWearAlarmType.LOW))
            assertNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))

            shadow.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
            CgmAlarmCoordinator.restore(context, NOW + 1_000L)
            assertNotNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))
        } finally {
            shadow.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @Test
    fun `active notification is restored after process restart`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        notificationManager.cancel(LOW_NOTIFICATION_ID)
        assertNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))

        CgmAlarmCoordinator.restore(context, NOW + 1_000L)

        assertNotNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))
    }

    @Test
    fun `sensor session change cancels alarms from the previous sensor`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        assertNotNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))

        val replacement = reading("sensor-b", "session-b", 110.0, NOW + 5 * 60_000L)
        switchSensor(replacement)
        CgmAlarmCoordinator.onReading(context, replacement, replacement.receivedAtEpochMs)

        assertNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))
    }

    @Test
    fun `invalid packet does not resolve an alarm from the last valid reading`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)

        CgmAlarmCoordinator.onReading(
            context,
            reading("sensor-a", "session-a", 0.0).copy(status = CgmReadingStatus.INVALID),
            NOW + 5 * 60_000L,
        )

        assertNotNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))
    }

    @Test
    fun `urgent low threshold is fixed at 55 mg dl`() {
        val rule = CgmAlarmSettingsStore.read(context).ruleFor(SugarWearAlarmType.URGENT_LOW)
        assertEquals(55.0, rule.thresholdMgDl, 0.0)
        assertTrue(rule.enabled)
    }

    @Test
    fun `saved automatic rearm deadline enables alarms on upgraded installations`() {
        context
            .getSharedPreferences("g7_alert_policy", Context.MODE_PRIVATE)
            .edit()
            .remove("local_alarms_enabled")
            .putBoolean("alarms_enabled", false)
            .putLong("automatic_enable_at", NOW + 1_000L)
            .apply()

        assertEquals(false, CgmAlertPolicyStore.alarmsEnabled(context, NOW))
        assertEquals(NOW + 1_000L, CgmAlertPolicyStore.nextAutomaticEnableAt(context, NOW))
        assertEquals(true, CgmAlertPolicyStore.alarmsEnabled(context, NOW + 1_000L))
        assertNull(CgmAlertPolicyStore.nextAutomaticEnableAt(context, NOW + 1_000L))
    }

    @Test
    fun `local alarm opt in takes precedence over a previously saved source policy`() {
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        context
            .getSharedPreferences("g7_alert_policy", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("alarms_enabled", false)
            .apply()
        assertTrue(CgmAlertPolicyStore.alarmsEnabled(context))
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        val notification = shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID)
        assertNull(notification.fullScreenIntent)
        assertNotNull(notification.contentIntent)
        val minutes = CgmAlarmSettingsStore.readActive(context, NOW).ruleFor(SugarWearAlarmType.LOW).snoozeMinutes
        assertEquals(listOf("Schlummerzeit · $minutes Min.", "Stumm", "Vibrieren"), notification.actions.map { it.title.toString() })
        CgmSensorStateStore(context).save(CgmSensorStateStore(context).read().copy(collectorEnabled = false))
        assertFalse(CgmAlertPolicyStore.alarmsEnabled(context))
    }

    @Test
    fun `snoozed low alarm resumes after snooze interval with a fresh reading`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        CgmAlarmCoordinator.snooze(context, SugarWearAlarmType.LOW, NOW)
        assertNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))
        val next = reading("sensor-a", "session-a", 70.0).copy(timestampEpochMs = NOW + 9 * 60_000L)
        CgmAlarmCoordinator.onReading(context, next, NOW + 9 * 60_000L)
        assertFalse(CgmAlarmCoordinator.isActive(context, SugarWearAlarmType.LOW))
        CgmAlarmCoordinator.onReading(context, next.copy(timestampEpochMs = NOW + 60 * 60_000L), NOW + 60 * 60_000L)
        assertTrue(CgmAlarmCoordinator.isActive(context, SugarWearAlarmType.LOW))
        val notification = shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID)
        assertEquals(
            "65 mg/dL",
            notification.extras
                .getCharSequence(android.app.Notification.EXTRA_TEXT)
                .toString()
                .substringAfterLast('\n'),
        )
        assertEquals(65.0, CgmAlarmCoordinator.pendingNotices(context).first { it.type == SugarWearAlarmType.LOW }.triggerGlucoseMgDl)
    }

    @Test
    fun `muting one alarm keeps its notification and does not suppress another alarm type`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        CgmAlarmDelivery.perform(context, SugarWearAlarmType.LOW, "mute")
        assertEquals("mute", CgmAlarmDelivery.mode(context, SugarWearAlarmType.LOW))
        assertNull(CgmAlarmDelivery.mode(context, SugarWearAlarmType.HIGH))
        assertNotNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 120.0), NOW)
        assertNull(CgmAlarmDelivery.mode(context, SugarWearAlarmType.LOW))
    }

    @Test
    fun `new notification actions refer to the episode being posted`() {
        val low = SugarWearAlarmType.LOW
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        val episode = cgmAlarmEpisodeKey(CgmAlarmCoordinator.pendingNotices(context).single { it.type == low })
        val notification = shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID)
        for (action in notification.actions.drop(1)) {
            assertEquals(episode, shadowOf(action.actionIntent).savedIntent.getStringExtra("episode"))
        }
    }

    @Test
    fun `all muted mode can display a notification with neither sound nor vibration`() {
        val type = SugarWearAlarmType.LOW
        val app = shadowOf(context as android.app.Application)
        while (app.nextStartedService != null) { /* drain prior requests */ }
        val settings = CgmAlarmSettingsStore.read(context).copy(globalMuteAll = true, globalVibrateOnly = true)
        CgmAlarmNotifier.showTest(context, type, settings)
        val vibrator = context.getSystemService(android.os.Vibrator::class.java)
        assertFalse(shadowOf(vibrator).isVibrating)
        assertNull(app.nextStartedService)
        assertNotNull(shadowOf(notificationManager).getNotification(CgmAlarmNotifier.testNotificationId(type)))
    }

    @Test
    fun `fullscreen alarm uses the configured profile duration`() {
        val type = SugarWearAlarmType.LOW
        val settings = CgmAlarmSettingsStore.read(context)
        CgmAlarmSettingsStore.write(context, settings.copy(rules = settings.rules + (type to settings.ruleFor(type).copy(snoozeMinutes = 25))))
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        CgmAlarmDelivery.setSnoozeMinutes(context, type, 20)
        val notification = shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID)
        assertEquals(
            "Schlummerzeit · 25 Min.",
            notification.actions
                .first()
                .title
                .toString(),
        )
        assertEquals(CgmWatchActivity::class.java.name, shadowOf(notification.contentIntent).savedIntent.component?.className)
        assertEquals(CgmAlarmAcknowledgeReceiver::class.java.name, shadowOf(notification.actions.first().actionIntent).savedIntent.component?.className)
        val episode = cgmAlarmEpisodeKey(CgmAlarmCoordinator.pendingNotices(context).first { it.type == type })
        val before = System.currentTimeMillis()
        val fullscreen =
            CgmAlarmFullBleedView(context, CgmAlarmArtwork.LOW, frozenGlucoseMgDl = 65.0, onAcknowledge = {
                CgmAlarmDelivery.perform(context, type, "snooze_configured", episode)
            })
        val button = fullscreen.findViewWithTag<android.widget.Button>("alarm-acknowledge")
        assertEquals(context.getString(android.R.string.ok), button.text.toString())
        assertEquals(1, (0 until fullscreen.childCount).count { fullscreen.getChildAt(it) is android.widget.Button })
        assertTrue(button.performClick())
        val alarm = CgmAlarmCoordinator.read(context).alarms.first { it.type == type }
        assertEquals(SugarWearAlarmState.SNOOZED, alarm.state)
        assertTrue(requireNotNull(alarm.snoozedUntilEpochMs) in (before + 25 * 60_000L)..(System.currentTimeMillis() + 25 * 60_000L))
        assertFalse(CgmAlarmCoordinator.isVisible(context, type))
        CgmAlarmDelivery.reset(context, type)
        assertEquals(20, CgmAlarmDelivery.snoozeMinutes(context, SugarWearAlarmType.LOW))
        assertEquals(10, CgmAlarmDelivery.snoozeMinutes(context, SugarWearAlarmType.HIGH))
    }

    @Test
    fun `snooze duration stays within selectable limits`() {
        CgmAlarmDelivery.setSnoozeMinutes(context, SugarWearAlarmType.LOW, -5)
        assertEquals(5, CgmAlarmDelivery.snoozeMinutes(context, SugarWearAlarmType.LOW))
        CgmAlarmDelivery.setSnoozeMinutes(context, SugarWearAlarmType.LOW, 200)
        assertEquals(120, CgmAlarmDelivery.snoozeMinutes(context, SugarWearAlarmType.LOW))
    }

    @Test
    fun `Bluetooth off opens the glucose tile and acknowledgement survives until Bluetooth returns`() {
        val type = SugarWearAlarmType.TECHNICAL_WARNING
        CgmAlarmCoordinator.onBluetoothChanged(context, enabled = false)
        val alarm = CgmAlarmCoordinator.pendingNotices(context).single { it.type == type }
        assertTrue(alarm.isBluetoothOffAlarm)
        val notification = shadowOf(notificationManager).getNotification(7109)
        assertEquals("Bluetooth aus", notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
        assertEquals(
            cgmAlarmEpisodeKey(alarm),
            shadowOf(notification.contentIntent).savedIntent.getStringExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE),
        )
        assertTrue(CgmAlarmCoordinator.acknowledgeEpisode(context, alarm))
        CgmAlarmCoordinator.onBluetoothChanged(context, enabled = false)
        assertFalse(CgmAlarmCoordinator.isVisible(context, type))
        CgmAlarmCoordinator.onBluetoothChanged(context, enabled = true)
        CgmAlarmCoordinator.onBluetoothChanged(context, enabled = false)
        assertTrue(CgmAlarmCoordinator.isVisible(context, type))
    }

    @Test
    fun `Bluetooth permission alarm posts a notification without entering the overview drawer`() {
        val error =
            app.sugarlicious.sensor.protocol
                .CgmCollectorError(CGM_BLUETOOTH_PERMISSION_ERROR, false, NOW, "Bluetooth-Berechtigung fehlt")
        val type = SugarWearAlarmType.TECHNICAL_WARNING
        CgmAlarmCoordinator.onTechnicalError(context, error, NOW)

        assertTrue(CgmAlarmCoordinator.pendingNotices(context).single { it.type == type }.isBluetoothPermissionAlarm)
        assertTrue(CgmAlarmCoordinator.overviewNotices(context).none { it.type == type })
        val notification = checkNotNull(shadowOf(notificationManager).getNotification(7109))
        assertEquals(CgmPermissionsActivity::class.java.name, shadowOf(notification.contentIntent).savedIntent.component?.className)
    }

    @Test
    fun `technical alarms carry their cause without replacing the live glucose reading`() {
        val store = CgmSensorStateStore(context)
        val current = reading("sensor-a", "session-a", 120.0)
        val error =
            app.sugarlicious.sensor.protocol
                .CgmCollectorError("G7-TEST", false, NOW, "Technischer Testfehler")
        store.save(store.read().copy(lastReading = current, lastError = error))
        CgmAlarmCoordinator.onTechnicalError(context, error, NOW)
        val type = SugarWearAlarmType.TECHNICAL_WARNING
        val alarm = CgmAlarmCoordinator.pendingNotices(context).single { it.type == type }
        assertEquals("Technischer Testfehler", alarm.technicalProblemDetail)
        assertEquals(alarm, CgmAlarmCoordinator.overviewNotices(context).single { it.type == type })
        assertEquals(CgmOverviewMode.LIVE, cgmOverviewPresentation(store.read(), true, null, NOW + 1_000L).mode)

        assertTrue(CgmAlarmCoordinator.acknowledgeEpisode(context, alarm))
        CgmAlarmCoordinator.onSignalLoss(context, current, NOW + 1_000L)
        assertFalse(CgmAlarmCoordinator.isVisible(context, type))
        assertEquals(CgmOverviewMode.LIVE, cgmOverviewPresentation(store.read(), true, null, NOW + 1_000L).mode)

        store.save(store.read().copy(lastError = null))
        assertEquals(CgmOverviewMode.LIVE, cgmOverviewPresentation(store.read(), true, null, NOW + 2_000L).mode)
    }

    @Test
    fun `new readings update and replay the same unacknowledged glucose alarm`() {
        val low = SugarWearAlarmType.LOW
        val settings = CgmAlarmSettingsStore.read(context)
        CgmAlarmSettingsStore.write(context, settings.copy(rules = settings.rules + (low to settings.ruleFor(low).copy(snoozeEnabled = false))))
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        val initial = CgmAlarmCoordinator.pendingNotices(context).single { it.type == low }

        CgmAlarmCoordinator.repeatActive(context, low, NOW + 30_000L)
        assertEquals(initial, CgmAlarmCoordinator.pendingNotices(context).single { it.type == low })

        val next =
            reading("sensor-a", "session-a", 62.0, NOW + 120_000L)
                .copy(trend = app.sugarlicious.model.Trend.FORTY_FIVE_DOWN)
        CgmAlarmCoordinator.onReading(context, next, next.receivedAtEpochMs)
        val refreshed = CgmAlarmCoordinator.pendingNotices(context).single { it.type == low }
        assertEquals(cgmAlarmEpisodeKey(initial), cgmAlarmEpisodeKey(refreshed))
        assertEquals(62.0, requireNotNull(refreshed.triggerGlucoseMgDl), 0.0)
        assertEquals("FORTY_FIVE_DOWN", refreshed.triggerTrend)
        assertEquals(next.receivedAtEpochMs, refreshed.lastNotifiedAtEpochMs)
        val notification = shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID)
        assertTrue(
            notification.extras
                .getCharSequence(android.app.Notification.EXTRA_TEXT)
                .toString()
                .contains("62 mg/dL ↘"),
        )

        CgmAlarmCoordinator.onReading(context, next, next.receivedAtEpochMs + 1L)
        assertEquals(refreshed, CgmAlarmCoordinator.pendingNotices(context).single { it.type == low })

        assertTrue(CgmAlarmCoordinator.acknowledgeEpisode(context, initial))
        val afterAck = reading("sensor-a", "session-a", 63.0, NOW + 240_000L)
        CgmAlarmCoordinator.onReading(context, afterAck, afterAck.receivedAtEpochMs)
        assertFalse(CgmAlarmCoordinator.isVisible(context, low))
    }

    @Test
    fun `enabling a high alarm fires for the current high and keeps the delay for the next excursion`() {
        val type = SugarWearAlarmType.HIGH
        val high = reading("sensor-a", "session-a", 197.0)
        val store = CgmSensorStateStore(context)
        store.save(store.read().copy(lastReading = high))
        val rule = SugarWearAlarmDefaults.defaultRule(type).copy(enabled = false, thresholdMgDl = 150.0, highDelayMinutes = 15)
        val disabled = SugarWearAlarmSettings(rules = mapOf(type to rule))
        val enabled = disabled.copy(rules = mapOf(type to rule.copy(enabled = true)))
        CgmAlarmSettingsStore.write(context, disabled, NOW)
        CgmAlarmSettingsStore.write(context, enabled, NOW)
        val alarm = CgmAlarmCoordinator.overviewNotices(context).single { it.type == type }
        assertEquals(SugarWearAlarmState.ACTIVE, alarm.state)
        assertEquals(197.0, alarm.triggerGlucoseMgDl)
        assertEquals(15, CgmAlarmSettingsStore.readActive(context, NOW).ruleFor(type).highDelayMinutes)
        assertEquals(CgmAppearanceRole.GLUCOSE_HIGH.defaultArgb, overviewGlucoseCircleData(high, CgmGraphColorStore(context).readThresholds(), NOW, alarm = alarm).fillColor)
        CgmAlarmSettingsStore.write(context, enabled, NOW + 1)
        assertEquals(cgmAlarmEpisodeKey(alarm), cgmAlarmEpisodeKey(CgmAlarmCoordinator.overviewNotices(context).single { it.type == type }))
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 100.0, NOW + 300_000), NOW + 300_000)
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 197.0, NOW + 600_000), NOW + 600_000)
        val nextEpisode = CgmAlarmCoordinator.read(context).alarms.single { it.type == type }
        assertEquals(SugarWearAlarmState.PENDING_DELAY, nextEpisode.state)
    }

    @Test
    fun `enabling a low alarm ignores an old reading and fires on a fresh existing low`() {
        val type = SugarWearAlarmType.LOW
        val low = reading("sensor-a", "session-a", 65.0)
        val store = CgmSensorStateStore(context)
        store.save(store.read().copy(lastReading = low))
        val rule = SugarWearAlarmDefaults.defaultRule(type).copy(enabled = false)
        val disabled = SugarWearAlarmSettings(rules = mapOf(type to rule))
        val enabled = disabled.copy(rules = mapOf(type to rule.copy(enabled = true)))
        val later = NOW + 900_000
        CgmAlarmSettingsStore.write(context, disabled, later)
        CgmAlarmSettingsStore.write(context, enabled, later)
        assertFalse(CgmAlarmCoordinator.isActive(context, type))
        CgmAlarmSettingsStore.write(context, disabled, later)
        store.save(store.read().copy(lastReading = reading("sensor-a", "session-a", 65.0, later)))
        CgmAlarmSettingsStore.write(context, enabled, later)
        assertTrue(CgmAlarmCoordinator.isActive(context, type))
    }

    @Test
    fun `unacknowledged notice survives recovery until explicitly acknowledged`() {
        val low = reading("sensor-a", "session-a", 65.0)
        val recovered = reading("sensor-a", "session-a", 92.0, NOW + 300_000L)
        val thresholds = CgmGraphColorStore(context).readThresholds()
        CgmAlarmCoordinator.onReading(context, low, NOW)
        val active = CgmAlarmCoordinator.overviewNotices(context).single { it.type == SugarWearAlarmType.LOW }
        assertEquals(SugarWearAlarmState.ACTIVE, active.state)
        assertEquals(low.timestampEpochMs, active.measuredAtEpochMs)
        assertEquals(CgmAppearanceRole.GLUCOSE_LOW.defaultArgb, overviewGlucoseCircleData(low, thresholds, NOW, alarm = active).fillColor)

        assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, overviewGlucoseCircleData(recovered, thresholds, recovered.timestampEpochMs, alarm = active).fillColor)
        CgmAlarmCoordinator.onReading(context, recovered, recovered.timestampEpochMs)
        assertFalse(CgmAlarmCoordinator.isActive(context, SugarWearAlarmType.LOW))
        assertTrue(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
        val pastNotice = CgmAlarmCoordinator.overviewNotices(context).single { it.type == SugarWearAlarmType.LOW }
        assertEquals(SugarWearAlarmState.RESOLVED, pastNotice.state)
        assertEquals(cgmAlarmEpisodeKey(active), cgmAlarmEpisodeKey(pastNotice))
        assertEquals(low.glucoseMgDl, pastNotice.triggerGlucoseMgDl)
        val circle = overviewGlucoseCircleData(recovered, thresholds, recovered.timestampEpochMs, alarm = pastNotice)
        assertEquals("92", circle.value)
        assertEquals(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb, circle.fillColor)

        CgmAlarmCoordinator.onReading(context, recovered, recovered.timestampEpochMs + 1)
        assertEquals(SugarWearAlarmState.RESOLVED, CgmAlarmCoordinator.overviewNotices(context).single { it.type == SugarWearAlarmType.LOW }.state)
        CgmAlarmCoordinator.restore(context, recovered.timestampEpochMs + 1)
        CgmAlarmCoordinator.repeatActive(context, SugarWearAlarmType.LOW, recovered.timestampEpochMs + 1)
        assertNull(shadowOf(notificationManager).getNotification(LOW_NOTIFICATION_ID))
        assertTrue(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
        CgmAlarmDelivery.perform(context, SugarWearAlarmType.LOW, "ack")
        assertFalse(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 120.0), NOW)
        assertFalse(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
    }

    @Test
    fun `muting preserves the overview notice while snoozing removes it`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        CgmAlarmDelivery.perform(context, SugarWearAlarmType.LOW, "mute")
        assertTrue(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
        CgmAlarmCoordinator.snooze(context, SugarWearAlarmType.LOW, NOW)
        assertFalse(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))
    }

    @Test
    fun `pausing alarms suppresses non-URGENT_LOW alarms but NEVER suppresses URGENT_LOW alarm`() {
        CgmAlarmPauseStore.setPause(context, 60, NOW)
        assertTrue(CgmAlarmPauseStore.isPaused(context, SugarWearAlarmType.HIGH, NOW))
        assertTrue(CgmAlarmPauseStore.isPaused(context, SugarWearAlarmType.LOW, NOW))
        assertFalse(CgmAlarmPauseStore.isPaused(context, SugarWearAlarmType.URGENT_LOW, NOW))

        // Trigger LOW alarm (65 mg/dL) while pause is active -> suppressed
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        assertFalse(CgmAlarmCoordinator.isActive(context, SugarWearAlarmType.LOW))
        assertFalse(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.LOW))

        // Trigger URGENT_LOW alarm (50 mg/dL) while pause is active -> MUST NOT BE SUPPRESSED!
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 50.0), NOW)
        assertTrue(CgmAlarmCoordinator.isActive(context, SugarWearAlarmType.URGENT_LOW))
        assertTrue(CgmAlarmCoordinator.isVisible(context, SugarWearAlarmType.URGENT_LOW))

        // Clear pause -> normal operation restored for LOW
        CgmAlarmPauseStore.clearPause(context)
        assertFalse(CgmAlarmPauseStore.isPaused(context, SugarWearAlarmType.LOW, NOW))
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        assertTrue(CgmAlarmCoordinator.isActive(context, SugarWearAlarmType.LOW))
    }

    @Test
    fun `stale acknowledgement cannot dismiss a new episode of the same type`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        val old = CgmAlarmCoordinator.pendingNotices(context).first { it.type == SugarWearAlarmType.LOW }
        val staleAction = CgmAlarmDelivery.pending(context, old.type, "ack", cgmAlarmEpisodeKey(old))
        val replacement = reading("sensor-b", "session-b", 65.0, NOW + 1)
        switchSensor(replacement)
        CgmAlarmCoordinator.onReading(context, replacement, replacement.receivedAtEpochMs)
        assertFalse(CgmAlarmCoordinator.acknowledgeEpisode(context, old))
        CgmAlarmDelivery.perform(context, old.type, "ack", cgmAlarmEpisodeKey(old))
        assertTrue(CgmAlarmCoordinator.isVisible(context, old.type))
        val current = CgmAlarmCoordinator.pendingNotices(context).first { it.type == old.type }
        val newAction = CgmAlarmDelivery.pending(context, current.type, "ack", cgmAlarmEpisodeKey(current))
        assertFalse(staleAction == newAction)
        assertTrue(CgmAlarmCoordinator.acknowledgeEpisode(context, current))
        assertFalse(CgmAlarmCoordinator.isVisible(context, old.type))
    }

    @Test
    fun `acknowledging alarm preserves sensor state and reading`() {
        val value = reading("sensor-a", "session-a", 65.0)
        CgmSensorStateStore(context).save(CgmPersistedState(sensor = CgmSensor(value.sensorId, value.sessionId), collectorEnabled = true, lastReading = value))
        CgmAlarmCoordinator.onReading(context, value, NOW)
        val before = CgmSensorStateStore(context).read()
        val notice = CgmAlarmCoordinator.pendingNotices(context).first { it.type == SugarWearAlarmType.LOW }
        assertTrue(CgmAlarmCoordinator.acknowledgeEpisode(context, notice))
        assertEquals(before, CgmSensorStateStore(context).read())
    }

    @Test
    fun `urgent alarm replaces the open low alarm and ignores its old actions`() {
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 65.0), NOW)
        val low = CgmAlarmCoordinator.pendingNotices(context).first { it.type == SugarWearAlarmType.LOW }
        CgmAlarmCoordinator.onReading(context, reading("sensor-a", "session-a", 40.0), NOW + 1)
        val vibrator = context.getSystemService(android.os.Vibrator::class.java)
        vibrator.vibrate(android.os.VibrationEffect.createOneShot(1_000L, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        assertEquals(
            listOf(SugarWearAlarmType.URGENT_LOW),
            CgmAlarmCoordinator.pendingNotices(context).filter { it.type.usesGlucoseReading }.map { it.type },
        )
        CgmAlarmCoordinator.repeatActive(context, low.type, NOW + 300_000L)
        assertFalse(CgmAlarmCoordinator.acknowledgeEpisode(context, low))
        assertTrue(shadowOf(vibrator).isVibrating)
        CgmAlarmCoordinator.acknowledge(context, SugarWearAlarmType.URGENT_LOW, NOW + 2)
        assertFalse(shadowOf(vibrator).isVibrating)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `a pending and then cancelled history transfer leaves the live alarm delivered once`() =
        runTest {
            val packet = SensorProtocolReading("sensor-a", "session-a", 1L, 50.0, NOW, NOW)
            val store = CgmSensorStateStore(context)
            val pending =
                async {
                    publishCgmLiveBeforeBackfill(
                        live = packet,
                        publishLive = {
                            val live = it.toCgm()
                            store.save(store.read().copy(lastReading = live))
                            CgmAlarmCoordinator.onLiveReading(context, live, NOW)
                        },
                        requestHistory = { awaitCancellation() },
                    )
                }
            runCurrent()
            assertFalse(pending.isCompleted)
            val active = CgmAlarmCoordinator.read(context)
            assertTrue(active.alarms.any { it.type == SugarWearAlarmType.URGENT_LOW && it.state == SugarWearAlarmState.ACTIVE })
            assertEquals(50.0, requireNotNull(store.read().lastReading).glucoseMgDl, 0.0)

            pending.cancelAndJoin()
            CgmAlarmCoordinator.onLiveReading(context, requireNotNull(store.read().lastReading), NOW + 100L)
            assertEquals(active, CgmAlarmCoordinator.read(context))
        }

    @Test
    fun `restart completes a fresh alarm delivery interrupted after state commit`() {
        val live = reading("sensor-a", "session-a", 50.0)
        val store = CgmSensorStateStore(context)
        store.save(store.read().copy(lastReading = live))
        val pending =
            SugarWearAlarmInstance(
                type = SugarWearAlarmType.URGENT_LOW,
                state = SugarWearAlarmState.ACTIVE,
                sensorId = live.sensorId,
                sessionId = live.sessionId,
                triggeredAtEpochMs = NOW,
                conditionFirstMetAtEpochMs = NOW,
                triggerGlucoseMgDl = live.glucoseMgDl,
                initialDeliveryPending = true,
            )
        CgmAlertPolicyStore.setLocalEnabled(context, true)
        CgmAlarmSettingsStore.read(context)
        val snapshot = SugarWearAlarmSnapshot(live.sensorId, live.sessionId, listOf(pending))
        val prefs = context.applicationContext.getSharedPreferences(CgmAlarmCoordinator.PREFERENCES, Context.MODE_PRIVATE)
        val codec = kotlinx.serialization.json.Json { explicitNulls = false }
        prefs
            .edit()
            .putString(
                "state_v2",
                codec.encodeToString(SugarWearAlarmSnapshot.serializer(), snapshot),
            ).commit()
        assertTrue(CgmAlertPolicyStore.alarmsEnabled(context, NOW + 100L))
        assertEquals(snapshot, CgmAlarmCoordinator.read(context))

        CgmAlarmCoordinator.restore(context, NOW + 100L)
        val restored = CgmAlarmCoordinator.read(context).alarms.single()
        assertFalse(restored.initialDeliveryPending)
        assertEquals(NOW + 100L, restored.lastNotifiedAtEpochMs)
        CgmAlarmCoordinator.restore(context, NOW + 200L)
        assertEquals(restored, CgmAlarmCoordinator.read(context).alarms.single())
    }

    @Test
    fun `stored live alarm is evaluated once and leaves acknowledgement intact`() {
        val live = reading("sensor-a", "session-a", 50.0)
        CgmSensorStateStore(context).save(CgmSensorStateStore(context).read().copy(lastReading = live))
        CgmAlarmCoordinator.onLiveReading(context, live, NOW)
        val evaluated = CgmAlarmCoordinator.read(context)
        assertNotNull(evaluated.lastEvaluatedLiveReadingKey)
        assertTrue(evaluated.alarms.any { it.type == SugarWearAlarmType.URGENT_LOW && it.state == SugarWearAlarmState.ACTIVE })

        CgmAlarmCoordinator.acknowledge(context, SugarWearAlarmType.URGENT_LOW, NOW + 100)
        val acknowledged = CgmAlarmCoordinator.read(context)
        CgmAlarmCoordinator.onLiveReading(context, live, NOW + 200)
        assertEquals(acknowledged, CgmAlarmCoordinator.read(context))
    }

    @Test
    fun `live alarm intake rejects backfill display only and foreign sessions`() {
        val live = reading("sensor-a", "session-a", 50.0)
        listOf(
            live.copy(origin = app.sugarlicious.sensor.protocol.CgmReadingOrigin.BACKFILL),
            live.copy(displayOnly = true),
            live.copy(sessionId = "old-session"),
        ).forEach { CgmAlarmCoordinator.onLiveReading(context, it, NOW) }
        assertNull(CgmAlarmCoordinator.read(context).lastEvaluatedLiveReadingKey)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }

    private fun switchSensor(reading: CgmReading) {
        CgmSensorStateStore(context).save(
            CgmPersistedState(sensor = CgmSensor(reading.sensorId, reading.sessionId), collectorEnabled = true),
        )
    }

    private fun reading(
        sensorId: String,
        sessionId: String,
        glucose: Double,
        timestamp: Long = NOW,
    ) = CgmReading(
        id = "$sensorId-$sessionId-$glucose",
        source = DataSourceId.DEXCOM_G7_WATCH,
        sensorId = sensorId,
        sessionId = sessionId,
        glucoseMgDl = glucose,
        timestampEpochMs = timestamp,
        receivedAtEpochMs = timestamp,
    )

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val LOW_NOTIFICATION_ID = 7103
    }
}
