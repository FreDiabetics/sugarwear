package app.sugarwear

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.sugarlicious.complications.ActiveProviderUpdates
import app.sugarlicious.complications.ApexGlucoseRangeComplication
import app.sugarlicious.complications.ComplicationUpdatePlanner
import app.sugarlicious.model.TherapyDisplayFormatter
import app.sugarlicious.model.Trend
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import kotlinx.serialization.json.Json

internal object CgmAlarmSettingsStore {
    fun read(context: Context, now: Long = System.currentTimeMillis()): SugarWearAlarmSettings =
        SugarWearAlarmMigration.migrateIfNeeded(context).expireQuietMode(now)

    fun readActive(context: Context, now: Long = System.currentTimeMillis()): SugarWearAlarmSettings =
        read(context, now).let { it.forProfile(it.activeProfile(now).profile) }

    fun write(
        context: Context,
        settings: SugarWearAlarmSettings,
        now: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        val previous = read(context, now)
        SugarWearAlarmMigration.writeSettings(context, settings)
        val quietMode = settings.quietModeAt(now)
        if (quietMode != null && previous.quietModeAt(now) != quietMode) {
            CgmAlarmAudioService.stop(context)
            if (quietMode == SugarWearQuietMode.MUTE) context.getSystemService(android.os.Vibrator::class.java)?.cancel()
        }
        if (previous.manualProfile != settings.manualProfile || previous.schedule != settings.schedule || previous.scheduleEnabled != settings.scheduleEnabled) {
            CgmAlarmCoordinator.onProfileConfigurationChanged(context, previous.activeProfile(now), settings.activeProfile(now), now)
        }
        val selected = settings.activeProfile(now).profile
        CgmAlarmCoordinator.onGlucoseRulesEnabled(context, previous.forProfile(selected), settings.forProfile(selected), now)
        CgmSignalLossMonitor.scheduleFromState(context, CgmSensorStateStore(context).read(), now)
        CgmCollectorTileService.requestUpdate(context)
        val previousRules = previous.forProfile(previous.activeProfile(now).profile)
        val currentRules = settings.forProfile(selected)
        val rangeChanged =
            listOf(SugarWearAlarmType.LOW, SugarWearAlarmType.HIGH).any {
                previousRules.ruleFor(it).thresholdMgDl != currentRules.ruleFor(it).thresholdMgDl
            }
        if (rangeChanged) {
            ActiveProviderUpdates.requestKnownActive(context, ApexGlucoseRangeComplication::class.java)
            ActiveProviderUpdates.requestKnownActive(context, app.sugarlicious.complications.TitrTextComplication::class.java)
            ActiveProviderUpdates.requestKnownActive(context, app.sugarlicious.complications.TirPairTextComplication::class.java)
            ComplicationUpdatePlanner.graphProviders.forEach { ActiveProviderUpdates.requestKnownActive(context, it) }
        }
    }
}

internal object CgmAlarmCoordinator {
    const val PREFERENCES = "g7_cgm_alarm_state"
    private const val KEY_STATE = "state_v2"
    private const val KEY_NOTICES = "pending_notices_v2"
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    fun acknowledgeEpisode(context: Context, expected: SugarWearAlarmInstance): Boolean =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            if (!matchesEpisode(context, expected.type, cgmAlarmEpisodeKey(expected))) return@synchronized false
            acknowledge(context, expected.type)
            true
        }

    fun matchesEpisode(context: Context, type: SugarWearAlarmType, key: String): Boolean {
        val current = pendingNotices(context).firstOrNull { it.type == type } ?: return false
        val sensor = CgmSensorStateStore(context).read().sensor
        if (sensor != null && (sensor.sensorId != current.sensorId || (sensor.sessionId != null && sensor.sessionId != current.sessionId))) return false
        return cgmAlarmEpisodeKey(current) == key
    }

    fun onProfileConfigurationChanged(
        context: Context,
        previous: ActiveSugarWearAlarmProfile,
        next: ActiveSugarWearAlarmProfile,
        now: Long,
    ) {
        val snapshot = read(context)
        val updated = snapshot.withActiveProfile(previous, now).withActiveProfile(next, now, configurationChanged = true)
        if (updated != snapshot) save(context, updated)
    }

    fun onReading(
        context: Context,
        reading: CgmReading,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!CgmAlertPolicyStore.alarmsEnabled(context)) {
            clearSuppressed(context)
            return@synchronized
        }
        if (reading.status == CgmReadingStatus.INVALID) return@synchronized
        evaluate(context, reading = reading, nowEpochMs = nowEpochMs)
    }

    fun onLiveReading(
        context: Context,
        reading: CgmReading,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        val state = CgmSensorStateStore(context).read()
        val sensor = state.sensor ?: return@synchronized
        if (!state.collectorEnabled || !shouldPublishAsCurrentReading(reading, sensor, state.lastReading, nowEpochMs)) {
            return@synchronized
        }
        if (!CgmAlertPolicyStore.alarmsEnabled(context, nowEpochMs)) {
            clearSuppressed(context)
            return@synchronized
        }
        val readingKey = reading.measurementSensorClock()?.let { "clock:$it" } ?: reading.id
        val snapshot = read(context)
        if (snapshot.sensorId == reading.sensorId &&
            snapshot.sessionId == reading.sessionId &&
            snapshot.lastEvaluatedLiveReadingKey == readingKey
        ) {
            return@synchronized
        }
        evaluate(context, reading = reading, nowEpochMs = nowEpochMs, liveReadingKey = readingKey)
    }

    fun onSignalLoss(
        context: Context,
        reading: CgmReading?,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!CgmAlertPolicyStore.alarmsEnabled(context)) {
            clearSuppressed(context)
            return@synchronized
        }
        evaluate(context, reading = null, nowEpochMs = nowEpochMs)
    }

    fun onTechnicalError(
        context: Context,
        error: CgmCollectorError,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!CgmAlertPolicyStore.alarmsEnabled(context)) {
            clearSuppressed(context)
            return@synchronized
        }
        evaluate(context, technicalError = error, nowEpochMs = nowEpochMs)
    }

    fun onBluetoothChanged(context: Context, enabled: Boolean) =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val state = CgmSensorStateStore(context).read()
            if (state.collectorEnabled && state.sensor != null && CgmAlertPolicyStore.alarmsEnabled(context)) {
                evaluate(context, nowEpochMs = System.currentTimeMillis(), bluetoothOff = !enabled)
            }
        }

    fun acknowledge(
        context: Context,
        type: SugarWearAlarmType,
        nowEpochMs: Long = System.currentTimeMillis(),
        episodeKey: String? = null,
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (episodeKey != null) {
            val currentNotice = pendingNotices(context).firstOrNull { it.type == type }
            if (currentNotice == null || cgmAlarmEpisodeKey(currentNotice) != episodeKey) return@synchronized
        }
        val snapshot = read(context)
        val visibleAlarms = pendingNotices(context)
        val dismissesAudibleAlarm = CgmAlarmArbitrator.select(visibleAlarms)?.type == type
        dismissNotice(context, type)
        val next =
            snapshot.alarms.map { alarm ->
                if (alarm.type == type && (alarm.state == SugarWearAlarmState.ACTIVE || alarm.state == SugarWearAlarmState.PENDING_DELAY)) {
                    alarm.copy(
                        state = SugarWearAlarmState.ACKNOWLEDGED,
                        acknowledgedAtEpochMs = nowEpochMs,
                        snoozedUntilEpochMs = null,
                    )
                } else {
                    alarm
                }
            }
        save(context, snapshot.copy(alarms = next))
        CgmAlarmNotifier.cancel(context, type)
        if (dismissesAudibleAlarm) context.getSystemService(android.os.Vibrator::class.java)?.cancel()
        val resumeAt = next.firstOrNull { it.type == type && it.state == SugarWearAlarmState.ACKNOWLEDGED }?.resumeAlarmAt()
        if (resumeAt == null) CgmAlarmRepeatScheduler.cancel(context, type) else CgmAlarmRepeatScheduler.scheduleAt(context, type, resumeAt)
        CgmAlarmDelivery.reset(context, type)
        CgmCollectorTileService.requestUpdate(context)
    }

    fun isActive(context: Context, type: SugarWearAlarmType): Boolean =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            read(context).alarms.any { it.type == type && it.state == SugarWearAlarmState.ACTIVE }
        }

    fun pendingNotices(context: Context): List<SugarWearAlarmInstance> =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            val storedNotices = preferences.getString(KEY_NOTICES, null)
            val saved =
                storedNotices
                    ?.let {
                        runCatching { json.decodeFromString<List<SugarWearAlarmInstance>>(it) }.getOrNull()
                    }.orEmpty()
            val savedByType = saved.associateBy { it.type }
            val activeList =
                read(context).alarms.filter { alarm ->
                    alarm.state == SugarWearAlarmState.ACTIVE &&
                        (
                            !alarm.type.usesGlucoseReading ||
                                storedNotices == null ||
                                savedByType[alarm.type]?.let(::cgmAlarmEpisodeKey) == cgmAlarmEpisodeKey(alarm)
                        )
                }
            val byType = (saved + activeList).associateBy { it.type }
            val visible = byType.values.filterNot { CgmAlarmPauseStore.isPaused(context, it.type) }
            val glucose =
                visible.filter { it.type.usesGlucoseReading }.maxWithOrNull(
                    compareBy({ it.triggeredAtEpochMs }, { SugarWearAlarmDefaults.priority(it.type) }),
                )
            (visible.filterNot { it.type.usesGlucoseReading } + listOfNotNull(glucose))
                .sortedByDescending { SugarWearAlarmDefaults.priority(it.type) }
        }

    /** The overview keeps unacknowledged notices, but their saved state is from when they rang. */
    fun overviewNotices(context: Context): List<SugarWearAlarmInstance> =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val activeGlucoseEpisodes =
                read(context)
                    .alarms
                    .filter { it.type.usesGlucoseReading && it.state == SugarWearAlarmState.ACTIVE }
                    .mapTo(mutableSetOf(), ::cgmAlarmEpisodeKey)
            pendingNotices(context).filterNot { it.isBluetoothPermissionAlarm }.map { notice ->
                if (notice.type.usesGlucoseReading && cgmAlarmEpisodeKey(notice) !in activeGlucoseEpisodes) {
                    notice.copy(state = SugarWearAlarmState.RESOLVED)
                } else {
                    notice
                }
            }
        }

    fun isVisible(context: Context, type: SugarWearAlarmType): Boolean = pendingNotices(context).any { it.type == type }

    private fun saveNotices(context: Context, notices: List<SugarWearAlarmInstance>) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit {
            putString(KEY_NOTICES, json.encodeToString(kotlinx.serialization.builtins.ListSerializer(SugarWearAlarmInstance.serializer()), notices.filterNot { it.type.isSensorLifetime }))
        }
    }

    private fun dismissNotice(context: Context, type: SugarWearAlarmType) =
        saveNotices(context, pendingNotices(context).filterNot { it.type == type })

    fun refreshNotification(context: Context, type: SugarWearAlarmType) =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            if (CgmAlarmPauseStore.isPaused(context, type)) return@synchronized
            val alarm = read(context).alarms.firstOrNull { it.type == type && it.state == SugarWearAlarmState.ACTIVE } ?: return@synchronized
            if (type.usesGlucoseReading && !matchesEpisode(context, type, cgmAlarmEpisodeKey(alarm))) return@synchronized
            val settings = CgmAlarmSettingsStore.readActive(context)
            if (settings.ruleFor(type).enabled) CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = true)
        }

    fun snooze(
        context: Context,
        type: SugarWearAlarmType,
        now: Long = System.currentTimeMillis(),
        useConfiguredDuration: Boolean = false,
    ) =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val snapshot = read(context)
            dismissNotice(context, type)
            val minutes =
                if (useConfiguredDuration) {
                    CgmAlarmSettingsStore.readActive(context, now).ruleFor(type).snoozeMinutes
                } else {
                    CgmAlarmDelivery.snoozeMinutes(context, type, now)
                }
            val until = now + minutes * 60_000L
            save(
                context,
                snapshot.copy(
                    alarms =
                        snapshot.alarms.map {
                            if (it.type == type) it.copy(state = SugarWearAlarmState.SNOOZED, snoozedUntilEpochMs = until) else it
                        },
                ),
            )
            CgmAlarmNotifier.cancel(context, type)
            CgmAlarmRepeatScheduler.scheduleAt(context, type, until)
            CgmAlarmDelivery.reset(context, type)
        }

    fun repeatActive(
        context: Context,
        type: SugarWearAlarmType,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!CgmAlertPolicyStore.alarmsEnabled(context, nowEpochMs) || CgmAlarmPauseStore.isPaused(context, type, nowEpochMs)) {
            CgmAlarmNotifier.cancel(context, type)
            CgmAlarmRepeatScheduler.cancel(context, type)
            return@synchronized
        }
        if (type == SugarWearAlarmType.SIGNAL_LOSS) evaluate(context, nowEpochMs = nowEpochMs)
        val (snapshot, settings) = readRuntime(context, nowEpochMs)
        val alarm = snapshot.alarms.firstOrNull { it.type == type } ?: return@synchronized
        val rule = settings.ruleFor(type)
        if (!rule.enabled) {
            CgmAlarmNotifier.cancel(context, type)
            CgmAlarmRepeatScheduler.cancel(context, type)
            return@synchronized
        }
        alarm.resumeAlarmAt()?.let { resumeAt ->
            if (resumeAt > nowEpochMs) {
                CgmAlarmRepeatScheduler.scheduleAt(context, type, resumeAt)
            } else {
                evaluate(context, reading = CgmSensorStateStore(context).read().lastReading, nowEpochMs = nowEpochMs)
            }
            return@synchronized
        }
        val interval = rule.activeRepeatIntervalMs() ?: return@synchronized
        if (alarm.state != SugarWearAlarmState.ACTIVE) return@synchronized
        if (type == SugarWearAlarmType.SIGNAL_LOSS) {
            val dueAt = (alarm.lastNotifiedAtEpochMs ?: alarm.triggeredAtEpochMs ?: nowEpochMs) + interval
            if (dueAt > nowEpochMs) {
                CgmAlarmRepeatScheduler.scheduleAt(context, type, dueAt)
                return@synchronized
            }
        }
        CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = false)
        val updated =
            snapshot.alarms.map {
                if (it.type == type) it.copy(lastNotifiedAtEpochMs = nowEpochMs) else it
            }
        save(context, snapshot.copy(alarms = updated))
        CgmAlarmRepeatScheduler.scheduleAt(context, type, nowEpochMs + interval)
    }

    fun clearSuppressed(context: Context) =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val notices = pendingNotices(context).filterNot { it.type.usesGlucoseReading }
            val snapshot = read(context)
            save(context, snapshot.copy(sensorId = null, sessionId = null, alarms = snapshot.alarms.filter { it.type.isSensorLifetime }, sensorErrorSinceEpochMs = null))
            saveNotices(context, notices)
            CgmAlarmNotifier.cancelAll(context)
            CgmAlarmRepeatScheduler.cancelAll(context)
        }

    fun clearForSensorRemoval(context: Context) {
        clearSuppressed(context)
        val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        preferences.clearSynchronously("SugarWear alarm runtime cleanup failed")
    }

    fun reevaluateSavedConditions(
        context: Context,
        now: Long,
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!CgmAlertPolicyStore.alarmsEnabled(context, now)) {
            clearSuppressed(context)
            return@synchronized
        }
        val permissionError =
            CgmCollectorError(CGM_BLUETOOTH_PERMISSION_ERROR, false, now, CGM_BLUETOOTH_PERMISSION_HINT).takeIf {
                CgmSensorStateStore(context).read().sensor != null && CgmSystemAccess.missingBluetoothPermissions(context).isNotEmpty()
            }
        val bluetoothOff =
            if (context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                try {
                    context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.state?.let {
                        it == android.bluetooth.BluetoothAdapter.STATE_OFF
                    }
                } catch (_: SecurityException) {
                    // Permission may have been revoked since the check.
                    null
                }
            } else {
                null
            }
        evaluate(context, technicalError = permissionError, nowEpochMs = now, bluetoothOff = if (permissionError != null) false else bluetoothOff)
    }

    fun restore(
        context: Context,
        nowEpochMs: Long = System.currentTimeMillis(),
    ) = synchronized(CgmSensorStateStore.lifecycleLock) {
        if (!CgmAlertPolicyStore.alarmsEnabled(context, nowEpochMs)) {
            clearSuppressed(context)
            return@synchronized
        }
        val (snapshot, settings) = readRuntime(context, nowEpochMs)
        val glucoseNotice = pendingNotices(context).firstOrNull { it.type.usesGlucoseReading }
        SugarWearAlarmType.entries.forEach { type ->
            if (!settings.ruleFor(type).enabled || CgmAlarmPauseStore.isPaused(context, type, nowEpochMs)) {
                CgmAlarmNotifier.cancel(context, type)
                CgmAlarmRepeatScheduler.cancel(context, type)
                return@forEach
            }
            val alarm = snapshot.alarms.firstOrNull { it.type == type }
            val resumeAt = alarm?.resumeAlarmAt()
            if (resumeAt != null) {
                CgmAlarmRepeatScheduler.scheduleAt(context, type, resumeAt)
            } else if (type.usesGlucoseReading && glucoseNotice?.type != type) {
                CgmAlarmNotifier.cancel(context, type)
                CgmAlarmRepeatScheduler.cancel(context, type)
            } else if (alarm?.state == SugarWearAlarmState.ACTIVE) {
                val lastReading = CgmSensorStateStore(context).read().lastReading
                val shouldDeliver =
                    alarm.initialDeliveryPending &&
                        (
                            !type.usesGlucoseReading ||
                                (
                                    lastReading?.sensorId == alarm.sensorId &&
                                        lastReading?.sessionId == alarm.sessionId &&
                                        lastReading?.isFreshAlarmReading(nowEpochMs) == true
                                )
                        )
                CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = !shouldDeliver)
                if (alarm.initialDeliveryPending) finishInitialDelivery(context, alarm, nowEpochMs)
                val intervalMs = settings.ruleFor(type).activeRepeatIntervalMs()
                if (intervalMs != null) {
                    val lastDelivery = nowEpochMs.takeIf { shouldDeliver } ?: alarm.lastNotifiedAtEpochMs ?: alarm.triggeredAtEpochMs ?: nowEpochMs
                    val nextRepeat = lastDelivery + intervalMs
                    CgmAlarmRepeatScheduler.scheduleAt(context, type, maxOf(nextRepeat, nowEpochMs + 1_000L))
                } else {
                    CgmAlarmRepeatScheduler.cancel(context, type)
                }
            } else {
                CgmAlarmNotifier.cancel(context, type)
                CgmAlarmRepeatScheduler.cancel(context, type)
            }
        }
    }

    /** Enabling a rule applies it to the current live reading once, without the high delay. */
    fun onGlucoseRulesEnabled(
        context: Context,
        previous: SugarWearAlarmSettings,
        next: SugarWearAlarmSettings,
        now: Long,
    ) {
        val enabled =
            listOf(SugarWearAlarmType.HIGH, SugarWearAlarmType.LOW).filter { type ->
                !previous.ruleFor(type).enabled && next.ruleFor(type).enabled
            }
        if (enabled.isEmpty() || !CgmAlertPolicyStore.alarmsEnabled(context, now)) return
        val state = CgmSensorStateStore(context).read()
        if (!state.collectorEnabled) return
        val reading = state.lastReading?.takeIf { it.isFreshAlarmReading(now) } ?: return
        val met =
            enabled.filterTo(mutableSetOf()) { type ->
                val threshold = next.ruleFor(type).thresholdMgDl
                if (type == SugarWearAlarmType.HIGH) reading.glucoseMgDl >= threshold else reading.glucoseMgDl <= threshold
            }
        if (met.isNotEmpty()) evaluate(context, reading = reading, nowEpochMs = now, immediateGlucoseTypes = met)
    }

    private fun evaluate(
        context: Context,
        reading: CgmReading? = null,
        technicalError: CgmCollectorError? = null,
        nowEpochMs: Long,
        liveReadingKey: String? = null,
        bluetoothOff: Boolean? = null,
        immediateGlucoseTypes: Set<SugarWearAlarmType> = emptySet(),
    ) {
        val (previous, settings) = readRuntime(context, nowEpochMs)
        val stateStore = CgmSensorStateStore(context).read()

        val activeSensor = stateStore.sensor
        val canonicalSensorId = activeSensor?.sensorId
        val canonicalSessionId = activeSensor?.sessionId ?: activeSensor?.sensorId

        val isForeignPacket =
            reading != null &&
                (
                    canonicalSensorId == null ||
                        canonicalSessionId == null ||
                        reading.sensorId != canonicalSensorId ||
                        reading.sessionId != canonicalSessionId
                )

        if (isForeignPacket) return

        if (
            reading?.status == CgmReadingStatus.SENSOR_ERROR &&
            !acceptsSensorError(reading, stateStore, previous.technicalSensorState, nowEpochMs)
        ) {
            return
        }

        val currentReading =
            (reading ?: stateStore.lastReading)?.takeIf {
                canonicalSensorId != null &&
                    canonicalSessionId != null &&
                    it.sensorId == canonicalSensorId &&
                    it.sessionId == canonicalSessionId
            }

        val sameSession =
            canonicalSensorId != null &&
                canonicalSessionId != null &&
                previous.sensorId == canonicalSensorId &&
                previous.sessionId == canonicalSessionId
        if (!sameSession) {
            SugarWearAlarmType.entries.filterNot { it.isSensorLifetime }.forEach { CgmAlarmNotifier.cancel(context, it) }
            CgmAlarmRepeatScheduler.cancelAll(context)
        }

        val isBluetoothOff =
            bluetoothOff ?: (
                stateStore.collectorEnabled &&
                    activeSensor != null &&
                    (
                        technicalError?.code == CGM_BLUETOOTH_OFF_CODE ||
                            (
                                previous.alarms.any { it.isBluetoothOffAlarm } &&
                                    runCatching { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == false }.getOrDefault(false)
                            )
                    )
            )
        val activeError =
            when {
                activeSensor != null && !stateStore.collectorEnabled -> null
                isBluetoothOff -> CgmCollectorError(CGM_BLUETOOTH_OFF_CODE, false, nowEpochMs, "Bluetooth ist ausgeschaltet")
                else -> {
                    val collectorError =
                        (technicalError ?: stateStore.lastError)
                            ?.takeUnless { technicalError == null && isCgmBluetoothPermissionError(it.code) && CgmSystemAccess.missingBluetoothPermissions(context).isEmpty() }
                            ?.let {
                                if (isCgmBluetoothPermissionError(it.code)) {
                                    it.copy(code = CGM_BLUETOOTH_PERMISSION_ERROR, safeMessage = CGM_BLUETOOTH_PERMISSION_HINT)
                                } else {
                                    it
                                }
                            }?.takeIf {
                                it.code == G7_CALIBRATION_REJECTED_CODE ||
                                    (it.code != CGM_BLUETOOTH_OFF_CODE && shouldPostImmediateCollectorAlert(true, it, stateStore.sessionState))
                            }?.copy(recoverable = false)
                    collectorError ?: CgmSensorStateStore(context).calibrationTarget()?.let { target ->
                        G7CalibrationStateStore(context).rejectionError(target, nowEpochMs, context.getString(R.string.fingerstick_calibration_failure))
                    }
                }
            }

        val effectiveReading = reading
        val effectiveCurrentReading = currentReading

        val previousMap =
            if (sameSession) {
                previous.alarms.associateBy(SugarWearAlarmInstance::type)
            } else {
                previous.alarms.filter { it.type.isSensorLifetime }.associateBy(SugarWearAlarmInstance::type)
            }

        val lastContactAt =
            listOfNotNull(
                stateStore.correctedLiveContactAt(nowEpochMs),
                effectiveCurrentReading?.takeUnless { it == stateStore.lastReading }?.timestampEpochMs,
                reading?.takeIf { it.status == CgmReadingStatus.SENSOR_ERROR }?.receivedAtEpochMs,
                previous.technicalSensorState?.takeIf { sameSession }?.receivedAtEpochMs,
            ).filter { it in 1L..nowEpochMs }.maxOrNull() ?: 0L
        val signalLossDuration =
            if (lastContactAt > 0L) {
                (nowEpochMs - lastContactAt) / 60_000L
            } else {
                0L
            }

        val previousErrorTimestamp = maxOf(previous.sensorErrorSinceEpochMs ?: 0L, previous.technicalSensorState?.stateTimestampEpochMs ?: 0L)

        val isOutOfOrder =
            sameSession &&
                effectiveReading != null &&
                previous.technicalSensorState?.stateTimestampEpochMs != null &&
                effectiveReading.timestampEpochMs < previous.technicalSensorState.stateTimestampEpochMs

        val isExplicitFreshRecovery =
            effectiveReading != null &&
                effectiveReading.status == CgmReadingStatus.VALID &&
                effectiveReading.origin == app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE &&
                isFreshCgmCycleReading(effectiveReading, nowEpochMs) &&
                sameSession &&
                previousErrorTimestamp > 0L &&
                effectiveReading.timestampEpochMs > previousErrorTimestamp &&
                activeSensor.state != app.sugarlicious.sensor.protocol.CgmSensorState.ERROR

        val isSensorInErrorState =
            (effectiveReading?.status == CgmReadingStatus.SENSOR_ERROR && effectiveReading.origin == app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE && !isOutOfOrder) ||
                activeSensor?.state == app.sugarlicious.sensor.protocol.CgmSensorState.ERROR

        val activeTechnicalSensorFault =
            if (!sameSession) {
                isSensorInErrorState
            } else {
                !isExplicitFreshRecovery &&
                    (isSensorInErrorState || previous.sensorErrorSinceEpochMs != null)
            }

        val sensorErrorSince =
            if (activeTechnicalSensorFault) {
                val existingEpisodeStart =
                    previous.sensorErrorSinceEpochMs?.takeIf {
                        sameSession && it in 1L..nowEpochMs
                    }

                val errorMeasurementAt =
                    effectiveReading
                        ?.takeIf {
                            it.status == CgmReadingStatus.SENSOR_ERROR &&
                                it.origin == app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE &&
                                it.timestampEpochMs in 1L..nowEpochMs
                        }?.timestampEpochMs

                existingEpisodeStart ?: errorMeasurementAt ?: nowEpochMs
            } else {
                null
            }

        val sensorErrorDuration = sensorErrorSince?.let { (nowEpochMs - it).coerceAtLeast(0L) / 60_000L } ?: 0L

        val updatedTechnicalState =
            when {
                !activeTechnicalSensorFault || canonicalSensorId == null || canonicalSessionId == null || sensorErrorSince == null -> null
                isOutOfOrder && sameSession -> previous.technicalSensorState
                effectiveReading != null && effectiveReading.status == CgmReadingStatus.SENSOR_ERROR && effectiveReading.origin == app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE -> {
                    SugarWearTechnicalSensorState(
                        sensorId = canonicalSensorId,
                        sessionId = canonicalSessionId,
                        state = app.sugarlicious.sensor.protocol.CgmSensorState.ERROR,
                        stateTimestampEpochMs = effectiveReading.timestampEpochMs,
                        receivedAtEpochMs = effectiveReading.receivedAtEpochMs,
                        episodeStartEpochMs = sensorErrorSince,
                    )
                }
                sameSession -> previous.technicalSensorState
                else -> null
            }

        val result =
            SugarWearAlarmEngine.evaluate(
                // The sensor rate alone cannot establish continuity after a gap.
                reading = currentReading?.let { if (it.deltaMgDl == null) it.copy(trendRateMgDlPerMinute = null) else it },
                technicalError = activeError,
                activeTechnicalSensorFault = (sensorErrorSince != null),
                signalLossDurationMinutes = signalLossDuration,
                sensorErrorDurationMinutes = sensorErrorDuration,
                previousState =
                    if (activeError != null && previousMap[SugarWearAlarmType.TECHNICAL_WARNING]?.technicalErrorSignature != cgmErrorSignature(activeError)) {
                        previousMap - SugarWearAlarmType.TECHNICAL_WARNING
                    } else {
                        previousMap
                    },
                settings = settings,
                nowEpochMs = nowEpochMs,
                evaluateGlucose = immediateGlucoseTypes.isEmpty() && previous.acceptsGlucoseFrom(currentReading?.timestampEpochMs),
                immediateGlucoseTypes = immediateGlucoseTypes,
            )

        val newlyActive = mutableListOf<SugarWearAlarmInstance>()
        val withNotifications =
            result.updatedInstances
                .mapValues { (_, alarm) ->
                    if (alarm.type.usesGlucoseReading) alarm else alarm.copy(sensorId = canonicalSensorId, sessionId = canonicalSessionId)
                }.toMutableMap()
        val notices =
            pendingNotices(context)
                .filter { sameSession || !it.type.usesGlucoseReading }
                .associateBy { it.type }
                .toMutableMap()

        SugarWearAlarmType.entries.forEach { type ->
            if (type.isSensorLifetime) return@forEach
            val old = previousMap[type]
            val current = withNotifications[type]
            val isPaused = CgmAlarmPauseStore.isPaused(context, type, nowEpochMs)
            when {
                isPaused -> {
                    dismissNotice(context, type)
                    CgmAlarmDelivery.reset(context, type)
                    CgmAlarmNotifier.cancel(context, type)
                    CgmAlarmRepeatScheduler.cancel(context, type)
                    if (old != null) {
                        withNotifications[type] = old.copy(state = SugarWearAlarmState.INACTIVE)
                    } else {
                        withNotifications.remove(type)
                    }
                }
                current?.state == SugarWearAlarmState.ACTIVE && (old?.state != SugarWearAlarmState.ACTIVE || cgmAlarmEpisodeKey(current) != cgmAlarmEpisodeKey(old)) -> {
                    val pending = current.copy(initialDeliveryPending = true)
                    notices[type] = current
                    newlyActive += pending
                    withNotifications[type] = pending
                }
                current?.state == SugarWearAlarmState.RESOLVED -> {
                    CgmAlarmDelivery.reset(context, type)
                    CgmAlarmNotifier.cancel(context, type)
                    CgmAlarmRepeatScheduler.cancel(context, type)
                }
                current?.state == SugarWearAlarmState.ACTIVE -> {
                    if (settings.ruleFor(type).enabled && (!type.usesGlucoseReading || type in notices)) {
                        CgmAlarmNotifier.show(context, current, settings, onlyAlertOnce = true)
                    } else {
                        CgmAlarmNotifier.cancel(context, type)
                        CgmAlarmRepeatScheduler.cancel(context, type)
                    }
                }
            }
        }

        val newGlucoseAlarm =
            newlyActive
                .filter { it.type.usesGlucoseReading }
                .maxByOrNull { SugarWearAlarmDefaults.priority(it.type) }
        if (newGlucoseAlarm != null) {
            for (type in SugarWearAlarmType.entries) {
                if (!type.usesGlucoseReading || type == newGlucoseAlarm.type) continue
                val removedNotice = notices.remove(type)
                val old = withNotifications[type]
                if (old?.state == SugarWearAlarmState.ACTIVE) {
                    withNotifications[type] = old.copy(state = SugarWearAlarmState.ACKNOWLEDGED, initialDeliveryPending = false)
                }
                if (removedNotice != null || old?.state == SugarWearAlarmState.ACTIVE) {
                    CgmAlarmNotifier.cancel(context, type)
                    CgmAlarmRepeatScheduler.cancel(context, type)
                    CgmAlarmDelivery.reset(context, type)
                    context.getSystemService(android.os.Vibrator::class.java)?.cancel()
                }
            }
        }

        val freshGlucose =
            reading?.takeIf {
                it.isFreshAlarmReading(nowEpochMs) && previous.acceptsGlucoseFrom(it.timestampEpochMs)
            }
        val refreshedGlucoseAlarm =
            if (newGlucoseAlarm == null && freshGlucose != null) {
                val notice = notices.values.firstOrNull { it.type.usesGlucoseReading }
                val active = notice?.let { withNotifications[it.type] }
                active
                    ?.takeIf {
                        it.state == SugarWearAlarmState.ACTIVE &&
                            settings.ruleFor(it.type).enabled &&
                            freshGlucose.timestampEpochMs > (it.measuredAtEpochMs ?: it.triggeredAtEpochMs ?: Long.MIN_VALUE)
                    }?.copy(
                        measuredAtEpochMs = freshGlucose.timestampEpochMs,
                        receivedAtEpochMs = freshGlucose.receivedAtEpochMs,
                        triggerGlucoseMgDl = freshGlucose.glucoseMgDl,
                        triggerTrend = freshGlucose.trend.name,
                        initialDeliveryPending = true,
                    )
            } else {
                null
            }
        if (refreshedGlucoseAlarm != null) {
            withNotifications[refreshedGlucoseAlarm.type] = refreshedGlucoseAlarm
            notices[refreshedGlucoseAlarm.type] = refreshedGlucoseAlarm
        }

        val nextSnapshot =
            SugarWearAlarmSnapshot(
                sensorId = canonicalSensorId,
                sessionId = canonicalSessionId,
                alarms = (withNotifications.values + previous.alarms.filter { it.type.isSensorLifetime }).sortedBy { SugarWearAlarmDefaults.priority(it.type) },
                sensorErrorSinceEpochMs = sensorErrorSince,
                technicalSensorState = updatedTechnicalState,
                activeProfile = previous.activeProfile,
                glucoseProfileStartedAtEpochMs = previous.glucoseProfileStartedAtEpochMs,
                lastEvaluatedLiveReadingKey = liveReadingKey ?: previous.lastEvaluatedLiveReadingKey.takeIf { sameSession },
            )
        val editor = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
        editor.putString(KEY_STATE, json.encodeToString(SugarWearAlarmSnapshot.serializer(), nextSnapshot))
        editor.putString(
            KEY_NOTICES,
            json.encodeToString(notices.values.filterNot { it.type.isSensorLifetime }),
        )
        // Commit the measurement and episode together before requesting external delivery.
        if (liveReadingKey == null && immediateGlucoseTypes.isEmpty()) {
            editor.apply()
        } else if (!editor.commit()) {
            android.util.Log.e("CgmAlarmCoordinator", "Live alarm state could not be persisted")
        }
        for (alarm in newlyActive) {
            if (alarm.type.usesGlucoseReading && alarm != newGlucoseAlarm) continue
            CgmAlarmDelivery.reset(context, alarm.type)
            CgmAlarmNotifier.show(context, alarm, settings, onlyAlertOnce = false)
            finishInitialDelivery(context, alarm, nowEpochMs)
            val interval = settings.ruleFor(alarm.type).activeRepeatIntervalMs()
            if (interval == null) {
                CgmAlarmRepeatScheduler.cancel(context, alarm.type)
            } else {
                CgmAlarmRepeatScheduler.scheduleAt(context, alarm.type, nowEpochMs + interval)
            }
        }
        if (refreshedGlucoseAlarm != null) {
            CgmAlarmNotifier.show(context, refreshedGlucoseAlarm, settings, onlyAlertOnce = false)
            finishInitialDelivery(context, refreshedGlucoseAlarm, nowEpochMs)
        }
        val activeTypes =
            nextSnapshot.alarms
                .filter { it.state == SugarWearAlarmState.ACTIVE }
                .map { it.type }
                .toSet()
        val previousActiveTypes =
            previous.alarms
                .filter { it.state == SugarWearAlarmState.ACTIVE }
                .map { it.type }
                .toSet()
        if (newlyActive.isNotEmpty() || activeTypes != previousActiveTypes) CgmCollectorTileService.requestUpdate(context)
    }

    private fun finishInitialDelivery(context: Context, alarm: SugarWearAlarmInstance, now: Long) {
        val snapshot = read(context)
        val alarms =
            snapshot.alarms.map {
                if (it.initialDeliveryPending && cgmAlarmEpisodeKey(it) == cgmAlarmEpisodeKey(alarm)) {
                    it.copy(initialDeliveryPending = false, lastNotifiedAtEpochMs = now)
                } else {
                    it
                }
            }
        save(context, snapshot.copy(alarms = alarms), durable = true)
    }

    /** Reconciles persisted episodes and returns the next verified sensor deadline. */
    fun reconcileSensorLifetime(context: Context, now: Long): Long? =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            // Finish legacy migration before reading or writing runtime episodes.
            val settings = CgmAlarmSettingsStore.readActive(context, now)
            val state = CgmSensorStateStore(context).read()
            val sensor = state.sensor
            val session = sensor?.sessionId
            val snapshot = read(context)
            val previous = snapshot.alarms.filter { it.type.isSensorLifetime }
            val current = previous.filter { sensor != null && session != null && it.sensorId == sensor.sensorId && it.sessionId == session }
            val lifetime = cgmSensorLifetime(state, now)
            val end = lifetime?.regularEndEpochMs
            val graceEnd = lifetime?.verifiedGraceEndEpochMs
            val deadlines =
                if (end != null && graceEnd != null && state.collectorEnabled && session != null) {
                    listOf(SugarWearAlarmType.SENSOR_END_24H to end - 86_400_000L, SugarWearAlarmType.SENSOR_GRACE_START to end)
                } else {
                    emptyList()
                }
            val enabled = CgmAlertPolicyStore.alarmsEnabled(context, now)
            val additions =
                deadlines.mapNotNull { (type, deadline) ->
                    if (!enabled || now < deadline || current.any { it.type == type }) return@mapNotNull null
                    SugarWearAlarmInstance(
                        type = type,
                        state = SugarWearAlarmState.ACTIVE,
                        sensorId = sensor?.sensorId,
                        sessionId = session,
                        conditionFirstMetAtEpochMs = deadline,
                        triggeredAtEpochMs = deadline,
                        lastNotifiedAtEpochMs = now,
                    )
                }
            if (current != previous || additions.isNotEmpty()) {
                save(context, snapshot.copy(alarms = snapshot.alarms.filterNot { it.type.isSensorLifetime } + current + additions))
                previous.filterNot { it in current }.forEach { CgmAlarmNotifier.cancel(context, it.type) }
                additions.forEach { CgmAlarmNotifier.show(context, it, settings, onlyAlertOnce = false) }
            }
            deadlines
                .filter { (type, deadline) -> deadline > now && current.none { it.type == type } }
                .minOfOrNull { it.second }
        }

    /** Additional deadlines for the existing monitor, independent of the overview's 16-minute label. */
    fun nextTimedEvaluationAt(context: Context, state: app.sugarlicious.sensor.protocol.CgmPersistedState, now: Long): Long? =
        synchronized(CgmSensorStateStore.lifecycleLock) {
            if (!state.collectorEnabled || !CgmAlertPolicyStore.alarmsEnabled(context, now)) return@synchronized null
            val activeSensor = state.sensor ?: return@synchronized null
            val sensorId = activeSensor.sensorId
            val sessionId = activeSensor.sessionId ?: activeSensor.sensorId

            val reading =
                state.lastReading?.takeIf {
                    it.sensorId == sensorId &&
                        it.sessionId == sessionId
                }

            val snapshot = read(context)
            val sameSession = snapshot.sensorId == sensorId && snapshot.sessionId == sessionId
            val configured = CgmAlarmSettingsStore.read(context, now)
            val settings = configured.forProfile(configured.activeProfile(now).profile)
            val alarmDeadline =
                listOf(SugarWearAlarmType.SIGNAL_LOSS, SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM)
                    .mapNotNull { type ->
                        val rule = settings.ruleFor(type)
                        if (!rule.enabled || CgmAlarmPauseStore.isPaused(context, type, now)) return@mapNotNull null
                        val alarm = snapshot.alarms.firstOrNull { it.type == type }.takeIf { sameSession }
                        if (alarm?.state in setOf(SugarWearAlarmState.ACTIVE, SugarWearAlarmState.ACKNOWLEDGED, SugarWearAlarmState.SNOOZED)) return@mapNotNull null
                        val since =
                            when (type) {
                                SugarWearAlarmType.SIGNAL_LOSS -> {
                                    val lastContact =
                                        listOfNotNull(
                                            state.correctedLiveContactAt(now),
                                            snapshot.technicalSensorState?.takeIf { sameSession }?.receivedAtEpochMs,
                                        ).filter { it in 1L..now }.maxOrNull() ?: return@mapNotNull null
                                    lastContact
                                }
                                SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> {
                                    val errorSince = snapshot.sensorErrorSinceEpochMs.takeIf { sameSession }
                                    if (errorSince == null && reading?.status != CgmReadingStatus.SENSOR_ERROR && state.sensor?.state != app.sugarlicious.sensor.protocol.CgmSensorState.ERROR) {
                                        return@mapNotNull null
                                    }
                                    errorSince ?: reading?.timestampEpochMs ?: return@mapNotNull null
                                }
                                else -> return@mapNotNull null
                            }
                        maxOf(now, since + rule.durationMinutes * 60_000L)
                    }.minOrNull()
            val profileDeadline = configured.schedule.takeIf { configured.scheduleEnabled }?.nextChangeAfter(now)
            listOfNotNull(alarmDeadline, profileDeadline).minOrNull()
        }

    private fun readRuntime(context: Context, now: Long): Pair<SugarWearAlarmSnapshot, SugarWearAlarmSettings> {
        val configured = CgmAlarmSettingsStore.read(context, now)
        val selection = configured.activeProfile(now)
        val previous = read(context)
        val updated = previous.withActiveProfile(selection, now)
        if (updated != previous) save(context, updated)
        return updated to configured.forProfile(selection.profile)
    }

    internal fun acceptsSensorError(
        reading: CgmReading,
        state: app.sugarlicious.sensor.protocol.CgmPersistedState,
        technicalState: SugarWearTechnicalSensorState?,
        nowEpochMs: Long,
    ): Boolean {
        val sensor = state.sensor ?: return false
        val sessionId = sensor.sessionId ?: sensor.sensorId
        if (
            reading.status != CgmReadingStatus.SENSOR_ERROR ||
            reading.sensorId != sensor.sensorId ||
            reading.sessionId != sessionId ||
            reading.source != app.sugarlicious.model.DataSourceId.DEXCOM_G7_WATCH ||
            reading.origin != app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE ||
            reading.timestampEpochMs !in 1L..nowEpochMs ||
            reading.receivedAtEpochMs !in reading.timestampEpochMs..nowEpochMs
        ) {
            return false
        }
        val lastValidAt =
            state.lastReading
                ?.takeIf {
                    it.sensorId == sensor.sensorId &&
                        it.sessionId == sessionId &&
                        it.status == CgmReadingStatus.VALID &&
                        it.origin == app.sugarlicious.sensor.protocol.CgmReadingOrigin.LIVE
                }?.timestampEpochMs ?: 0L
        val lastTechnicalAt =
            technicalState
                ?.takeIf { it.sensorId == sensor.sensorId && it.sessionId == sessionId }
                ?.stateTimestampEpochMs ?: 0L
        return reading.timestampEpochMs > maxOf(lastValidAt, lastTechnicalAt)
    }

    internal fun read(context: Context): SugarWearAlarmSnapshot =
        context.applicationContext
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(KEY_STATE, null)
            ?.let { runCatching { json.decodeFromString<SugarWearAlarmSnapshot>(it) }.getOrNull() }
            ?: SugarWearAlarmSnapshot()

    private fun save(
        context: Context,
        snapshot: SugarWearAlarmSnapshot,
        durable: Boolean = false,
    ) {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit(commit = durable) {
            putString(KEY_STATE, json.encodeToString(SugarWearAlarmSnapshot.serializer(), snapshot))
        }
    }
}

internal object CgmAlarmNotifier {
    private const val NOW_BAR_TECHNICAL_COLOR = 0xFF626A73.toInt()
    private const val NOW_BAR_BLUETOOTH_COLOR = 0xFF1769AA.toInt()
    private const val NOW_BAR_SENSOR_ERROR_COLOR = 0xFFD63850.toInt()

    private const val CHANNEL_PREFIX = "sugarwear_alarm_v9_"
    private const val CHANNEL_FAMILY_PREFIX = "sugarwear_alarm_"

    private fun notificationId(type: SugarWearAlarmType): Int =
        when (type) {
            SugarWearAlarmType.URGENT_LOW -> 7101
            SugarWearAlarmType.URGENT_LOW_SOON -> 7102
            SugarWearAlarmType.LOW -> 7103
            SugarWearAlarmType.HIGH -> 7104
            SugarWearAlarmType.RAPID_RISE -> 7105
            SugarWearAlarmType.RAPID_FALL -> 7106
            SugarWearAlarmType.SIGNAL_LOSS -> 7107
            SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> 7108
            SugarWearAlarmType.SENSOR_END_24H -> 7110
            SugarWearAlarmType.SENSOR_GRACE_START -> 7111
            SugarWearAlarmType.TECHNICAL_WARNING -> 7109
        }

    fun show(
        context: Context,
        alarm: SugarWearAlarmInstance,
        settings: SugarWearAlarmSettings,
        onlyAlertOnce: Boolean,
    ) {
        val channelId = channelId(context, alarm.type, settings)
        val episode = cgmAlarmEpisodeKey(alarm)
        val channelsReady =
            try {
                ensureAllChannels(context, settings)
                true
            } catch (error: RuntimeException) {
                android.util.Log.e("CgmAlarmNotifier", "Cannot prepare alarm channels", error)
                false
            }
        val destination =
            if (alarm.isBluetoothPermissionAlarm) {
                CgmPermissionsActivity.bluetoothIntent(context)
            } else {
                Intent(context, CgmWatchActivity::class.java).putExtra(CgmWatchActivity.EXTRA_OPEN_ALARM_EPISODE, episode)
            }
        val open =
            PendingIntent.getActivity(
                context,
                notificationId(alarm.type),
                destination.setData("sugarwear:alarm/${android.net.Uri.encode(episode)}".toUri()),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        if (!onlyAlertOnce) {
            try {
                playAlarm(context, alarm.type, settings)
            } catch (error: RuntimeException) {
                android.util.Log.e("CgmAlarmNotifier", "Alarm audio or vibration failed", error)
            }
        }
        if (!channelsReady) return
        val notifications = context.getSystemService(NotificationManager::class.java)
        val delivery =
            cgmAlarmNotificationReadiness(
                permissionGranted = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
                appNotificationsEnabled = notifications.areNotificationsEnabled(),
                channelImportance = notifications.getNotificationChannel(channelId)?.importance,
            )
        if (!delivery.canSubmit) {
            if (!onlyAlertOnce) android.util.Log.w("CgmAlarmNotifier", "Wear alarm notification blocked: ${delivery.name}")
            return
        }
        if (delivery != CgmAlarmNotificationReadiness.READY && !onlyAlertOnce) {
            android.util.Log.w("CgmAlarmNotifier", "Wear alarm not prominent: ${delivery.name}")
        }
        val icon = IconCompat.createWithResource(context, app.sugarlicious.uishared.R.drawable.ic_alert)
        val unit = CgmDirectToWatchSettingsStore(context).glucoseUnit()
        val glucose =
            alarm.triggerGlucoseMgDl
                ?.takeIf { alarm.type.usesGlucoseReading && it.isFinite() }
                ?.let { cgmGlucoseNumber(it, unit) }
        val trend = Trend.entries.firstOrNull { it.name == alarm.triggerTrend } ?: Trend.UNKNOWN
        val arrow = TherapyDisplayFormatter.trendArrow(trend)
        val nowBarGlucose = glucose?.let { "$it $arrow".trimEnd() }
        val body =
            when {
                alarm.type.isSensorLifetime -> requireNotNull(alarm.type.lifetimeDescription)
                alarm.isBluetoothPermissionAlarm -> CGM_BLUETOOTH_PERMISSION_HINT
                alarm.isBluetoothOffAlarm -> "Bitte Bluetooth einschalten."
                alarm.isCalibrationRejectedAlarm -> context.getString(R.string.fingerstick_calibration_retry_later)
                alarm.type == SugarWearAlarmType.TECHNICAL_WARNING -> alarm.technicalProblemDetail ?: "Bitte den Systemstatus prüfen."
                glucose != null -> "$glucose ${unit.label} $arrow".trimEnd()
                else -> cgmAlarmTitle(alarm.type)
            }
        val rangeRole =
            alarm.triggerGlucoseMgDl
                ?.takeIf { alarm.type.usesGlucoseReading }
                ?.let { cgmGraphAlarmGuides(settings).glucoseAlertColorRole(it) }
        val alarmColor = color(context, alarm.type, rangeRole)
        val alarmTitle =
            when {
                alarm.isCalibrationRejectedAlarm -> context.getString(R.string.fingerstick_calibration_failure)
                alarm.isBluetoothOffAlarm -> "Bluetooth aus"
                else -> cgmAlarmHeadline(alarm.type)
            }
        val nowBarTitle =
            if (alarm.isBluetoothOffAlarm) {
                "Bluetooth aus"
            } else {
                when (alarm.type) {
                    SugarWearAlarmType.LOW, SugarWearAlarmType.URGENT_LOW -> "Tief"
                    SugarWearAlarmType.URGENT_LOW_SOON -> "Bald Tief"
                    SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> "Sensorfehler"
                    else -> cgmAlarmTitle(alarm.type)
                }
            }
        // The notification body opens the active alarm in the app's glucose tile.
        val builder =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(
                    when {
                        alarm.isCalibrationRejectedAlarm -> R.drawable.ic_calibrationdenied
                        alarm.type == SugarWearAlarmType.SENSOR_END_24H -> R.drawable.ic_sensorend
                        else -> R.drawable.ic_cgm_notification
                    },
                ).setColor(alarmColor)
                .setContentTitle(alarmTitle)
                .setContentText(if (alarm.type.isSensorLifetime) body else audioAwareBody(context, body, settings))
                .setContentIntent(open)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(onlyAlertOnce)
        if (alarm.type.isSensorLifetime) {
            builder
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .addAction(NotificationCompat.Action.Builder(icon, "OK", CgmAlarmDelivery.pending(context, alarm.type, "ack", episode)).build())
        } else {
            val snooze = CgmAlarmDelivery.pending(context, alarm.type, "snooze_configured", episode)
            builder
                .addAction(NotificationCompat.Action.Builder(icon, "Schlummerzeit · ${settings.ruleFor(alarm.type).snoozeMinutes} Min.", snooze).build())
                .addAction(NotificationCompat.Action.Builder(icon, "Stumm", CgmAlarmDelivery.pending(context, alarm.type, "mute", episode)).build())
                .addAction(NotificationCompat.Action.Builder(icon, "Vibrieren", CgmAlarmDelivery.pending(context, alarm.type, "vibrate", episode)).build())
        }
        if (usesSamsungNowBar) {
            val cardColor =
                when {
                    alarm.isBluetoothOffAlarm -> NOW_BAR_BLUETOOTH_COLOR
                    alarm.type == SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> NOW_BAR_SENSOR_ERROR_COLOR
                    alarm.type == SugarWearAlarmType.SIGNAL_LOSS || alarm.type == SugarWearAlarmType.TECHNICAL_WARNING -> NOW_BAR_TECHNICAL_COLOR
                    else -> alarmColor
                }
            val cardTitle = if (alarm.type.usesGlucoseReading) nowBarTitle.uppercase() else nowBarTitle
            // One UI Watch chooses the uncolored Wear OS chip when the notification contains both cards.
            builder.addExtras(samsungNowBarExtras(context, cardTitle, nowBarGlucose, body, cardColor))
        } else {
            try {
                OngoingActivity
                    .Builder(context, notificationId(alarm.type), builder)
                    .setStaticIcon(app.sugarlicious.uishared.R.drawable.ic_sugarwear_filled)
                    .setStatus(
                        Status
                            .Builder()
                            .addTemplate("#alarm#")
                            .addPart("alarm", Status.TextPart(nowBarTitle))
                            .build(),
                    ).setTouchIntent(open)
                    .build()
                    .apply(context)
            } catch (error: RuntimeException) {
                android.util.Log.w("CgmAlarmNotifier", "Wear ongoing indicator unavailable", error)
            }
        }
        try {
            notifications.notify(notificationId(alarm.type), builder.build())
        } catch (error: RuntimeException) {
            android.util.Log.e("CgmAlarmNotifier", "Alarm notification submission failed", error)
        }
    }

    fun cancel(
        context: Context,
        type: SugarWearAlarmType,
    ) {
        context.getSystemService(NotificationManager::class.java).cancel(notificationId(type))
        CgmAlarmAudioService.stop(context, type)
    }

    fun cancelAll(context: Context) = SugarWearAlarmType.entries.forEach { cancel(context, it) }

    private val usesSamsungNowBar: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    private fun samsungNowBarExtras(context: Context, title: String, glucose: String?, body: String, color: Int): Bundle {
        val card =
            Bundle().apply {
                putInt("type", 1)
                putString("cardContents", glucose?.let { "$title $it" } ?: title)
                putString("expandPrimaryInfo", title)
                putString("expandSecondaryInfo", glucose ?: body)
                putParcelable("cardIconLeft", Icon.createWithResource(context, app.sugarlicious.uishared.R.drawable.ic_sugarwear_filled))
                putInt("cardColorStart", color)
                putInt("cardColorEnd", color)
            }
        return Bundle().apply {
            putBundle(
                "customDisplayBundle",
                Bundle().apply {
                    putBoolean("enableNowBar", true)
                    putBundle("nowBarData", card)
                },
            )
        }
    }

    fun showTest(
        context: Context,
        type: SugarWearAlarmType,
        settings: SugarWearAlarmSettings,
    ) {
        val channelId = channelId(context, type, settings)
        ensureAllChannels(context, settings)
        playAlarm(context, type, settings, test = true)
        val title = "Test · ${cgmAlarmTitle(type)}"
        val body = audioAwareBody(context, "Sound, Vibration und Nicht-stören-Verhalten dieses Alarms werden geprüft.", settings)
        val accent = color(context, type)
        val builder =
            Notification
                .Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_cgm_notification)
                .setColor(accent)
                .setContentTitle(title)
                .setContentText(body)
                .setCategory(Notification.CATEGORY_ALARM)
                .setSilent(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setTimeoutAfter(10_000L)
        if (usesSamsungNowBar && type.usesGlucoseReading) {
            builder.addExtras(samsungNowBarExtras(context, title, null, body, accent))
        }
        context.getSystemService(NotificationManager::class.java).notify(testNotificationId(type), builder.build())
    }

    private fun audioAwareBody(context: Context, body: String, settings: SugarWearAlarmSettings): String {
        val warning = if (!settings.globalMuteAll) cgmAlarmAudioWarning(CgmAlarmSystemAccess.snapshot(context)) else null
        return if (warning == null) body else "$warning $body"
    }

    fun prepareCurrentChannels(context: Context) {
        CgmAlarmVolume.recoverExpired(context)
        val settings = CgmAlarmSettingsStore.readActive(context)
        SugarWearAlarmType.entries.forEach { type -> ensureChannel(context, channelId(context, type, settings), type, settings) }
    }

    fun ensureAllChannels(
        context: Context,
        settings: SugarWearAlarmSettings,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val desiredIds = SugarWearAlarmType.entries.associateWith { channelId(context, it, settings) }
        desiredIds.forEach { (type, id) -> ensureChannel(context, id, type, settings) }
        manager.notificationChannels
            .filter { it.id.startsWith(CHANNEL_FAMILY_PREFIX) && it.id !in desiredIds.values }
            .forEach { manager.deleteNotificationChannel(it.id) }
    }

    private fun playAlarm(context: Context, type: SugarWearAlarmType, settings: SugarWearAlarmSettings, test: Boolean = false) {
        val mode = if (test) null else CgmAlarmDelivery.mode(context, type)
        val deliveryMode = settings.deliveryModeFor(type)
        val allowSound = !settings.globalMuteAll && !settings.globalVibrateOnly && deliveryMode != SugarWearAlertDeliveryMode.VIBRATE
        if (allowSound && mode == null) CgmAlarmAudioService.play(context, type, settings.soundLevelFor(type), test)
        val allowVibration = !settings.globalMuteAll && mode != "mute"
        if (allowVibration && (settings.globalVibrateOnly || deliveryMode == SugarWearAlertDeliveryMode.VIBRATE || mode == "vibrate")) {
            context.getSystemService(android.os.Vibrator::class.java)?.vibrate(
                android.os.VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1),
                android.os.VibrationAttributes
                    .Builder()
                    .setUsage(android.os.VibrationAttributes.USAGE_ALARM)
                    .build(),
            )
        }
    }

    private fun ensureChannel(
        context: Context,
        channelId: String,
        type: SugarWearAlarmType,
        settings: SugarWearAlarmSettings,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(channelId) != null) return
        manager.createNotificationChannel(
            NotificationChannel(channelId, cgmAlarmTitle(type), NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Eigenständiger SugarWear-Alarm: ${cgmAlarmTitle(type)}"
                enableVibration(false)
                val alarmAudio =
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                setSound(null, alarmAudio)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    private fun color(context: Context, type: SugarWearAlarmType, rangeRole: CgmAppearanceRole? = null): Int =
        CgmAppearanceStore(context).load().argb(
            rangeRole ?: when (type) {
                SugarWearAlarmType.HIGH, SugarWearAlarmType.RAPID_RISE, SugarWearAlarmType.SENSOR_END_24H -> CgmAppearanceRole.GLUCOSE_HIGH
                SugarWearAlarmType.LOW,
                SugarWearAlarmType.URGENT_LOW,
                SugarWearAlarmType.URGENT_LOW_SOON,
                SugarWearAlarmType.RAPID_FALL,
                -> CgmAppearanceRole.GLUCOSE_LOW
                SugarWearAlarmType.SIGNAL_LOSS,
                SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM,
                SugarWearAlarmType.TECHNICAL_WARNING,
                SugarWearAlarmType.SENSOR_GRACE_START,
                -> CgmAppearanceRole.GLUCOSE_ERROR
            },
        )

    internal fun channelId(
        context: Context,
        type: SugarWearAlarmType,
        settings: SugarWearAlarmSettings,
    ): String =
        buildString {
            append(CHANNEL_PREFIX)
            append(type.id)
            append("_m")
            append(
                if (settings.globalMuteAll) {
                    '0'
                } else if (settings.globalVibrateOnly) {
                    'v'
                } else {
                    '1'
                },
            )
        }

    private const val TEST_NOTIFICATION_BASE = 7_300

    internal fun testNotificationId(type: SugarWearAlarmType): Int = TEST_NOTIFICATION_BASE + notificationId(type)
}

internal fun cgmAlarmSoundAsset(type: SugarWearAlarmType): String = SugarWearAlarmDefaults.audioAssetPath(type)

internal fun cgmAlarmTitle(type: SugarWearAlarmType): String = type.titleGerman

internal fun cgmAlarmSoundName(type: SugarWearAlarmType): String =
    when (type) {
        SugarWearAlarmType.URGENT_LOW -> "Urgent Low"
        SugarWearAlarmType.URGENT_LOW_SOON -> "Urgent Low Soon"
        SugarWearAlarmType.LOW -> "Low"
        SugarWearAlarmType.HIGH -> "High Alert"
        SugarWearAlarmType.RAPID_RISE -> "Rise Rate"
        SugarWearAlarmType.RAPID_FALL -> "Fall Rate"
        SugarWearAlarmType.SIGNAL_LOSS -> "Signal Loss"
        SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> "Sensorfehler-Beep"
        SugarWearAlarmType.SENSOR_END_24H, SugarWearAlarmType.SENSOR_GRACE_START -> "Systemhinweis"
        SugarWearAlarmType.TECHNICAL_WARNING -> "Beep"
    }

internal object CgmAlarmRepeatScheduler {
    fun scheduleAt(
        context: Context,
        type: SugarWearAlarmType,
        triggerAtEpochMs: Long,
    ) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val trigger = maxOf(triggerAtEpochMs, System.currentTimeMillis() + 1_000L)
        val operation = pendingIntent(context, type)
        if (type == SugarWearAlarmType.SIGNAL_LOSS && manager.canScheduleExactAlarms()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation)
                return
            } catch (error: SecurityException) {
                android.util.Log.w("CgmAlarmRepeat", "Exact alarm access changed while scheduling signal loss", error)
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, operation)
    }

    fun cancel(
        context: Context,
        type: SugarWearAlarmType,
    ) {
        val pending = pendingIntent(context, type)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
    }

    fun cancelAll(context: Context) = SugarWearAlarmType.entries.forEach { cancel(context, it) }

    private fun pendingIntent(
        context: Context,
        type: SugarWearAlarmType,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            7_200 + SugarWearAlarmDefaults.priority(type),
            Intent(context, CgmAlarmRepeatReceiver::class.java)
                .setAction(CgmAlarmRepeatReceiver.ACTION_REPEAT)
                .putExtra(CgmAlarmRepeatReceiver.EXTRA_TYPE, type.name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}

class CgmAlarmAcknowledgeReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action == CgmAlarmDelivery.ACTION) {
            val type = intent.getStringExtra(EXTRA_TYPE)?.let { runCatching { SugarWearAlarmType.valueOf(it) }.getOrNull() } ?: return
            val operation = intent.getStringExtra("operation") ?: return
            val episode = intent.getStringExtra("episode") ?: return
            val pending = goAsync()
            CgmReceiverWork
                .dispatcher { app, _ -> CgmAlarmDelivery.perform(app, type, operation, episode) }
                .dispatch(context, intent.action, onFinished = pending::finish)
            return
        }
        if (intent.action != ACTION_ACKNOWLEDGE) return
        val type = intent.getStringExtra(EXTRA_TYPE)?.let { runCatching { SugarWearAlarmType.valueOf(it) }.getOrNull() } ?: return
        val episode = intent.getStringExtra("episode") ?: return
        CgmAlarmDelivery.perform(context, type, "ack", episode)
    }

    companion object {
        const val ACTION_ACKNOWLEDGE = "app.aapswear.g7watch.ACKNOWLEDGE_CGM_ALARM"
        const val EXTRA_TYPE = "alarm_type"
    }
}

class CgmAlarmRepeatReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION_REPEAT) return
        val type = intent.getStringExtra(EXTRA_TYPE)?.let { runCatching { SugarWearAlarmType.valueOf(it) }.getOrNull() } ?: return
        val pending = goAsync()
        CgmReceiverWork
            .dispatcher { app, _ -> CgmAlarmCoordinator.repeatActive(app, type) }
            .dispatch(context, intent.action, onFinished = pending::finish)
    }

    companion object {
        const val ACTION_REPEAT = "app.aapswear.g7watch.REPEAT_CGM_ALARM"
        const val EXTRA_TYPE = "alarm_type"
    }
}
