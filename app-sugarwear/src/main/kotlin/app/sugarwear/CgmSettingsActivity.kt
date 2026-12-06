package app.sugarwear

import android.app.Application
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
import androidx.lifecycle.viewModelScope
import app.sugarlicious.uishared.AppReleaseInfo
import app.sugarlicious.uishared.WearCgmGraphScale
import app.sugarlicious.uishared.WearSettingsUi
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** The profile is the in-app navigation home, not a second set of settings. */
internal enum class CgmSettingsSection(
    val title: String,
    val summary: String,
) {
    ALARMS("Alarme", "Glukosealarme, Ruhemodi und Wiederholung"),
    IN_APP("In-App", "Glukose, Trend, Graph und Darstellung"),
    TILES("Tiles", "Glukose- und Graph-Tiles"),
    VIGIL("Vigil", "Watchface und dessen Unterkategorien"),
    PERMISSIONS("Berechtigungen", "Bluetooth, Benachrichtigungen und Systemzugriff"),
    ABOUT("Über", "SugarWear"),
}

@HiltViewModel
internal class CgmProfileAppearanceViewModel
    @Inject
    constructor(
        app: Application,
    ) : ViewModel() {
        private val worker = CgmSettingsWorker(viewModelScope, read = { CgmAppearanceStore(app).load() })
        val state = worker.state

        fun refresh() = worker.refresh()
    }

@dagger.hilt.android.AndroidEntryPoint
class CgmSettingsActivity : CgmSettingsHostActivity() {
    private val appearance by viewModels<CgmProfileAppearanceViewModel>()
    private val directSettings by lazy { CgmDirectToWatchSettingsStore(this) }
    private val navigation by viewModels<CgmSettingsNavigationViewModel>()
    private val aboutExpanded get() = navigation.state.value.aboutExpanded
    private var scrollView: ScrollView? = null
    private var renderedState: Pair<CgmAppearancePalette, Boolean>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(navigation.state, render = ::render)
        bindSettingsState(appearance.state, { old, new -> old.snapshot != new.snapshot || old.error != new.error }, waitForIdleBeforeClosing = false, render = ::render)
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
        val palette = checkNotNull(state.snapshot)
        val presentation = palette to aboutExpanded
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
                "ALARME" to listOf(CgmSettingsSection.ALARMS),
                "DARSTELLUNG" to listOf(CgmSettingsSection.IN_APP, CgmSettingsSection.TILES, CgmSettingsSection.VIGIL),
                "SYSTEM" to listOf(CgmSettingsSection.PERMISSIONS, CgmSettingsSection.ABOUT),
            )
        groups.forEach { (title, sections) ->
            root.addView(
                text(title, 9f, palette.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), true),
                cardParams(13),
            )
            val rows =
                sections.map { section ->
                    app.sugarlicious.uishared.WearSettingsUi
                        .navigationRow(
                            this,
                            section.title,
                            null,
                            palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
                            palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY),
                        ) {
                            if (section == CgmSettingsSection.ABOUT) {
                                navigation.toggleAbout()
                            } else {
                                openSection(section)
                            }
                        }.apply {
                            tag = "settings-category-" + section.name.lowercase()
                        }
                } + if (CgmSettingsSection.IN_APP in sections) listOf(diagramHeightRow(palette)) else emptyList()
            root.addView(
                app.sugarlicious.uishared.WearSettingsUi.navigationGroup(
                    this,
                    rows,
                    palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE),
                ),
                cardParams(5),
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
                        },
                        cardParams(10),
                    )
                    val changes = AppReleaseInfo.changes(AppReleaseInfo.Product.COLLECTOR)
                    if (changes.isNotEmpty()) {
                        addView(text(changes.joinToString("\n", prefix = "Neu\n") { "• $it" }, 9f, secondary), cardParams(12))
                    }
                },
                cardParams(6),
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
                CgmSettingsSection.IN_APP ->
                    Intent(this, CgmAppearanceActivity::class.java)
                        .putExtra(CgmAppearanceActivity.EXTRA_SCOPE, CgmAppearanceActivity.SCOPE_IN_APP)
                CgmSettingsSection.TILES ->
                    Intent(this, CgmAppearanceActivity::class.java)
                        .putExtra(CgmAppearanceActivity.EXTRA_SCOPE, CgmAppearanceActivity.SCOPE_TILES)
                CgmSettingsSection.VIGIL -> Intent(this, CgmDirectToWatchSettingsActivity::class.java)
                CgmSettingsSection.PERMISSIONS -> Intent(this, CgmPermissionsActivity::class.java)
                CgmSettingsSection.ABOUT -> return
            }
        startActivity(intent)
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            includeFontPadding = false
            textSize =
                app.sugarlicious.uishared.WearSettingsUi
                    .textSize(size)
            setTextColor(color)
            app.sugarlicious.uishared.SystemTypography
                .apply(this, bold)
        }

    private fun fullWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun cardParams(top: Int) = fullWidth().apply { topMargin = top.dp }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
}
