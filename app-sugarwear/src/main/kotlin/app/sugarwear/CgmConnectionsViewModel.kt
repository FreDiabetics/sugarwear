package app.sugarwear

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

internal data class CgmConnectionsMenuState(
    val palette: CgmAppearancePalette,
    val sensor: CgmConnectionsSensorPresentation,
)

@HiltViewModel
internal class CgmConnectionsViewModel
    @Inject
    constructor(
        app: Application,
    ) : ViewModel() {
        private var reconciled = false
        private val worker =
            CgmSettingsWorker(
                viewModelScope,
                read = {
                    if (!reconciled) {
                        CgmRuntimeReconciler.reconcile(app, CgmRuntimeEntryPoint.SYSTEM_STATUS)
                        reconciled = true
                    }
                    val sensor = CgmSensorStateStore(app).read()
                    val notices = CgmAlarmCoordinator.pendingNotices(app).map { it.type }.filterNot { it.usesGlucoseReading }
                    CgmConnectionsMenuState(
                        palette = CgmAppearanceStore(app).load(),
                        sensor = cgmConnectionsSensorPresentation(sensor, System.currentTimeMillis(), notices),
                    )
                },
            )
        val state = worker.state

        fun refresh() = worker.refresh()
    }
