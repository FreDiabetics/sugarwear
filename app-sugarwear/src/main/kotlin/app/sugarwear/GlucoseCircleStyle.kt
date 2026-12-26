package app.sugarwear

import android.graphics.Color
import app.sugarlicious.model.AppearanceMode

internal enum class CirclePart(
    val title: String,
) {
    BACKGROUND("Hintergrund"),
    RING("Ring"),
    SEGMENT("Trendsegment"),
    ARROW("Pfeil"),
    TRIANGLE("Dreieck"),
    VALUE("Glukosewert"),
    UNIT("Einheit"),
}

/** Dimensions and offsets use the same 126 dp reference circle on every surface. */
internal enum class CircleControl(
    val part: CirclePart,
    val title: String,
    val default: Int,
    val range: IntRange? = null,
    val suffix: String = " %",
) {
    STATIC(CirclePart.BACKGROUND, "Statische Farbe", 0, 0..1),
    STATIC_COLOR(CirclePart.BACKGROUND, "Statisch", 0xFF202020.toInt()),
    TARGET(CirclePart.BACKGROUND, "Im Zielbereich", 0xFF202020.toInt()),
    LOW(CirclePart.BACKGROUND, "Tief", 0xFFFF5C69.toInt()),
    HIGH(CirclePart.BACKGROUND, "Hoch", 0xFFFFD040.toInt()),
    FILL_SIZE(CirclePart.BACKGROUND, "Durchmesser", 100, 60..100),
    RING_COLOR(CirclePart.RING, "Farbe", 0xFF202020.toInt()),
    RING_SIZE(CirclePart.RING, "Durchmesser", 100, 75..100),
    RING_WIDTH(CirclePart.RING, "Dicke", 6, 1..16, " dp"),
    SEGMENT_COLOR(CirclePart.SEGMENT, "Farbe", Color.WHITE),
    SEGMENT_WIDTH(CirclePart.SEGMENT, "Dicke", 10, 4..16, " dp"),
    SEGMENT_LENGTH(CirclePart.SEGMENT, "Winkel", 40, 20..120, "°"),
    SEGMENT_GAP(CirclePart.SEGMENT, "Abstand zum Ring", 4, 0..14, " dp"),
    SEGMENT_ROTATION(CirclePart.SEGMENT, "Drehung", 0, -180..180, "°"),
    ARROW_COLOR(CirclePart.ARROW, "Farbe", Color.WHITE),
    ARROW_HEIGHT(CirclePart.ARROW, "Höhe", 100, 65..130),
    ARROW_WIDTH(CirclePart.ARROW, "Breite", 100, 50..135),
    ARROW_POSITION(CirclePart.ARROW, "Abstand", 0, -3..5, " dp"),
    ARROW_ROUNDING(CirclePart.ARROW, "Rundung", 35, 0..50),
    TRIANGLE_COLOR(CirclePart.TRIANGLE, "Farbe", Color.BLACK),
    TRIANGLE_SIZE(CirclePart.TRIANGLE, "Größe", 100, 0..110),
    TRIANGLE_POSITION(CirclePart.TRIANGLE, "Abstand", 0, -3..3, " dp"),
    VALUE_COLOR(CirclePart.VALUE, "Farbe", Color.WHITE),
    VALUE_X(CirclePart.VALUE, "Horizontal", 0, -28..28, " dp"),
    VALUE_Y(CirclePart.VALUE, "Vertikal", 0, -28..28, " dp"),
    UNIT_COLOR(CirclePart.UNIT, "Farbe", 0xFFAAAAAA.toInt()),
    UNIT_SIZE(CirclePart.UNIT, "Schriftgröße", 100, 50..200),
    UNIT_X(CirclePart.UNIT, "Horizontal", 0, -28..28, " dp"),
    UNIT_Y(CirclePart.UNIT, "Vertikal", 0, -28..28, " dp"),
    ;

    fun defaultColor(palette: CgmAppearancePalette): Int =
        when (this) {
            LOW -> palette.argb(CgmAppearanceRole.GLUCOSE_LOW)
            HIGH -> palette.argb(CgmAppearanceRole.GLUCOSE_HIGH)
            TARGET, STATIC_COLOR, RING_COLOR -> CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb
            SEGMENT_COLOR, ARROW_COLOR -> if (palette.mode == AppearanceMode.LIGHT) palette.argb(CgmAppearanceRole.GLUCOSE_TREND) else default
            TRIANGLE_COLOR -> if (palette.mode == AppearanceMode.LIGHT) palette.argb(CgmAppearanceRole.MENU_BACKGROUND) else default
            UNIT_COLOR -> overviewGlucoseInkColor(CgmAppearanceRole.GRAPH_BACKGROUND.defaultArgb)
            else -> default
        }
}

internal data class GlucoseCircleStyle(
    val values: Map<CircleControl, Int> = emptyMap(),
) {
    operator fun get(control: CircleControl): Int = values[control] ?: control.default

    fun color(control: CircleControl, fallback: Int): Int = values[control] ?: fallback

    fun fill(range: CircleControl?, fallback: Int?): Int? {
        if (range == null) return fallback
        return if (get(CircleControl.STATIC) == 1) get(CircleControl.STATIC_COLOR) else values[range] ?: fallback
    }
}
