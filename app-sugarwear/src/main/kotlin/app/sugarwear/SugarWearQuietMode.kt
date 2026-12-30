package app.sugarwear

internal enum class SugarWearQuietMode { VIBRATE, MUTE }

internal enum class SugarWearQuietDuration(
    val minutes: Int?,
) {
    HALF_HOUR(30),
    ONE_HOUR(60),
    TWO_HOURS(120),
    THREE_HOURS(180),
    FOUR_HOURS(240),
    FIVE_HOURS(300),
    SIX_HOURS(360),
    UNTIL_DISABLED(null),
}

internal fun SugarWearAlarmSettings.quietModeAt(now: Long): SugarWearQuietMode? =
    when {
        quietModeUntilEpochMs?.let { now >= it } == true -> null
        globalMuteAll -> SugarWearQuietMode.MUTE
        globalVibrateOnly -> SugarWearQuietMode.VIBRATE
        else -> null
    }

internal fun SugarWearAlarmSettings.quietDuration(): SugarWearQuietDuration =
    SugarWearQuietDuration.entries.firstOrNull { it.minutes == quietModeDurationMinutes } ?: SugarWearQuietDuration.UNTIL_DISABLED

internal fun SugarWearAlarmSettings.expireQuietMode(now: Long): SugarWearAlarmSettings =
    if (quietModeUntilEpochMs?.let { now >= it } == true) withQuietMode(null, SugarWearQuietDuration.UNTIL_DISABLED, now) else this

internal fun SugarWearAlarmSettings.withQuietMode(mode: SugarWearQuietMode?, duration: SugarWearQuietDuration, now: Long): SugarWearAlarmSettings =
    withQuietMode(mode, duration.minutes, now)

internal fun SugarWearAlarmSettings.withQuietMode(mode: SugarWearQuietMode?, durationMinutes: Int?, now: Long): SugarWearAlarmSettings {
    val minutes = durationMinutes.takeIf { mode != null }
    return copy(
        globalMuteAll = mode == SugarWearQuietMode.MUTE,
        globalVibrateOnly = mode == SugarWearQuietMode.VIBRATE,
        quietModeDurationMinutes = minutes,
        quietModeUntilEpochMs = minutes?.let { now + it * 60_000L },
    )
}
