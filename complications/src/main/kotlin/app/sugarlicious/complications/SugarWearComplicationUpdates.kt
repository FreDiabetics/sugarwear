package app.sugarlicious.complications

import android.content.Context
import app.sugarlicious.model.Freshness
import app.sugarlicious.model.TherapyDisplayFormatter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Standalone SugarWear providers, separate from Vigil bitmap internals. */
object SugarWearComplicationUpdates {
    internal val providers: List<Class<*>> =
        listOf(
            GlucoseComplication::class.java,
            GlucoseLongTextComplication::class.java,
            GlucoseRangedValueComplication::class.java,
            GlucoseTrendComplication::class.java,
            GlucoseTrendLongTextComplication::class.java,
            GlucoseTrendRangedValueComplication::class.java,
            ApexGlucoseRangeComplication::class.java,
            TrendOnlyComplication::class.java,
            GlucoseDeltaComplication::class.java,
            CgmDeltaRangedComplication::class.java,
            CgmValueAgeRangedComplication::class.java,
            NativeApexGraphComplication::class.java,
            NativeSimpleUltraGraphComplication::class.java,
            NativeOrbitGraphComplication::class.java,
            NativeAtlasGraphComplication::class.java,
            NativeAxisGraphComplication::class.java,
            NativePulseGraphComplication::class.java,
            NativeOrbitLayeredGraphComplication::class.java,
            TirRangedValueComplication::class.java,
            TirTextComplication::class.java,
            TitrTextComplication::class.java,
            TirPairTextComplication::class.java,
            OrbitDailyTirComplication::class.java,
            DateComplication::class.java,
        )

    fun request(context: Context) = request(context, ActiveProviderUpdates::request)

    internal fun request(context: Context, requestProvider: (Context, Class<*>) -> Unit) {
        if (context.packageName != "app.sugarwear") return
        providers.forEach { requestProvider(context, it) }
    }

    internal fun timedProviders(freshnessChanged: Boolean, dateChanged: Boolean): List<Class<*>> =
        when {
            freshnessChanged -> providers
            dateChanged -> listOf(CgmValueAgeRangedComplication::class.java, DateComplication::class.java)
            else -> listOf(CgmValueAgeRangedComplication::class.java)
        }

    class TimedRefresh(
        private val context: Context,
    ) {
        private var previousFreshness: Freshness? = null
        private var previousDate: LocalDate? = null

        @Synchronized
        fun refresh() {
            if (context.packageName != "app.sugarwear") return
            val now = System.currentTimeMillis()
            val date = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
            val reading = DirectSensorReadingResolver.resolveWatchDirect(context, now)
            val freshness = TherapyDisplayFormatter.freshness(reading, now)
            val providers = timedProviders(previousFreshness != freshness, previousDate != date)
            previousFreshness = freshness
            previousDate = date
            providers.forEach { ActiveProviderUpdates.requestKnownActive(context, it) }
        }
    }
}
