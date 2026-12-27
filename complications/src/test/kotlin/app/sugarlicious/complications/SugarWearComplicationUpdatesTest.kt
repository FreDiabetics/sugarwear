package app.sugarlicious.complications

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SugarWearComplicationUpdatesTest {
    @Test fun `ordinary minute ticks refresh only the age provider`() {
        assertEquals(listOf(CgmValueAgeRangedComplication::class.java), SugarWearComplicationUpdates.timedProviders(false, false))
        assertEquals(setOf(CgmValueAgeRangedComplication::class.java, DateComplication::class.java), SugarWearComplicationUpdates.timedProviders(false, true).toSet())
        assertEquals(SugarWearComplicationUpdates.providers, SugarWearComplicationUpdates.timedProviders(true, false))
    }

    @Test fun `collector updates every SugarWear provider only in standalone SugarWear`() {
        val base = ApplicationProvider.getApplicationContext<Context>()

        fun context(name: String) =
            object : ContextWrapper(base) {
                override fun getPackageName() = name
            }
        val requests = mutableListOf<Class<*>>()
        SugarWearComplicationUpdates.request(context("app.sugarwear")) { _, type -> requests += type }
        assertEquals(setOf(GlucoseComplication::class.java, GlucoseLongTextComplication::class.java, GlucoseRangedValueComplication::class.java, GlucoseTrendComplication::class.java, GlucoseTrendLongTextComplication::class.java, GlucoseTrendRangedValueComplication::class.java, ApexGlucoseRangeComplication::class.java, TrendOnlyComplication::class.java, GlucoseDeltaComplication::class.java, CgmDeltaRangedComplication::class.java, CgmValueAgeRangedComplication::class.java, NativeApexGraphComplication::class.java, NativeSimpleUltraGraphComplication::class.java, NativeAtlasGraphComplication::class.java, NativeAxisGraphComplication::class.java, NativePulseGraphComplication::class.java, NativeOrbitGraphComplication::class.java, NativeOrbitLayeredGraphComplication::class.java, TirRangedValueComplication::class.java, TirTextComplication::class.java, TitrTextComplication::class.java, TirPairTextComplication::class.java, OrbitDailyTirComplication::class.java, DateComplication::class.java), requests.toSet())
        requests.clear()
        SugarWearComplicationUpdates.request(context("app.sugarlicious")) { _, type -> requests += type }
        assertTrue(requests.isEmpty())
    }
}
