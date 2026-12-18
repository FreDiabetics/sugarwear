package app.sugarwear

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import app.sugarlicious.uishared.ScrollSafeSeekBar
import app.sugarlicious.uishared.ScrollSafeSwitch
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WearSettingsUi

internal class CgmQuietModeControls(
    private val context: Context,
    palette: CgmAppearancePalette,
    private val edit: (CgmAlarmSettingsEdit) -> Unit,
    private val requestDuration: ((SugarWearQuietMode) -> Unit)? = null,
) {
    private val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
    private val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
    private val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
    private val secondaryActionSurface = ColorUtils.blendARGB(palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE), primary, 0.12f)
    private var draftMode: SugarWearQuietMode? = null
    private var boundSettings: SugarWearAlarmSettings? = null
    private val vibrate = ModeControl(SugarWearQuietMode.VIBRATE, "vibrate", R.string.cgm_graph_quick_vibrate, R.drawable.ic_alarm_vibrate)
    private val mute = ModeControl(SugarWearQuietMode.MUTE, "mute", R.string.cgm_graph_quick_mute, R.drawable.ic_alarm_silent)
    val view =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(vibrate.view)
            addView(mute.view)
        }

    fun bind(settings: SugarWearAlarmSettings?) {
        boundSettings = settings
        val active = settings?.quietModeAt(System.currentTimeMillis())
        val duration = settings?.quietModeDurationMinutes
        vibrate.bind(settings != null, active, duration)
        mute.bind(settings != null, active, duration)
    }

    private fun dp(value: Int) = WearSettingsUi.dp(context, value)

    private inner class ModeControl(
        private val mode: SugarWearQuietMode,
        tagSuffix: String,
        label: Int,
        drawable: Int,
    ) {
        private val title = context.getString(label)
        private val toggle =
            ScrollSafeSwitch(context).apply {
                tag = "graph-quick-$tagSuffix"
                contentDescription = title
                isEnabled = false
                WearSettingsUi.toggle(this, accent, primary)
                setPadding(0, 0, 0, 0)
            }
        private val value =
            TextView(context).apply {
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(secondary)
                SystemTypography.apply(this, false)
            }
        private val slider =
            ScrollSafeSeekBar(context).apply {
                tag = "graph-quick-duration-$tagSuffix"
                max = SugarWearQuietDuration.entries.size
                keyProgressIncrement = 1
                WearSettingsUi.slider(this, accent, secondary, context.getString(R.string.cgm_quiet_duration, title))
            }
        private var boundMinutes: Int? = null
        private var progressBeforeDrag = 0
        private val actions =
            LinearLayout(context).apply {
                tag = "graph-quick-actions-$tagSuffix"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isVisible = false
                addView(
                    actionButton(android.R.string.cancel, secondaryActionSurface, primary) {
                        resetDuration()
                        if (draftMode == mode) {
                            draftMode = null
                            this@CgmQuietModeControls.bind(boundSettings)
                        }
                    },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(4) },
                )
                addView(
                    actionButton(R.string.cgm_quiet_activate, accent, app.sugarlicious.uishared.graphTextContrast(accent)) {
                        val duration = SugarWearQuietDuration.entries.getOrNull(slider.progress - 1) ?: return@actionButton
                        draftMode = null
                        resetDuration()
                        edit(CgmAlarmSettingsEdit.SetQuietMode(mode, true, duration))
                    },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(4) },
                )
            }
        private val durationRow =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(14), dp(6))
                isVisible = false
                addView(value)
                addView(slider)
                addView(actions)
            }
        val view =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    LinearLayout(context).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        val inset = if (requestDuration == null) dp(14) else 0
                        setPadding(inset, 0, inset, 0)
                        addView(
                            ImageView(context).apply {
                                setImageResource(drawable)
                                imageTintList = ColorStateList.valueOf(secondary)
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                            },
                            LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(4) },
                        )
                        addView(
                            TextView(context).apply {
                                text = title
                                textSize = 15f
                                setTextColor(primary)
                                setPadding(0, 0, dp(4), 0)
                                SystemTypography.apply(this, false)
                                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                                setOnClickListener { if (toggle.isEnabled) toggle.performClick() }
                            },
                            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
                        )
                        addView(toggle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(4) })
                    },
                )
                addView(durationRow)
            }

        init {
            slider.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) {
                        if (!slider.isCancellingGesture) showProgress(progress)
                    }

                    override fun onStartTrackingTouch(view: SeekBar) {
                        progressBeforeDrag = slider.progress
                    }

                    override fun onStopTrackingTouch(view: SeekBar) {
                        if (slider.isCancellingGesture) slider.progress = progressBeforeDrag
                        showProgress(slider.progress)
                    }
                },
            )
        }

        fun bind(enabled: Boolean, active: SugarWearQuietMode?, durationMinutes: Int?) {
            toggle.setOnCheckedChangeListener(null)
            toggle.isChecked = active == mode || draftMode == mode
            toggle.isEnabled = enabled
            toggle.setOnCheckedChangeListener { _, checked ->
                resetDuration()
                if (checked) {
                    if (requestDuration == null) draftMode = mode
                    this@CgmQuietModeControls.bind(boundSettings)
                    requestDuration?.invoke(mode)
                } else {
                    if (draftMode == mode) draftMode = null
                    if (active == mode) edit(CgmAlarmSettingsEdit.SetQuietMode(mode, false))
                    this@CgmQuietModeControls.bind(boundSettings)
                }
            }
            boundMinutes = durationMinutes.takeIf { active == mode }
            durationRow.isVisible = requestDuration == null && toggle.isChecked
            if (!durationRow.isVisible) resetDuration() else showProgress(slider.progress)
        }

        private fun resetDuration() {
            slider.progress = 0
            showProgress(0)
        }

        private fun showProgress(progress: Int) {
            val duration = SugarWearQuietDuration.entries.getOrNull(progress - 1)
            val minutes = if (duration != null) duration.minutes else boundMinutes
            value.text =
                when {
                    minutes == null -> context.getString(if (progress == 0 && (!toggle.isChecked || draftMode == mode)) R.string.cgm_quiet_duration_zero else R.string.cgm_quiet_until_disabled)
                    minutes < 60 -> context.getString(R.string.cgm_quiet_minutes, minutes)
                    else -> context.getString(R.string.cgm_graph_hours_only, minutes / 60)
                }
            slider.stateDescription = value.text
            actions.isVisible = progress > 0
        }

        private fun actionButton(label: Int, fill: Int, foreground: Int, action: () -> Unit): Button =
            Button(context).apply {
                applyCgmTileActionStyle()
                setText(label)
                setTextColor(foreground)
                textSize = 12f
                minimumHeight = dp(44)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                backgroundTintList = ColorStateList.valueOf(fill)
                SystemTypography.apply(this, true)
                setOnClickListener { action() }
            }
    }
}
