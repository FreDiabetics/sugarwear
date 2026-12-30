package app.sugarlicious.model

import java.time.LocalDate

/** Sample data for the Wear OS editor and the packaged watchface previews. */
object WatchfacePreview {
    const val GLUCOSE = 123.0
    const val DELTA = 5.0
    const val AGE_MINUTES = 2L
    val date: LocalDate = LocalDate.of(2026, 12, 28)

    fun state(now: Long): TherapyDisplayState {
        val history =
            (0..36).map { index ->
                val minutesAgo = AGE_MINUTES + (36 - index) * 5L
                val wave =
                    when {
                        index < 10 -> 108.0 + index * 2.0
                        index < 22 -> 128.0 - (index - 10) * 1.3
                        index < 35 -> 112.0 + (index - 22) * 0.5
                        index == 35 -> GLUCOSE - DELTA
                        else -> GLUCOSE
                    }
                GlucoseSample(
                    valueMgDl = wave,
                    measuredAtEpochMs = now - minutesAgo * 60_000L,
                )
            }

        return TherapyDisplayState(
            receivedAtEpochMs = now,
            sourceVersion = "Lokale Quelle",
            glucose =
                GlucoseState(
                    valueMgDl = GLUCOSE,
                    displayUnit = GlucoseUnit.MG_DL,
                    trend = Trend.FORTY_FIVE_UP,
                    measuredAtEpochMs = now - AGE_MINUTES * 60_000L,
                    deltaMgDl = DELTA,
                    averageDeltaMgDl = 3.0,
                ),
            glucoseHistory = history,
            insulin = InsulinState(1.2, 0.8, 0.4),
            carbs = CarbState(15.0, 0.0),
            basal =
                BasalState(
                    currentUnitsPerHour = 0.8,
                    tempPercent = 120,
                    displayText = "120%",
                ),
            target = TargetState(80.0, 160.0),
            loop = LoopState("enacted", now),
            pump = PumpState("OK", 120.0, 80),
            device = DeviceState(85, 90),
            profile = ProfileState("Default"),
            capabilities = DataCapability.entries.toSet(),
        )
    }
}
