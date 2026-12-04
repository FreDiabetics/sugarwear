package app.sugarwear

import android.app.Application
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.DatePicker
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TimePicker
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import app.sugarlicious.uishared.WearSettingsUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.UUID

internal class FingerstickModel(
    application: Application,
    private val state: SavedStateHandle,
) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val id = state.get<String>("id") ?: UUID.randomUUID().toString().also { state["id"] = it }
    var editId: String?
        get() = state["editId"]
        set(value) {
            state["editId"] = value
        }

    var measuredAt: Long?
        get() = state["measuredAt"]
        set(value) {
            state["measuredAt"] = value
        }

    enum class Status { READY, SAVING, SAVED, INVALID, FUTURE, ERROR }

    val status = MutableStateFlow(Status.READY)

    fun dismissFutureTimeWarning() {
        status.compareAndSet(Status.FUTURE, Status.READY)
    }

    fun save(raw: String, unit: String) {
        if (status.value == Status.SAVING || status.value == Status.SAVED) return
        val value = raw.trim().replace(',', '.')
        val now = System.currentTimeMillis()
        val time = measuredAt ?: now
        if (time > now) {
            status.value = Status.FUTURE
            return
        }
        if (!Regex("[0-9]+([.][0-9]+)?").matches(value) || value.toDoubleOrNull()?.let { it.isFinite() && it > 0 } != true) {
            status.value = Status.INVALID
            return
        }
        val existingId = editId
        status.value = Status.SAVING
        viewModelScope.launch {
            val saved =
                withContext(Dispatchers.IO) {
                    try {
                        FingerstickJournal(appContext).use { journal ->
                            if (existingId == null) {
                                journal.record(id, value, unit, time)
                                true
                            } else {
                                journal.update(existingId, value, unit, time)
                            }
                        }
                    } catch (_: android.database.SQLException) {
                        false
                    }
                }
            status.value = if (saved) Status.SAVED else Status.ERROR
        }
    }
}

class FingerstickActivity : ComponentActivity() {
    private val model by viewModels<FingerstickModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            model.editId = intent.getStringExtra("entryId")
            if (model.editId != null) model.measuredAt = intent.getLongExtra("measuredAt", 0L)
        }
        val palette = CgmAppearanceStore(this).load()
        val surface = palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
        val foreground = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
        val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isFocusableInTouchMode = true
                WearSettingsUi.pagePadding(this)
                setBackgroundColor(android.graphics.Color.BLACK)
                addView(WearSettingsUi.pageHeader(context, getString(R.string.fingerstick_log), foreground))
            }
        setContentView(
            CgmEdgeFadeScrollView(this)
                .apply {
                    isFillViewport = true
                    addView(panel)
                }.applyCgmEdgeFade(),
        )
        if (intent.getBooleanExtra("history", false)) {
            historyPanel = panel
            return
        }
        val input =
            EditText(this).apply {
                id = R.id.fingerstick_input
                setTextColor(foreground)
                setHintTextColor(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY))
                backgroundTintList =
                    android.content.res.ColorStateList
                        .valueOf(accent)
                setHint(R.string.fingerstick_value)
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setSingleLine()
                setText(intent.getStringExtra("value"))
            }
        panel.addView(input)
        val unit =
            Button(this).apply {
                text = savedInstanceState?.getString("unit") ?: intent.getStringExtra("unit") ?: "mg/dl"
                setOnClickListener { text = if (text == "mg/dl") "mmol/l" else "mg/dl" }
                WearSettingsUi.actionButton(this, surface, foreground)
                tag = "fingerstick-unit"
            }
        panel.addView(unit)
        val time = Button(this).apply { WearSettingsUi.actionButton(this, surface, foreground) }

        fun updateTime() {
            time.text = model.measuredAt?.let {
                getString(R.string.fingerstick_time, fingerstickDateTime(it))
            } ?: getString(R.string.fingerstick_now)
        }
        updateTime()
        time.setOnClickListener {
            val clock = Calendar.getInstance().apply { model.measuredAt?.let { timeInMillis = it } }
            val themed = android.view.ContextThemeWrapper(this, R.style.FingerstickPickerTheme)
            val date =
                DatePicker(themed).apply {
                    maxDate = System.currentTimeMillis()
                    init(clock.get(Calendar.YEAR), clock.get(Calendar.MONTH), clock.get(Calendar.DAY_OF_MONTH), null)
                }
            showCgmSettingsDialog(getString(R.string.fingerstick_date), date, confirm = getString(android.R.string.ok)) { dialog ->
                date.clearFocus()
                clock.set(date.year, date.month, date.dayOfMonth)
                dialog.dismiss()
                val picker =
                    TimePicker(themed).apply {
                        setIs24HourView(
                            android.text.format.DateFormat
                                .is24HourFormat(this@FingerstickActivity),
                        )
                        hour = clock.get(Calendar.HOUR_OF_DAY)
                        minute = clock.get(Calendar.MINUTE)
                    }
                showCgmSettingsDialog(getString(R.string.fingerstick_measurement_time), picker, confirm = getString(android.R.string.ok)) { timeDialog ->
                    picker.clearFocus()
                    clock.set(Calendar.HOUR_OF_DAY, picker.hour)
                    clock.set(Calendar.MINUTE, picker.minute)
                    clock.set(Calendar.SECOND, 0)
                    clock.set(Calendar.MILLISECOND, 0)
                    model.measuredAt = clock.timeInMillis
                    updateTime()
                    timeDialog.dismiss()
                }
            }
        }
        panel.addView(time)
        panel.addView(
            Button(this).apply {
                setText(R.string.fingerstick_use_now)
                WearSettingsUi.actionButton(this, surface, foreground)
                setOnClickListener {
                    model.measuredAt = null
                    updateTime()
                }
            },
        )
        val save =
            Button(this).apply {
                setText(R.string.fingerstick_save)
                WearSettingsUi.actionButton(this, surface, accent)
                setOnClickListener { model.save(input.text.toString(), unit.text.toString()) }
            }
        panel.addView(save)
        if (savedInstanceState == null) panel.requestFocus()
        lifecycleScope.launch {
            model.status.collect { status ->
                save.isEnabled = status != FingerstickModel.Status.SAVING
                when (status) {
                    FingerstickModel.Status.SAVED -> {
                        Toast.makeText(this@FingerstickActivity, R.string.fingerstick_saved, Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    FingerstickModel.Status.INVALID -> input.error = getString(R.string.fingerstick_invalid)
                    FingerstickModel.Status.FUTURE -> {
                        showCgmSettingsDialog(getString(R.string.fingerstick_future), cancel = getString(android.R.string.ok))
                            .setOnDismissListener { model.dismissFutureTimeWarning() }
                    }
                    FingerstickModel.Status.ERROR -> input.error = getString(R.string.fingerstick_error)
                    else -> Unit
                }
            }
        }
    }

    private var historyPanel: LinearLayout? = null

    override fun onResume() {
        super.onResume()
        refreshHistory()
    }

    private fun refreshHistory() {
        val panel = historyPanel ?: return
        lifecycleScope.launch {
            val rows = journalOperation { entries() } ?: return@launch
            val palette = CgmAppearanceStore(this@FingerstickActivity).load()
            panel.removeAllViews()
            panel.addView(
                WearSettingsUi.pageHeader(
                    this@FingerstickActivity,
                    getString(R.string.fingerstick_history),
                    palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
                ),
            )
            if (rows.isEmpty()) {
                panel.addView(
                    android.widget.TextView(this@FingerstickActivity).apply {
                        setText(R.string.fingerstick_empty)
                        setTextColor(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY))
                        gravity = Gravity.CENTER
                    },
                )
            }
            rows.forEach { entry ->
                panel.addView(
                    fingerstickButton(getString(R.string.fingerstick_row, entry.value, entry.unit, fingerstickDateTime(entry.measuredAt)), palette).apply {
                        setOnClickListener { showEntryActions(entry, palette) }
                    },
                )
            }
        }
    }

    private fun showEntryActions(entry: FingerstickEntry, palette: CgmAppearancePalette) {
        val actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val edit = fingerstickButton(getString(R.string.fingerstick_edit), palette)
        val delete = fingerstickButton(getString(R.string.fingerstick_delete), palette)
        val graph = fingerstickButton(getString(R.string.fingerstick_show_graph), palette)
        actions.addView(graph)
        actions.addView(edit)
        actions.addView(delete)
        val menu = showCgmSettingsDialog(getString(R.string.fingerstick_history), actions)
        graph.setOnClickListener {
            menu.dismiss()
            showHistoricalGraph(entry, palette)
        }
        edit.setOnClickListener {
            menu.dismiss()
            startActivity(
                android.content.Intent(this, FingerstickActivity::class.java).apply {
                    putExtra("entryId", entry.id)
                    putExtra("value", entry.value)
                    putExtra("unit", entry.unit)
                    putExtra("measuredAt", entry.measuredAt)
                },
            )
        }
        delete.setOnClickListener {
            menu.dismiss()
            showCgmSettingsDialog(getString(R.string.fingerstick_delete_confirm), confirm = getString(R.string.fingerstick_delete)) { dialog ->
                dialog.dismiss()
                lifecycleScope.launch {
                    journalOperation { delete(entry.id) }
                    refreshHistory()
                }
            }
        }
    }

    private fun showHistoricalGraph(entry: FingerstickEntry, palette: CgmAppearancePalette) {
        lifecycleScope.launch {
            val end = minOf(System.currentTimeMillis(), entry.measuredAt + app.sugarlicious.model.RelativeGraphTimeAxis.HOUR_MS)
            val hours = 3
            val start = cgmCollectorGraphWindow(end, hours).startEpochMs
            val rows =
                try {
                    withContext(Dispatchers.IO) {
                        CgmReadingDatabase(applicationContext).use { it.getRange(start, end) }
                    }
                } catch (_: android.database.SQLException) {
                    Toast.makeText(this@FingerstickActivity, R.string.fingerstick_error, Toast.LENGTH_SHORT).show()
                    return@launch
                }
            val graph =
                CgmCollectorGraphView(this@FingerstickActivity).apply {
                    minimumHeight = (resources.displayMetrics.density * 135).toInt()
                    setFingersticks(listOf(entry))
                    bind(rows, palette, hours, end, historical = true)
                }
            showCgmSettingsDialog(
                fingerstickDateTime(entry.measuredAt),
                graph,
                cancel = getString(android.R.string.ok),
            )
        }
    }

    private suspend fun <T> journalOperation(action: FingerstickJournal.() -> T): T? =
        try {
            withContext(Dispatchers.IO) { FingerstickJournal(applicationContext).use(action) }
        } catch (_: android.database.SQLException) {
            Toast.makeText(this, R.string.fingerstick_error, Toast.LENGTH_SHORT).show()
            null
        }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val unit = (window.decorView as android.view.ViewGroup).findViewWithTag<Button>("fingerstick-unit")
        outState.putString("unit", unit?.text?.toString())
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
