package app.sugarlicious.complications

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.GlucoseState
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.TherapyDisplayState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class CgmRangedComplicationsTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test fun `Pulse shows signed delta and a running age from the same reading`() {
        val measuredAt = 900_000L
        val reading = GlucoseState(120.0, GlucoseUnit.MG_DL, measuredAtEpochMs = measuredAt, deltaMgDl = -1.0)
        val state = TherapyDisplayState(receivedAtEpochMs = measuredAt, glucose = reading)
        val (delta, age) = pulseDeltaAge(context, state, measuredAt)
        val at = java.time.Instant.ofEpochMilli(measuredAt)
        assertEquals("-1", delta.getTextAt(context.resources, at).toString())
        assertTrue(age.getTextAt(context.resources, at.plusSeconds(120)).toString().contains("2"))
        assertTrue(age.getTextAt(context.resources, at.plusSeconds(180)).toString().contains("3"))
        for (elapsed in listOf(480_000L, 780_000L)) {
            val delayed = pulseDeltaAge(context, state, measuredAt + elapsed).first
            assertEquals("-1", delayed.getTextAt(context.resources, at.plusMillis(elapsed)).toString())
        }
        val loss = pulseDeltaAge(context, state, measuredAt + 960_000L).first
        assertEquals("-1", loss.getTextAt(context.resources, at.plusSeconds(960)).toString())
        val missing = pulseDeltaAge(context, null, measuredAt).second
        assertEquals("-", missing.getTextAt(context.resources, at).toString())
        val preview = pulseDeltaAge(context, state, measuredAt, preview = true).second
        assertEquals("2 Min.", preview.getTextAt(context.resources, at.plusSeconds(86_400)).toString())
    }

    @Test fun `delta and age retain the collector tap across live timeline changes`() {
        val measuredAt = 900_000L
        val reading = GlucoseState(120.0, GlucoseUnit.MG_DL, measuredAtEpochMs = measuredAt, deltaMgDl = -1.0)
        val state = TherapyDisplayState(receivedAtEpochMs = measuredAt, glucose = reading)
        val tap = DirectToWatchActions.collector(context)
        val delta = cgmDeltaTimeline(context, state, measuredAt, tap)
        val age = cgmAgeTimeline(context, measuredAt, measuredAt, tap)

        for (timeline in listOf(delta, age)) {
            assertEquals(tap, timeline.defaultComplicationData.tapAction)
            assertTrue(timeline.timelineEntries.isNotEmpty())
            timeline.timelineEntries.forEach { assertEquals(tap, it.complicationData.tapAction) }
        }
        assertEquals(tap, cgmDeltaTimeline(context, null, measuredAt, tap).defaultComplicationData.tapAction)
        assertNull(cgmDeltaProgress(context, 5.0).tapAction)
        assertNull(cgmAgeProgress(context, 0).tapAction)
    }

    @Test fun `delta is signed and saturates without shifting zero`() {
        for ((delta, expected) in listOf(-12.0 to -10f, -5.0 to -5f, 0.0 to 0f, 5.0 to 5f, 12.0 to 10f)) {
            val data = cgmDeltaProgress(context, delta)
            assertEquals("Delta", data.title?.getTextAt(context.resources, java.time.Instant.EPOCH).toString())
            assertEquals(-10f, data.min)
            assertEquals(10f, data.max)
            assertEquals(expected, data.value)
            assertEquals(R.drawable.ic_delta, data.monochromaticImage?.image?.resId)
        }
        assertUnavailableDelta(cgmDeltaProgress(context, null))
        assertUnavailableDelta(cgmDeltaProgress(context, Double.NaN))
    }

    @Test fun `last validated delta remains visible without an asterisk when not current`() {
        val now = 2_000_000L
        val reading = GlucoseState(120.0, GlucoseUnit.MG_DL, measuredAtEpochMs = now, deltaMgDl = -1.0)
        val state = TherapyDisplayState(receivedAtEpochMs = now, glucose = reading)
        val current = cgmDeltaForState(context, state, now)
        assertEquals(-1f, current.value)
        assertEquals("-1", current.text?.getTextAt(context.resources, java.time.Instant.ofEpochMilli(now)).toString())
        for (age in listOf(360_001L, 720_001L, 959_999L)) {
            val later = now + age
            val last = cgmDeltaForState(context, state, later)
            assertEquals(-1f, last.value)
            assertEquals("-1", last.text?.getTextAt(context.resources, java.time.Instant.ofEpochMilli(later)).toString())
        }
        val signalLossAt = now + 960_000L
        val lost = cgmDeltaForState(context, state, signalLossAt)
        val at = java.time.Instant.ofEpochMilli(signalLossAt)
        assertEquals(0f, lost.value)
        assertEquals("Signalv", lost.text?.getTextAt(context.resources, at).toString())
        assertEquals("Signalverlust", lost.contentDescription?.getTextAt(context.resources, at).toString())
        val timeline = cgmDeltaTimeline(context, state, now)
        assertEquals(
            listOf("-1", "Signalv"),
            timeline.timelineEntries.map { (it.complicationData as RangedValueComplicationData).text?.getTextAt(context.resources, at).toString() },
        )
        val next = state.copy(glucose = reading.copy(measuredAtEpochMs = now + 300_000L, deltaMgDl = 1.0))
        assertEquals(1f, cgmDeltaForState(context, next, now + 300_000L).value)
        assertUnavailableDelta(cgmDeltaForState(context, state, now - 1L))
        assertUnavailableDelta(cgmDeltaForState(context, null, now))
        assertUnavailableDelta(cgmDeltaForState(context, state.copy(glucose = reading.copy(deltaMgDl = null)), now))
        assertUnavailableDelta(cgmDeltaForState(context, state.copy(glucose = reading.copy(quality = CgmQuality.SENSOR_ERROR)), now))
    }

    private fun assertUnavailableDelta(data: ComplicationData) {
        val delta = data as RangedValueComplicationData
        assertEquals(-10f, delta.min)
        assertEquals(10f, delta.max)
        assertEquals(0f, delta.value)
        assertEquals(R.drawable.ic_delta, delta.monochromaticImage?.image?.resId)
        assertEquals("—", delta.text?.getTextAt(context.resources, java.time.Instant.EPOCH).toString())
    }

    @Test fun `age fills for one measurement cycle and resets on a new reading`() {
        assertEquals(0f, (cgmAgeProgress(context, 0) as RangedValueComplicationData).value)
        assertEquals(2.5f, (cgmAgeProgress(context, 150_000) as RangedValueComplicationData).value)
        val expired = cgmAgeProgress(context, 1_200_000) as RangedValueComplicationData
        assertEquals(5f, expired.max)
        assertEquals(expired.max, expired.value)
        assertEquals(R.drawable.ic_clock, expired.monochromaticImage?.image?.resId)
        assertEquals(0f, (cgmAgeProgress(context, 0) as RangedValueComplicationData).value)
        assertTrue(cgmAgeProgress(context, null) is NoDataComplicationData)
        assertTrue(cgmAgeProgress(context, -1) is NoDataComplicationData)
    }

    @Test fun `age timeline offers half-minute values and stops at five minutes`() {
        val measuredAt = 900_000L
        val timeline = cgmAgeTimeline(context, measuredAt, measuredAt + 120_000)
        val values = timeline.timelineEntries.map { (it.complicationData as RangedValueComplicationData).value }
        assertEquals((0..10).map { it / 2f }, values)
        assertEquals(2f, (timeline.defaultComplicationData as RangedValueComplicationData).value)
        val fresh = cgmAgeTimeline(context, measuredAt + 120_000, measuredAt + 120_000)
        assertEquals(0f, (fresh.defaultComplicationData as RangedValueComplicationData).value)
        assertTrue(cgmAgeTimeline(context, measuredAt, measuredAt + 300_000).timelineEntries.isEmpty())
    }
}
