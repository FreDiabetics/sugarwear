package app.sugarwear

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.isVisible
import app.sugarlicious.uishared.ScrollSafeSeekBar
import app.sugarlicious.uishared.ScrollSafeSwitch
import app.sugarlicious.uishared.SystemTypography
import app.sugarlicious.uishared.WearSettingsUi

internal class CgmQuietModeControls(
    private val context: Context,
    palette: CgmAppearancePalette,
    private val edit: (CgmAlarmSettingsEdit) -> Unit,
) {
    private val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
    private val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
    private val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
    private val vibrate = ModeControl(SugarWearQuietMode.VIBRATE, "vibrate", R.string.cgm_graph_quick_vibrate, R.drawable.ic_alarm_vibrate)
    private val mute = ModeControl(SugarWearQuietMode.MUTE, "mute", R.string.cgm_graph_quick_mute, R.drawable.ic_alarm_silent)
    val view =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(vibrate.view)
            addView(mute.view)
        }

    fun bind(settings: SugarWearAlarmSettings?) {
        val active = settings?.quietModeAt(System.currentTimeMillis())
        val duration = settings?.quietDuration() ?: SugarWearQuietDuration.HALF_HOUR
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
                max = SugarWearQuietDuration.entries.lastIndex
                keyProgressIncrement = 1
                WearSettingsUi.slider(this, accent, secondary, context.getString(R.string.cgm_quiet_duration, title))
            }
        private var boundDuration = SugarWearQuietDuration.HALF_HOUR
        private var dragging = false
        private val durationRow =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(14), dp(6))
                isVisible = false
                addView(value)
                addView(slider)
            }
        val view =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    LinearLayout(context).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), 0, dp(14), 0)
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
                        if (!fromUser || slider.isCancellingGesture) return
                        val duration = SugarWearQuietDuration.entries[progress]
                        showDuration(duration)
                        if (!dragging) saveDuration(duration)
                    }

                    override fun onStartTrackingTouch(view: SeekBar) {
                        dragging = true
                    }

                    override fun onStopTrackingTouch(view: SeekBar) {
                        dragging = false
                        if (slider.isCancellingGesture) {
                            slider.progress = boundDuration.ordinal
                            showDuration(boundDuration)
                        } else {
                            saveDuration(SugarWearQuietDuration.entries[slider.progress])
                        }
                    }
                },
            )
        }

        fun bind(enabled: Boolean, active: SugarWearQuietMode?, duration: SugarWearQuietDuration) {
            toggle.setOnCheckedChangeListener(null)
            toggle.isChecked = active == mode
            toggle.isEnabled = enabled
            toggle.setOnCheckedChangeListener { _, checked -> edit(CgmAlarmSettingsEdit.SetQuietMode(mode, checked)) }
            durationRow.isVisible = toggle.isChecked
            boundDuration = duration
            if (!dragging) {
                slider.progress = duration.ordinal
                showDuration(duration)
            }
        }

        private fun showDuration(duration: SugarWearQuietDuration) {
            val minutes = duration.minutes
            value.text =
                when (minutes) {
                    null -> context.getString(R.string.cgm_quiet_until_disabled)
                    30 -> context.getString(R.string.cgm_quiet_minutes, minutes)
                    else -> context.getString(R.string.cgm_graph_hours_only, minutes / 60)
                }
            slider.stateDescription = value.text
        }

        private fun saveDuration(duration: SugarWearQuietDuration) {
            if (duration != boundDuration) edit(CgmAlarmSettingsEdit.QuietModeDuration(mode, duration))
        }
    }
}
