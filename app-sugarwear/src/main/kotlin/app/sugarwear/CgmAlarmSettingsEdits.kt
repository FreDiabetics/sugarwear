package app.sugarwear

/** Semantic edits applied to canonical settings inside the ordered worker. */
internal sealed interface CgmAlarmSettingsEdit {
    data class SetQuietMode(
        val mode: SugarWearQuietMode,
        val enabled: Boolean,
        val duration: SugarWearQuietDuration = SugarWearQuietDuration.HALF_HOUR,
        val minutes: Int? = duration.minutes,
    ) : CgmAlarmSettingsEdit

    data class QuietModeDuration(
        val mode: SugarWearQuietMode,
        val duration: SugarWearQuietDuration,
    ) : CgmAlarmSettingsEdit

    data class GlobalSoundLevel(
        val level: SugarWearAlarmSoundLevel?,
    ) : CgmAlarmSettingsEdit

    data class GlobalDeliveryMode(
        val mode: SugarWearAlertDeliveryMode?,
    ) : CgmAlarmSettingsEdit

    data class AlarmEnabled(
        val type: SugarWearAlarmType,
        val enabled: Boolean,
    ) : CgmAlarmSettingsEdit

    data class Threshold(
        val type: SugarWearAlarmType,
        val value: Double,
    ) : CgmAlarmSettingsEdit

    data class RateStep(
        val type: SugarWearAlarmType,
        val step: Int,
    ) : CgmAlarmSettingsEdit

    data class AdditionalGlucoseThreshold(
        val type: SugarWearAlarmType,
        val value: Double,
    ) : CgmAlarmSettingsEdit

    data class HighDelay(
        val type: SugarWearAlarmType,
        val minutes: Int,
    ) : CgmAlarmSettingsEdit

    data class SnoozeEnabled(
        val type: SugarWearAlarmType,
        val enabled: Boolean,
    ) : CgmAlarmSettingsEdit

    data class SnoozeMinutes(
        val type: SugarWearAlarmType,
        val minutes: Int,
    ) : CgmAlarmSettingsEdit

    data class DurationMinutes(
        val type: SugarWearAlarmType,
        val minutes: Int,
    ) : CgmAlarmSettingsEdit

    data class DeliveryMode(
        val type: SugarWearAlarmType,
        val mode: SugarWearAlertDeliveryMode,
    ) : CgmAlarmSettingsEdit

    data class SoundLevel(
        val type: SugarWearAlarmType,
        val level: SugarWearAlarmSoundLevel,
    ) : CgmAlarmSettingsEdit

    data class ManualProfile(
        val profile: SugarWearAlarmProfile,
    ) : CgmAlarmSettingsEdit

    data class ProfileName(
        val profile: SugarWearAlarmProfile,
        val name: String,
    ) : CgmAlarmSettingsEdit

    data class Schedule(
        val schedule: SugarWearAlarmSchedule,
    ) : CgmAlarmSettingsEdit

    data class ScheduleEnabled(
        val enabled: Boolean,
    ) : CgmAlarmSettingsEdit

    object DeleteSecondaryProfile : CgmAlarmSettingsEdit

    object AddSecondaryProfile : CgmAlarmSettingsEdit

    object ResetAll : CgmAlarmSettingsEdit
}

internal fun SugarWearAlarmType.thresholdEditRangeMgDl(): IntRange? =
    when (this) {
        SugarWearAlarmType.LOW -> 60..100
        SugarWearAlarmType.HIGH -> 100..400
        else -> null
    }

internal fun applyCgmAlarmSettingsEdit(
    current: SugarWearAlarmSettings,
    edit: CgmAlarmSettingsEdit,
    profile: SugarWearAlarmProfile = SugarWearAlarmProfile.DAY,
    now: Long = System.currentTimeMillis(),
): SugarWearAlarmSettings =
    when (edit) {
        CgmAlarmSettingsEdit.DeleteSecondaryProfile ->
            current.copy(
                secondaryProfileEnabled = false,
                nightRules = null,
                profileNames = current.profileNames - SugarWearAlarmProfile.NIGHT,
                manualProfile = SugarWearAlarmProfile.DAY,
                schedule = SugarWearAlarmSchedule(),
                scheduleEnabled = false,
            )
        CgmAlarmSettingsEdit.AddSecondaryProfile ->
            current.copy(secondaryProfileEnabled = true, nightRules = current.nightRules ?: emptyMap())
        is CgmAlarmSettingsEdit.ScheduleEnabled ->
            current.copy(
                scheduleEnabled = edit.enabled && current.secondaryProfileEnabled,
                nightRules = current.nightRules ?: current.rules.takeIf { edit.enabled && current.secondaryProfileEnabled },
            )
        is CgmAlarmSettingsEdit.ProfileName ->
            current.copy(profileNames = current.profileNames + (edit.profile to edit.name.trim().take(40)))
        is CgmAlarmSettingsEdit.ManualProfile ->
            current.copy(
                manualProfile = edit.profile,
                scheduleEnabled = false,
                nightRules = current.nightRules ?: current.rules.takeIf { edit.profile == SugarWearAlarmProfile.NIGHT },
            )
        is CgmAlarmSettingsEdit.Schedule ->
            current.copy(
                schedule = edit.schedule,
                scheduleEnabled = true,
                nightRules = current.nightRules ?: current.rules,
            )
        is CgmAlarmSettingsEdit.SetQuietMode ->
            when {
                edit.enabled -> current.withQuietMode(edit.mode, edit.minutes, now)
                current.quietModeAt(now) == edit.mode -> current.withQuietMode(null, SugarWearQuietDuration.UNTIL_DISABLED, now)
                else -> current.expireQuietMode(now)
            }
        is CgmAlarmSettingsEdit.QuietModeDuration ->
            if (current.quietModeAt(now) == edit.mode) current.withQuietMode(edit.mode, edit.duration, now) else current.expireQuietMode(now)
        is CgmAlarmSettingsEdit.GlobalSoundLevel,
        is CgmAlarmSettingsEdit.GlobalDeliveryMode,
        CgmAlarmSettingsEdit.ResetAll,
        -> editAlarmRules(current, edit)
        else -> {
            if (profile == SugarWearAlarmProfile.NIGHT) {
                current.copy(nightRules = editAlarmRules(current.forProfile(profile), edit).rules)
            } else {
                editAlarmRules(current, edit)
            }
        }
    }

private fun editAlarmRules(current: SugarWearAlarmSettings, edit: CgmAlarmSettingsEdit): SugarWearAlarmSettings {
    return when (edit) {
        is CgmAlarmSettingsEdit.ManualProfile,
        is CgmAlarmSettingsEdit.ProfileName,
        is CgmAlarmSettingsEdit.Schedule,
        is CgmAlarmSettingsEdit.ScheduleEnabled,
        CgmAlarmSettingsEdit.AddSecondaryProfile,
        CgmAlarmSettingsEdit.DeleteSecondaryProfile,
        is CgmAlarmSettingsEdit.SetQuietMode,
        is CgmAlarmSettingsEdit.QuietModeDuration,
        -> error("Schedule and quiet modes are applied before editing individual rules")
        is CgmAlarmSettingsEdit.GlobalSoundLevel -> current.copy(globalSoundLevel = edit.level)
        is CgmAlarmSettingsEdit.GlobalDeliveryMode -> current.copy(globalDeliveryMode = edit.mode)
        is CgmAlarmSettingsEdit.ResetAll -> SugarWearAlarmDefaults.defaultSettings()
        is CgmAlarmSettingsEdit.AlarmEnabled -> {
            // Reject domain-level disable for URGENT_LOW and TECHNICAL_WARNING
            if (edit.type.isMandatory) {
                return current
            }
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(enabled = edit.enabled)
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.Threshold -> {
            val rule = current.ruleFor(edit.type)
            val range = edit.type.thresholdEditRangeMgDl()
            val validated = if (range == null) edit.value else edit.value.coerceIn(range.first.toDouble(), range.last.toDouble())
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(thresholdMgDl = validated)
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.RateStep -> {
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(rateStep = edit.step.coerceIn(1, 2))
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.AdditionalGlucoseThreshold -> {
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(additionalGlucoseThresholdMgDl = edit.value.coerceIn(40.0, 400.0))
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.HighDelay -> {
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(highDelayMinutes = edit.minutes.coerceIn(0, 240))
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.SnoozeEnabled -> {
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(snoozeEnabled = edit.enabled)
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.SnoozeMinutes -> {
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(snoozeMinutes = edit.minutes.coerceIn(5, 120))
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.DurationMinutes -> {
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(durationMinutes = edit.minutes.coerceIn(5, 120))
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.DeliveryMode -> {
            val rule = current.ruleFor(edit.type)
            val updatedRules = current.rules.toMutableMap()
            updatedRules[edit.type] = rule.copy(deliveryMode = edit.mode)
            current.copy(rules = updatedRules)
        }
        is CgmAlarmSettingsEdit.SoundLevel ->
            current.copy(rules = current.rules + (edit.type to current.ruleFor(edit.type).copy(soundLevel = edit.level)))
    }
}
