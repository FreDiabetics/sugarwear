package app.sugarlicious.complications

import android.app.Application
import android.content.Context
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

class ColorSourceApplication :
    Application(),
    ComplicationGlucoseColorSource {
    override fun outOfRangeGlucoseColor(valueMgDl: Double): Int = 0xFF123456.toInt()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ColorSourceApplication::class)
class GlucoseComplicationColorTest {
    @Test
    fun `glucose ranged data carries exactly the host color without recoloring icon or title`() {
        val service = Robolectric.buildService(GlucoseRangedComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.RANGED_VALUE) as RangedValueComplicationData
        assertArrayEquals(intArrayOf(0xFF123456.toInt()), data.colorRamp?.colors)
        assertEquals(false, data.colorRamp?.interpolated)
        assertNotNull(data.text)
    }

    @Test
    fun `therapy providers use their own colors instead of a glucose hint`() {
        val service = Robolectric.buildService(IobRangedValueComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.RANGED_VALUE) as RangedValueComplicationData
        assertArrayEquals(intArrayOf(0xFF42B9E1.toInt()), data.colorRamp?.colors)
        val cob = Robolectric.buildService(CobRangedValueComplication::class.java).create().get()
        val carbs = cob.getPreviewData(ComplicationType.RANGED_VALUE) as RangedValueComplicationData
        assertArrayEquals(intArrayOf(0xFFFD861D.toInt()), carbs.colorRamp?.colors)
        assertArrayEquals(intArrayOf(0xFFFEBA18.toInt()), (cgmDeltaProgress(service, 5.0) as RangedValueComplicationData).colorRamp?.colors)
        assertArrayEquals(intArrayOf(0xFFFF4137.toInt()), (cgmAgeProgress(service, 120_000L) as RangedValueComplicationData).colorRamp?.colors)
    }

    @Test
    fun `ApeX receives the active glucose range and matching native color ramp`() {
        val service = Robolectric.buildService(ApexGlucoseRangeComplication::class.java).create().get()
        val preferences = service.getSharedPreferences("watch_display", Context.MODE_PRIVATE)
        val examples =
            listOf(
                Triple(130f, 180f, "ApexGlucoseLow"),
                Triple(80f, 160f, "ApexGlucoseTarget"),
                Triple(80f, 110f, "ApexGlucoseHigh"),
            )
        for ((low, high, expected) in examples) {
            preferences
                .edit()
                .putFloat("threshold_low", low)
                .putFloat("threshold_high", high)
                .apply()
            val data = service.getPreviewData(ComplicationType.RANGED_VALUE) as RangedValueComplicationData
            val color =
                when (expected) {
                    "ApexGlucoseLow" -> 0xFFFF4137.toInt()
                    "ApexGlucoseTarget" -> 0xFF14DC6F.toInt()
                    else -> 0xFFFEBA18.toInt()
                }
            assertArrayEquals(intArrayOf(color), data.colorRamp?.colors)
            assertFalse(data.colorRamp!!.interpolated)
            assertEquals(expected, data.title?.getTextAt(service.resources, Instant.EPOCH)?.toString())
            assertNotNull(data.text)
        }
    }
}
