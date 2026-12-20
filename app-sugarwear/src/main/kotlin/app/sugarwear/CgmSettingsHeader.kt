package app.sugarwear

import android.app.Activity
import android.widget.LinearLayout
import app.sugarlicious.model.AppearanceMode

internal const val SUGARWEAR_SYSTEM_ACCENT_ARGB = 0xFFB7D9A5.toInt()

internal val CgmAppearancePalette.settingsHeadingArgb: Int
    get() = settingsArgb(CgmAppearanceRole.MENU_PRIMARY)

internal fun Activity.cgmSettingsHeader(
    title: String,
    palette: CgmAppearancePalette,
): LinearLayout =
    app.sugarlicious.uishared.WearSettingsUi
        .pageHeader(this, title, palette.settingsHeadingArgb)

/** Menu chrome stays legible while the edited display palette retains its saved colors. */
internal fun CgmAppearancePalette.settingsArgb(role: CgmAppearanceRole): Int {
    if (mode == AppearanceMode.LIGHT) return argb(role)
    return when (role) {
        CgmAppearanceRole.MENU_BACKGROUND -> app.sugarlicious.uishared.WearSettingsUi.MENU_BACKGROUND
        CgmAppearanceRole.MENU_SURFACE -> app.sugarlicious.uishared.WearSettingsUi.MENU_SURFACE
        CgmAppearanceRole.MENU_TEXT_PRIMARY -> app.sugarlicious.uishared.WearSettingsUi.MENU_TEXT
        CgmAppearanceRole.MENU_TEXT_SECONDARY -> app.sugarlicious.uishared.WearSettingsUi.MENU_SECONDARY
        CgmAppearanceRole.MENU_PRIMARY -> SUGARWEAR_SYSTEM_ACCENT_ARGB
        CgmAppearanceRole.MENU_BORDER -> android.graphics.Color.TRANSPARENT
        else -> argb(role)
    }
}
