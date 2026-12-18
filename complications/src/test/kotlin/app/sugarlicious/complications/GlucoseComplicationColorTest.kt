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
    fun `therapy providers do not inherit a glucose color hint`() {
        val service = Robolectric.buildService(IobRangedValueComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.RANGED_VALUE) as RangedValueComplicationData
        assertNull(data.colorRamp)
    }

    @Test
    fun `ApeX receives the glucose range but no color ramp from SugarWear`() {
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
            assertNull(data.colorRamp)
            assertEquals(expected, data.title?.getTextAt(service.resources, Instant.EPOCH)?.toString())
            assertNotNull(data.text)
        }
    }
}
