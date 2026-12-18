package app.sugarwear

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.viewModels
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.uishared.ScrollSafeSeekBar
import app.sugarlicious.uishared.WearSettingsUi
import java.util.Locale

@dagger.hilt.android.AndroidEntryPoint
class CgmAlarmSettingsActivity : CgmSettingsHostActivity() {
    private lateinit var root: LinearLayout
    private lateinit var scrollView: ScrollView
    private val directSettings by lazy { CgmDirectToWatchSettingsStore(this) }
    private val access by viewModels<CgmSettingsAccessViewModel>()
    private var selectedAlarm: SugarWearAlarmType?
        get() = access.navigation.value.selectedAlarm
        set(value) = access.selectAlarm(value)
    private var alarmPage: String?
        get() = access.navigation.value.alarmPage
        set(value) = access.selectPage(value)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(access.state, { old, new -> old.snapshot != new.snapshot || old.error != new.error }, render = ::render)
        bindSettingsState(access.navigation, render = ::render)

        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    navigateBack()
                }
            },
        )
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollView =
            CgmEdgeFadeScrollView(this)
                .apply {
                    isFillViewport = true
                    addView(root)
                }.applyCgmEdgeFade()
        showSettingsView(scrollView)
        access.refresh(prepare = true)
        render()
    }

    override fun onResume() {
        super.onResume()
        access.refresh(prepare = true)
        render()
    }

    private fun render() {
        if (!settingsReady(access.state.value, { access.refresh() })) return
        showSettingsView(scrollView)
        val restoreScrollY = scrollView.scrollY
        val palette = checkNotNull(access.state.value.snapshot).palette
        val background = palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND)
        applyCgmSystemChrome(window, background)
        val configured = checkNotNull(access.state.value.snapshot).alarms
        val activeProfile = configured.activeProfile(System.currentTimeMillis()).profile
        val editedProfile = access.navigation.value.editedAlarmProfile ?: activeProfile
        val settings = configured.forProfile(editedProfile)

        root.apply {
            removeAllViews()
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            app.sugarlicious.uishared.WearSettingsUi
                .pagePadding(this)
            setBackgroundColor(background)
            addView(topBar(palette), fullWidth())

            val alarmAccess = checkNotNull(access.state.value.snapshot).alarmAccess
            val sugarstyleModeEnabled = checkNotNull(access.state.value.snapshot).sugarstyleModeEnabled
            val selected = selectedAlarm
            if (selected != null) {
                addView(alarmDetailCard(selected, settings, palette), cardParams(7))
                addView(
                    card(palette).apply {
                        addAlarmToneSwitches(settings, selected, palette)
                        addDeliveryModeSwitches(settings, selected, palette)
                        addView(actionButton("Alarm testen", palette) { access.test(selected, editedProfile()) })
                    },
                    cardParams(7),
                )
            } else if (alarmPage == "Alarmprofil") {
                addView(
                    card(palette).apply {
                        addView(
                            actionButton("Name: ${configured.profileName(editedProfile)}", palette) {
                                editProfileName(editedProfile, configured.profileName(editedProfile), palette)
                            },
                        )
                    },
                    cardParams(7),
                )
                // Section 2: Glucose Warnings
                addView(label("GEWEBEGLUKOSE-ALARME", 9f, palette.settingsHeadingArgb, true).apply { setPadding(0, 8.dp, 0, 4.dp) })
                val glucoseAlarmTypes =
                    listOf(
                        SugarWearAlarmType.URGENT_LOW,
                        SugarWearAlarmType.URGENT_LOW_SOON,
                        SugarWearAlarmType.LOW,
                        SugarWearAlarmType.HIGH,
                        SugarWearAlarmType.RAPID_RISE,
                        SugarWearAlarmType.RAPID_FALL,
                    )
                val glucoseRows =
                    glucoseAlarmTypes.map { type ->
                        val rule = settings.ruleFor(type)
                        val statusText =
                            if (type == SugarWearAlarmType.URGENT_LOW) {
                                "${cgmGlucoseWithUnit(55.0, directSettings.glucoseUnit())} (Aktiv)"
                            } else if (rule.enabled) {
                                "Aktiv"
                            } else {
                                "Aus"
                            }
                        app.sugarlicious.uishared.WearSettingsUi.navigationRow(this@CgmAlarmSettingsActivity, cgmAlarmTitle(type), statusText, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)) {
                            access.editAlarmProfile(editedProfile)
                            selectedAlarm = type
                            scrollView.scrollTo(0, 0)
                            render()
                        }
                    }
                addView(
                    app.sugarlicious.uishared.WearSettingsUi
                        .navigationGroup(this@CgmAlarmSettingsActivity, glucoseRows, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)),
                    cardParams(6),
                )

                // Section 3: System Warnings
                addView(label("SYSTEMALARME", 9f, palette.settingsHeadingArgb, true).apply { setPadding(0, 8.dp, 0, 4.dp) })
                val systemAlarmTypes =
                    listOf(
                        SugarWearAlarmType.SIGNAL_LOSS,
                        SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM,
                        SugarWearAlarmType.TECHNICAL_WARNING,
                        SugarWearAlarmType.SENSOR_END_24H,
                        SugarWearAlarmType.SENSOR_GRACE_START,
                    )
                val systemRows =
                    systemAlarmTypes.filter { sugarstyleModeEnabled || !it.isSensorLifetime }.map { type ->
                        val rule = settings.ruleFor(type)
                        val statusText =
                            if (type == SugarWearAlarmType.TECHNICAL_WARNING || type.isMandatory) {
                                "Aktiv"
                            } else if (rule.enabled) {
                                "Aktiv"
                            } else {
                                "Aus"
                            }
                        app.sugarlicious.uishared.WearSettingsUi.navigationRow(this@CgmAlarmSettingsActivity, cgmAlarmTitle(type), statusText, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)) {
                            access.editAlarmProfile(editedProfile)
                            selectedAlarm = type
                            scrollView.scrollTo(0, 0)
                            render()
                        }
                    }
                addView(
                    app.sugarlicious.uishared.WearSettingsUi
                        .navigationGroup(this@CgmAlarmSettingsActivity, systemRows, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)),
                    cardParams(6),
                )
                if (editedProfile == SugarWearAlarmProfile.NIGHT && configured.secondaryProfileEnabled) {
                    addView(alarmScheduleCard(configured, palette), cardParams(7))
                }
            } else {
                addView(
                    card(palette).apply {
                        addView(localAlarmsRow(checkNotNull(access.state.value.snapshot).localAlarmsEnabled, palette))
                        if (!alarmAccess.notificationPermissionGranted || !alarmAccess.appNotificationsEnabled) {
                            addView(
                                actionButton("Berechtigungen prüfen", palette) {
                                    startActivity(android.content.Intent(this@CgmAlarmSettingsActivity, CgmPermissionsActivity::class.java))
                                },
                            )
                        }
                    },
                    cardParams(7),
                )
                addView(quietModesCard(configured, palette), cardParams(7))
                addView(alarmProfilesCard(configured, activeProfile, palette), cardParams(7))
                addView(card(palette).apply { addDeliveryModeSwitches(configured, null, palette) }, cardParams(7))
                addView(card(palette).apply { addAlarmToneSwitches(configured, null, palette) }, cardParams(7))
                addView(
                    destructiveTextAction("Alarmeinstellungen zurücksetzen", palette) { edit(CgmAlarmSettingsEdit.ResetAll) },
                    cardParams(10),
                )
            }
        }
        restoreScrollPosition(restoreScrollY)
    }

    private fun localAlarmsRow(enabled: Boolean, palette: CgmAppearancePalette): LinearLayout =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            val control =
                toggle("", enabled, palette) { access.localAlarms(it) }.apply {
                    contentDescription = "SugarWear Alarme aktivieren"
                }
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(alarmCardHeading("SugarWear Alarme"))
                    addView(label("Aktivieren", 11f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                    setOnClickListener { control.performClick() }
                },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            addView(control, LinearLayout.LayoutParams(-2, -2))
        }

    private fun destructiveTextAction(title: String, palette: CgmAppearancePalette, action: () -> Unit): Button =
        actionButton(title, palette, action).apply {
            background = RippleDrawable(ColorStateList.valueOf(0x22777777), null, ColorDrawable(Color.WHITE))
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(palette.settingsArgb(CgmAppearanceRole.GLUCOSE_LOW))
        }

    private fun quietModesCard(
        settings: SugarWearAlarmSettings,
        palette: CgmAppearancePalette,
    ): LinearLayout =
        card(palette).apply {
            addView(alarmCardHeading("Ruhemodi"))
            val controls = CgmQuietModeControls(context, palette, ::edit) { mode -> showQuietDurationDrawer(mode, palette) }
            controls.bind(settings)
            addView(controls.view)
        }

    private fun showQuietDurationDrawer(mode: SugarWearQuietMode, palette: CgmAppearancePalette) {
        val dialog = CgmSlidingDrawerDialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
        val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
        val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
        val surface = palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
        val value = label("0 min", 13f, primary, true).apply { gravity = Gravity.END }
        val slider =
            ScrollSafeSeekBar(this).apply {
                max = 65
                WearSettingsUi.slider(this, accent, secondary, "Zeitdauer einstellen")
            }
        val activate =
            actionButton("Aktivieren", palette) {
                val position = slider.progress
                if (position == 0 || dialog.isClosing) return@actionButton
                val minutes =
                    when (position) {
                        65 -> null
                        in 1..59 -> position
                        else -> (position - 59) * 60
                    }
                dialog.dismiss()
                edit(CgmAlarmSettingsEdit.SetQuietMode(mode, true, minutes = minutes))
            }.apply {
                isEnabled = false
                alpha = .45f
            }

        fun refresh(progress: Int) {
            value.text =
                when (progress) {
                    65 -> "Unbegrenzt"
                    in 0..59 -> "$progress min"
                    else -> "${progress - 59} h"
                }
            slider.stateDescription = value.text
            activate.isEnabled = progress > 0
            activate.alpha = if (activate.isEnabled) 1f else .45f
        }
        slider.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) = refresh(progress)

                override fun onStartTrackingTouch(view: SeekBar) = Unit

                override fun onStopTrackingTouch(view: SeekBar) = Unit
            },
        )
        val panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = WearSettingsUi.background(context, surface)
                setPadding(16.dp, 8.dp, 16.dp, 22.dp)
                addView(
                    LinearLayout(context).apply {
                        addView(actionButton("Abbrechen", palette, dialog::dismiss), LinearLayout.LayoutParams(0, -2, 1f))
                        addView(activate, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 6.dp })
                    },
                )
                addView(
                    separator(palette),
                    fullWidth().apply {
                        height = 1.dp
                        topMargin = 6.dp
                        bottomMargin = 10.dp
                    },
                )
                addView(label("Zeitdauer einstellen", 14f, primary, true))
                addView(
                    LinearLayout(context).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(slider, LinearLayout.LayoutParams(0, -2, 1f))
                        addView(value, LinearLayout.LayoutParams(-2, -2).apply { marginStart = 5.dp })
                    },
                )
            }
        dialog.setDrawerContent(panel)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        panel.translationY = resources.displayMetrics.heightPixels.toFloat()
        panel
            .animate()
            .translationY(0f)
            .setDuration(220)
            .start()
    }

    private fun separator(palette: CgmAppearancePalette) =
        View(this).apply { setBackgroundColor(palette.settingsArgb(CgmAppearanceRole.MENU_BORDER)) }

    private fun editProfileName(profile: SugarWearAlarmProfile, name: String, palette: CgmAppearancePalette) {
        val input =
            EditText(this).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                setSingleLine()
                filters = arrayOf(android.text.InputFilter.LengthFilter(40))
                setTextColor(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
                setText(name)
                selectAll()
            }
        showCgmSettingsDialog("Profilname", content = input, confirm = "Speichern") { dialog ->
            dialog.dismiss()
            edit(CgmAlarmSettingsEdit.ProfileName(profile, input.text.toString()))
        }
    }

    private fun alarmDetailCard(
        type: SugarWearAlarmType,
        settings: SugarWearAlarmSettings,
        palette: CgmAppearancePalette,
    ): LinearLayout =
        card(palette).apply {
            val rule = settings.ruleFor(type)
            if (type.isMandatory) {
                addView(label("Immer aktiv", 14f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true))
            } else {
                addView(toggle("Alarm aktiv", rule.enabled, palette) { edit(CgmAlarmSettingsEdit.AlarmEnabled(type, it)) })
            }

            // Specific type rules & controls
            when (type) {
                SugarWearAlarmType.SENSOR_END_24H, SugarWearAlarmType.SENSOR_GRACE_START ->
                    addView(label(requireNotNull(type.lifetimeDescription), 11f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                SugarWearAlarmType.URGENT_LOW -> {
                    addView(label("Feste Alarmschwelle: ${cgmGlucoseWithUnit(55.0, directSettings.glucoseUnit())}", 11f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                    addView(label("Schlummerzeit: 30 Min. (nicht änderbar)", 10f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                }
                SugarWearAlarmType.URGENT_LOW_SOON -> {
                    addView(label("Alarm, wenn ${cgmGlucoseWithUnit(55.0, directSettings.glucoseUnit())} in weniger als 20 Min. erreicht wird.", 11f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                    addView(label("Schlummerzeit: 30 Min.", 10f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                }
                SugarWearAlarmType.LOW -> {
                    addView(
                        actionButton("< ${cgmGlucoseWithUnit(rule.thresholdMgDl, directSettings.glucoseUnit())}", palette) {
                            showGlucoseEditor("Tiefalarm", rule.thresholdMgDl) { value ->
                                edit(CgmAlarmSettingsEdit.Threshold(type, value))
                            }
                        },
                    )
                    addView(toggle("Schlummern aktiv", rule.snoozeEnabled, palette) { edit(CgmAlarmSettingsEdit.SnoozeEnabled(type, it)) })
                    if (rule.snoozeEnabled) {
                        addView(
                            stepper("Schlummerzeit", "${rule.snoozeMinutes} min", palette, {
                                edit(CgmAlarmSettingsEdit.SnoozeMinutes(type, rule.snoozeMinutes - 5))
                            }, {
                                edit(CgmAlarmSettingsEdit.SnoozeMinutes(type, rule.snoozeMinutes + 5))
                            }),
                        )
                    }
                }
                SugarWearAlarmType.HIGH -> {
                    addView(
                        actionButton("> ${cgmGlucoseWithUnit(rule.thresholdMgDl, directSettings.glucoseUnit())}", palette) {
                            showGlucoseEditor("Hochalarm", rule.thresholdMgDl) { value ->
                                edit(CgmAlarmSettingsEdit.Threshold(type, value))
                            }
                        },
                    )
                    val delayText =
                        when {
                            rule.highDelayMinutes == 0 -> "Aus (0 min)"
                            rule.highDelayMinutes < 60 -> "${rule.highDelayMinutes} min"
                            rule.highDelayMinutes % 60 == 0 -> "${rule.highDelayMinutes / 60} Std."
                            else -> "${rule.highDelayMinutes / 60} Std. ${rule.highDelayMinutes % 60} min"
                        }
                    addView(
                        stepper("Ersten Alarm verzögern", delayText, palette, {
                            val delta = if (rule.highDelayMinutes > 60) 15 else 5
                            edit(CgmAlarmSettingsEdit.HighDelay(type, rule.highDelayMinutes - delta))
                        }, {
                            val delta = if (rule.highDelayMinutes >= 60) 15 else 5
                            edit(CgmAlarmSettingsEdit.HighDelay(type, rule.highDelayMinutes + delta))
                        }),
                    )
                    addView(
                        actionButton("Minuten eingeben", palette) {
                            showNumberEditor("Verzögerung in Min. (5-240)", rule.highDelayMinutes.toString(), InputType.TYPE_CLASS_NUMBER) { value ->
                                value.toIntOrNull()?.let { edit(CgmAlarmSettingsEdit.HighDelay(type, it)) }
                            }
                        },
                    )
                    addView(toggle("Schlummern aktiv", rule.snoozeEnabled, palette) { edit(CgmAlarmSettingsEdit.SnoozeEnabled(type, it)) })
                    if (rule.snoozeEnabled) {
                        addView(
                            stepper("Schlummerzeit", "${rule.snoozeMinutes} min", palette, {
                                edit(CgmAlarmSettingsEdit.SnoozeMinutes(type, rule.snoozeMinutes - 5))
                            }, {
                                edit(CgmAlarmSettingsEdit.SnoozeMinutes(type, rule.snoozeMinutes + 5))
                            }),
                        )
                    }
                }
                SugarWearAlarmType.RAPID_RISE -> {
                    val stepText = rateStepText(rule.rateStep, "↑", "↑↑")
                    addView(
                        actionButton(stepText, palette) {
                            val nextStep = if (rule.rateStep == 1) 2 else 1
                            edit(CgmAlarmSettingsEdit.RateStep(type, nextStep))
                        },
                    )
                    addView(
                        actionButton("> ${cgmGlucoseWithUnit(rule.additionalGlucoseThresholdMgDl, directSettings.glucoseUnit())}", palette) {
                            showGlucoseEditor("Zusatzgrenze (steigend)", rule.additionalGlucoseThresholdMgDl) { value ->
                                edit(CgmAlarmSettingsEdit.AdditionalGlucoseThreshold(type, value))
                            }
                        },
                    )
                }
                SugarWearAlarmType.RAPID_FALL -> {
                    val stepText = rateStepText(rule.rateStep, "↓", "↓↓")
                    addView(
                        actionButton(stepText, palette) {
                            val nextStep = if (rule.rateStep == 1) 2 else 1
                            edit(CgmAlarmSettingsEdit.RateStep(type, nextStep))
                        },
                    )
                    addView(
                        actionButton("< ${cgmGlucoseWithUnit(rule.additionalGlucoseThresholdMgDl, directSettings.glucoseUnit())}", palette) {
                            showGlucoseEditor("Zusatzgrenze (fallend)", rule.additionalGlucoseThresholdMgDl) { value ->
                                edit(CgmAlarmSettingsEdit.AdditionalGlucoseThreshold(type, value))
                            }
                        },
                    )
                }
                SugarWearAlarmType.SIGNAL_LOSS -> {
                    addView(
                        stepper("Alarm nach", "${rule.durationMinutes} min", palette, {
                            edit(CgmAlarmSettingsEdit.DurationMinutes(type, rule.durationMinutes - 5))
                        }, {
                            edit(CgmAlarmSettingsEdit.DurationMinutes(type, rule.durationMinutes + 5))
                        }),
                    )
                }
                SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> {
                    addView(
                        stepper("Alarm nach", "${rule.durationMinutes} min", palette, {
                            edit(CgmAlarmSettingsEdit.DurationMinutes(type, rule.durationMinutes - 5))
                        }, {
                            edit(CgmAlarmSettingsEdit.DurationMinutes(type, rule.durationMinutes + 5))
                        }),
                    )
                }
                SugarWearAlarmType.TECHNICAL_WARNING -> {
                    addView(label("Alarm bei unbehebbaren Sensorfehlern oder wenn ein Eingriff erforderlich ist.", 10f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)))
                }
            }
        }

    private fun LinearLayout.addDeliveryModeSwitches(settings: SugarWearAlarmSettings, type: SugarWearAlarmType?, palette: CgmAppearancePalette) {
        val global = settings.globalDeliveryMode
        val selected = if (type == null) global else settings.deliveryModeFor(type)
        val modes = listOf(SugarWearAlertDeliveryMode.SOUND, SugarWearAlertDeliveryMode.VIBRATE)
        val choices = modes + SugarWearAlertDeliveryMode.MATCH_DEVICE
        addView(alarmCardHeading(if (type == null) "Tonausgabe Alle" else "Ausgabe"))
        val controls =
            choices.associateWith { mode ->
                val title = if (type == null && mode == SugarWearAlertDeliveryMode.MATCH_DEVICE) "Telefoneinstellungen abgleichen" else mode.labelGerman
                toggle(title, mode == selected, palette)
            }
        controls.forEach { (mode, control) ->
            if (type == null && mode == SugarWearAlertDeliveryMode.MATCH_DEVICE) addView(separator(palette), fullWidth().apply { height = 1.dp })
            addView(control)
            control.isEnabled = type == null || global == null
            control.setOnClickListener {
                if (type != null && !control.isChecked) {
                    control.isChecked = true
                    return@setOnClickListener
                }
                val next = mode.takeIf { control.isChecked }
                controls.forEach { (choice, switch) -> switch.isChecked = choice == next }
                val change =
                    if (type == null) CgmAlarmSettingsEdit.GlobalDeliveryMode(next) else CgmAlarmSettingsEdit.DeliveryMode(type, mode)
                access.edit(change, editedProfile())
            }
        }
    }

    private fun LinearLayout.addAlarmToneSwitches(settings: SugarWearAlarmSettings, type: SugarWearAlarmType?, palette: CgmAppearancePalette) {
        val global = settings.globalSoundLevel
        val selected = if (type == null) global else settings.soundLevelFor(type)
        addView(alarmCardHeading(if (type == null) "Alarmton Alle" else getString(R.string.cgm_alarm_tone)))
        val switches = SugarWearAlarmSoundLevel.entries.associateWith { level -> toggle(soundLevelLabel(level), level == selected, palette) }
        switches.forEach { (level, control) ->
            addView(control)
            control.isEnabled = type == null || global == null
            control.setOnClickListener {
                if (type != null && !control.isChecked) {
                    control.isChecked = true
                    return@setOnClickListener
                }
                val next = level.takeIf { control.isChecked }
                switches.forEach { (choice, toneSwitch) -> toneSwitch.isChecked = choice == next }
                val edit =
                    if (type == null) CgmAlarmSettingsEdit.GlobalSoundLevel(next) else CgmAlarmSettingsEdit.SoundLevel(type, level)
                access.edit(edit, editedProfile())
            }
        }
    }

    private fun soundLevelLabel(level: SugarWearAlarmSoundLevel): String =
        getString(
            when (level) {
                SugarWearAlarmSoundLevel.SOFT -> R.string.cgm_alarm_tone_softer
                SugarWearAlarmSoundLevel.NORMAL -> R.string.cgm_alarm_tone_normal
                SugarWearAlarmSoundLevel.LOUD -> R.string.cgm_alarm_tone_louder
            },
        )

    private fun edit(edit: CgmAlarmSettingsEdit) {
        access.edit(edit, editedProfile())
        render()
    }

    private fun editedProfile(): SugarWearAlarmProfile =
        access.navigation.value.editedAlarmProfile
            ?: checkNotNull(access.state.value.snapshot).alarms.activeProfile(System.currentTimeMillis()).profile

    private fun alarmProfilesCard(
        settings: SugarWearAlarmSettings,
        active: SugarWearAlarmProfile,
        palette: CgmAppearancePalette,
    ): LinearLayout =
        card(palette).apply {
            val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
            val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
            addView(alarmCardHeading("Alarmprofile"))
            SugarWearAlarmProfile.entries.filter { it == SugarWearAlarmProfile.DAY || settings.secondaryProfileEnabled }.forEach { profile ->
                val name = settings.profileName(profile)
                addView(
                    LinearLayout(context).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(
                            RadioButton(context).apply {
                                buttonTintList = ColorStateList.valueOf(if (active == profile) accent else primary)
                                isChecked = active == profile
                                contentDescription = "$name auswählen"
                                setOnClickListener {
                                    if (profile != active) edit(CgmAlarmSettingsEdit.ManualProfile(profile))
                                }
                            },
                        )
                        addView(label(name, 14f, primary), LinearLayout.LayoutParams(0, -2, 1f))
                        addView(
                            actionButton("›", palette) {
                                access.editAlarmProfile(profile)
                                alarmPage = "Alarmprofil"
                                scrollView.scrollTo(0, 0)
                                render()
                            }.apply {
                                contentDescription = "$name bearbeiten"
                                textSize = 22f
                                background = RippleDrawable(ColorStateList.valueOf(0x22777777), null, ColorDrawable(Color.WHITE))
                            },
                            LinearLayout.LayoutParams(46.dp, -2),
                        )
                    },
                )
            }
            if (!settings.secondaryProfileEnabled) {
                addView(actionButton("Zweites Alarmprofil hinzufügen", palette) { edit(CgmAlarmSettingsEdit.AddSecondaryProfile) })
            }
        }

    private fun alarmScheduleCard(settings: SugarWearAlarmSettings, palette: CgmAppearancePalette): LinearLayout =
        card(palette).apply {
            val schedule = settings.schedule
            addView(
                toggle("Planung", settings.scheduleEnabled, palette) { edit(CgmAlarmSettingsEdit.ScheduleEnabled(it)) }.apply {
                    setTextColor(WearSettingsUi.accent(context))
                },
                fullWidth().apply { bottomMargin = ALARM_CARD_HEADING_GAP_DP.dp },
            )
            if (settings.scheduleEnabled) {
                val days = weekdayLabels.filterIndexed { index, _ -> index + 1 in schedule.weekdays }.joinToString(" ")
                addView(scheduleRow("Tage", days.ifEmpty { "Keine Tage" }, palette) { editScheduleDays(schedule, palette) })
                addView(
                    scheduleRow("Startzeit", timeLabel(schedule.nightStartsMinute), palette) {
                        editProfileTime(schedule, start = true, palette)
                    },
                )
                addView(
                    scheduleRow("Endzeit", timeLabel(schedule.dayStartsMinute), palette) {
                        editProfileTime(schedule, start = false, palette)
                    },
                )
            }
            addView(destructiveTextAction("Zweites Alarmprofil löschen", palette, ::confirmDeleteSecondaryProfile))
        }

    private fun scheduleRow(title: String, summary: String, palette: CgmAppearancePalette, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 48.dp
            val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
            val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
            val labels =
                WearSettingsUi.navigationRow(context, title, summary, primary, secondary, action).apply {
                    setPadding(0, 5.dp, 0, 5.dp)
                    background = null
                    isClickable = false
                    isFocusable = false
                }
            addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            addView(label("›", 23f, secondary).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            isFocusable = true
            setOnClickListener { action() }
        }

    private val weekdayLabels = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

    private fun editScheduleDays(schedule: SugarWearAlarmSchedule, palette: CgmAppearancePalette) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val selected = schedule.weekdays.toMutableSet()
        val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
        val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
        val size = ((resources.configuration.screenWidthDp - 48) / 4).coerceIn(24, 36).dp
        val content =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, 12.dp, 0, 12.dp)
                addView(label("Alarmplan", 17f, primary, true).apply { gravity = Gravity.CENTER })
                weekdayLabels.chunked(4).forEachIndexed { row, days ->
                    addView(
                        LinearLayout(context).apply {
                            gravity = Gravity.CENTER
                            days.forEachIndexed { column, day ->
                                val weekday = row * 4 + column + 1
                                val button = label(day.take(1), 15f, primary, true).apply { gravity = Gravity.CENTER }

                                fun refresh() {
                                    val checked = weekday in selected
                                    button.isSelected = checked
                                    button.contentDescription =
                                        java.time.DayOfWeek
                                            .of(weekday)
                                            .getDisplayName(java.time.format.TextStyle.FULL, Locale.GERMAN)
                                    button.background = rounded(if (checked) accent else 0xFF777777.toInt(), Color.TRANSPARENT, 50f)
                                    button.setTextColor(if (checked) Color.WHITE else 0xFF282828.toInt())
                                }
                                refresh()
                                button.setOnClickListener {
                                    if (!selected.add(weekday)) selected.remove(weekday)
                                    refresh()
                                }
                                addView(button, LinearLayout.LayoutParams(size, size).apply { setMargins(3.dp, 4.dp, 3.dp, 4.dp) })
                            }
                        },
                    )
                }
                addView(
                    actionButton("Speichern", palette) {
                        dialog.dismiss()
                        edit(CgmAlarmSettingsEdit.Schedule(schedule.copy(weekdays = selected.toSet())))
                    },
                    LinearLayout.LayoutParams(125.dp, -2).apply { topMargin = 6.dp },
                )
            }
        dialog.setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                setBackgroundColor(palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND))
                addView(content)
            },
        )
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun editProfileTime(schedule: SugarWearAlarmSchedule, start: Boolean, palette: CgmAppearancePalette) {
        val minute = if (start) schedule.nightStartsMinute else schedule.dayStartsMinute
        val other = if (start) schedule.dayStartsMinute else schedule.nightStartsMinute
        val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)

        fun field(value: Int, description: String) =
            EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(android.text.InputFilter.LengthFilter(2))
                setSingleLine()
                gravity = Gravity.CENTER
                setTextColor(primary)
                setText(String.format(Locale.ROOT, "%02d", value))
                contentDescription = description
                setSelectAllOnFocus(true)
            }
        val hourField = field(minute / 60, "Stunden")
        val minuteField = field(minute % 60, "Minuten")
        val inputs =
            LinearLayout(this).apply {
                gravity = Gravity.CENTER
                addView(hourField, LinearLayout.LayoutParams(54.dp, -2))
                addView(label(":", 20f, primary, true))
                addView(minuteField, LinearLayout.LayoutParams(54.dp, -2))
            }
        showCgmSettingsDialog(if (start) "Startzeit" else "Endzeit", content = inputs, confirm = "Speichern") { dialog ->
            val hour = hourField.text.toString().toIntOrNull()
            val minutes = minuteField.text.toString().toIntOrNull()
            if (hour == null || hour !in 0..23 || minutes == null || minutes !in 0..59) {
                android.widget.Toast
                    .makeText(this, "Gültige Uhrzeit eingeben", android.widget.Toast.LENGTH_SHORT)
                    .show()
                return@showCgmSettingsDialog
            }
            val value = hour * 60 + minutes
            if (value == other) {
                android.widget.Toast
                    .makeText(this, "Startzeit und Endzeit müssen verschieden sein", android.widget.Toast.LENGTH_SHORT)
                    .show()
                return@showCgmSettingsDialog
            }
            dialog.dismiss()
            val updated = if (start) schedule.copy(nightStartsMinute = value) else schedule.copy(dayStartsMinute = value)
            edit(CgmAlarmSettingsEdit.Schedule(updated))
        }
    }

    private fun confirmDeleteSecondaryProfile() {
        showCgmSettingsDialog(
            title = "Zweites Alarmprofil löschen?",
            message = "Name, Alarmeinstellungen und Planung des zweiten Profils werden zurückgesetzt. Das primäre Profil wird aktiv.",
            confirm = "Löschen",
            centeredConfirmation = true,
        ) { dialog ->
            dialog.dismiss()
            edit(CgmAlarmSettingsEdit.DeleteSecondaryProfile)
            navigateBack()
        }
    }

    private fun timeLabel(minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)

    private fun topBar(palette: CgmAppearancePalette) = cgmSettingsHeader(selectedAlarm?.let(::cgmAlarmTitle) ?: if (alarmPage == null) "Alarme" else checkNotNull(access.state.value.snapshot).alarms.profileName(editedProfile()), palette)

    private fun navigateBack() {
        if (selectedAlarm == null && alarmPage == null) {
            finish()
        } else {
            if (selectedAlarm == null) alarmPage = null
            selectedAlarm = null
            scrollView.scrollTo(0, 0)
            render()
        }
    }

    private fun rateStepText(step: Int, singleArrow: String, doubleArrow: String): String {
        val unit = directSettings.glucoseUnit()
        val second = cgmGlucoseRateNumber(3.0, unit)
        return if (step == 1) {
            "Stufe 1: ${cgmGlucoseRateNumber(2.0, unit)} bis <$second ${unit.label}/min ($singleArrow)"
        } else {
            "Stufe 2: ≥$second ${unit.label}/min ($doubleArrow)"
        }
    }

    private fun showGlucoseEditor(title: String, valueMgDl: Double, onValue: (Double) -> Unit) {
        val unit = directSettings.glucoseUnit()
        val current = cgmGlucoseNumber(valueMgDl, unit)
        val inputType = InputType.TYPE_CLASS_NUMBER or if (unit == GlucoseUnit.MMOL_L) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0
        showNumberEditor("$title · ${unit.label}", current, inputType) { text ->
            val converted = cgmGlucoseInputMgDl(text, unit)
            if (converted != null && converted != cgmGlucoseInputMgDl(current, unit)) onValue(converted)
        }
    }

    private fun showNumberEditor(
        title: String,
        current: String,
        inputType: Int,
        onValue: (String) -> Unit,
    ) {
        val restoreScrollY = scrollView.scrollY
        SugarWearNumberEditor.showText(
            activity = this,
            title = title,
            current = current,
            inputType = inputType,
            validate = { null },
            onValue = { text -> onValue(text) },
            onDismiss = { restoreScrollPosition(restoreScrollY) },
        )
    }

    private fun restoreScrollPosition(scrollY: Int) {
        val scheduledScrollY = scrollView.scrollY
        scrollView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    scrollView.viewTreeObserver.removeOnPreDrawListener(this)
                    val maxScroll = (root.measuredHeight - scrollView.height).coerceAtLeast(0)
                    if (scrollView.scrollY == scheduledScrollY) scrollView.scrollTo(0, scrollY.coerceAtMost(maxScroll))
                    return true
                }
            },
        )
    }

    @Suppress("DEPRECATION")
    private fun toggle(
        title: String,
        checked: Boolean,
        palette: CgmAppearancePalette,
        changed: ((Boolean) -> Unit)? = null,
    ) = app.sugarlicious.uishared.ScrollSafeSwitch(this).apply {
        app.sugarlicious.uishared.WearSettingsUi
            .toggle(this, palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
        text = title
        isChecked = checked
        setTextColor(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
        textSize = 15f
        app.sugarlicious.uishared.SystemTypography
            .apply(this, true)
        if (changed != null) setOnCheckedChangeListener { _, value -> changed(value) }
    }

    private fun stepper(
        title: String,
        value: String,
        palette: CgmAppearancePalette,
        minus: () -> Unit,
        plus: () -> Unit,
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            label("$title · $value", 12f, palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(actionButton("−", palette, minus), LinearLayout.LayoutParams(42.dp, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(actionButton("+", palette, plus), LinearLayout.LayoutParams(42.dp, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = 4.dp })
    }

    private fun actionButton(
        title: String,
        palette: CgmAppearancePalette,
        action: () -> Unit,
    ) = Button(this).apply {
        text = title
        textSize = 14f
        minimumHeight = 40.dp
        app.sugarlicious.uishared.SystemTypography
            .apply(this, true)
        isAllCaps = false
        setTextColor(palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
        app.sugarlicious.uishared.WearSettingsUi
            .actionButton(this, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE), palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
        setOnClickListener { action() }
    }

    private fun card(palette: CgmAppearancePalette) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(13.dp, 10.dp, 13.dp, 10.dp)
            background = rounded(palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE), palette.settingsArgb(CgmAppearanceRole.MENU_BORDER), 19f)
        }

    private fun alarmCardHeading(title: String): TextView =
        label(title, 14f, WearSettingsUi.accent(this), true).apply {
            layoutParams = fullWidth().apply { bottomMargin = ALARM_CARD_HEADING_GAP_DP.dp }
        }

    private fun label(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
    ) = TextView(this).apply {
        includeFontPadding = false
        text = value
        textSize =
            app.sugarlicious.uishared.WearSettingsUi
                .textSize(size)
        setTextColor(color)
        app.sugarlicious.uishared.SystemTypography
            .apply(this, bold)
    }

    private fun rounded(
        fill: Int,
        stroke: Int,
        radiusDp: Float,
    ) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        setStroke(0, stroke)
        cornerRadius = maxOf(radiusDp, 26f) * resources.displayMetrics.density
    }

    private fun fullWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun cardParams(top: Int) = fullWidth().apply { topMargin = top.dp }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}

private const val ALARM_CARD_HEADING_GAP_DP = 6
