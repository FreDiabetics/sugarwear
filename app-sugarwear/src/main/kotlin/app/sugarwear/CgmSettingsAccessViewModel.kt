package app.sugarwear

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal data class CgmSettingsAccessState(
    val palette: CgmAppearancePalette,
    val access: CgmSystemAccessSnapshot,
    val alarmAccess: CgmAlarmSystemSnapshot,
    val alarms: SugarWearAlarmSettings,
    val volumeOverride: Boolean,
    val volumePercent: Int,
    val sensor: app.sugarlicious.sensor.protocol.CgmPersistedState,
    val requestedPermissions: Set<String>,
    val silentOverride: Boolean = false,
    val localAlarmsEnabled: Boolean = false,
    val sugarstyleModeEnabled: Boolean = false,
)

/** Adapts canonical preference and system-access stores; never launches permission UI. */
internal class CgmSettingsAccessRepository(
    private val app: Context,
) {
    fun read() =
        CgmSettingsAccessState(
            CgmAppearanceStore(app).load(),
            CgmSystemAccess.snapshot(app),
            CgmAlarmSystemAccess.snapshot(app),
            CgmAlarmSettingsStore.read(app),
            CgmAlarmVolume.enabled(app),
            CgmAlarmVolume.percent(app),
            CgmSensorStateStore(app).read(),
            requested(),
            CgmAlarmVolume.silentOverrideEnabled(app),
            CgmAlertPolicyStore.configuredEnabled(app),
            app.isSugarstyleModeEnabled(),
        )

    fun prepareChannels() = CgmAlarmNotifier.prepareCurrentChannels(app)

    fun edit(edit: CgmAlarmSettingsEdit, profile: SugarWearAlarmProfile) {
        synchronized(CgmSensorStateStore.lifecycleLock) {
            val now = System.currentTimeMillis()
            val before = CgmAlarmSettingsStore.read(app, now)
            val settings = applyCgmAlarmSettingsEdit(before, edit, profile, now)
            if (edit is CgmAlarmSettingsEdit.SetQuietMode && edit.enabled) CgmAlarmPauseStore.clearPause(app)
            CgmAlarmSettingsStore.write(app, settings)
        }
        CgmAlarmNotifier.prepareCurrentChannels(app)
    }

    fun test(type: SugarWearAlarmType, profile: SugarWearAlarmProfile) =
        CgmAlarmNotifier.showTest(app, type, CgmAlarmSettingsStore.read(app).forProfile(profile))

    fun volume(enabled: Boolean, percent: Int?) = CgmAlarmVolume.configure(app, enabled, percent ?: CgmAlarmVolume.percent(app))

    fun adjustVolume(delta: Int) = CgmAlarmVolume.configure(app, CgmAlarmVolume.enabled(app), CgmAlarmVolume.percent(app) + delta)

    fun silentOverride(enabled: Boolean) = CgmAlarmVolume.configureSilentOverride(app, enabled)

    fun localAlarms(enabled: Boolean) {
        CgmAlertPolicyStore.setLocalEnabled(app, enabled)
        if (enabled) {
            CgmAlarmCoordinator.onSignalLoss(app, CgmSensorStateStore(app).read().lastReading)
            CgmAlarmCoordinator.restore(app)
        } else {
            CgmAlarmCoordinator.clearSuppressed(app)
        }
    }

    fun completeSetup() = app.getSharedPreferences("g7_setup", Context.MODE_PRIVATE).edit { putBoolean("complete", true) }

    fun requested(): Set<String> =
        app
            .getSharedPreferences("g7_permission_requests", Context.MODE_PRIVATE)
            .all
            .filterValues { it == true }
            .keys

    fun recordRequests(missing: List<String>) = app.getSharedPreferences("g7_permission_requests", Context.MODE_PRIVATE).edit { missing.forEach { putBoolean(it, true) } }
}

internal data class CgmAlarmNavigationState(
    val selectedAlarm: SugarWearAlarmType? = null,
    val alarmPage: String? = null,
    val editedAlarmProfile: SugarWearAlarmProfile? = null,
)

@dagger.hilt.android.lifecycle.HiltViewModel
internal class CgmSettingsAccessViewModel(
    app: Application,
    private val createDependency: () -> CgmSettingsAccessRepository = { CgmSettingsAccessRepository(app) },
) : AndroidViewModel(app) {
    @javax.inject.Inject
    constructor(app: Application, dependency: dagger.Lazy<CgmSettingsAccessRepository>) : this(app, { dependency.get() })

    private val repository by lazy(createDependency)
    private val worker = CgmSettingsWorker(viewModelScope, read = { repository.read() })
    val state = worker.state
    private val navigationState = MutableStateFlow(CgmAlarmNavigationState())
    val navigation = navigationState.asStateFlow()
    private val completedState = MutableStateFlow(false)
    val setupCompleted = completedState.asStateFlow()
    private var setupCompletionPending = false

    init {
        viewModelScope.launch {
            state.collectLatest { current ->
                val expiry = current.snapshot?.alarms?.quietModeUntilEpochMs ?: return@collectLatest
                if (current.loading || current.error != null) return@collectLatest
                delay((expiry - System.currentTimeMillis()).coerceAtLeast(1L))
                worker.refresh()
            }
        }
    }

    fun refresh(prepare: Boolean = false) {
        worker.submit({ if (prepare) repository.prepareChannels() })
    }

    fun selectAlarm(type: SugarWearAlarmType?) {
        navigationState.value = navigation.value.copy(selectedAlarm = type)
    }

    fun selectPage(page: String?) {
        navigationState.value = navigation.value.copy(alarmPage = page)
    }

    fun editAlarmProfile(profile: SugarWearAlarmProfile) {
        navigationState.value = navigation.value.copy(editedAlarmProfile = profile)
    }

    fun edit(edit: CgmAlarmSettingsEdit, profile: SugarWearAlarmProfile = SugarWearAlarmProfile.DAY) {
        worker.submit({ repository.edit(edit, profile) })
    }

    fun test(type: SugarWearAlarmType, profile: SugarWearAlarmProfile = SugarWearAlarmProfile.DAY) {
        worker.submit({ repository.test(type, profile) })
    }

    fun volume(enabled: Boolean, percent: Int? = null) {
        worker.submit({ repository.volume(enabled, percent) })
    }

    fun adjustVolume(delta: Int) {
        worker.submit({ repository.adjustVolume(delta) })
    }

    fun silentOverride(enabled: Boolean) {
        worker.submit({ repository.silentOverride(enabled) })
    }

    fun localAlarms(enabled: Boolean) {
        worker.submit({ repository.localAlarms(enabled) })
    }

    fun completeSetup() {
        if (setupCompletionPending || setupCompleted.value) return
        setupCompletionPending = true
        worker.submit({ repository.completeSetup() }, {
            setupCompletionPending = false
            completedState.value = true
        }, { setupCompletionPending = false })
    }

    fun requestedPermissions() = worker.snapshot().requestedPermissions

    fun recordRequests(missing: List<String>) {
        worker.submit({ repository.recordRequests(missing) })
    }
}
