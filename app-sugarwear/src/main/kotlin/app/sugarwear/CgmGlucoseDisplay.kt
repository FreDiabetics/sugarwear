package app.sugarwear

import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.model.TherapyDisplayFormatter
import java.util.Locale

internal const val CGM_GLUCOSE_FRACTION_TEXT_SCALE = 0.75f

internal val GlucoseUnit.label: String
    get() = if (this == GlucoseUnit.MMOL_L) "mmol/L" else "mg/dL"

internal fun cgmGlucoseNumber(valueMgDl: Double, unit: GlucoseUnit): String =
    if (valueMgDl.isFinite()) TherapyDisplayFormatter.glucose(valueMgDl, unit).replace('.', ',') else "—"

internal fun cgmGlucoseWithUnit(valueMgDl: Double, unit: GlucoseUnit): String =
    "${cgmGlucoseNumber(valueMgDl, unit)} ${unit.label}"

internal fun cgmGlucoseRateNumber(valueMgDlPerMinute: Double, unit: GlucoseUnit): String =
    if (unit == GlucoseUnit.MMOL_L) {
        String.format(Locale.GERMANY, "%.2f", valueMgDlPerMinute / 18.0)
    } else {
        String.format(Locale.GERMANY, "%.1f", valueMgDlPerMinute).removeSuffix(",0")
    }

internal fun cgmGlucoseInputMgDl(value: String, unit: GlucoseUnit): Double? =
    value.trim().replace(',', '.').toDoubleOrNull()?.takeIf(Double::isFinite)?.let {
        if (unit == GlucoseUnit.MMOL_L) it * 18.0 else it
    }
