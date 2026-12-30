package app.sugarwear

import android.app.Activity
import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.Trend
import app.sugarlicious.sensor.protocol.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** Device-only presentation fixtures: never persist CGM samples, credentials or alarm episodes. */
class CgmDeviceScenarioInstrumentation : Instrumentation() {
    private val results = mutableListOf<String>()
    private lateinit var output: File
    private lateinit var activity: CgmWatchActivity
    private var nowBarOnly = false
    private var alarmFlowOnly = false
    private var runAudioTests = false
    private var pairingHeight: Int? = null
    private val now get() = System.currentTimeMillis()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        nowBarOnly = arguments?.getString("nowBarOnly") == "true"
        alarmFlowOnly = arguments?.getString("alarmFlowOnly") == "true"
        runAudioTests = arguments?.getString("audio") == "true"
        start()
    }

    override fun onStart() {
        if (alarmFlowOnly) {
            verifyAlarmFlow()
            return
        }
        if (nowBarOnly) {
            captureNowBar()
            return
        }
        output = File(targetContext.filesDir, if (runAudioTests) "device-scenarios" else "device-scenarios-visual").apply { mkdirs() }
        val before = CgmSensorStateStore(targetContext).read()
        val manager = targetContext.getSystemService(NotificationManager::class.java)
        val idMethod = CgmAlarmNotifier::class.java.getDeclaredMethod("notificationId", SugarWearAlarmType::class.java).apply { isAccessible = true }
        SugarWearAlarmType.entries.filterNot { CgmAlarmCoordinator.isVisible(targetContext, it) }.forEach {
            manager.cancel(idMethod.invoke(CgmAlarmNotifier, it) as Int)
        }
        try {
            activity = startActivitySync(Intent(targetContext, CgmWatchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as CgmWatchActivity
            waitForIdleSync()
            Thread.sleep(700)
            val sensor = CgmSensor("device-fixture", "device-session", deviceAddress = "AA:BB:CC:DD:EE:FF", state = CgmSensorState.ACTIVE)

            fun reading(value: Double = 120.0, trend: Trend = Trend.FLAT, age: Long = 0L) = CgmReading("device-fixture", DataSourceId.DEXCOM_G7_WATCH, sensor.sensorId, sensor.sessionId!!, value, now - age, now - age, trend = trend)
            val base = CgmPersistedState(sensor = sensor, collectorEnabled = true, lastReading = reading(), authenticationState = CgmAuthenticationState.AUTHENTICATED)

            fun snapshot(state: CgmPersistedState = base, permission: Boolean = true, bluetooth: Boolean = true, transition: CgmUiSensorTransition? = null, alarms: List<SugarWearAlarmInstance> = emptyList()) = CgmOverviewSnapshot(state, state.sensor != null, emptyList(), transition, pendingAlarms = alarms, bluetoothPermission = permission, bluetoothEnabled = bluetooth, lastValidReading = state.lastReading?.takeIf { it.status == CgmReadingStatus.VALID }, pairingCode = "0123")
            captureOverview("live", snapshot())
            captureOverview("no-sensor", snapshot(CgmPersistedState()))
            captureOverview("paused", snapshot(base.copy(collectorEnabled = false), transition = CgmUiSensorTransition(CgmUiSensorAction.PAUSE, now, sensor.sensorId, sensor.sessionId)))
            captureOverview("bluetooth-off", snapshot(bluetooth = false))
            captureOverview("permission-missing", snapshot(permission = false))
            captureOverview("sensor-error", snapshot(base.copy(sensor = sensor.copy(state = CgmSensorState.ERROR), lastReading = reading().copy(status = CgmReadingStatus.SENSOR_ERROR))))
            captureOverview("signal-loss", snapshot(base.copy(lastReading = reading(age = 25 * 60_000L))))
            captureOverview("resume", snapshot(base.copy(lastReading = reading(age = 5 * 60_000L), protocolState = CgmProtocolState.SCANNING), transition = CgmUiSensorTransition(CgmUiSensorAction.RESUME, now - 1_000L, sensor.sensorId, sensor.sessionId)))
            captureOverview("waiting-first-value", snapshot(base.copy(lastReading = null, protocolState = CgmProtocolState.AUTHENTICATED, lastSuccessfulConnectionEpochMs = now), transition = CgmUiSensorTransition(CgmUiSensorAction.PAIR, now - 1_000L, sensor.sensorId, sensor.sessionId, connectedAt = now)))
            val warmingUp = sensor.copy(state = CgmSensorState.WARMUP, sensorStartEpochMs = now - 6 * 60_000L)
            captureOverview(
                "sensor-warmup",
                snapshot(base.copy(sensor = warmingUp, lastReading = null, pairingStartedAtEpochMs = now - 1_000L)),
                CgmPairingUiState(step = CgmPairingScreenStep.CONNECTING, draft = "0123", startedAt = now - 1_000L),
            )
            captureOverview("pairing-code", snapshot(CgmPersistedState()), CgmPairingUiState(step = CgmPairingScreenStep.ENTER_CODE, draft = "0123"))
            captureOverview("pairing-connecting", snapshot(base.copy(lastReading = null, protocolState = CgmProtocolState.SCANNING)), CgmPairingUiState(step = CgmPairingScreenStep.CONNECTING, draft = "0123", startedAt = now - 1_000L))
            captureOverview("pairing-error", snapshot(base.copy(lastReading = null)), CgmPairingUiState(step = CgmPairingScreenStep.ENTER_CODE, failureMessage = "Test: Sensor nicht gefunden"))
            captureOverview("pairing-success", snapshot(base), CgmPairingUiState(step = CgmPairingScreenStep.CONNECTED))
            captureOverview("unlink-failed", snapshot(base), CgmPairingUiState(unlinkFailed = true, unlinkFailureReason = "Test: Bond-Removal nicht bestätigt"))
            captureOverview("unlink-confirmed", snapshot(CgmPersistedState()), CgmPairingUiState(offerStop = true))
            for (type in SugarWearAlarmType.entries) {
                val trend =
                    when (type) {
                        SugarWearAlarmType.RAPID_RISE -> Trend.DOUBLE_UP
                        SugarWearAlarmType.RAPID_FALL -> Trend.DOUBLE_DOWN
                        SugarWearAlarmType.LOW, SugarWearAlarmType.URGENT_LOW, SugarWearAlarmType.URGENT_LOW_SOON -> Trend.SINGLE_DOWN
                        else -> Trend.SINGLE_UP
                    }
                val value =
                    when (type) {
                        SugarWearAlarmType.LOW, SugarWearAlarmType.URGENT_LOW -> 65.0
                        SugarWearAlarmType.URGENT_LOW_SOON -> 90.0
                        else -> 202.0
                    }
                val sample = reading(value, trend)
                val alarm =
                    SugarWearAlarmInstance(
                        type,
                        SugarWearAlarmState.ACTIVE,
                        sensor.sensorId,
                        sensor.sessionId,
                        triggeredAtEpochMs = now,
                        conditionFirstMetAtEpochMs = now,
                        triggerGlucoseMgDl = value.takeIf { type.usesGlucoseReading },
                        triggerTrend = trend.name.takeIf { type.usesGlucoseReading },
                    )
                captureOverview("alarm-${type.id}", snapshot(base.copy(lastReading = sample), alarms = listOf(alarm)))
            }
            for (artwork in CgmAlarmArtwork.entries) {
                onUi {
                    applyCgmAlarmFullBleedChrome(activity.window)
                    val value =
                        when (artwork) {
                            CgmAlarmArtwork.LOW -> 65.0
                            CgmAlarmArtwork.LOW_SOON -> 90.0
                            else -> 202.0
                        }
                    val appearance = CgmAppearanceStore(targetContext)
                    val palette = appearance.load()
                    val role =
                        when (CgmGraphColorStore(targetContext).readThresholds().classify(value)) {
                            app.sugarlicious.model.CgmRangeClass.VERY_HIGH, app.sugarlicious.model.CgmRangeClass.HIGH -> CgmAppearanceRole.GLUCOSE_HIGH
                            app.sugarlicious.model.CgmRangeClass.VERY_LOW, app.sugarlicious.model.CgmRangeClass.LOW -> CgmAppearanceRole.GLUCOSE_LOW
                            app.sugarlicious.model.CgmRangeClass.IN_RANGE -> CgmAppearanceRole.GLUCOSE_IN_RANGE
                            null -> CgmAppearanceRole.GLUCOSE_NO_SOURCE
                        }
                    val view =
                        CgmAlarmFullBleedView(
                            activity,
                            artwork,
                            reading(
                                value,
                                when (artwork) {
                                    CgmAlarmArtwork.RAPID_FALL -> Trend.DOUBLE_DOWN
                                    CgmAlarmArtwork.RAPID_RISE -> Trend.DOUBLE_UP
                                    CgmAlarmArtwork.LOW, CgmAlarmArtwork.LOW_SOON -> Trend.SINGLE_DOWN
                                    else -> Trend.SINGLE_UP
                                },
                            ),
                            glucoseColor = palette.argb(role),
                            trendStyle = appearance.trendArrowStyle().renderSpec(),
                        )
                    method("showScreen", View::class.java).invoke(activity, view)
                }
                capture("full-${artwork.name.lowercase()}")
            }
            onUi {
                val appearance = CgmAppearanceStore(targetContext)
                method("showScreen", View::class.java).invoke(activity, CgmAlarmFullBleedView(activity, CgmAlarmArtwork.HIGH, reading(202.0, Trend.DOUBLE_UP), glucoseColor = appearance.load().argb(CgmAppearanceRole.GLUCOSE_HIGH), trendStyle = appearance.trendArrowStyle().renderSpec()))
            }
            capture("full-high-double-trend")
            uiAutomation.executeShellCommand("input keyevent 3").close()
            Thread.sleep(500)
            // Dedicated test notification IDs and the existing bounded settings test path.
            for (type in SugarWearAlarmType.entries) {
                if (!runAudioTests) {
                    results += "SKIP sound ${type.id}: silent visual run"
                    continue
                }
                if (CgmAlarmCoordinator.isActive(targetContext, type)) {
                    results += "SKIP audio ${type.id}: real episode active"
                    continue
                }
                onUi { CgmAlarmNotifier.showTest(targetContext, type, CgmAlarmSettingsStore.read(targetContext)) }
                Thread.sleep(1_200)
                val manager = targetContext.getSystemService(NotificationManager::class.java)
                check(manager.activeNotifications.any { it.id == CgmAlarmNotifier.testNotificationId(type) }) { "Test notification missing: $type" }
                capture("notification-${type.id}")
                results += "PASS notification ${type.id}; audioPlaying=${CgmAlarmAudioService.isPlaying()}"
                if (!CgmAlarmCoordinator.isActive(targetContext, type)) onUi { CgmAlarmAudioService.stop(targetContext, type) }
                manager.cancel(CgmAlarmNotifier.testNotificationId(type))
            }
            if (!runAudioTests) {
                val manager = targetContext.getSystemService(NotificationManager::class.java)
                val idMethod = CgmAlarmNotifier::class.java.getDeclaredMethod("notificationId", SugarWearAlarmType::class.java).apply { isAccessible = true }
                for (type in SugarWearAlarmType.entries) {
                    val id = idMethod.invoke(CgmAlarmNotifier, type) as Int
                    if (manager.activeNotifications.any { it.id == id } || CgmAlarmCoordinator.isActive(targetContext, type)) {
                        results += "SKIP silent notification ${type.id}: real notice present"
                        continue
                    }
                    uiAutomation.executeShellCommand("input keyevent 3").close()
                    Thread.sleep(400)
                    val settings = CgmAlarmSettingsStore.read(targetContext)
                    val channel = manager.getNotificationChannel(CgmAlarmNotifier.channelId(targetContext, type, settings))
                    if (channel?.sound != null || channel?.shouldVibrate() == true) {
                        results += "SKIP silent notification ${type.id}: user channel may make sound or vibrate"
                        continue
                    }
                    val audioWasPlaying = CgmAlarmAudioService.isPlaying()
                    val sampleTrend =
                        when (type) {
                            SugarWearAlarmType.RAPID_RISE -> Trend.DOUBLE_UP
                            SugarWearAlarmType.RAPID_FALL -> Trend.DOUBLE_DOWN
                            SugarWearAlarmType.LOW, SugarWearAlarmType.URGENT_LOW, SugarWearAlarmType.URGENT_LOW_SOON -> Trend.SINGLE_DOWN
                            else -> Trend.SINGLE_UP
                        }
                    val sampleValue =
                        when (type) {
                            SugarWearAlarmType.LOW, SugarWearAlarmType.URGENT_LOW -> 65.0
                            SugarWearAlarmType.URGENT_LOW_SOON -> 90.0
                            else -> 202.0
                        }
                    val sample =
                        reading(sampleValue, sampleTrend, if (type == SugarWearAlarmType.SIGNAL_LOSS) 25 * 60_000L else 0L).let {
                            if (type == SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM) it.copy(status = CgmReadingStatus.SENSOR_ERROR) else it
                        }
                    val preview = SugarWearAlarmInstance(type, SugarWearAlarmState.ACTIVE, sensor.sensorId, sensor.sessionId, triggeredAtEpochMs = now, conditionFirstMetAtEpochMs = now)
                    onUi { CgmAlarmNotifier.show(targetContext, preview.copy(triggerGlucoseMgDl = sample.glucoseMgDl.takeIf { sample.status == CgmReadingStatus.VALID }, triggerTrend = sample.trend.name), settings, onlyAlertOnce = true) }
                    val deadline = System.currentTimeMillis() + 5_000L
                    var posted = manager.activeNotifications.firstOrNull { it.id == id }?.notification
                    while (posted == null && System.currentTimeMillis() < deadline) {
                        Thread.sleep(50)
                        posted = manager.activeNotifications.firstOrNull { it.id == id }?.notification
                    }
                    val delivered = posted ?: error("Notification was not published: $type")
                    val expectedIcon = if (type == SugarWearAlarmType.SENSOR_END_24H) R.drawable.ic_sensorend else R.drawable.ic_cgm_notification
                    check(delivered.smallIcon.resId == expectedIcon && delivered.getLargeIcon() == null) { "Unexpected notification icon: $type" }
                    val previewId = CgmAlarmNotifier.testNotificationId(type)
                    onUi {
                        val marked =
                            android.app.Notification.Builder
                                .recoverBuilder(targetContext, delivered)
                                .setContentTitle("[TEST] ${cgmAlarmHeadline(type)}")
                                .setActions()
                                .setSilent(true)
                                .build()
                        manager.notify(previewId, marked)
                    }
                    if (!CgmAlarmCoordinator.isActive(targetContext, type)) manager.cancel(id)
                    Thread.sleep(700)
                    check(manager.activeNotifications.any { it.id == previewId }) { "Silent production notification missing: $type" }
                    if (!audioWasPlaying) check(!CgmAlarmAudioService.isPlaying()) { "Silent preview started playback" }
                    capture("silent-notification-${type.id}-headsup")
                    uiAutomation.executeShellCommand("input swipe 24 240 450 240 350").close()
                    Thread.sleep(600)
                    capture("silent-notification-${type.id}-card")
                    manager.cancel(previewId)
                    results += "PASS silent production notification ${type.id}; no playback requested"
                }
            }
            val after = CgmSensorStateStore(targetContext).read()
            check(before.sensor?.sensorId == after.sensor?.sensorId && before.sensor?.sessionId == after.sensor?.sessionId && before.collectorEnabled == after.collectorEnabled) { "Sensor association or reception setting changed" }
            results += "PASS real sensor association and collector setting preserved"
            onUi { activity.finish() }
            File(output, "results.txt").writeText(results.joinToString("\n"))
            finish(Activity.RESULT_OK, Bundle().apply { putString("result", "PASS ${results.size} device checks; files/device-scenarios") })
        } catch (error: Exception) {
            if (::activity.isInitialized) onUi { activity.finish() }
            File(output, "results.txt").writeText(results.joinToString("\n") + "\nFAIL " + error.stackTraceToString())
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("failure", error.toString()) })
        }
    }

    /** Uses synthetic UI snapshots and restores the alarm runtime immediately after each OK click. */
    private fun verifyAlarmFlow() {
        val context = targetContext
        val collector = CgmSensorStateStore(context)
        val before = collector.read()
        val manager = context.getSystemService(NotificationManager::class.java)
        val prefs = context.getSharedPreferences(CgmAlarmCoordinator.PREFERENCES, android.content.Context.MODE_PRIVATE)
        val stateKey = "state_v2"
        val noticesKey = "pending_notices_v2"
        val codec = kotlinx.serialization.json.Json { explicitNulls = false }
        val noticeCodec = kotlinx.serialization.builtins.ListSerializer(SugarWearAlarmInstance.serializer())
        val captures = File(context.filesDir, "alarm-flow-check").apply { mkdirs() }
        val idMethod = CgmAlarmNotifier::class.java.getDeclaredMethod("notificationId", SugarWearAlarmType::class.java).apply { isAccessible = true }
        val report = mutableListOf<String>()

        fun shell(command: String) {
            uiAutomation.executeShellCommand(command).use {
                android.os.ParcelFileDescriptor
                    .AutoCloseInputStream(it)
                    .readBytes()
            }
        }

        fun screenshot(name: String) {
            val bitmap = uiAutomation.takeScreenshot() ?: return
            File(captures, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }

        fun ok(view: View): View? {
            if (view is TextView && view.text.toString() == context.getString(android.R.string.ok) && view.isClickable) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) ok(view.getChildAt(index))?.let { return it }
            return null
        }
        val outcome =
            try {
                val sensor = checkNotNull(before.sensor) { "A paired sensor is required for episode validation" }
                val session = sensor.sessionId ?: sensor.sensorId
                activity = startActivitySync(Intent(context, CgmWatchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as CgmWatchActivity
                val fixtures = SugarWearAlarmType.entries.map { it to false } + (SugarWearAlarmType.TECHNICAL_WARNING to true)
                for ((type, bluetooth) in fixtures) {
                    val name = if (bluetooth) "bluetooth-off" else type.id
                    val id = idMethod.invoke(CgmAlarmNotifier, type) as Int
                    val date = now
                    val error = CgmCollectorError("G7-TEST", false, date, "Gerätetest")
                    val alarm =
                        SugarWearAlarmInstance(
                            type,
                            SugarWearAlarmState.ACTIVE,
                            sensor.sensorId,
                            session,
                            triggeredAtEpochMs = date,
                            conditionFirstMetAtEpochMs = date,
                            triggerGlucoseMgDl = if (type.usesGlucoseReading) 62.0 else null,
                            triggerTrend = if (type.usesGlucoseReading) Trend.FORTY_FIVE_DOWN.name else null,
                            technicalErrorSignature = if (bluetooth) "$CGM_BLUETOOTH_OFF_CODE|Bluetooth ist ausgeschaltet" else null,
                        )
                    val settings = CgmAlarmSettingsStore.readActive(context)
                    CgmAlarmNotifier.ensureAllChannels(context, settings)
                    val channel = checkNotNull(manager.getNotificationChannel(CgmAlarmNotifier.channelId(context, type, settings)))
                    check(channel.sound == null && !channel.shouldVibrate()) { "$name: user channel is audible" }
                    var posted = false
                    try {
                        shell("input keyevent KEYCODE_WAKEUP")
                        shell("input keyevent KEYCODE_HOME")
                        Thread.sleep(1_200)
                        synchronized(CgmSensorStateStore.lifecycleLock) {
                            check(CgmAlarmCoordinator.read(context).alarms.none { it.state == SugarWearAlarmState.ACTIVE || it.state == SugarWearAlarmState.SNOOZED }) { "$name: real alarm active or snoozed" }
                            check(manager.activeNotifications.none { it.id == id }) { "$name: real notification already posted" }
                            CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = true)
                            posted = true
                        }
                        Thread.sleep(1_000)
                        if (manager.activeNotifications.none { it.id == id }) {
                            synchronized(CgmSensorStateStore.lifecycleLock) {
                                check(CgmAlarmCoordinator.read(context).alarms.none { it.state == SugarWearAlarmState.ACTIVE || it.state == SugarWearAlarmState.SNOOZED }) { "$name: real alarm active or snoozed" }
                                CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = true)
                            }
                            Thread.sleep(1_000)
                        }
                        val notice = checkNotNull(manager.activeNotifications.firstOrNull { it.id == id }?.notification) { "$name: notification missing" }
                        val card = checkNotNull(notice.extras.getBundle("customDisplayBundle")?.getBundle("nowBarData")) { "$name: Now Bar data missing" }
                        val title = checkNotNull(card.getString("cardContents"))
                        check(title.isNotBlank() && notice.fullScreenIntent == null) { "$name: invalid alarm notification" }
                        shell("input keyevent KEYCODE_WAKEUP")
                        shell("input keyevent KEYCODE_HOME")
                        Thread.sleep(700)
                        screenshot("$name-nowbar")
                        val bounds = activity.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
                        val tapX = bounds.centerX()
                        val tapY = bounds.top + bounds.height() * 89 / 100
                        shell("input tap $tapX $tapY")
                        Thread.sleep(850)
                        val episode = cgmAlarmEpisodeKey(alarm)
                        val tapOpened = activity.intent.getStringExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE) == episode
                        if (!tapOpened) {
                            notice.contentIntent.send()
                            Thread.sleep(850)
                        }
                        check(activity.intent.getStringExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE) == episode) { "$name: notification did not open the alarm in SugarWear" }

                        val sample = CgmReading("alarm-flow-fixture", DataSourceId.DEXCOM_G7_WATCH, sensor.sensorId, session, 120.0, date, date)
                        val state =
                            before.copy(
                                sensor = sensor.copy(state = if (type == SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM) CgmSensorState.ERROR else CgmSensorState.ACTIVE),
                                collectorEnabled = true,
                                lastReading =
                                    when (type) {
                                        SugarWearAlarmType.SIGNAL_LOSS -> sample.copy(timestampEpochMs = date - 40 * 60_000L)
                                        SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> sample.copy(status = CgmReadingStatus.SENSOR_ERROR)
                                        else -> sample
                                    },
                                lastError = error.takeIf { type == SugarWearAlarmType.TECHNICAL_WARNING && !bluetooth },
                            )
                        val snapshot = CgmOverviewSnapshot(state, true, emptyList(), null, pendingAlarms = listOf(alarm), bluetoothEnabled = !bluetooth)

                        fun render(viewState: CgmOverviewSnapshot) {
                            field("overviewResumed").setBoolean(activity, true)
                            field("overviewState").set(activity, CgmOverviewState(viewState, now))
                            field("screenBuilt").setBoolean(activity, false)
                            try {
                                method("refreshScreen").invoke(activity)
                            } finally {
                                field("overviewResumed").setBoolean(activity, false)
                            }
                        }

                        onUi {
                            render(snapshot)
                            val drawer = checkNotNull(activity.window.decorView.findViewWithTag<View>("overview-alarm-drawer")) { "$name: alarm drawer missing" }
                            val tile = checkNotNull(drawer.findViewWithTag<View>("glucose-tile-alarm")) { "$name: alarm tile missing" }
                            val button = checkNotNull(ok(tile)) { "$name: OK missing" }
                            synchronized(CgmSensorStateStore.lifecycleLock) {
                                check(CgmAlarmCoordinator.read(context).alarms.none { it.state == SugarWearAlarmState.ACTIVE || it.state == SugarWearAlarmState.SNOOZED }) { "$name: real alarm appeared during test" }
                                val originalState = prefs.getString(stateKey, null)
                                val originalNotices = prefs.getString(noticesKey, null)
                                try {
                                    val runtime = CgmAlarmCoordinator.read(context).copy(sensorId = sensor.sensorId, sessionId = session, alarms = listOf(alarm))
                                    prefs
                                        .edit()
                                        .putString(stateKey, codec.encodeToString(SugarWearAlarmSnapshot.serializer(), runtime))
                                        .putString(noticesKey, codec.encodeToString(noticeCodec, listOf(alarm)))
                                        .apply()
                                    check(button.performClick()) { "$name: OK click not handled" }
                                    check(CgmAlarmCoordinator.pendingNotices(context).none { cgmAlarmEpisodeKey(it) == episode }) { "$name: alarm still open after OK" }
                                    check(manager.activeNotifications.none { it.id == id }) { "$name: notification still posted after OK" }
                                } finally {
                                    prefs
                                        .edit()
                                        .putString(stateKey, originalState)
                                        .putString(noticesKey, originalNotices)
                                        .apply()
                                }
                            }
                            render(snapshot.copy(pendingAlarms = emptyList()))
                            check(activity.window.decorView.findViewWithTag<View>("overview-alarm-drawer") == null) { "$name: alarm drawer persisted after OK" }
                        }
                        val problem =
                            when {
                                bluetooth -> "Bluetooth"
                                type == SugarWearAlarmType.SIGNAL_LOSS -> "Signalverlust"
                                type == SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> "Sensorfehler"
                                type == SugarWearAlarmType.TECHNICAL_WARNING -> "Technisches Problem"
                                else -> null
                            }
                        if (problem != null) {
                            fun contains(view: View): Boolean =
                                (view is TextView && view.text.contains(problem)) ||
                                    (view is ViewGroup && (0 until view.childCount).any { contains(view.getChildAt(it)) })
                            onUi {
                                val host = checkNotNull(activity.window.decorView.findViewWithTag<View>("glucose-host"))
                                check(contains(host)) { "$name: problem missing from glucose tile after OK" }
                            }
                            screenshot("$name-after-ok")
                        }
                        report += "PASS $name | $title | physical tap=$tapOpened | OK | persistent problem=${problem != null}"
                    } catch (error: Exception) {
                        report += "FAIL $name: $error"
                    } finally {
                        synchronized(CgmSensorStateStore.lifecycleLock) {
                            if (posted && !CgmAlarmCoordinator.isActive(context, type)) manager.cancel(id)
                        }
                    }
                }
                val passed = report.count { it.startsWith("PASS") }
                (if (passed == fixtures.size) Activity.RESULT_OK else Activity.RESULT_CANCELED) to
                    Bundle().apply { putString("result", "$passed/${fixtures.size} alarm scenarios passed") }
            } catch (error: Exception) {
                report += error.stackTraceToString()
                Activity.RESULT_CANCELED to Bundle().apply { putString("failure", error.toString()) }
            }
        val after = collector.read()
        val sensorPreserved =
            before.sensor?.sensorId == after.sensor?.sensorId &&
                before.sensor?.sessionId == after.sensor?.sessionId &&
                before.collectorEnabled == after.collectorEnabled
        report += "Sensor association and reception setting preserved: $sensorPreserved"
        val result = File(captures, "results.txt").apply { writeText(report.joinToString("\n")) }
        if (::activity.isInitialized) onUi { activity.finish() }
        if (sensorPreserved) finish(outcome.first, outcome.second) else finish(Activity.RESULT_CANCELED, Bundle().apply { putString("failure", "Sensor association changed: ${result.name}") })
    }

    private fun captureNowBar() {
        val context = targetContext
        val manager = context.getSystemService(NotificationManager::class.java)
        val before = CgmSensorStateStore(context).read()
        val captures = File(context.filesDir, "now-bar-check").apply { mkdirs() }
        val idMethod =
            CgmAlarmNotifier::class.java
                .getDeclaredMethod("notificationId", SugarWearAlarmType::class.java)
                .apply { isAccessible = true }
        val result =
            try {
                for ((type, value, trend) in listOf(
                    Triple(SugarWearAlarmType.HIGH, 184.0, "FORTY_FIVE_UP"),
                    Triple(SugarWearAlarmType.LOW, 62.0, "FORTY_FIVE_DOWN"),
                )) {
                    val id = idMethod.invoke(CgmAlarmNotifier, type) as Int
                    val settings = CgmAlarmSettingsStore.readActive(context)
                    CgmAlarmNotifier.ensureAllChannels(context, settings)
                    val channel = requireNotNull(manager.getNotificationChannel(CgmAlarmNotifier.channelId(context, type, settings)))
                    check(channel.sound == null && !channel.shouldVibrate()) { "Alarm channel is not silent: $type" }
                    var published = false
                    try {
                        uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
                        uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
                        synchronized(CgmSensorStateStore.lifecycleLock) {
                            check(SugarWearAlarmType.entries.none { it.usesGlucoseReading && CgmAlarmCoordinator.isActive(context, it) }) { "Real glucose alarm active" }
                            check(manager.activeNotifications.none { it.id == id }) { "Notification already posted: $type" }
                            val preview =
                                SugarWearAlarmInstance(
                                    type,
                                    SugarWearAlarmState.ACTIVE,
                                    triggeredAtEpochMs = now,
                                    triggerGlucoseMgDl = value,
                                    triggerTrend = trend,
                                )
                            CgmAlarmNotifier.show(context, preview, settings, onlyAlertOnce = true)
                            published = true
                        }
                        Thread.sleep(1_000)
                        val notification = checkNotNull(manager.activeNotifications.firstOrNull { it.id == id }?.notification) { "Preview notification missing: $type" }
                        val card = checkNotNull(notification.extras.getBundle("customDisplayBundle")?.getBundle("nowBarData")) { "Now Bar payload missing: $type" }
                        val expected = if (type == SugarWearAlarmType.HIGH) "HOCH 184 ↗" else "TIEF 62 ↘"
                        check(card.getString("cardContents") == expected) { "Unexpected Now Bar text for $type: ${card.getString("cardContents")}" }
                        Thread.sleep(5_000)
                        uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
                        uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
                        repeat(12) { index ->
                            Thread.sleep(500)
                            val screenshot = requireNotNull(uiAutomation.takeScreenshot())
                            File(captures, "${type.id}-$index.png").outputStream().use { screenshot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            screenshot.recycle()
                        }
                    } finally {
                        synchronized(CgmSensorStateStore.lifecycleLock) {
                            if (published && !CgmAlarmCoordinator.isActive(context, type)) manager.cancel(id)
                        }
                    }
                }
                val after = CgmSensorStateStore(context).read()
                check(before.sensor?.sensorId == after.sensor?.sensorId && before.sensor?.sessionId == after.sensor?.sessionId && before.collectorEnabled == after.collectorEnabled)
                Activity.RESULT_OK to Bundle().apply { putString("result", "PASS high and low Now Bar payloads and screenshots; sensor association preserved") }
            } catch (error: Exception) {
                Activity.RESULT_CANCELED to Bundle().apply { putString("failure", error.toString()) }
            }
        finish(result.first, result.second)
    }

    private fun onUi(action: () -> Unit) {
        var failure: Exception? = null
        super.runOnMainSync {
            try {
                action()
            } catch (error: Exception) {
                failure = error
            }
        }
        failure?.let { throw it }
    }

    private fun field(name: String) = CgmWatchActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun method(name: String, vararg parameters: Class<*>) = CgmWatchActivity::class.java.getDeclaredMethod(name, *parameters).apply { isAccessible = true }

    private fun captureOverview(name: String, snapshot: CgmOverviewSnapshot, pairing: CgmPairingUiState = CgmPairingUiState()) {
        onUi {
            field("overviewResumed").setBoolean(activity, false)
            val model = ViewModelProvider(activity)[SensorConnectionViewModel::class.java]
            val stateField = SensorConnectionViewModel::class.java.getDeclaredField("mutableState").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val state = stateField.get(model) as MutableStateFlow<CgmPairingUiState>
            state.value = pairing
            field("overviewState").set(activity, CgmOverviewState(snapshot, now))
            field("screenBuilt").setBoolean(activity, false)
            field("openAlarms").set(activity, emptyList<SugarWearAlarmInstance>())
            method("refreshScreen").invoke(activity)
            if (snapshot.pendingAlarms.isNotEmpty()) {
                field("overviewResumed").setBoolean(activity, true)
                try {
                    method("renderOverviewAlarms", List::class.java, CgmAppearancePalette::class.java)
                        .invoke(activity, snapshot.pendingAlarms, CgmAppearanceStore(activity).load())
                } finally {
                    field("overviewResumed").setBoolean(activity, false)
                }
                checkNotNull(activity.window.decorView.findViewWithTag<View>("overview-alarm-drawer")) { "Missing alarm drawer: $name" }
            }

            fun isolateActions(view: View) {
                if (view !is EditText && view.hasOnClickListeners()) view.setOnClickListener { /* Presentation fixture: no real sensor commands. */ }
                if (view is ViewGroup) for (index in 0 until view.childCount) isolateActions(view.getChildAt(index))
            }
            isolateActions(activity.window.decorView)
            val host = activity.window.decorView.findViewWithTag<ViewGroup>("glucose-host")
            check(host != null && host.childCount == 2) { "Expected one glucose heading and one tile: $name" }
            if (pairing.step == CgmPairingScreenStep.ENTER_CODE) {
                check(findEditor(host) != null) { "Inline editor missing" }
            }
        }
        capture(name)
        onUi {
            if (name == "sensor-warmup") {
                val card = checkNotNull(activity.window.decorView.findViewWithTag<ViewGroup>(CgmWarmupTokens.CARD_TAG))
                check((card.getChildAt(0) as TextView).text.toString() == "25") { "Wrong sensor warmup time" }
                check((card.getChildAt(1) as TextView).text.toString() == targetContext.getString(R.string.cgm_warmup_minutes))
            } else if (pairing.step != null) {
                val card = activity.window.decorView.findViewWithTag<View>("glucose-tile-pairing")
                pairingHeight?.let { check(card.height == it) { "Pairing tile changed height: $name" } }
                pairingHeight = card.height
            }
            if (name == "resume" || name == "pairing-connecting") {
                val code = activity.window.decorView.findViewWithTag<TextView>("connection-sensor-code")
                check(code?.text?.toString() == "0123") { "Submitted sensor code missing below progress: $name" }
            }

            fun scroll(view: View): ScrollView? {
                if (view is ScrollView) return view
                if (view is ViewGroup) for (index in 0 until view.childCount) scroll(view.getChildAt(index))?.let { return it }
                return null
            }
            val host = activity.window.decorView.findViewWithTag<ViewGroup>("glucose-host")
            val container = scroll(activity.window.decorView)
            if (container != null && host != null) container.scrollTo(0, (host.bottom - container.height + 28 * activity.resources.displayMetrics.density).toInt().coerceAtLeast(0))
        }
        capture("$name-bottom")
        if (name == "pairing-code") {
            val tap = IntArray(2)
            onUi {
                val editor = findEditor(activity.window.decorView)!!
                editor.getLocationOnScreen(tap)
                tap[0] += editor.width / 2
                tap[1] += editor.height / 2
            }
            uiAutomation.executeShellCommand("input tap ${tap[0]} ${tap[1]}").close()
            Thread.sleep(500)
            onUi {
                val editor = findEditor(activity.window.decorView)!!
                editor.requestFocus()
                activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(editor, 0)
            }
            Thread.sleep(700)
            capture("pairing-code-keyboard")
            onUi {
                val editor = findEditor(activity.window.decorView)!!
                activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(editor.windowToken, 0)
                editor.clearFocus()
                check(editor.text.toString() == "0123") { "Keyboard return lost pairing draft" }
            }
            Thread.sleep(350)
        }
    }

    private fun findEditor(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) findEditor(view.getChildAt(index))?.let { return it }
        return null
    }

    private fun capture(name: String) {
        waitForIdleSync()
        Thread.sleep(250)
        onUi {
            fun validate(view: View) {
                if (view is TextView && view.parent is CgmAlarmFullBleedView && view.isShown && view.width > 0) {
                    val layout = view.layout ?: error("Native alarm text has no layout: $name (${view.text})")
                    check(layout.getLineEnd(0) == view.text.length) { "Truncated native alarm text: $name" }
                    check(layout.height <= view.height - view.compoundPaddingTop - view.compoundPaddingBottom) { "Vertically clipped native alarm text: $name" }
                }
                if (view is ViewGroup) for (index in 0 until view.childCount) validate(view.getChildAt(index))
            }
            validate(activity.window.decorView)
        }
        val bitmap = uiAutomation.takeScreenshot() ?: error("Screenshot unavailable: $name")
        File(output, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        results += "PASS screenshot $name ${bitmap.width}x${bitmap.height}"
    }
}
