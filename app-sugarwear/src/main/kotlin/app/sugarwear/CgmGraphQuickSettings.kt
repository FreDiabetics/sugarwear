package app.sugarwear

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.uishared.ScrollSafeSeekBar
import app.sugarlicious.uishared.ScrollSafeSwitch
import app.sugarlicious.uishared.SugarliciousAccentPalette
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WearSettingsUi
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val HIGH_THRESHOLD_STEP_MG_DL = 10
private const val QUIET_MODE_NOTE_SURFACE = 0xFF38383C.toInt()

internal fun ComponentActivity.showCgmGraphQuickSettings(
    alarms: CgmSettingsAccessViewModel,
    palette: CgmAppearancePalette,
    unit: GlucoseUnit,
    onDismiss: () -> Unit,
): Dialog {
    val menu = GraphQuickSettings(this, alarms, palette, unit)
    val dialog =
        showCgmSettingsDialog(
            getString(R.string.cgm_graph_quick_settings_title),
            content = menu.view,
            cancel = null,
            drawerCloseLabel = getString(R.string.cgm_graph_quick_close),
        )
    val binding =
        lifecycleScope.launch {
            alarms.state.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED).collect(menu::bindAlarms)
        }
    dialog.setOnDismissListener {
        binding.cancel()
        onDismiss()
    }
    alarms.refresh()
    return dialog
}

private class GraphQuickSettings(
    private val context: Context,
    private val alarms: CgmSettingsAccessViewModel,
    palette: CgmAppearancePalette,
    private val unit: GlucoseUnit,
) {
    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
    private val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
    private val surface = palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
    private val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
    private val loadError = caption(context.getString(R.string.settings_load_failed)).apply { isVisible = false }
    private val alarmsDisabled = caption(context.getString(R.string.cgm_graph_quick_warnings_disabled)).apply { isVisible = false }
    private val high = WarningControl(SugarWearAlarmType.HIGH, R.string.cgm_graph_quick_high_warning)
    private val low = WarningControl(SugarWearAlarmType.LOW, R.string.cgm_graph_quick_low_warning)
    private val quietControls = CgmQuietModeControls(context, palette) { alarms.edit(it) }
    private val quietChevron =
        icon(R.drawable.ic_quiet_modes_chevron, SugarliciousAccentPalette.SEED).apply {
            tag = "graph-quick-quiet-chevron"
        }
    private val quietModes =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
            addView(quietControls.view)
            addView(
                caption(context.getString(R.string.cgm_graph_quick_quiet_modes_description)).apply {
                    gravity = Gravity.CENTER
                    textSize = 11f
                    setPadding(dp(9), dp(6), dp(9), dp(6))
                    background = WearSettingsUi.background(context, QUIET_MODE_NOTE_SURFACE)
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    marginStart = dp(10)
                    marginEnd = dp(10)
                    bottomMargin = dp(8)
                },
            )
        }
    private val retry =
        Button(context).apply {
            text = context.getString(R.string.settings_retry)
            WearSettingsUi.actionButton(this, surface, primary)
            setOnClickListener { alarms.refresh() }
            isVisible = false
        }

    init {
        buildMenu()
    }

    private fun buildMenu() =
        with(view) {
            addView(loadError)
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
                        SugarliciousAccentPalette.SEED,
                        secondary,
                    ) {
                        quietModes.isVisible = !quietModes.isVisible
                        updateQuietModesDescription()
                        if (quietModes.isVisible) revealQuietModes()
                    }.apply {
                        tag = "graph-quick-quiet-modes"
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER
                        (getChildAt(0) as TextView).apply {
                            gravity = Gravity.CENTER
                            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                        }
                        addView(quietChevron, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginStart = dp(5) })
                    },
            )
            updateQuietModesDescription()
            addView(quietModes)
        }

    private fun updateQuietModesDescription() {
        quietChevron.rotation = if (quietModes.isVisible) 180f else 0f
        view.findViewWithTag<View>("graph-quick-quiet-modes").stateDescription =
            context.getString(if (quietModes.isVisible) R.string.cgm_graph_quick_quiet_modes_close else R.string.cgm_graph_quick_quiet_modes_open)
    }

    private fun revealQuietModes() {
        quietModes.alpha = 0f
        quietModes.animate().alpha(1f).start()
        quietModes.doOnNextLayout { panel ->
            panel.post {
                if (!panel.isVisible) return@post
                val scroll = generateSequence(panel.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull() ?: return@post
                val bounds = Rect(0, 0, panel.width, panel.height)
                scroll.offsetDescendantRectToMyCoords(panel, bounds)
                val obscuredHeight = bounds.bottom + scroll.paddingBottom - scroll.height - scroll.scrollY
                if (obscuredHeight > 0) scroll.smoothScrollBy(0, obscuredHeight)
            }
        }
    }

    private fun icon(drawable: Int, tint: Int) =
        ImageView(context).apply {
            setImageResource(drawable)
            imageTintList = ColorStateList.valueOf(tint)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    fun bindAlarms(state: CgmSettingsIoState<CgmSettingsAccessState>) {
        if (state.loading) return
        val snapshot = state.snapshot
        retry.isVisible = state.error != null
        loadError.isVisible = retry.isVisible
        val current = snapshot?.takeIf { state.error == null }
        val selection = current?.alarms?.activeProfile(System.currentTimeMillis())?.profile
        val rules = if (current != null && selection != null) current.alarms.forProfile(selection) else null
        alarmsDisabled.isVisible = current?.localAlarmsEnabled == false
        high.bind(selection, rules)
        low.bind(selection, rules)
        quietControls.bind(current?.alarms)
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

    private fun dp(value: Int) = WearSettingsUi.dp(context, value)

    private inner class WarningControl(
        private val type: SugarWearAlarmType,
        title: Int,
    ) {
        private val range = requireNotNull(type.thresholdEditRangeMgDl())
        private val step = if (type == SugarWearAlarmType.HIGH) HIGH_THRESHOLD_STEP_MG_DL else 1
        private val warning = toggle(title, "graph-quick-warning-${type.id}")
        private val readout =
            caption().apply {
                setPadding(0, 0, dp(14), 0)
                gravity = Gravity.END
                // Keep the track in place as the number changes during a drag.
                minWidth = ceil(range.maxOf { paint.measureText(cgmGraphGlucoseLabel(context, it, unit)) }).toInt() + paddingRight
            }
        private var boundProfile: SugarWearAlarmProfile? = null
        private var boundProgress: Int? = null
        private var dragProfile: SugarWearAlarmProfile? = null
        private var dragStart = range.first
        private var tracking = false
        private val slider =
            ScrollSafeSeekBar(context).apply {
                tag = "graph-quick-threshold-${type.id}"
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                max = range.last
                min = range.first
                keyProgressIncrement = step
                isEnabled = false
                WearSettingsUi.slider(
                    this,
                    accent,
                    secondary,
                    context.getString(R.string.cgm_graph_quick_threshold, context.getString(title)),
                    fillAfterThumb = type == SugarWearAlarmType.HIGH,
                )
            }
        val view =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(warning)
                addView(
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        addView(slider, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                        addView(readout, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    },
                )
            }

        init {
            slider.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {
                        if (!fromUser || slider.isCancellingGesture) return
                        val snapped = range.first + ((value - range.first) / step.toFloat()).roundToInt() * step
                        if (view.progress != snapped) view.progress = snapped
                        showValue(snapped)
                        if (!tracking) saveValue(boundProfile, snapped)
                    }

                    override fun onStartTrackingTouch(view: SeekBar) {
                        tracking = true
                        dragStart = view.progress
                        dragProfile = boundProfile
                    }

                    override fun onStopTrackingTouch(view: SeekBar) {
                        tracking = false
                        if (slider.isCancellingGesture) {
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
            readout.text = cgmGraphGlucoseLabel(context, value, unit)
            slider.stateDescription = readout.text
        }

        private fun saveValue(profile: SugarWearAlarmProfile?, value: Int) {
            profile?.let { alarms.edit(CgmAlarmSettingsEdit.Threshold(type, value.toDouble()), it) }
        }
    }
}
