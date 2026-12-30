package app.sugarlicious.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

data class DailyTir(
    val date: LocalDate,
    val percent: Int?,
    val coveredMillis: Long,
)

/** Historical statistics only: never extends a sample across a signal gap or supplies live glucose. */
object DailyTimeInRange {
    const val ARCHIVE_WINDOW_MS = 6L * 24 * 60 * 60_000
    const val ARCHIVE_MAX_POINTS = 9_000
    private const val MAX_SAMPLE_DURATION_MS = 5 * 60_000L

    // Extra calendar-day margin covers the oldest selected day across DST transitions.
    const val LONG_TERM_ARCHIVE_WINDOW_MS = 92L * 24 * 60 * 60_000

    fun calculate(samples: List<GlucoseSample>, now: Long, zone: ZoneId, thresholds: CgmThresholds): List<DailyTir> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val valid = CanonicalCgmHistory.merge(samples, now, windowMs = ARCHIVE_WINDOW_MS, futureToleranceMs = 0, maxPoints = ARCHIVE_MAX_POINTS)
        var index = 0
        return (4 downTo 0).map { offset ->
            val date = today.minusDays(offset.toLong())
            val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val end =
                minOf(
                    now,
                    date
                        .plusDays(1)
                        .atStartOfDay(zone)
                        .toInstant()
                        .toEpochMilli(),
                )
            var covered = 0L
            var inRange = 0L
            var observedStart = Long.MAX_VALUE
            var observedEnd = Long.MIN_VALUE
            while (index < valid.size && valid[index].measuredAtEpochMs < end) {
                val sample = valid[index]
                val nextTime = valid.getOrNull(index + 1)?.measuredAtEpochMs ?: now
                val sampleEnd = sample.measuredAtEpochMs + minOf(MAX_SAMPLE_DURATION_MS, nextTime - sample.measuredAtEpochMs)
                val left = maxOf(start, sample.measuredAtEpochMs)
                val right = minOf(end, sampleEnd)
                if (right > left) {
                    val duration = right - left
                    observedStart = minOf(observedStart, left)
                    observedEnd = maxOf(observedEnd, right)
                    covered += duration
                    if (thresholds.classify(sample.valueMgDl) == CgmRangeClass.IN_RANGE) inRange += duration
                }
                // Keep a reading that straddles midnight for the start of the next day.
                if (sampleEnd > end) break
                index++
            }
            // A newly installed archive can contain only the final minutes of an older day.
            // Never present that fragment as the day's TIR. Today is measured from midnight
            // to now; missing history is not filled or treated as time in range.
            val spansPeriod = observedStart <= start + MAX_SAMPLE_DURATION_MS && observedEnd >= end - MAX_SAMPLE_DURATION_MS
            // The same two five-minute edge allowances are the total missing-data budget,
            // not permission for an unobserved gap between otherwise matching endpoints.
            val sufficientlyCovered = end - start - covered <= 2 * MAX_SAMPLE_DURATION_MS
            DailyTir(date, if (covered > 0 && thresholds.isValid && spansPeriod && sufficientlyCovered) (100.0 * inRange / covered).roundToInt() else null, covered)
        }
    }
}
