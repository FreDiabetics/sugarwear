package app.sugarlicious.complications

import android.content.Context
import android.graphics.drawable.Icon
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.*
import app.sugarlicious.complications.WearField.*
import app.sugarlicious.model.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

private const val MINUTE = 60_000L
private const val APPLE_RED = 0xFFFF3B30.toInt()
private const val MISSING = "-"

internal fun wearPreview(context: Context, variant: WearVariant): ComplicationData {
    val now =
        WatchfacePreview.date
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    return wearData(context, variant, WatchfacePreview.state(now), now, ownFace = true, preview = true)
}

internal fun wearTimeline(context: Context, variant: WearVariant, request: ComplicationRequest): ComplicationDataTimeline {
    ActiveProviderUpdates.activate(context, context.javaClass, request.complicationInstanceId)
    val now = System.currentTimeMillis()
    val state = if (variant.field.date) null else DirectSensorReadingResolver.resolveWatchDirect(context, now)
    val own = request.isForSafeWatchFace == TargetWatchFaceSafety.SAFE
    return wearTimelineForState(context, variant, state, now, own)
}

internal fun wearTimelineForState(context: Context, variant: WearVariant, state: TherapyDisplayState?, now: Long, own: Boolean): ComplicationDataTimeline {
    val current = wearData(context, variant, state, now, own)
    // Missing data cannot become available through a time change alone. A placeholder
    // in a later entry must not be mixed with a bare NO_DATA default on Wear OS.
    if (current is NoDataComplicationData) return ComplicationDataTimeline(current, emptyList())
    val measured = state?.glucose?.measuredAtEpochMs?.takeIf { it in 1..now }
    if (measured == null) return ComplicationDataTimeline(current, emptyList())
    if (variant.field in setOf(DELTA, DELTA_RING, DELTA_ONLY)) {
        val delayed = measured + FreshnessPolicy.CURRENT_MAX_MS + 1
        val lost = measured + CgmPresentationPolicy.SIGNAL_LOSS_AFTER_MS
        val entries =
            listOf(delayed, lost, Long.MAX_VALUE).zipWithNext().filter { it.first > now }.map { (start, end) ->
                TimelineEntry(TimeInterval(Instant.ofEpochMilli(start), Instant.ofEpochMilli(end)), wearData(context, variant, state, start, own))
            }
        return ComplicationDataTimeline(current, entries)
    }
    if (variant.field !in setOf(AGE, AGE_RING, AGE_ONLY) || variant.type != ComplicationType.RANGED_VALUE) {
        return ComplicationDataTimeline(current, emptyList())
    }
    val end = measured + 5 * MINUTE
    val entries =
        (measured until end step MINUTE / 2).filter { it + MINUTE / 2 > now }.map { start ->
            TimelineEntry(
                TimeInterval(Instant.ofEpochMilli(start), Instant.ofEpochMilli(start + MINUTE / 2)),
                wearData(context, variant, state, start, own),
            )
        }
    val afterFive =
        (5L..59L).map { measured + it * MINUTE }.filter { it + MINUTE > now }.map { start ->
            TimelineEntry(
                TimeInterval(Instant.ofEpochMilli(start), Instant.ofEpochMilli(start + MINUTE)),
                wearData(context, variant, state, start, own),
            )
        }
    return ComplicationDataTimeline(current, entries + afterFive)
}

private data class Fields(
    val text: CharSequence?,
    val title: CharSequence? = null,
    val icon: MonochromaticImage? = null,
    val value: Float? = null,
    val min: Float = 0f,
    val max: Float = 100f,
    val color: Int? = null,
    val description: String = listOfNotNull(text, title).joinToString(" "),
)

private fun CharSequence.asText() = PlainComplicationText.Builder(this).build()

private fun styled(text: String, color: Int?, lost: Boolean = false, length: Int = text.length): CharSequence {
    if (color == null && !lost) return text
    return SpannableString(text).apply {
        if (color != null) setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (lost) setSpan(StrikethroughSpan(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

internal fun wearData(
    context: Context,
    variant: WearVariant,
    state: TherapyDisplayState?,
    now: Long,
    ownFace: Boolean,
    preview: Boolean = false,
): ComplicationData {
    val fields =
        when {
            variant.field.date -> dateFields(variant.field, now)
            variant.field.range -> rangeFields(context, variant, state, now)
            else -> readingFields(context, variant, state, now)
        }
    val tap =
        when {
            preview -> null
            variant.field.date -> calendarComplicationAction(context, now)
            else -> DirectToWatchActions.collector(context)
        }
    val description = fields.description.asText()
    val icon = fields.icon.takeIf { variant.icon }
    val title = fields.title?.asText()
    val text = fields.text?.asText()
    return when (variant.type) {
        ComplicationType.SHORT_TEXT ->
            ShortTextComplicationData
                .Builder(requireNotNull(text), description)
                .apply {
                    title?.let(::setTitle)
                    icon?.let(::setMonochromaticImage)
                    setTapAction(tap)
                }.build()
        ComplicationType.LONG_TEXT ->
            LongTextComplicationData
                .Builder(requireNotNull(text), description)
                .apply {
                    title?.let(::setTitle)
                    icon?.let(::setMonochromaticImage)
                    setTapAction(tap)
                }.build()
        ComplicationType.RANGED_VALUE -> {
            if (fields.value == null && !ownFace) {
                if (variant.field !in setOf(AGE, DELTA, APEX)) return NoDataComplicationData()
                val placeholder =
                    RangedValueComplicationData
                        .Builder(
                            RangedValueComplicationData.PLACEHOLDER,
                            fields.min,
                            fields.max,
                            description,
                        ).apply {
                            text?.let(::setText)
                            title?.let(::setTitle)
                            icon?.let(::setMonochromaticImage)
                        }.build()
                return NoDataComplicationData(placeholder)
            }
            val value = fields.value?.coerceIn(fields.min, fields.max) ?: fields.min
            RangedValueComplicationData
                .Builder(value, fields.min, fields.max, description)
                .apply {
                    text?.let(::setText)
                    title?.let(::setTitle)
                    icon?.let(::setMonochromaticImage)
                    fields.color?.let { setColorRamp(ColorRamp(intArrayOf(it), false)) }
                    setTapAction(tap)
                }.build()
        }
        else -> error("Unsupported SugarWear type ${variant.type}")
    }
}

private fun Context.symbol(id: Int): MonochromaticImage {
    val icon = Icon.createWithResource(this, id)
    return MonochromaticImage.Builder(icon).setAmbientImage(icon).build()
}

private fun readingFields(context: Context, variant: WearVariant, state: TherapyDisplayState?, now: Long): Fields {
    val field = variant.field
    val long = variant.type == ComplicationType.LONG_TEXT
    val freshness = TherapyDisplayFormatter.freshness(state, now)
    val reading = state?.glucose?.takeIf { TherapyDisplayFormatter.isGlucoseKnown(state) && it.measuredAtEpochMs in 1..now }
    val unit = reading?.displayUnit ?: DirectToWatchPreferences.glucoseUnit(context)
    val mmol = unit == GlucoseUnit.MMOL_L
    val unitText = if (mmol) "mmol/L" else "mg/dL"
    val lost = freshness == Freshness.SIGNAL_LOSS
    val minutes = reading?.let { (now - it.measuredAtEpochMs) / MINUTE }
    val age =
        when {
            minutes == null -> MISSING
            !long -> "${minutes}m"
            minutes == 1L -> "vor 1 Minute"
            else -> "vor $minutes Minuten"
        }
    val deltaValue = reading?.deltaMgDl?.takeIf { it.isFinite() }
    val delta = deltaValue?.let { TherapyDisplayFormatter.signedDelta(it, unit) } ?: MISSING
    val deltaText = styled(delta, if (lost) NativeProgressColors.UNAVAILABLE else null, lost && deltaValue != null)
    val boundary = cgmBoundaryDisplay(reading?.valueMgDl)
    val trend = reading?.trend?.takeUnless { it == Trend.UNKNOWN || boundary != null }
    val arrow =
        when {
            boundary != null -> "!!"
            trend == null -> MISSING
            else -> TherapyDisplayFormatter.trendArrow(trend)
        }
    val trendIcon =
        when {
            !variant.icon || field !in setOf(TREND, GLUCOSE_TREND, GLUCOSE_TREND_UNIT, GLUCOSE_TREND_DELTA, GLUCOSE_TREND_AGE, GLUCOSE_TREND_DELTA_AGE, APEX) -> null
            boundary != null -> context.symbol(R.drawable.ic_glucose_extreme_trend)
            else -> trend?.let { TrendComplicationIcon.monochromaticImage(context, it) } ?: context.symbol(R.drawable.ic_trend_missing)
        }
    when (field) {
        TREND -> {
            val label =
                when (trend) {
                    Trend.FLAT -> "Gerade"
                    Trend.FORTY_FIVE_UP -> "leicht steigend"
                    Trend.FORTY_FIVE_DOWN -> "leicht fallend"
                    Trend.SINGLE_UP -> "steigend"
                    Trend.SINGLE_DOWN -> "fallend"
                    Trend.DOUBLE_UP -> "stark steigend"
                    Trend.DOUBLE_DOWN -> "stark fallend"
                    else -> arrow.ifEmpty { MISSING }
                }
            return Fields(label, "Trend", trendIcon)
        }
        DELTA_AGE -> return Fields(deltaText, age)
        DELTA, DELTA_ONLY, DELTA_RING -> {
            val full = if (long && deltaValue != null) "$delta $unitText" else delta
            val limit = if (mmol) 10f / 18 else 10f
            val value = deltaValue?.let { if (mmol) (it / 18).toFloat() else it.roundToInt().toFloat() }
            val title =
                if (field == DELTA) {
                    if (long) {
                        "Delta"
                    } else {
                        unitText
                    }
                } else {
                    null
                }
            return Fields(
                if (field == DELTA_RING) null else styled(full, if (lost) NativeProgressColors.UNAVAILABLE else null, lost && deltaValue != null, delta.length),
                title,
                context.symbol(R.drawable.ic_delta),
                value,
                -limit,
                limit,
                if (lost) NativeProgressColors.UNAVAILABLE else NativeProgressColors.HIGH,
                "Delta $delta $unitText",
            )
        }
        AGE, AGE_ONLY, AGE_RING -> return Fields(
            if (field == AGE_RING) null else age,
            if (field == AGE) {
                if (long) {
                    "Zuletzt aktualisiert"
                } else {
                    "Alter"
                }
            } else {
                null
            },
            context.symbol(R.drawable.ic_clock),
            reading?.let { (now - it.measuredAtEpochMs) / MINUTE.toFloat() },
            0f,
            5f,
            NativeProgressColors.LOW,
            "Alter $age",
        )
        else -> Unit
    }
    val raw = reading?.valueMgDl
    val range =
        raw?.takeUnless { lost }?.let {
            (context.applicationContext as? ApexGlucoseRangeSource)?.apexGlucoseRange(it, now)
                ?: context.complicationCgmThresholds().classify(it)
        }
    val color =
        when {
            lost -> NativeProgressColors.UNAVAILABLE
            !variant.colored || raw == null -> null
            else -> (context.applicationContext as? ApexGlucoseRangeSource)?.glucoseInk(range) ?: NativeProgressColors.glucose(range)
        }
    val number = boundary?.label ?: reading?.let(TherapyDisplayFormatter::glucose) ?: MISSING
    val withTrend = field in setOf(GLUCOSE_TREND, GLUCOSE_TREND_UNIT, GLUCOSE_TREND_DELTA, GLUCOSE_TREND_AGE, GLUCOSE_TREND_DELTA_AGE, APEX)
    val details =
        long &&
            !(field == GLUCOSE_TREND && !variant.icon) ||
            field == GLUCOSE_TREND &&
            variant.icon &&
            variant.type == ComplicationType.RANGED_VALUE
    val full =
        when {
            boundary != null || raw == null -> number
            withTrend && !variant.icon -> "$number $arrow"
            details -> "$number $unitText"
            else -> number
        }
    val title =
        when {
            !variant.showTitle -> null
            field == APEX ->
                when (range) {
                    CgmRangeClass.VERY_LOW, CgmRangeClass.LOW -> "ApexGlucoseLow"
                    CgmRangeClass.VERY_HIGH, CgmRangeClass.HIGH -> "ApexGlucoseHigh"
                    CgmRangeClass.IN_RANGE -> "ApexGlucoseTarget"
                    null -> "ApexGlucoseUnavailable"
                }
            boundary != null || field == GLUCOSE_RING -> null
            field == GLUCOSE_DELTA || field == GLUCOSE_TREND_DELTA -> deltaText
            field == GLUCOSE_AGE || field == GLUCOSE_TREND_AGE -> age
            field == GLUCOSE_TREND_DELTA_AGE ->
                SpannableString("$delta \u00b7 $age").apply {
                    if (lost && deltaValue != null) {
                        setSpan(ForegroundColorSpan(NativeProgressColors.UNAVAILABLE), 0, delta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(StrikethroughSpan(), 0, delta.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            lost -> "Signalverlust"
            details -> "Glukose"
            else -> unitText
        }
    val icon =
        when {
            !variant.icon -> null
            withTrend -> trendIcon
            variant.type == ComplicationType.RANGED_VALUE -> TrendComplicationIcon.glucoseValueImage(context)
            else -> context.symbol(R.drawable.ic_complication_glucose)
        }
    val value = raw?.let { if (mmol) (it / 18).toFloat() else it.toFloat() }
    val text = if (field == GLUCOSE_RING) null else styled(full, color, lost && raw != null, number.length)
    return Fields(
        text,
        title,
        icon,
        value,
        if (mmol) 40f / 18 else 40f,
        if (mmol) 400f / 18 else 400f,
        color.takeIf { variant.colored },
        listOfNotNull("Glukose $number", unitText.takeIf { boundary == null }, arrow.takeIf { withTrend }, title, "Signalverlust".takeIf { lost }).joinToString(" "),
    )
}

private fun rangeFields(context: Context, variant: WearVariant, state: TherapyDisplayState?, now: Long): Fields {
    val field = variant.field
    val mmol = (state?.glucose?.displayUnit ?: DirectToWatchPreferences.glucoseUnit(context)) == GlucoseUnit.MMOL_L
    val unit = if (mmol) "mmol/L" else "mg/dL"
    val samples =
        state?.glucoseHistory.orEmpty().filter {
            it.measuredAtEpochMs in (now - 24 * 60 * MINUTE)..now && it.valueMgDl in 20.0..1000.0
        }

    fun percent(bounds: CgmThresholds): Float? =
        samples.takeIf { it.isNotEmpty() }?.let {
            it.count { sample -> sample.valueMgDl in bounds.lowMgDl..bounds.highMgDl } * 100f / it.size
        }

    fun boundsText(bounds: CgmThresholds): String {
        fun format(value: Double) = if (mmol) TherapyDisplayFormatter.glucose(value, GlucoseUnit.MMOL_L) else value.roundToInt().toString()
        return "${format(bounds.lowMgDl)}-${format(bounds.highMgDl)}"
    }

    fun label(value: Float?) = value?.let { "${it.toInt()}%" } ?: MISSING
    val standard = CgmThresholds.DEFAULT
    val tight = (context.applicationContext as? ComplicationGraphGuideSource)?.graphGuideThresholds(now) ?: context.complicationCgmThresholds()
    val tir = label(percent(standard))
    val titr = label(percent(tight))
    val first = "${boundsText(standard)}: $tir"
    val second = "${boundsText(tight)}: $titr"
    val icon = context.symbol(app.sugarlicious.uishared.R.drawable.ic_tir)
    return when (field) {
        TIR_FIRST -> Fields(first, second, icon)
        TITR_FIRST -> Fields(second, first, icon)
        TIR_SUMMARY -> Fields("TIR: $tir TITR: $titr", "Time in Range", icon)
        else -> {
            val bounds = if (field in setOf(TIR, TIR_PERCENT, TIR_RING)) standard else tight
            val value = percent(bounds)
            val title = if (field !in setOf(TIR, TITR)) null else boundsText(bounds) + if (variant.type == ComplicationType.LONG_TEXT) " $unit" else ""
            Fields(if (field in setOf(TIR_RING, TITR_RING)) null else label(value), title, icon, value, description = "${boundsText(bounds)} $unit ${label(value)}")
        }
    }
}

private fun dateFields(field: WearField, now: Long): Fields {
    val date = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
    val locale = Locale.getDefault()
    val name =
        when (field) {
            WEEKDAY_SYSTEM, WEEKDAY_SYSTEM_REVERSED -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
            WEEKDAY_CAPS, WEEKDAY_CAPS_REVERSED -> listOf("MON", "DIE", "MIT", "DON", "FRE", "SAM", "SON")[date.dayOfWeek.value - 1]
            MONTH_SYSTEM, MONTH_SYSTEM_REVERSED -> date.month.getDisplayName(TextStyle.SHORT, locale)
            else ->
                date.month
                    .getDisplayName(TextStyle.FULL, locale)
                    .take(3)
                    .uppercase(locale)
        }
    val day = date.dayOfMonth.toString()
    val red = styled(name, APPLE_RED)
    return if (field.name.endsWith("_REVERSED")) Fields(red, day) else Fields(day, red)
}
