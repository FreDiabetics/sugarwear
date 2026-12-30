package app.sugarwear

import android.app.Application
import android.content.pm.ApplicationInfo
import android.database.SQLException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.sugarlicious.model.RelativeGraphTimeAxis
import app.sugarlicious.sensor.protocol.CgmReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class FingerstickDraft(
    val value: String = "",
    val unit: String = "mg/dl",
    val measuredAt: Long? = null,
)

private val decimalFingerstickValue = Regex("[0-9]+([.][0-9]+)?")

internal fun parseFingerstickValue(raw: String): Double? {
    val value = raw.trim().replace(',', '.')
    if (!decimalFingerstickValue.matches(value)) return null
    return value.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
}

internal data class FingerstickUiState(
    val draft: FingerstickDraft,
    val history: List<FingerstickEntry> = emptyList(),
    val loadingHistory: Boolean = true,
    val historyError: Boolean = false,
    val busy: Boolean = false,
    val status: FingerstickModel.Status = FingerstickModel.Status.READY,
    val prompt: FingerstickPrompt? = null,
    val calibrationSimulationAvailable: Boolean = false,
    val calibrationResult: G7CalibrationSimulation.Result? = null,
    val nativeCalibrationResult: G7CalibrationCollector.Result? = null,
    val nativeCalibrationLocked: Boolean = false,
)

internal sealed interface FingerstickPrompt {
    data class Calibration(
        val measurement: G7CalibrationMeasurement,
    ) : FingerstickPrompt

    data class CalibrationPending(
        val attempt: G7CalibrationSimulation.Attempt,
    ) : FingerstickPrompt

    data class NativeCalibration(
        val measurement: G7CalibrationMeasurement,
        val target: G7CalibrationCollector.Target,
    ) : FingerstickPrompt

    data class Date(
        val initialTime: Long,
    ) : FingerstickPrompt

    data class Time(
        val date: Long,
    ) : FingerstickPrompt

    data class Entry(
        val entry: FingerstickEntry,
    ) : FingerstickPrompt

    data class Delete(
        val entry: FingerstickEntry,
    ) : FingerstickPrompt

    data class Graph(
        val entry: FingerstickEntry,
        val readings: List<CgmReading>,
        val hours: Int,
        val end: Long,
    ) : FingerstickPrompt
}

internal class FingerstickModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val id =
        savedState.get<String>("id") ?: java.util.UUID
            .randomUUID()
            .toString()
            .also { savedState["id"] = it }
    private val calibrationSimulation =
        if (application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) G7CalibrationSimulation(savedState) else null
    private val mutableUiState =
        MutableStateFlow(
            FingerstickUiState(
                restoredDraft(),
                calibrationSimulationAvailable = calibrationSimulation != null && savedState.get<String>("editId") == null,
                calibrationResult = calibrationSimulation?.result,
                nativeCalibrationResult =
                    savedState.get<String>(NATIVE_CALIBRATION_RESULT)?.let(G7CalibrationCollector.Result::valueOf)?.let {
                        if (it == G7CalibrationCollector.Result.WAITING) G7CalibrationCollector.Result.UNKNOWN else it
                    },
            ),
        )
    val uiState = mutableUiState.asStateFlow()
    private var historyJob: Job? = null
    private var calibrationLockJob: Job? = null

    enum class Status { READY, SAVING, SAVED, INVALID, FUTURE, ERROR, CALIBRATION_INVALID }

    fun initialize(editId: String?, draft: FingerstickDraft) {
        if (savedState.get<Boolean>("initialized") == true) return
        savedState["initialized"] = true
        savedState["editId"] = editId
        mutableUiState.update { it.copy(calibrationSimulationAvailable = calibrationSimulation != null && editId == null) }
        updateDraft(draft)
    }

    fun refreshNativeCalibrationLock() {
        calibrationLockJob?.cancel()
        calibrationLockJob =
            viewModelScope.launch {
                val remaining =
                    withContext(Dispatchers.IO) {
                        val app = getApplication<Application>()
                        val target = CgmSensorStateStore(app).calibrationTarget()
                        target?.let { G7CalibrationStateStore(app).lockRemaining(it) } ?: 0L
                    }
                mutableUiState.update { it.copy(nativeCalibrationLocked = remaining > 0) }
                if (remaining > 0) {
                    delay(remaining)
                    mutableUiState.update { it.copy(nativeCalibrationLocked = false) }
                }
            }
    }

    fun unlockNativeCalibration() {
        if (!uiState.value.calibrationSimulationAvailable) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val app = getApplication<Application>()
                CgmSensorStateStore(app).calibrationTarget()?.let { G7CalibrationStateStore(app).unlock(it) }
            }
            refreshNativeCalibrationLock()
        }
    }

    private fun restoredDraft() =
        FingerstickDraft(savedState.get<String>("value").orEmpty(), savedState["unit"] ?: "mg/dl", savedState["measuredAt"])

    private fun updateDraft(draft: FingerstickDraft) {
        if (uiState.value.status in setOf(Status.SAVING, Status.SAVED)) return
        savedState["value"] = draft.value
        savedState["unit"] = draft.unit
        savedState["measuredAt"] = draft.measuredAt
        mutableUiState.update { it.copy(draft = draft, status = Status.READY) }
    }

    fun updateValue(value: String) {
        val draft = uiState.value.draft
        if (draft.value != value) updateDraft(draft.copy(value = value))
    }

    fun toggleUnit() {
        val draft = uiState.value.draft
        updateDraft(draft.copy(unit = if (draft.unit == "mg/dl") "mmol/l" else "mg/dl"))
    }

    fun useCurrentTime() = updateDraft(uiState.value.draft.copy(measuredAt = null))

    fun requestDate() = showPrompt(FingerstickPrompt.Date(uiState.value.draft.measuredAt ?: System.currentTimeMillis()))

    fun requestTime() = showPrompt(FingerstickPrompt.Time(uiState.value.draft.measuredAt ?: System.currentTimeMillis()))

    fun selectDate(date: Long) = showPrompt(FingerstickPrompt.Time(date))

    fun selectTime(time: Long) {
        updateDraft(uiState.value.draft.copy(measuredAt = time))
        dismissPrompt()
    }

    fun showEntry(entry: FingerstickEntry) = showPrompt(FingerstickPrompt.Entry(entry))

    fun confirmDelete(entry: FingerstickEntry) = showPrompt(FingerstickPrompt.Delete(entry))

    private fun showPrompt(prompt: FingerstickPrompt) {
        mutableUiState.update { it.copy(prompt = prompt) }
    }

    fun dismissPrompt() {
        val prompt = uiState.value.prompt
        if (prompt is FingerstickPrompt.CalibrationPending) {
            interruptCalibrationSimulation(prompt.attempt, sensorChanged = false)
            return
        }
        mutableUiState.update { it.copy(prompt = null) }
    }

    fun requestCalibrationSimulation() {
        val current = uiState.value
        if (!current.calibrationSimulationAvailable || current.prompt != null || current.status in setOf(Status.SAVING, Status.SAVED)) return
        val measurement = G7CalibrationMeasurement.from(current.draft, System.currentTimeMillis())
        if (measurement == null) {
            setStatus(Status.CALIBRATION_INVALID)
        } else {
            mutableUiState.update { it.copy(prompt = FingerstickPrompt.Calibration(measurement), status = Status.READY) }
        }
    }

    fun requestNativeCalibration() {
        val current = uiState.value
        if (!current.calibrationSimulationAvailable || current.prompt != null || current.status in setOf(Status.SAVING, Status.SAVED)) return
        if (current.nativeCalibrationResult == G7CalibrationCollector.Result.WAITING) return
        val measurement = G7CalibrationMeasurement.from(current.draft, System.currentTimeMillis())
        if (measurement == null) {
            setStatus(Status.CALIBRATION_INVALID)
            return
        }
        viewModelScope.launch {
            val target = withContext(Dispatchers.IO) { CgmSensorStateStore(getApplication<Application>()).calibrationTarget() }
            if (uiState.value != current) return@launch
            if (target == null) {
                setNativeCalibrationResult(G7CalibrationCollector.Result.NOT_SENT)
            } else {
                mutableUiState.update { it.copy(prompt = FingerstickPrompt.NativeCalibration(measurement, target), status = Status.READY) }
            }
        }
    }

    fun confirmNativeCalibration() {
        val prompt = uiState.value.prompt as? FingerstickPrompt.NativeCalibration ?: return
        dismissPrompt()
        val remaining = NATIVE_MEASUREMENT_MAX_AGE_MS - (System.currentTimeMillis() - prompt.measurement.measuredAt)
        if (remaining !in 1..NATIVE_MEASUREMENT_MAX_AGE_MS) {
            setStatus(Status.CALIBRATION_INVALID)
            return
        }
        val collector = G7CalibrationCollector.instance
        val request = collector.submit(prompt.target, prompt.measurement)
        if (request == null) {
            setNativeCalibrationResult(G7CalibrationCollector.Result.NOT_SENT)
            return
        }
        setNativeCalibrationResult(G7CalibrationCollector.Result.WAITING)
        viewModelScope.launch {
            try {
                withTimeoutOrNull(remaining) { request.result.await() }
                collector.cancelIfPending(request)
                setNativeCalibrationResult(request.result.await())
                refreshNativeCalibrationLock()
            } finally {
                collector.cancelIfPending(request)
            }
        }
    }

    private fun setNativeCalibrationResult(result: G7CalibrationCollector.Result) {
        savedState[NATIVE_CALIBRATION_RESULT] = result.name
        mutableUiState.update { it.copy(nativeCalibrationResult = result) }
    }

    fun confirmCalibrationSimulation() {
        val simulation = calibrationSimulation ?: return
        val prompt = uiState.value.prompt as? FingerstickPrompt.Calibration ?: return
        val attempt = simulation.start(prompt.measurement, System.currentTimeMillis())
        if (attempt == null) {
            mutableUiState.update { it.copy(prompt = null, status = Status.CALIBRATION_INVALID) }
            return
        }
        mutableUiState.update { it.copy(prompt = FingerstickPrompt.CalibrationPending(attempt), calibrationResult = simulation.result) }
    }

    fun simulateCalibrationReply(attempt: G7CalibrationSimulation.Attempt, accepted: Boolean) {
        val simulation = calibrationSimulation ?: return
        if (simulation.reply(attempt, accepted)) {
            mutableUiState.update { it.copy(prompt = null, calibrationResult = simulation.result) }
        }
    }

    fun interruptCalibrationSimulation(attempt: G7CalibrationSimulation.Attempt, sensorChanged: Boolean) {
        val simulation = calibrationSimulation ?: return
        if (simulation.pending != attempt) return
        if (sensorChanged) simulation.changeSession() else simulation.interrupt()
        mutableUiState.update { it.copy(prompt = null, calibrationResult = simulation.result) }
    }

    fun dismissFutureTimeWarning() {
        mutableUiState.update { if (it.status == Status.FUTURE) it.copy(status = Status.READY) else it }
    }

    fun save() {
        val current = uiState.value
        if (current.status == Status.SAVING || current.status == Status.SAVED) return
        val draft = current.draft
        val value = draft.value.trim().replace(',', '.')
        val now = System.currentTimeMillis()
        val time = draft.measuredAt ?: now
        if (time > now) {
            setStatus(Status.FUTURE)
            return
        }
        if (parseFingerstickValue(value) == null) {
            setStatus(Status.INVALID)
            return
        }
        val existingId = savedState.get<String>("editId")
        setStatus(Status.SAVING)
        viewModelScope.launch {
            val saved =
                storage {
                    FingerstickJournal(getApplication<Application>()).use { journal ->
                        if (existingId == null) {
                            journal.record(id, value, draft.unit, time)
                            true
                        } else {
                            journal.update(existingId, value, draft.unit, time)
                        }
                    }
                }
            setStatus(if (saved == true) Status.SAVED else Status.ERROR)
            if (saved == true) CgmCollectorTileService.requestUpdate(getApplication())
        }
    }

    private fun setStatus(status: Status) {
        mutableUiState.update { it.copy(status = status) }
    }

    fun refreshHistory() {
        if (uiState.value.busy) return
        historyJob?.cancel()
        mutableUiState.update { it.copy(loadingHistory = true, historyError = false) }
        historyJob =
            viewModelScope.launch {
                val rows = storage { FingerstickJournal(getApplication<Application>()).use { it.entries() } }
                mutableUiState.update {
                    it.copy(history = rows ?: it.history, loadingHistory = false, historyError = rows == null)
                }
            }
    }

    fun delete(entry: FingerstickEntry) {
        if (uiState.value.busy) return
        historyJob?.cancel()
        mutableUiState.update { it.copy(prompt = null, busy = true, loadingHistory = false, historyError = false) }
        viewModelScope.launch {
            val removed = storage { FingerstickJournal(getApplication<Application>()).use { it.delete(entry.id) } }
            mutableUiState.update { it.copy(busy = false, historyError = removed != true) }
            if (removed == true) {
                CgmCollectorTileService.requestUpdate(getApplication())
                refreshHistory()
            }
        }
    }

    fun showHistoricalGraph(entry: FingerstickEntry) {
        if (uiState.value.busy) return
        mutableUiState.update { it.copy(prompt = null, busy = true, historyError = false) }
        viewModelScope.launch {
            val end = minOf(System.currentTimeMillis(), entry.measuredAt + RelativeGraphTimeAxis.HOUR_MS)
            val start = cgmCollectorGraphWindow(end, HISTORICAL_GRAPH_HOURS).startEpochMs
            val readings = storage { CgmReadingDatabase(getApplication<Application>()).use { it.getRange(start, end) } }
            mutableUiState.update {
                it.copy(
                    busy = false,
                    historyError = readings == null,
                    prompt = readings?.let { rows -> FingerstickPrompt.Graph(entry, rows, HISTORICAL_GRAPH_HOURS, end) },
                )
            }
        }
    }

    private suspend fun <T> storage(operation: suspend () -> T): T? =
        withContext(Dispatchers.IO) {
            try {
                operation()
            } catch (error: SQLException) {
                android.util.Log.w("FingerstickJournal", "Storage operation failed: ${error.javaClass.simpleName}")
                null
            }
        }

    private companion object {
        const val NATIVE_MEASUREMENT_MAX_AGE_MS = 5 * 60_000L
        const val NATIVE_CALIBRATION_RESULT = "nativeCalibrationResult"
        const val HISTORICAL_GRAPH_HOURS = 3
    }
}
