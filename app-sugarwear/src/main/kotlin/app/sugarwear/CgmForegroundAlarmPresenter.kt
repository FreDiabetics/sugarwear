package app.sugarwear

/** Highest priority fresh episode wins; repeats and CGM updates never reopen it. */
internal object CgmForegroundAlarmPresentation {
    fun pickNext(
        seenEpisodes: MutableSet<String>,
        activeNotices: List<SugarWearAlarmInstance>,
    ): SugarWearAlarmInstance? {
        val newAlarms = activeNotices.filter { cgmAlarmEpisodeKey(it) !in seenEpisodes }
        seenEpisodes.clear()
        seenEpisodes.addAll(activeNotices.map(::cgmAlarmEpisodeKey))
        return newAlarms.maxByOrNull { SugarWearAlarmDefaults.priority(it.type) }
    }
}

/**
 * Baseline existing alarm episodes only when the app actually returns from the
 * background. Navigation and the full-screen alarm Activity remain inside one
 * foreground session and must not consume newly triggered episodes.
 */
internal class CgmAlarmAppVisibility {
    private var startedActivities = 0
    private var baselineRequired = true

    fun onStarted() {
        if (startedActivities == 0) baselineRequired = true
        startedActivities++
    }

    fun onStopped() {
        if (startedActivities > 0) startedActivities--
    }

    fun consumeBaselineRequired(): Boolean {
        val required = baselineRequired
        baselineRequired = false
        return required
    }
}
