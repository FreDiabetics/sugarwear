package app.sugarwear

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.widget.LinearLayout
import app.sugarlicious.model.AppearanceMode
import app.sugarlicious.uishared.WearSettingsUi
import kotlin.math.roundToInt

internal fun cgmMenuInsetDp(config: Configuration): Int {
    if (!config.isScreenRound) return 12
    if (Build.VERSION.SDK_INT >= 37) return 6
    val width = config.screenWidthDp.takeIf { it > 0 } ?: 192
    return (width * 0.085f).roundToInt().coerceIn(16, 28)
}

internal fun LinearLayout.applyCgmMenuPadding() {
    WearSettingsUi.pagePadding(this)
    val horizontal = WearSettingsUi.dp(context, cgmMenuInsetDp(resources.configuration))
    setPadding(horizontal, paddingTop, horizontal, paddingBottom)
}

internal fun cgmMenuGroup(context: Context, rows: List<View>, surface: Int): LinearLayout {
    if (Build.VERSION.SDK_INT >= 37 && context.resources.configuration.isScreenRound) {
        val vertical = WearSettingsUi.dp(context, 8)
        rows.forEach { row ->
            row.setPaddingRelative(row.paddingStart, vertical, row.paddingEnd, vertical)
        }
    }
    return WearSettingsUi.navigationGroup(context, rows, surface)
}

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
