package app.sugarwear

import android.content.Intent
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.widget.Button
import android.widget.DatePicker
import android.widget.TimePicker
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sugarlicious.uishared.WearSettingsUi
import java.util.Calendar
import kotlin.math.roundToInt

class FingerstickActivity : ComponentActivity() {
    private val model by viewModels<FingerstickModel>()
    private val showHistory get() = intent.getBooleanExtra("history", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val editId = intent.getStringExtra("entryId")
        model.initialize(
            editId,
            FingerstickDraft(
                value = intent.getStringExtra("value").orEmpty(),
                unit = intent.getStringExtra("unit") ?: "mg/dl",
                measuredAt = editId?.let { intent.getLongExtra("measuredAt", 0L) },
            ),
        )
        val palette = CgmAppearanceStore(this).load()
        setContent {
            val state by model.uiState.collectAsStateWithLifecycle()
            FingerstickScreen(state, model, palette, showHistory)

            LaunchedEffect(state.status) {
                if (state.status == FingerstickModel.Status.SAVED) {
                    Toast.makeText(this@FingerstickActivity, R.string.fingerstick_saved, Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
            if (state.status == FingerstickModel.Status.FUTURE) {
                DisposableEffect(Unit) {
                    val dialog = showCgmSettingsDialog(getString(R.string.fingerstick_future), cancel = getString(android.R.string.ok))
                    dialog.setOnDismissListener { model.dismissFutureTimeWarning() }
                    onDispose {
                        dialog.setOnDismissListener(null)
                        dialog.dismiss()
                    }
                }
            }
            state.prompt?.let { prompt ->
                FingerstickPromptContent(prompt, model, palette, ::editEntry, ::showNativePrompt)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (showHistory) model.refreshHistory()
    }

    private fun editEntry(entry: FingerstickEntry) {
        model.dismissPrompt()
        startActivity(
            Intent(this, FingerstickActivity::class.java).apply {
                putExtra("entryId", entry.id)
                putExtra("value", entry.value)
                putExtra("unit", entry.unit)
                putExtra("measuredAt", entry.measuredAt)
            },
        )
    }

    private fun showNativePrompt(prompt: FingerstickPrompt, palette: CgmAppearancePalette): android.app.Dialog =
        when (prompt) {
            is FingerstickPrompt.Date -> showDatePicker(prompt.initialTime)
            is FingerstickPrompt.Time -> showTimePicker(prompt.date)
            is FingerstickPrompt.Graph -> {
                val graph =
                    CgmCollectorGraphView(this).apply {
                        minimumHeight = (resources.displayMetrics.density * 135).toInt()
                        setFingersticks(listOf(prompt.entry))
                        bind(prompt.readings, palette, prompt.hours, prompt.end, historical = true)
                    }
                showCgmSettingsDialog(fingerstickDateTime(prompt.entry.measuredAt), graph, cancel = getString(android.R.string.ok))
            }
            is FingerstickPrompt.Calibration,
            is FingerstickPrompt.CalibrationPending,
            is FingerstickPrompt.Entry,
            is FingerstickPrompt.Delete,
            -> error("Prompt uses Compose actions")
        }

    private fun showDatePicker(initialTime: Long): android.app.Dialog {
        val clock = Calendar.getInstance().apply { timeInMillis = initialTime }
        val picker =
            DatePicker(ContextThemeWrapper(this, R.style.FingerstickPickerTheme)).apply {
                maxDate = System.currentTimeMillis()
                init(clock.get(Calendar.YEAR), clock.get(Calendar.MONTH), clock.get(Calendar.DAY_OF_MONTH), null)
            }
        return showCgmSettingsDialog(getString(R.string.fingerstick_date), picker, confirm = getString(android.R.string.ok)) {
            picker.clearFocus()
            clock.set(picker.year, picker.month, picker.dayOfMonth)
            model.selectDate(clock.timeInMillis)
        }
    }

    private fun showTimePicker(date: Long): android.app.Dialog {
        val clock = Calendar.getInstance().apply { timeInMillis = date }
        val picker =
            TimePicker(ContextThemeWrapper(this, R.style.FingerstickPickerTheme)).apply {
                setIs24HourView(
                    android.text.format.DateFormat
                        .is24HourFormat(this@FingerstickActivity),
                )
                hour = clock.get(Calendar.HOUR_OF_DAY)
                minute = clock.get(Calendar.MINUTE)
            }
        return showCgmSettingsDialog(getString(R.string.fingerstick_measurement_time), picker, confirm = getString(android.R.string.ok)) {
            picker.clearFocus()
            clock.set(Calendar.HOUR_OF_DAY, picker.hour)
            clock.set(Calendar.MINUTE, picker.minute)
            clock.set(Calendar.SECOND, 0)
            clock.set(Calendar.MILLISECOND, 0)
            model.selectTime(clock.timeInMillis)
        }
    }
}

@Composable
private fun FingerstickScreen(
    state: FingerstickUiState,
    model: FingerstickModel,
    palette: CgmAppearancePalette,
    history: Boolean,
) {
    val modifier =
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .imePadding()
    val padding = fingerstickPadding()
    if (history) {
        LazyColumn(
            modifier = modifier,
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item { FingerstickHeading(stringResource(R.string.fingerstick_history), palette) }
            if (state.historyError) {
                item {
                    FingerstickMessage(stringResource(R.string.fingerstick_history_error), palette)
                    FingerstickAction(stringResource(R.string.fingerstick_retry), palette, onClick = model::refreshHistory)
                }
            } else if (state.loadingHistory && state.history.isEmpty()) {
                item { FingerstickMessage(stringResource(R.string.fingerstick_loading), palette) }
            } else if (state.history.isEmpty()) {
                item { FingerstickMessage(stringResource(R.string.fingerstick_empty), palette) }
            }
            items(state.history, key = FingerstickEntry::id) { entry ->
                val label = stringResource(R.string.fingerstick_row, entry.value, entry.unit, fingerstickDateTime(entry.measuredAt))
                FingerstickAction(label, palette, enabled = !state.busy) { model.showEntry(entry) }
            }
        }
    } else {
        Column(
            modifier = modifier.verticalScroll(rememberScrollState()).padding(padding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FingerstickHeading(stringResource(R.string.fingerstick_log), palette)
            FingerstickForm(state, model, palette)
        }
    }
}

@Composable
private fun FingerstickForm(state: FingerstickUiState, model: FingerstickModel, palette: CgmAppearancePalette) {
    val label = stringResource(R.string.fingerstick_value)
    val editable = state.status !in setOf(FingerstickModel.Status.SAVING, FingerstickModel.Status.SAVED)
    val activity = LocalActivity.current as? ComponentActivity
    FingerstickAction(
        state.draft.value.ifBlank { label },
        palette,
        enabled = editable && activity != null,
        onClick = {
            if (activity == null) return@FingerstickAction
            app.sugarlicious.uishared.SharedNumberEditor.showText(
                activity = activity,
                title = label,
                current = state.draft.value,
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL,
                validate = { if (it.trim().replace(',', '.').toDoubleOrNull() != null) null else "Zahlenwert eingeben" },
                onValue = model::updateValue,
            )
        },
    )
    when (state.status) {
        FingerstickModel.Status.INVALID -> FingerstickMessage(stringResource(R.string.fingerstick_invalid), palette)
        FingerstickModel.Status.ERROR -> FingerstickMessage(stringResource(R.string.fingerstick_error), palette)
        FingerstickModel.Status.CALIBRATION_INVALID ->
            FingerstickMessage(stringResource(R.string.fingerstick_calibration_invalid), palette)
        else -> Unit
    }
    FingerstickAction(state.draft.unit, palette, enabled = editable, onClick = model::toggleUnit)
    val timeLabel =
        state.draft.measuredAt?.let { stringResource(R.string.fingerstick_time, fingerstickDateTime(it)) }
            ?: stringResource(R.string.fingerstick_now)
    FingerstickAction(timeLabel, palette, enabled = editable, onClick = model::requestDate)
    FingerstickAction(stringResource(R.string.fingerstick_use_now), palette, enabled = editable, onClick = model::useCurrentTime)
    FingerstickAction(stringResource(R.string.fingerstick_save), palette, enabled = editable, emphasized = true, onClick = model::save)
    if (state.calibrationSimulationAvailable) {
        FingerstickAction(
            stringResource(R.string.fingerstick_calibration_simulate),
            palette,
            enabled = editable,
            onClick = model::requestCalibrationSimulation,
        )
        val resultLabel =
            when (state.calibrationResult) {
                G7CalibrationSimulation.Result.ACCEPTED -> R.string.fingerstick_calibration_accepted
                G7CalibrationSimulation.Result.REJECTED -> R.string.fingerstick_calibration_rejected
                G7CalibrationSimulation.Result.UNKNOWN -> R.string.fingerstick_calibration_unknown
                G7CalibrationSimulation.Result.PENDING, null -> null
            }
        resultLabel?.let { FingerstickMessage(stringResource(it), palette) }
    }
}

@Composable
private fun FingerstickPromptContent(
    prompt: FingerstickPrompt,
    model: FingerstickModel,
    palette: CgmAppearancePalette,
    edit: (FingerstickEntry) -> Unit,
    showNative: (FingerstickPrompt, CgmAppearancePalette) -> android.app.Dialog,
) {
    when (prompt) {
        is FingerstickPrompt.Calibration ->
            FingerstickDialog(stringResource(R.string.fingerstick_calibration_simulate), palette, model::dismissPrompt) {
                FingerstickMessage(
                    stringResource(
                        R.string.fingerstick_calibration_confirm,
                        prompt.measurement.mgDl,
                        fingerstickDateTime(prompt.measurement.measuredAt),
                    ),
                    palette,
                )
                FingerstickAction(
                    stringResource(R.string.fingerstick_calibration_start),
                    palette,
                    emphasized = true,
                    onClick = model::confirmCalibrationSimulation,
                )
            }
        is FingerstickPrompt.CalibrationPending ->
            FingerstickDialog(
                stringResource(R.string.fingerstick_calibration_pending),
                palette,
                { model.interruptCalibrationSimulation(prompt.attempt, sensorChanged = false) },
            ) {
                FingerstickAction(stringResource(R.string.fingerstick_calibration_accept), palette) {
                    model.simulateCalibrationReply(prompt.attempt, accepted = true)
                }
                FingerstickAction(stringResource(R.string.fingerstick_calibration_reject), palette) {
                    model.simulateCalibrationReply(prompt.attempt, accepted = false)
                }
                FingerstickAction(stringResource(R.string.fingerstick_calibration_disconnect), palette) {
                    model.interruptCalibrationSimulation(prompt.attempt, sensorChanged = false)
                }
                FingerstickAction(stringResource(R.string.fingerstick_calibration_sensor_change), palette) {
                    model.interruptCalibrationSimulation(prompt.attempt, sensorChanged = true)
                }
            }
        is FingerstickPrompt.Entry ->
            FingerstickDialog(stringResource(R.string.fingerstick_history), palette, model::dismissPrompt) {
                FingerstickAction(stringResource(R.string.fingerstick_show_graph), palette) { model.showHistoricalGraph(prompt.entry) }
                FingerstickAction(stringResource(R.string.fingerstick_edit), palette) { edit(prompt.entry) }
                FingerstickAction(stringResource(R.string.fingerstick_delete), palette) { model.confirmDelete(prompt.entry) }
            }
        is FingerstickPrompt.Delete ->
            FingerstickDialog(stringResource(R.string.fingerstick_delete_confirm), palette, model::dismissPrompt) {
                FingerstickAction(stringResource(R.string.fingerstick_delete), palette, emphasized = true) { model.delete(prompt.entry) }
            }
        else ->
            DisposableEffect(prompt) {
                val dialog = showNative(prompt, palette)
                dialog.setOnDismissListener {
                    if (model.uiState.value.prompt == prompt) model.dismissPrompt()
                }
                onDispose {
                    dialog.setOnDismissListener(null)
                    dialog.dismiss()
                }
            }
    }
}

@Composable
private fun FingerstickDialog(
    title: String,
    palette: CgmAppearancePalette,
    dismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .safeDrawingPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(fingerstickPadding()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FingerstickHeading(title, palette)
            content()
            FingerstickAction(stringResource(android.R.string.cancel), palette, onClick = dismiss)
        }
    }
}

@Composable
private fun fingerstickPadding(): PaddingValues {
    val configuration = LocalConfiguration.current
    val round = configuration.isScreenRound
    val horizontal = if (round) (configuration.screenWidthDp * .085f).roundToInt().coerceIn(16, 28) else 12
    return PaddingValues(horizontal.dp, if (round) 32.dp else 16.dp, horizontal.dp, if (round) 56.dp else 24.dp)
}

@Composable
private fun FingerstickHeading(label: String, palette: CgmAppearancePalette) {
    BasicText(
        label,
        Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp),
        style = TextStyle(color = Color(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)), fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
    )
}

@Composable
private fun FingerstickMessage(label: String, palette: CgmAppearancePalette) {
    BasicText(label, style = TextStyle(color = Color(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)), fontSize = 14.sp))
}

@Composable
private fun FingerstickAction(
    label: String,
    palette: CgmAppearancePalette,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    onClick: () -> Unit,
) {
    val surface = Color(palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE))
    val ink = Color(palette.settingsArgb(if (emphasized) CgmAppearanceRole.MENU_PRIMARY else CgmAppearanceRole.MENU_TEXT_PRIMARY))
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(lerp(surface, ink, .10f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = TextStyle(color = ink.copy(alpha = if (enabled) 1f else .5f), fontSize = 15.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))
    }
}

internal fun android.app.Activity.fingerstickButton(label: String, palette: CgmAppearancePalette): Button =
    Button(this).apply {
        text = label
        WearSettingsUi.actionButton(
            this,
            palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE),
            palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
        )
    }

private fun fingerstickDateTime(epochMs: Long): String =
    java.text.DateFormat
        .getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        .format(java.util.Date(epochMs))
