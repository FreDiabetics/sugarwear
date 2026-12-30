package app.sugarlicious.complications

import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.datasource.ComplicationRequest

internal enum class WearField {
    GLUCOSE,
    GLUCOSE_TREND,
    GLUCOSE_RING,
    GLUCOSE_TREND_UNIT,
    APEX,
    TREND,
    DELTA_AGE,
    DELTA,
    DELTA_ONLY,
    DELTA_RING,
    AGE,
    AGE_ONLY,
    AGE_RING,
    GLUCOSE_DELTA,
    GLUCOSE_AGE,
    GLUCOSE_TREND_DELTA,
    GLUCOSE_TREND_AGE,
    GLUCOSE_TREND_DELTA_AGE,
    TIR,
    TIR_PERCENT,
    TIR_RING,
    TITR,
    TITR_PERCENT,
    TITR_RING,
    TITR_FIRST,
    TIR_FIRST,
    TIR_SUMMARY,
    WEEKDAY_CAPS,
    WEEKDAY_CAPS_REVERSED,
    WEEKDAY_SYSTEM,
    WEEKDAY_SYSTEM_REVERSED,
    MONTH_CAPS,
    MONTH_CAPS_REVERSED,
    MONTH_SYSTEM,
    MONTH_SYSTEM_REVERSED,
    ;

    val date get() = this in WEEKDAY_CAPS..MONTH_SYSTEM_REVERSED
    val range get() = this in TIR..TIR_SUMMARY
    val age get() = this in setOf(AGE, AGE_ONLY, AGE_RING, DELTA_AGE, GLUCOSE_AGE, GLUCOSE_TREND_AGE, GLUCOSE_TREND_DELTA_AGE)
}

internal data class WearVariant(
    val field: WearField,
    val type: ComplicationType,
    val icon: Boolean = true,
    val colored: Boolean = true,
    val showTitle: Boolean = true,
)

internal object WearCatalog {
    val variants =
        mapOf<Class<*>, WearVariant>(
            GlucoseComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.SHORT_TEXT),
            GlucoseLongTextComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.LONG_TEXT),
            GlucoseRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.RANGED_VALUE),
            GlucoseRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.RANGED_VALUE, colored = false),
            GlucoseNoIconComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.SHORT_TEXT, icon = false),
            GlucoseNoIconLongTextComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.LONG_TEXT, icon = false),
            GlucoseNoIconRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.RANGED_VALUE, icon = false),
            GlucoseNoIconRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE, ComplicationType.RANGED_VALUE, icon = false, colored = false),
            GlucoseTrendComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.SHORT_TEXT),
            GlucoseTrendOnlyComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.SHORT_TEXT, showTitle = false),
            GlucoseTrendLongTextComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.LONG_TEXT),
            GlucoseTrendRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.RANGED_VALUE),
            GlucoseTrendRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.RANGED_VALUE, colored = false),
            GlucoseTrendNoIconComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.SHORT_TEXT, icon = false),
            GlucoseTrendNoIconLongTextComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.LONG_TEXT, icon = false),
            GlucoseTrendNoIconRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.RANGED_VALUE, icon = false),
            GlucoseTrendNoIconRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE_TREND, ComplicationType.RANGED_VALUE, icon = false, colored = false),
            GlucoseRingComplication::class.java to WearVariant(WearField.GLUCOSE_RING, ComplicationType.RANGED_VALUE, icon = false),
            GlucoseTrendUnitComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_UNIT, ComplicationType.RANGED_VALUE),
            GlucoseRingPlainComplication::class.java to WearVariant(WearField.GLUCOSE_RING, ComplicationType.RANGED_VALUE, icon = false, colored = false),
            GlucoseTrendUnitPlainComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_UNIT, ComplicationType.RANGED_VALUE, colored = false),
            ApexGlucoseRangeComplication::class.java to WearVariant(WearField.APEX, ComplicationType.RANGED_VALUE),
            TrendOnlyComplication::class.java to WearVariant(WearField.TREND, ComplicationType.SHORT_TEXT),
            GlucoseDeltaComplication::class.java to WearVariant(WearField.DELTA_AGE, ComplicationType.SHORT_TEXT, icon = false),
            DeltaComplication::class.java to WearVariant(WearField.DELTA, ComplicationType.SHORT_TEXT),
            DeltaLongTextComplication::class.java to WearVariant(WearField.DELTA, ComplicationType.LONG_TEXT),
            CgmDeltaRangedComplication::class.java to WearVariant(WearField.DELTA, ComplicationType.RANGED_VALUE),
            DeltaNoIconComplication::class.java to WearVariant(WearField.DELTA, ComplicationType.SHORT_TEXT, icon = false),
            DeltaNoIconLongTextComplication::class.java to WearVariant(WearField.DELTA, ComplicationType.LONG_TEXT, icon = false),
            DeltaNoIconRangedComplication::class.java to WearVariant(WearField.DELTA, ComplicationType.RANGED_VALUE, icon = false),
            OnlyDeltaComplication::class.java to WearVariant(WearField.DELTA_ONLY, ComplicationType.SHORT_TEXT, icon = false),
            DeltaRingComplication::class.java to WearVariant(WearField.DELTA_RING, ComplicationType.RANGED_VALUE, icon = false),
            AgeComplication::class.java to WearVariant(WearField.AGE, ComplicationType.SHORT_TEXT),
            AgeLongTextComplication::class.java to WearVariant(WearField.AGE, ComplicationType.LONG_TEXT),
            CgmValueAgeRangedComplication::class.java to WearVariant(WearField.AGE, ComplicationType.RANGED_VALUE),
            AgeNoIconComplication::class.java to WearVariant(WearField.AGE, ComplicationType.SHORT_TEXT, icon = false),
            AgeNoIconLongTextComplication::class.java to WearVariant(WearField.AGE, ComplicationType.LONG_TEXT, icon = false),
            AgeNoIconRangedComplication::class.java to WearVariant(WearField.AGE, ComplicationType.RANGED_VALUE, icon = false),
            OnlyAgeComplication::class.java to WearVariant(WearField.AGE_ONLY, ComplicationType.SHORT_TEXT, icon = false),
            OnlyAgeRangedComplication::class.java to WearVariant(WearField.AGE_ONLY, ComplicationType.RANGED_VALUE, icon = false),
            AgeRingComplication::class.java to WearVariant(WearField.AGE_RING, ComplicationType.RANGED_VALUE, icon = false),
            GlucosePlusDeltaComplication::class.java to WearVariant(WearField.GLUCOSE_DELTA, ComplicationType.SHORT_TEXT, icon = false),
            GlucosePlusDeltaLongTextComplication::class.java to WearVariant(WearField.GLUCOSE_DELTA, ComplicationType.LONG_TEXT),
            GlucosePlusDeltaRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE_DELTA, ComplicationType.RANGED_VALUE),
            GlucosePlusDeltaRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE_DELTA, ComplicationType.RANGED_VALUE, colored = false),
            GlucoseAgeComplication::class.java to WearVariant(WearField.GLUCOSE_AGE, ComplicationType.SHORT_TEXT),
            GlucoseAgeLongTextComplication::class.java to WearVariant(WearField.GLUCOSE_AGE, ComplicationType.LONG_TEXT),
            GlucoseAgeRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE_AGE, ComplicationType.RANGED_VALUE),
            GlucoseAgeRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE_AGE, ComplicationType.RANGED_VALUE, colored = false),
            GlucoseTrendDeltaComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA, ComplicationType.SHORT_TEXT),
            GlucoseTrendDeltaLongTextComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA, ComplicationType.LONG_TEXT),
            GlucoseTrendDeltaRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA, ComplicationType.RANGED_VALUE),
            GlucoseTrendDeltaRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA, ComplicationType.RANGED_VALUE, colored = false),
            GlucoseTrendAgeComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_AGE, ComplicationType.SHORT_TEXT),
            GlucoseTrendAgeLongTextComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_AGE, ComplicationType.LONG_TEXT),
            GlucoseTrendAgeRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_AGE, ComplicationType.RANGED_VALUE),
            GlucoseTrendAgeRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_AGE, ComplicationType.RANGED_VALUE, colored = false),
            GlucoseTrendDeltaAgeComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA_AGE, ComplicationType.SHORT_TEXT),
            GlucoseTrendDeltaAgeLongTextComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA_AGE, ComplicationType.LONG_TEXT),
            GlucoseTrendDeltaAgeRangedValueComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA_AGE, ComplicationType.RANGED_VALUE),
            GlucoseTrendDeltaAgeRangedValuePlainComplication::class.java to WearVariant(WearField.GLUCOSE_TREND_DELTA_AGE, ComplicationType.RANGED_VALUE, colored = false),
            TirComplication::class.java to WearVariant(WearField.TIR, ComplicationType.SHORT_TEXT),
            TirTextComplication::class.java to WearVariant(WearField.TIR, ComplicationType.LONG_TEXT),
            TirRangedValueComplication::class.java to WearVariant(WearField.TIR, ComplicationType.RANGED_VALUE),
            TirNoIconComplication::class.java to WearVariant(WearField.TIR, ComplicationType.SHORT_TEXT, icon = false),
            TirNoIconTextComplication::class.java to WearVariant(WearField.TIR, ComplicationType.LONG_TEXT, icon = false),
            TirNoIconRangedValueComplication::class.java to WearVariant(WearField.TIR, ComplicationType.RANGED_VALUE, icon = false),
            TirPercentRingComplication::class.java to WearVariant(WearField.TIR_PERCENT, ComplicationType.RANGED_VALUE, icon = false),
            TirRingComplication::class.java to WearVariant(WearField.TIR_RING, ComplicationType.RANGED_VALUE, icon = false),
            TitrComplication::class.java to WearVariant(WearField.TITR, ComplicationType.SHORT_TEXT),
            TitrTextComplication::class.java to WearVariant(WearField.TITR, ComplicationType.LONG_TEXT),
            TitrRangedValueComplication::class.java to WearVariant(WearField.TITR, ComplicationType.RANGED_VALUE),
            TitrNoIconComplication::class.java to WearVariant(WearField.TITR, ComplicationType.SHORT_TEXT, icon = false),
            TitrNoIconTextComplication::class.java to WearVariant(WearField.TITR, ComplicationType.LONG_TEXT, icon = false),
            TitrNoIconRangedValueComplication::class.java to WearVariant(WearField.TITR, ComplicationType.RANGED_VALUE, icon = false),
            TitrPercentRingComplication::class.java to WearVariant(WearField.TITR_PERCENT, ComplicationType.RANGED_VALUE, icon = false),
            TitrRingComplication::class.java to WearVariant(WearField.TITR_RING, ComplicationType.RANGED_VALUE, icon = false),
            TirPairTextComplication::class.java to WearVariant(WearField.TITR_FIRST, ComplicationType.LONG_TEXT),
            TirFirstComplication::class.java to WearVariant(WearField.TIR_FIRST, ComplicationType.LONG_TEXT),
            TirSummaryComplication::class.java to WearVariant(WearField.TIR_SUMMARY, ComplicationType.LONG_TEXT),
            DateComplication::class.java to WearVariant(WearField.WEEKDAY_CAPS, ComplicationType.SHORT_TEXT, icon = false),
            DateWeekdayCapsReversedComplication::class.java to WearVariant(WearField.WEEKDAY_CAPS_REVERSED, ComplicationType.SHORT_TEXT, icon = false),
            DateWeekdaySystemComplication::class.java to WearVariant(WearField.WEEKDAY_SYSTEM, ComplicationType.SHORT_TEXT, icon = false),
            DateWeekdaySystemReversedComplication::class.java to WearVariant(WearField.WEEKDAY_SYSTEM_REVERSED, ComplicationType.SHORT_TEXT, icon = false),
            DateMonthCapsComplication::class.java to WearVariant(WearField.MONTH_CAPS, ComplicationType.SHORT_TEXT, icon = false),
            DateMonthCapsReversedComplication::class.java to WearVariant(WearField.MONTH_CAPS_REVERSED, ComplicationType.SHORT_TEXT, icon = false),
            DateMonthSystemComplication::class.java to WearVariant(WearField.MONTH_SYSTEM, ComplicationType.SHORT_TEXT, icon = false),
            DateMonthSystemReversedComplication::class.java to WearVariant(WearField.MONTH_SYSTEM_REVERSED, ComplicationType.SHORT_TEXT, icon = false),
        )
}

abstract class WearComplicationService : TrackedTimelineComplicationService() {
    private val variant get() = WearCatalog.variants.getValue(javaClass)

    override fun getPreviewData(type: ComplicationType) = wearPreview(this, variant)

    override suspend fun onComplicationRequest(request: ComplicationRequest) = wearTimeline(this, variant, request)
}

class GlucoseTrendOnlyComplication : WearComplicationService()

class GlucoseRangedValuePlainComplication : WearComplicationService()

class GlucoseNoIconComplication : WearComplicationService()

class GlucoseNoIconLongTextComplication : WearComplicationService()

class GlucoseNoIconRangedValueComplication : WearComplicationService()

class GlucoseNoIconRangedValuePlainComplication : WearComplicationService()

class GlucoseTrendRangedValuePlainComplication : WearComplicationService()

class GlucoseTrendNoIconComplication : WearComplicationService()

class GlucoseTrendNoIconLongTextComplication : WearComplicationService()

class GlucoseTrendNoIconRangedValueComplication : WearComplicationService()

class GlucoseTrendNoIconRangedValuePlainComplication : WearComplicationService()

class GlucoseRingComplication : WearComplicationService()

class GlucoseTrendUnitComplication : WearComplicationService()

class GlucoseRingPlainComplication : WearComplicationService()

class GlucoseTrendUnitPlainComplication : WearComplicationService()

class DeltaComplication : WearComplicationService()

class DeltaLongTextComplication : WearComplicationService()

class DeltaNoIconComplication : WearComplicationService()

class DeltaNoIconLongTextComplication : WearComplicationService()

class DeltaNoIconRangedComplication : WearComplicationService()

class OnlyDeltaComplication : WearComplicationService()

class DeltaRingComplication : WearComplicationService()

class AgeComplication : WearComplicationService()

class AgeLongTextComplication : WearComplicationService()

class AgeNoIconComplication : WearComplicationService()

class AgeNoIconLongTextComplication : WearComplicationService()

class AgeNoIconRangedComplication : WearComplicationService()

class OnlyAgeComplication : WearComplicationService()

class OnlyAgeRangedComplication : WearComplicationService()

class AgeRingComplication : WearComplicationService()

class GlucosePlusDeltaRangedValueComplication : WearComplicationService()

class GlucosePlusDeltaRangedValuePlainComplication : WearComplicationService()

class GlucoseAgeLongTextComplication : WearComplicationService()

class GlucoseAgeRangedValueComplication : WearComplicationService()

class GlucoseAgeRangedValuePlainComplication : WearComplicationService()

class GlucoseTrendDeltaLongTextComplication : WearComplicationService()

class GlucoseTrendDeltaRangedValueComplication : WearComplicationService()

class GlucoseTrendDeltaRangedValuePlainComplication : WearComplicationService()

class GlucoseTrendAgeRangedValueComplication : WearComplicationService()

class GlucoseTrendAgeRangedValuePlainComplication : WearComplicationService()

class GlucoseTrendDeltaAgeRangedValueComplication : WearComplicationService()

class GlucoseTrendDeltaAgeRangedValuePlainComplication : WearComplicationService()

class TirNoIconComplication : WearComplicationService()

class TirNoIconTextComplication : WearComplicationService()

class TirNoIconRangedValueComplication : WearComplicationService()

class TirPercentRingComplication : WearComplicationService()

class TirRingComplication : WearComplicationService()

class TitrComplication : WearComplicationService()

class TitrRangedValueComplication : WearComplicationService()

class TitrNoIconComplication : WearComplicationService()

class TitrNoIconTextComplication : WearComplicationService()

class TitrNoIconRangedValueComplication : WearComplicationService()

class TitrPercentRingComplication : WearComplicationService()

class TitrRingComplication : WearComplicationService()

class TirFirstComplication : WearComplicationService()

class TirSummaryComplication : WearComplicationService()

class DateWeekdayCapsReversedComplication : WearComplicationService()

class DateWeekdaySystemComplication : WearComplicationService()

class DateWeekdaySystemReversedComplication : WearComplicationService()

class DateMonthCapsComplication : WearComplicationService()

class DateMonthCapsReversedComplication : WearComplicationService()

class DateMonthSystemComplication : WearComplicationService()

class DateMonthSystemReversedComplication : WearComplicationService()
