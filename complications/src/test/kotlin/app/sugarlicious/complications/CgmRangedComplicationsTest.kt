package app.sugarlicious.complications

import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CgmRangedComplicationsTest {
    @Test fun `delta is signed and saturates without shifting zero`() {
        for ((delta, expected) in listOf(-12.0 to -10f, -5.0 to -5f, 0.0 to 0f, 5.0 to 5f, 12.0 to 10f)) {
            val data = cgmDeltaProgress(delta) as RangedValueComplicationData
            assertEquals(-10f, data.min)
            assertEquals(10f, data.max)
            assertEquals(expected, data.value)
        }
        assertTrue(cgmDeltaProgress(null) is NoDataComplicationData)
        assertTrue(cgmDeltaProgress(Double.NaN) is NoDataComplicationData)
    }

    @Test fun `age fills for one measurement cycle and resets on a new reading`() {
        assertEquals(0f, (cgmAgeProgress(0) as RangedValueComplicationData).value)
        assertEquals(2.5f, (cgmAgeProgress(150_000) as RangedValueComplicationData).value)
        val expired = cgmAgeProgress(1_200_000) as RangedValueComplicationData
        assertEquals(5f, expired.max)
        assertEquals(expired.max, expired.value)
        assertEquals(0f, (cgmAgeProgress(0) as RangedValueComplicationData).value)
        assertTrue(cgmAgeProgress(null) is NoDataComplicationData)
        assertTrue(cgmAgeProgress(-1) is NoDataComplicationData)
    }
}
