package app.sugarlicious.complications

import android.content.Context
import android.text.Spanned
import android.text.style.StrikethroughSpan
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.*
import app.sugarlicious.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class WearFieldsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = 1_800_000_000_000L
    private val reading = GlucoseState(126.0, GlucoseUnit.MG_DL, measuredAtEpochMs = now - 120_000L, deltaMgDl = 4.0, trend = Trend.FORTY_FIVE_UP)
    private val state = TherapyDisplayState(receivedAtEpochMs = now, glucose = reading)

    private fun data(provider: Class<*>, sample: TherapyDisplayState? = state, own: Boolean = true) =
        wearData(context, WearCatalog.variants.getValue(provider), sample, now, own, preview = true)

    private fun ComplicationText?.value() = this?.getTextAt(context.resources, Instant.ofEpochMilli(now))

    @Test fun allVariantsRender() {
        for ((provider, variant) in WearCatalog.variants) {
            assertEquals(provider.name, variant.type, data(provider).type)
            assertEquals(provider.name, variant.type, data(provider, null).type)
            if (variant.type == ComplicationType.RANGED_VALUE) assertTrue(data(provider, null, false) is NoDataComplicationData)
        }
    }

    @Test fun missingAgeAndDeltaKeepIconsWithoutPublishingAReading() {
        for (provider in listOf(CgmValueAgeRangedComplication::class.java, CgmDeltaRangedComplication::class.java)) {
            val result = data(provider, null, false) as NoDataComplicationData
            val placeholder = result.placeholder as RangedValueComplicationData
            assertEquals(RangedValueComplicationData.PLACEHOLDER, placeholder.value, 0f)
            assertEquals("-", placeholder.text.value().toString())
            assertNotNull(placeholder.monochromaticImage)
        }
    }

    @Test fun glucoseTrendOnlyHasNoTitleOrUnit() {
        val result = data(GlucoseTrendOnlyComplication::class.java) as ShortTextComplicationData
        assertEquals("126", result.text.value().toString())
        assertNull(result.title)
        assertNotNull(result.monochromaticImage)
    }

    @Test fun glucoseFieldsAndUnits() {
        val short = data(GlucoseComplication::class.java) as ShortTextComplicationData
        assertEquals("126", short.text.value().toString())
        assertEquals("mg/dL", short.title.value().toString())
        val mmol = state.copy(glucose = reading.copy(displayUnit = GlucoseUnit.MMOL_L))
        val ring = data(GlucoseTrendUnitComplication::class.java, mmol) as RangedValueComplicationData
        assertEquals("7.0", ring.text.value().toString())
        assertEquals("mmol/L", ring.title.value().toString())
        assertEquals(7f, ring.value)
        assertEquals(400f / 18, ring.max)
        assertNotNull(ring.monochromaticImage)
        val plain = data(GlucoseRingPlainComplication::class.java) as RangedValueComplicationData
        assertNull(plain.colorRamp)
        assertNull(plain.text)
        assertNull(plain.title)
        assertNull(plain.monochromaticImage)
        val combo = data(GlucoseTrendDeltaAgeLongTextComplication::class.java) as LongTextComplicationData
        assertEquals("126 mg/dL", combo.text.value().toString())
        assertEquals("+4 \u00b7 vor 2 Minuten", combo.title.value().toString())
    }

    @Test fun delayedGlucoseHasNoStarInEitherUnit() {
        for (age in listOf(360_001L, 720_001L)) {
            val delayed = state.copy(glucose = reading.copy(measuredAtEpochMs = now - age))
            val short = data(GlucoseTrendDeltaAgeComplication::class.java, delayed) as ShortTextComplicationData
            assertEquals("126", short.text.value().toString())
            assertTrue(
                short.title
                    .value()
                    .toString()
                    .startsWith("+4 · "),
            )
            val mmol = delayed.copy(glucose = delayed.glucose!!.copy(displayUnit = GlucoseUnit.MMOL_L))
            val ring = data(GlucoseTrendUnitComplication::class.java, mmol) as RangedValueComplicationData
            assertEquals("7.0", ring.text.value().toString())
            val long = data(GlucoseTrendDeltaAgeLongTextComplication::class.java, delayed) as LongTextComplicationData
            assertEquals("126 mg/dL", long.text.value().toString())
        }
    }

    @Test fun delayedReadingsHaveNoAsteriskInAnyProviderFieldOrTimeline() {
        for (unit in GlucoseUnit.entries) {
            for (age in listOf(480_000L, 780_000L, 960_000L)) {
                val delayed = state.copy(glucose = reading.copy(measuredAtEpochMs = now - age, displayUnit = unit))
                for ((provider, variant) in WearCatalog.variants) {
                    val timeline = wearTimelineForState(context, variant, delayed, now, own = true)
                    val entries = listOf(timeline.defaultComplicationData) + timeline.timelineEntries.map { it.complicationData }
                    for (entry in entries) {
                        val fields =
                            when (entry) {
                                is ShortTextComplicationData -> listOf(entry.text, entry.title, entry.contentDescription)
                                is LongTextComplicationData -> listOf(entry.text, entry.title, entry.contentDescription)
                                is RangedValueComplicationData -> listOf(entry.text, entry.title, entry.contentDescription)
                                else -> emptyList()
                            }
                        for (field in fields) {
                            assertFalse("${provider.simpleName} $age $unit", field.value()?.contains('*') == true)
                        }
                    }
                }
            }
        }
    }

    @Test fun lostValuesAreRetainedAndAgeAdvances() {
        val lost = state.copy(glucose = reading.copy(measuredAtEpochMs = now - 1_200_000L))
        val result = data(GlucoseTrendDeltaAgeComplication::class.java, lost) as ShortTextComplicationData
        assertEquals("126", result.text.value().toString())
        val title = result.title.value() as Spanned
        assertEquals("+4 \u00b7 20m", title.toString())
        assertEquals(2, title.getSpanEnd(title.getSpans(0, title.length, StrikethroughSpan::class.java).single()))
        val age = data(CgmValueAgeRangedComplication::class.java, lost) as RangedValueComplicationData
        assertEquals(5f, age.value)
        assertEquals("20m", age.text.value().toString())
        val delta = data(CgmDeltaRangedComplication::class.java, lost) as RangedValueComplicationData
        assertEquals(4f, delta.value)
    }

    @Test fun ageTimelineContinuesAfterTheRingIsFull() {
        val variant = WearCatalog.variants.getValue(CgmValueAgeRangedComplication::class.java)
        val timeline = wearTimelineForState(context, variant, state, now, true)
        val values = timeline.timelineEntries.map { it.complicationData as RangedValueComplicationData }
        assertEquals(2.5f, values[1].value)
        val eight = values.first { it.text.value().toString() == "8m" }
        assertEquals(5f, eight.value)
    }

    @Test fun missingDeltaDoesNotScheduleIncompatiblePlaceholders() {
        val firstReading = state.copy(glucose = reading.copy(deltaMgDl = null))
        for (provider in listOf(CgmDeltaRangedComplication::class.java, DeltaRingComplication::class.java)) {
            val variant = WearCatalog.variants.getValue(provider)
            val timeline = wearTimelineForState(context, variant, firstReading, now, own = false)
            assertTrue(timeline.defaultComplicationData is NoDataComplicationData)
            assertTrue(timeline.timelineEntries.isEmpty())
        }
    }

    @Test fun boundariesAndMissingDelta() {
        for ((value, label) in listOf(39.0 to "TIEF", 401.0 to "HOCH")) {
            val result = data(GlucoseLongTextComplication::class.java, state.copy(glucose = reading.copy(valueMgDl = value))) as LongTextComplicationData
            assertEquals(label, result.text.value().toString())
            assertNull(result.title)
            assertNotNull(result.monochromaticImage)
        }
        val missing = state.copy(glucose = reading.copy(deltaMgDl = null))
        assertTrue(data(CgmDeltaRangedComplication::class.java, missing, false) is NoDataComplicationData)
        val combined = data(GlucosePlusDeltaRangedValueComplication::class.java, missing) as RangedValueComplicationData
        assertEquals(126f, combined.value)
        assertEquals("-", combined.title.value().toString())
    }

    @Test fun rangeCountsOneDayAndDateSwapsFields() {
        val history =
            listOf(70.0, 180.0, 181.0).map { GlucoseSample(valueMgDl = it, measuredAtEpochMs = now - 60_000L) } +
                GlucoseSample(valueMgDl = 100.0, measuredAtEpochMs = now - 86_400_001L)
        val range = data(TirRangedValueComplication::class.java, state.copy(glucoseHistory = history)) as RangedValueComplicationData
        assertEquals("66%", range.text.value().toString())
        assertEquals("70-180", range.title.value().toString())
        assertEquals(100f * 2 / 3, range.value)
        val date = data(DateComplication::class.java) as ShortTextComplicationData
        val reversed = data(DateWeekdayCapsReversedComplication::class.java) as ShortTextComplicationData
        assertEquals(date.text.value().toString(), reversed.title.value().toString())
        assertEquals(date.title.value().toString(), reversed.text.value().toString())
    }

    @Test fun missingTrendKeepsTheGlucoseAndSuppliesADash() {
        val unknown = state.copy(glucose = reading.copy(trend = Trend.UNKNOWN))
        val icon = data(GlucoseTrendComplication::class.java, unknown) as ShortTextComplicationData
        assertEquals("126", icon.text.value().toString())
        assertEquals(R.drawable.ic_trend_missing, icon.monochromaticImage?.image?.resId)
        val plain = data(GlucoseTrendNoIconComplication::class.java, unknown) as ShortTextComplicationData
        assertEquals("126 -", plain.text.value().toString())
        assertNull(plain.monochromaticImage)
        val trend = data(TrendOnlyComplication::class.java, null) as ShortTextComplicationData
        assertEquals("-", trend.text.value().toString())
    }
}
