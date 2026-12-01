package app.sugarwear

import android.app.Dialog
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.TherapyDisplayFormatter
import app.sugarlicious.uishared.ScrollSafeSeekBar
import app.sugarlicious.uishared.ScrollSafeSwitch
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WearCgmGraphScale
import app.sugarlicious.uishared.WearSettingsUi
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal fun ComponentActivity.showCgmGraphQuickSettings(
    alarms: CgmSettingsAccessViewModel,
    palette: CgmAppearancePalette,
    unit: GlucoseUnit,
    maximumMgDl: Int,
    onMaximumChanged: (Int) -> Unit,
    onDismiss: () -> Unit,
): Dialog {
    val menu = GraphQuickSettingsView(this, alarms, palette, unit, maximumMgDl, onMaximumChanged)
    val dialog = showCgmSettingsDialog(getString(R.string.cgm_graph_quick_settings_title), content = menu)
    val binding =
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                alarms.state.collect(menu::bindAlarms)
            }
        }
    dialog.setOnDismissListener {
        binding.cancel()
        onDismiss()
    }
    alarms.refresh()
    return dialog
}

private class GraphQuickSettingsView(
    context: Context,
    private val alarms: CgmSettingsAccessViewModel,
    palette: CgmAppearancePalette,
    private val unit: GlucoseUnit,
    maximumMgDl: Int,
    private val onMaximumChanged: (Int) -> Unit,
) : LinearLayout(context) {
    private val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
    private val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
    private val surface = palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
    private val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
    private val maximum = LinearLayout(context).apply { orientation = VERTICAL }
    private var selectedMaximum = maximumMgDl
    private var maximumExpanded = false
    private val profile = caption()
    private val alarmsDisabled = caption(context.getString(R.string.cgm_graph_quick_warnings_disabled)).apply { isVisible = false }
    private val high = WarningControl(SugarWearAlarmType.HIGH, R.string.cgm_graph_quick_high_warning)
    private val low = WarningControl(SugarWearAlarmType.LOW, R.string.cgm_graph_quick_low_warning)
    private val vibrate = toggle(R.string.cgm_graph_quick_vibrate, "graph-quick-vibrate")
    private val mute = toggle(R.string.cgm_graph_quick_mute, "graph-quick-mute")
    private val quietModes =
        LinearLayout(context).apply {
            orientation = VERTICAL
            isVisible = false
            addView(vibrate)
            addView(mute)
            addView(caption(context.getString(R.string.cgm_graph_quick_quiet_modes_description)))
        }
    private val retry =
        Button(context).apply {
            text = context.getString(R.string.settings_retry)
            WearSettingsUi.actionButton(this, surface, primary)
            setOnClickListener { alarms.refresh() }
            isVisible = false
        }

    init {
        orientation = VERTICAL
        addView(maximum)
        renderMaximum()
        addView(caption(context.getString(R.string.cgm_graph_quick_warnings)).apply { isAccessibilityHeading = true })
        addView(profile)
        addView(alarmsDisabled)
        addView(high.view)
        addView(low.view)
        addView(retry)
        addView(
            WearSettingsUi
                .navigationRow(
                    context,
                    context.getString(R.string.cgm_graph_quick_quiet_modes),
                    null,
                    primary,
                    secondary,
                ) {
                    quietModes.isVisible = !quietModes.isVisible
                    updateQuietModesDescription()
                }.apply { tag = "graph-quick-quiet-modes" },
        )
        updateQuietModesDescription()
        addView(quietModes)
    }

    private fun updateQuietModesDescription() {
        findViewWithTag<View>("graph-quick-quiet-modes").stateDescription =
            context.getString(if (quietModes.isVisible) R.string.cgm_graph_quick_quiet_modes_close else R.string.cgm_graph_quick_quiet_modes_open)
    }

    fun bindAlarms(state: CgmSettingsIoState<CgmSettingsAccessState>) {
        if (state.loading) return
        val snapshot = state.snapshot
        retry.isVisible = state.error != null
        profile.text = if (retry.isVisible) context.getString(R.string.settings_load_failed) else ""
        val current = snapshot?.takeIf { state.error == null }
        val selection = current?.alarms?.activeProfile(System.currentTimeMillis())?.profile
        val rules = if (current != null && selection != null) current.alarms.forProfile(selection) else null
        if (selection != null) profile.text = context.getString(R.string.cgm_graph_quick_profile, selection.label)
        profile.isVisible = profile.text.isNotEmpty()
        alarmsDisabled.isVisible = current?.localAlarmsEnabled == false
        high.bind(selection, rules)
        low.bind(selection, rules)
        vibrate.bind(rules?.globalVibrateOnly) { alarms.edit(CgmAlarmSettingsEdit.GlobalVibrateOnly(it)) }
        mute.bind(rules?.globalMuteAll) { alarms.edit(CgmAlarmSettingsEdit.GlobalMuteAll(it)) }
    }

    private fun renderMaximum() {
        maximum.removeAllViews()
        maximum.addView(
            WearSettingsUi
                .navigationRow(
                    context,
                    context.getString(R.string.cgm_graph_maximum_title),
                    glucoseLabel(selectedMaximum),
                    primary,
                    secondary,
                ) {
                    maximumExpanded = !maximumExpanded
                    renderMaximum()
                }.apply { tag = "graph-quick-maximum" },
        )
        if (!maximumExpanded) return
        WearCgmGraphScale.maximumOptionsMgDl.forEach { option ->
            maximum.addView(
                WearSettingsUi
                    .choice(context, glucoseLabel(option), option == selectedMaximum, accent, surface) {
                        if (selectedMaximum != option) {
                            selectedMaximum = option
                            onMaximumChanged(option)
                        }
                        maximumExpanded = false
                        renderMaximum()
                    }.apply { setTextColor(primary) },
            )
        }
    }

    private fun caption(value: String = "") =
        TextView(context).apply {
            text = value
            textSize = 12f
            setTextColor(secondary)
            SystemTypography.apply(this, false)
            setPadding(dp(14), dp(3), dp(14), dp(3))
        }

    private fun toggle(title: Int, controlTag: String) =
        ScrollSafeSwitch(context).apply {
            tag = controlTag
            text = context.getString(title)
            isEnabled = false
            WearSettingsUi.toggle(this, accent, primary)
            setPadding(dp(14), 0, dp(14), 0)
        }

    private fun ScrollSafeSwitch.bind(value: Boolean?, change: (Boolean) -> Unit) {
        setOnCheckedChangeListener(null)
        isEnabled = value != null
        isChecked = value == true
        setOnCheckedChangeListener { _, checked -> change(checked) }
    }

    private fun glucoseLabel(value: Int): String =
        context.getString(
            R.string.cgm_graph_maximum_option,
            TherapyDisplayFormatter.glucose(value.toDouble(), unit),
            if (unit == GlucoseUnit.MMOL_L) "mmol/L" else "mg/dL",
        )

    private fun dp(value: Int) = WearSettingsUi.dp(context, value)

    private inner class WarningControl(
        private val type: SugarWearAlarmType,
        title: Int,
    ) {
        private val range = requireNotNull(type.thresholdEditRangeMgDl())
        private val warning = toggle(title, "graph-quick-warning-${type.id}")
        private val readout = caption().apply { gravity = Gravity.END }
        private var boundProfile: SugarWearAlarmProfile? = null
        private var boundProgress: Int? = null
        private var dragProfile: SugarWearAlarmProfile? = null
        private var dragStart = range.first
        private var tracking = false
        private val slider =
            object : ScrollSafeSeekBar(context) {
                var cancelling = false
                    private set

                override fun onTouchEvent(event: MotionEvent): Boolean {
                    cancelling = event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
                    return try {
                        super.onTouchEvent(event)
                    } finally {
                        cancelling = false
                    }
                }
            }.apply {
                tag = "graph-quick-threshold-${type.id}"
                max = range.last
                min = range.first
                isEnabled = false
                WearSettingsUi.slider(this, accent, secondary, context.getString(R.string.cgm_graph_quick_threshold, context.getString(title)))
            }
        val view =
            LinearLayout(context).apply {
                orientation = VERTICAL
                addView(warning)
                addView(readout)
                addView(slider)
            }

        init {
            slider.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {
                        if (!fromUser || slider.cancelling) return
                        showValue(value)
                        if (!tracking) saveValue(boundProfile, value)
                    }

                    override fun onStartTrackingTouch(view: SeekBar) {
                        tracking = true
                        dragStart = view.progress
                        dragProfile = boundProfile
                    }

                    override fun onStopTrackingTouch(view: SeekBar) {
                        tracking = false
                        if (slider.cancelling) {
                            view.progress = boundProgress ?: dragStart
                            showValue(view.progress)
                        } else if (view.progress != dragStart) {
                            saveValue(dragProfile, view.progress)
                        }
                        dragProfile = null
                    }
                },
            )
        }

        fun bind(profile: SugarWearAlarmProfile?, settings: SugarWearAlarmSettings?) {
            boundProfile = profile
            val rule = settings?.ruleFor(type)
            boundProgress = rule?.thresholdMgDl?.roundToInt()?.coerceIn(range)
            warning.bind(rule?.enabled) { checked ->
                profile?.let { alarms.edit(CgmAlarmSettingsEdit.AlarmEnabled(type, checked), it) }
            }
            if (tracking) return
            slider.isEnabled = rule != null
            readout.isVisible = rule != null
            boundProgress?.let {
                slider.progress = it
                showValue(it)
            }
        }

        private fun showValue(value: Int) {
            readout.text = glucoseLabel(value)
            slider.stateDescription = readout.text
        }

        private fun saveValue(profile: SugarWearAlarmProfile?, value: Int) {
            profile?.let { alarms.edit(CgmAlarmSettingsEdit.Threshold(type, value.toDouble()), it) }
        }
    }
}
