package app.sugarwear

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.uishared.AppReleaseInfo
import app.sugarlicious.uishared.WearCgmGraphScale
import app.sugarlicious.uishared.WearSettingsUi
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/** The profile is the in-app navigation home, not a second set of settings. */
internal enum class CgmSettingsSection(
    val title: String,
    val summary: String,
    val requiresSugarstyleMode: Boolean = false,
) {
    ALARMS("Alarme", "Glukosealarme, Ruhemodi und Wiederholung"),
    UNITS("Einheiten", "Glukoseeinheit"),
    APPEARANCE("Darstellung", "Hell oder Dunkel"),
    IN_APP("In-App", "Glukose, Trend, Graph und Darstellung", requiresSugarstyleMode = true),
    TILES("Tiles", "Glukose- und Graph-Tiles", requiresSugarstyleMode = true),
    VIGIL("Vigil", "Watchface und dessen Unterkategorien"),
    PERMISSIONS("Berechtigungen", "Bluetooth, Benachrichtigungen und Systemzugriff"),
    ABOUT("Über", "SugarWear"),
}

internal data class CgmProfileAppearance(
    val palette: CgmAppearancePalette,
    val sugarstyleModeEnabled: Boolean,
)

private const val SUGARSTYLE_MODE_ENABLED = "enabled"

private fun Context.sugarstylePreferences() = getSharedPreferences("sugarstyle", Context.MODE_PRIVATE)

internal fun Context.isSugarstyleModeEnabled(): Boolean = sugarstylePreferences().getBoolean(SUGARSTYLE_MODE_ENABLED, false)

@HiltViewModel
internal class CgmProfileAppearanceViewModel
    @Inject
    constructor(
        app: Application,
    ) : ViewModel() {
        private val preferences by lazy { app.sugarstylePreferences() }
        private val worker =
            CgmSettingsWorker(viewModelScope) {
                CgmProfileAppearance(CgmAppearanceStore(app).load(), app.isSugarstyleModeEnabled())
            }
        val state = worker.state
        private var versionTaps = 0

        fun refresh() = worker.refresh()

        fun tapVersion() {
            if (state.value.snapshot?.sugarstyleModeEnabled != false || versionTaps == SUGARSTYLE_UNLOCK_TAPS) return
            versionTaps++
            if (versionTaps == SUGARSTYLE_UNLOCK_TAPS) {
                worker.submit(
                    action = {
                        if (!preferences.commitSynchronously { putBoolean(SUGARSTYLE_MODE_ENABLED, true) }) {
                            throw IOException("Could not save Sugarstyle mode")
                        }
                    },
                    failed = { versionTaps = 0 },
                )
            }
        }

        private companion object {
            const val SUGARSTYLE_UNLOCK_TAPS = 15
        }
    }

@dagger.hilt.android.AndroidEntryPoint
class CgmSettingsActivity : CgmSettingsHostActivity() {
    private val appearance by viewModels<CgmProfileAppearanceViewModel>()
    private val directSettings by lazy { CgmDirectToWatchSettingsStore(this) }
    private val navigation by viewModels<CgmSettingsNavigationViewModel>()
    private val aboutExpanded get() = navigation.state.value.aboutExpanded
    private var scrollView: ScrollView? = null
    private var renderedState: Pair<CgmProfileAppearance, Boolean>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(navigation.state, render = ::render)
        bindSettingsState(appearance.state, { old, new -> old.snapshot != new.snapshot || old.error != new.error }, render = ::render)
        render()
    }

    override fun onResume() {
        super.onResume()
        appearance.refresh()
    }

    private fun render() {
        val state = appearance.state.value
        if (!settingsReady(state, appearance::refresh)) {
            renderedState = null
            return
        }
        val snapshot = checkNotNull(state.snapshot)
        val palette = snapshot.palette
        val presentation = snapshot to aboutExpanded
        if (renderedState == presentation) return
        renderedState = presentation
        val background = palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND)
        applyCgmSystemChrome(window, background)
        val restoreScrollY = scrollView?.scrollY ?: 0
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                app.sugarlicious.uishared.WearSettingsUi
                    .pagePadding(this)
                setBackgroundColor(background)
                addView(cgmSettingsHeader("Profil", palette), fullWidth())
            }

        val groups =
            listOf(
                listOf(CgmSettingsSection.ALARMS),
                listOf(CgmSettingsSection.UNITS, CgmSettingsSection.APPEARANCE, CgmSettingsSection.IN_APP, CgmSettingsSection.TILES, CgmSettingsSection.VIGIL),
                listOf(CgmSettingsSection.PERMISSIONS, CgmSettingsSection.ABOUT),
            )
        groups.forEach { sections ->
            val rows =
                sections
                    .filter { snapshot.sugarstyleModeEnabled || !it.requiresSugarstyleMode }
                    .map { section ->
                        WearSettingsUi
                            .navigationRow(
                                this,
                                section.title,
                                if (section.requiresSugarstyleMode) getString(R.string.cgm_sugarstyle_mode) else null,
                                palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
                                palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY),
                            ) {
                                when (section) {
                                    CgmSettingsSection.ABOUT -> navigation.toggleAbout()
                                    CgmSettingsSection.UNITS -> showUnits(palette)
                                    else -> openSection(section)
                                }
                            }.apply {
                                tag = "settings-category-" + section.name.lowercase()
                            }
                    }
            val groupRows = if (CgmSettingsSection.UNITS in sections) listOf(diagramHeightRow(palette)) + rows else rows
            groupRows.forEach { row -> row.setPaddingRelative(row.paddingStart, 8.dp, row.paddingEnd, 8.dp) }
            root.addView(
                WearSettingsUi.navigationGroup(
                    this,
                    groupRows,
                    palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE),
                ),
                cardParams(4),
            )
        }
        if (aboutExpanded) {
            root.addView(
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(13.dp, 16.dp, 13.dp, 12.dp)
                    this.background =
                        GradientDrawable().apply {
                            setColor(palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE))
                            cornerRadius = 22.dp.toFloat()
                        }
                    addView(
                        ImageView(context).apply {
                            tag = "about-wordmark"
                            setImageResource(R.drawable.sugarwear_wordmark)
                            adjustViewBounds = true
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = getString(R.string.app_name)
                        },
                        fullWidth(),
                    )
                    val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
                    addView(
                        text(
                            getString(R.string.cgm_about_version, AppReleaseInfo.version(context)),
                            9f,
                            secondary,
                        ).apply {
                            tag = "about-version"
                            gravity = Gravity.CENTER
                            if (!snapshot.sugarstyleModeEnabled) {
                                setOnClickListener { appearance.tapVersion() }
                                isFocusable = true
                            }
                        },
                        cardParams(10),
                    )
                    val changes = AppReleaseInfo.changes(AppReleaseInfo.Product.COLLECTOR)
                    if (changes.isNotEmpty()) {
                        addView(text(changes.joinToString("\n", prefix = "Neu\n") { "• $it" }, 9f, secondary), cardParams(12))
                    }
                },
                cardParams(4),
            )
        }
        scrollView =
            CgmEdgeFadeScrollView(this)
                .apply {
                    isFillViewport = true
                    setBackgroundColor(background)
                    addView(root)
                    viewTreeObserver.addOnPreDrawListener(
                        object : ViewTreeObserver.OnPreDrawListener {
                            override fun onPreDraw(): Boolean {
                                viewTreeObserver.removeOnPreDrawListener(this)
                                val maxScroll = (root.measuredHeight - height).coerceAtLeast(0)
                                scrollTo(0, restoreScrollY.coerceAtMost(maxScroll))
                                return true
                            }
                        },
                    )
                }.applyCgmEdgeFade()
        showSettingsView(checkNotNull(scrollView), palette)
    }

    private fun diagramHeightRow(palette: CgmAppearancePalette): LinearLayout {
        val title = getString(R.string.cgm_graph_maximum_title)
        val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
        val secondary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
        return WearSettingsUi.navigationRow(this, title, null, primary, secondary) {
            val surface = palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
            val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
            val unit = directSettings.glucoseUnit()
            val selected = directSettings.graphMaximumMgDl()
            val options = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val dialog = showCgmSettingsDialog(title, options)
            WearCgmGraphScale.maximumOptionsMgDl.forEach { option ->
                options.addView(
                    WearSettingsUi
                        .choice(this, cgmGraphGlucoseLabel(this, option, unit), option == selected, accent, surface) {
                            if (option != selected) directSettings.saveGraphMaximumMgDl(option)
                            dialog.dismiss()
                        }.apply { setTextColor(primary) },
                )
            }
        }
    }

    private fun openSection(section: CgmSettingsSection) {
        val intent =
            when (section) {
                CgmSettingsSection.ALARMS -> Intent(this, CgmAlarmSettingsActivity::class.java)
                CgmSettingsSection.APPEARANCE ->
                    Intent(this, CgmAppearanceActivity::class.java).putExtra(CgmAppearanceActivity.EXTRA_SCOPE, CgmAppearanceActivity.SCOPE_THEME)
                CgmSettingsSection.IN_APP ->
                    Intent(this, CgmAppearanceActivity::class.java)
                        .putExtra(CgmAppearanceActivity.EXTRA_SCOPE, CgmAppearanceActivity.SCOPE_IN_APP)
                CgmSettingsSection.TILES ->
                    Intent(this, CgmAppearanceActivity::class.java)
                        .putExtra(CgmAppearanceActivity.EXTRA_SCOPE, CgmAppearanceActivity.SCOPE_TILES)
                CgmSettingsSection.VIGIL -> Intent(this, CgmDirectToWatchSettingsActivity::class.java)
                CgmSettingsSection.PERMISSIONS -> Intent(this, CgmPermissionsActivity::class.java)
                CgmSettingsSection.ABOUT, CgmSettingsSection.UNITS -> return
            }
        startActivity(intent)
    }

    private fun showUnits(palette: CgmAppearancePalette) {
        val selected = directSettings.glucoseUnit()
        val options = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dialog = showCgmSettingsDialog(CgmSettingsSection.UNITS.title, options)
        val accent = palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY)
        val surface = palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)
        val primary = palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)
        GlucoseUnit.entries.forEach { unit ->
            options.addView(
                WearSettingsUi
                    .choice(this, unit.label, unit == selected, accent, surface) {
                        if (unit != selected) {
                            lifecycleScope.launch(Dispatchers.IO) { directSettings.saveGlucoseUnit(unit) }
                        }
                        dialog.dismiss()
                    }.apply { setTextColor(primary) },
            )
        }
    }

    private fun text(value: String, size: Float, color: Int): TextView =
        TextView(this).apply {
            text = value
            includeFontPadding = false
            textSize =
                app.sugarlicious.uishared.WearSettingsUi
                    .textSize(size)
            setTextColor(color)
            app.sugarlicious.uishared.SystemTypography
                .apply(this, false)
        }

    private fun fullWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun cardParams(top: Int) = fullWidth().apply { topMargin = top.dp }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
