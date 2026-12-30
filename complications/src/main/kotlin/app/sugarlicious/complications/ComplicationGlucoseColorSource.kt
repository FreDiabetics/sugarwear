package app.sugarlicious.complications

import app.sugarlicious.model.CgmRangeClass
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.uishared.WatchfaceGraphRangeInk

/** Optional host-provided semantic color; no dependency from providers back to the Wear UI. */
interface ComplicationGlucoseColorSource {
    fun outOfRangeGlucoseColor(valueMgDl: Double): Int?
}

/** Host-provided graph guides, independent of the display ranges used for sample colors. */
interface ComplicationGraphGuideSource {
    fun graphGuideThresholds(now: Long): CgmThresholds

    fun compactGraphInk(): WatchfaceGraphRangeInk =
        WatchfaceGraphRangeInk.compact(NativeProgressColors.LOW, NativeProgressColors.HIGH)
}

/** Supplies the active alarm limits to the dedicated ApeX glucose complication. */
interface ApexGlucoseRangeSource {
    fun apexGlucoseRange(valueMgDl: Double, now: Long): CgmRangeClass?

    fun glucoseInk(range: CgmRangeClass?): Int = NativeProgressColors.glucose(range)
}

// Native ranged-value colors. A watch face may override the ramp with its own theme.
internal object NativeProgressColors {
    const val LOW = 0xFFFF4137.toInt()
    const val TARGET = 0xFF14DC6F.toInt()
    const val HIGH = 0xFFFEBA18.toInt()
    const val UNAVAILABLE = 0xFF9E9E9E.toInt()
    const val IOB = 0xFF42B9E1.toInt()
    const val COB = 0xFFFD861D.toInt()

    fun glucose(range: CgmRangeClass?): Int =
        when (range) {
            CgmRangeClass.VERY_LOW, CgmRangeClass.LOW -> LOW
            CgmRangeClass.IN_RANGE -> TARGET
            CgmRangeClass.HIGH, CgmRangeClass.VERY_HIGH -> HIGH
            null -> UNAVAILABLE
        }
}
