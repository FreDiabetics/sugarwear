package app.sugarwear

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.viewModels
import app.sugarlicious.model.AppearanceControlContract
import app.sugarlicious.model.AppearanceMode
import app.sugarlicious.model.AppearanceTerminology
import app.sugarlicious.model.GlucoseTrendSizing
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.protocol.WatchGraphColors
import app.sugarlicious.uishared.SharedColorEditor
import app.sugarlicious.uishared.SharedNumberEditor
import kotlin.math.roundToInt

@dagger.hilt.android.AndroidEntryPoint
class CgmDirectToWatchSettingsActivity : CgmSettingsComposeActivity() {
    private val navigation by viewModels<CgmSettingsNavigationViewModel>()
    private val settings by viewModels<CgmVigilSettingsViewModel>()
    private val appearance by viewModels<CgmAppearanceSettingsViewModel>()
    private val mode get() = checkNotNull(settings.state.value.snapshot).activeMode
    private lateinit var scrollView: ScrollView
    private lateinit var pageRoot: LinearLayout
    private var selectedCategory: String?
        get() = navigation.state.value.category
        set(value) = navigation.selectCategory(value)
    private val categoryTitles = linkedSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bindSettingsState(navigation.state, render = ::render)
        bindSettingsState(settings.state, { old, new -> old.snapshot != new.snapshot || old.error != new.error }, render = ::render)
        bindSettingsState(appearance.state, { old, new -> old.snapshot != new.snapshot || old.error != new.error }, render = ::render)

        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    navigateBack()
                }
            },
        )
        selectedCategory = savedInstanceState?.getString("settings-category")
        pageRoot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollView =
            CgmEdgeFadeScrollView(this)
                .apply {
                    isFillViewport = true
                    addView(pageRoot)
                }.applyCgmEdgeFade()
        showSettingsView(scrollView)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("settings-category", selectedCategory)
    }

    private fun render() {
        if (!settingsReady(settings.state.value, settings::refresh)) return
        if (!settingsReady(appearance.state.value, appearance::refresh)) return
        showSettingsView(scrollView)
        val restoreScrollY = scrollView.scrollY
        categoryTitles.clear()
        val palette = appearance.load(mode)
        var root =
            pageRoot.apply {
                removeAllViews()
                orientation = LinearLayout.VERTICAL
                app.sugarlicious.uishared.WearSettingsUi
                    .pagePadding(this)
                setBackgroundColor(palette.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND))
            }
        root.addView(topBar(palette))
        if (selectedCategory != null) root.addView(modeSelector(palette), params(8))

        root = elementCard("Glukose", palette)
        val glucoseCard = root
        root.addView(glucoseUnitRow(settings.glucoseUnit(), palette), params(5))
        root.addView(
            toggle("Zuckerwert fett", settings.glucoseBold(), palette) {
                settings.saveGlucoseBold(it)
            },
            params(5),
        )
        root = elementCard("Delta und Einheit", palette)
        root.addView(
            colorRow(AppearanceTerminology.DELTA_UNIT, settings.deltaUnitColor(mode), palette, if (mode == AppearanceMode.LIGHT) 0xFF666666.toInt() else 0xFFA8A8BA.toInt()) {
                settings.saveDeltaUnitColor(mode, it)
            },
            params(5),
        )
        root = elementCard("Alter und Skala", palette)
        root.addView(
            slider("Größe", 75, 150, settings.statusSizePercent(), palette, { "Größe · $it %" }) {
                settings.saveStatusSizePercent(it)
            },
            params(5),
        )
        root.addView(toggle("Fett", settings.statusBold(), palette, settings::saveStatusBold), params(5))
        root = elementCard("Uhrzeit", palette)
        root.addView(
            slider("Größe", 75, 450, settings.clockSizePercent(), palette, { "Größe · $it %" }) {
                settings.saveClockSizePercent(it)
            },
            params(5),
        )
        root.addView(colorRow("Farbe", settings.clockColor(), palette, 0xFFA8A8BA.toInt(), settings::saveClockColor), params(5))
        root.addView(toggle("Fett", settings.clockBold(), palette, settings::saveClockBold), params(5))
        val thresholds = settings.thresholds()
        root = glucoseCard
        section(root, "Zielbereich", palette)
        root.addView(numericThresholdRow("Tief", thresholds.lowMgDl, isHigh = false, palette), params(5))
        root.addView(numericThresholdRow("Hoch", thresholds.highMgDl, isHigh = true, palette), params(5))

        root = elementCard("Graph", palette)
        section(root, "Zeitskala", palette)
        root.addView(choiceRow(settings.graphHours(), palette), params(5))
        root.addView(
            toggle("Vigil · Skalengröße anpassen", settings.scaleSizeEnabled(), palette) {
                settings.saveScaleSizeEnabled(it)
                render()
            },
            params(5),
        )
        if (settings.scaleSizeEnabled()) {
            root.addView(
                slider("Skalengröße", 50, 120, settings.scaleSizePercent(), palette, { "Skalengröße · $it %" }) {
                    settings.saveScaleSizePercent(it)
                },
                params(5),
            )
        }
        val graphStyle = settings.graphStyle()
        root.addView(
            toggle("Skalenmaximum anzeigen", graphStyle.maximumScaleEnabled, palette) {
                settings.saveGraphStyle(settings.graphStyle().copy(maximumScaleEnabled = it))
            },
            params(5),
        )
        section(root, "GRAPH · PUNKTE", palette)
        root.addView(
            slider("Punktgröße", 15, 60, (graphStyle.dotRadiusDp * 10).roundToInt(), palette, { "Punktgröße · ${it / 10f} dp" }) {
                settings.saveGraphStyle(settings.graphStyle().copy(dotRadiusDp = it / 10f))
            },
            params(5),
        )
        root.addView(
            toggle(AppearanceTerminology.GRAPH_HISTORICAL_DOT_OUTLINE, graphStyle.historicalDotOutlineEnabled, palette) {
                settings.saveGraphStyle(settings.graphStyle().copy(historicalDotOutlineEnabled = it))
            },
            params(5),
        )
        root.addView(
            slider(
                AppearanceTerminology.GRAPH_HISTORICAL_DOT_OUTLINE_WIDTH,
                25,
                300,
                (graphStyle.historicalDotOutlineWidthDp * 100).roundToInt(),
                palette,
                { "Konturbreite · ${it / 100f} dp" },
            ) {
                settings.saveGraphStyle(
                    settings.graphStyle().copy(
                        historicalDotOutlineWidthDp =
                            AppearanceControlContract.quantizeDotOutlineWidth(it / 100f),
                    ),
                )
            },
            params(5),
        )
        root.addView(
            slider(AppearanceTerminology.GRAPH_CURRENT_DOT_OUTLINE_WIDTH, 25, 300, (graphStyle.currentDotOutlineWidthDp * 100).roundToInt(), palette, { "Aktuell · ${it / 100f} dp" }) {
                settings.saveGraphStyle(
                    settings.graphStyle().copy(
                        currentDotOutlineWidthDp =
                            AppearanceControlContract.quantizeDotOutlineWidth(it / 100f),
                    ),
                )
            },
            params(5),
        )
        root.addView(
            slider("Eckenrundung", 0, 400, (graphStyle.cornerRadiusDp * 10).roundToInt(), palette, { "Eckenrundung · ${it / 10f} dp" }) {
                settings.saveGraphStyle(settings.graphStyle().copy(cornerRadiusDp = it / 10f))
            },
            params(5),
        )
        root.addView(
            toggle("Graphkontur", graphStyle.borderEnabled, palette) {
                settings.saveGraphStyle(settings.graphStyle().copy(borderEnabled = it))
            },
            params(5),
        )
        root.addView(
            toggle("Zeitachsenskala", graphStyle.timeAxisEnabled, palette) {
                settings.saveGraphStyle(settings.graphStyle().copy(timeAxisEnabled = it))
            },
            params(5),
        )
        root.addView(
            slider("Skalenbereich", 0, 100, graphStyle.scaleLaneOpacityPercent, palette, { "Skalenbereich · $it %" }) {
                settings.saveGraphStyle(settings.graphStyle().copy(scaleLaneOpacityPercent = it))
            },
            params(5),
        )
        val colors = settings.graphColors()
        section(root, "GRAPH · FARBEN", palette)
        graphColorRows(root, colors, palette)
        root.addView(
            button("GRAPH ZURÜCKSETZEN", palette) {
                settings.resetGraph()
                render()
            },
            params(8),
        )

        val trend = settings.trendStyle(mode)
        root = elementCard("Trendpfeil", palette)
        root.addView(
            slider("Größe", GlucoseTrendSizing.MIN_SCALE_PERCENT, GlucoseTrendSizing.MAX_SCALE_PERCENT, trend.sizePercent, palette, {
                "Größe · $it %"
            }) {
                settings.saveTrendStyle(mode, settings.trendStyle(mode).copy(sizePercent = it))
            },
            params(5),
        )
        root.addView(
            colorRow(
                "Füllfarbe",
                trend.fillColor,
                palette,
                app.sugarlicious.model.TrendArrowStyle
                    .defaults(mode, 0xFFFFFFFF.toInt())
                    .fillColor,
            ) { value -> settings.saveTrendStyle(mode, settings.trendStyle(mode).copy(fillColor = value)) },
            params(5),
        )
        root.addView(
            toggle("Kontur", trend.outlineEnabled, palette) {
                settings.saveTrendStyle(mode, settings.trendStyle(mode).copy(outlineEnabled = it))
            },
            params(5),
        )
        root.addView(
            colorRow(
                "Konturfarbe",
                trend.outlineColor,
                palette,
                app.sugarlicious.model.TrendArrowStyle
                    .defaults(mode, 0xFFFFFFFF.toInt())
                    .outlineColor,
            ) { value -> settings.saveTrendStyle(mode, settings.trendStyle(mode).copy(outlineColor = value)) },
            params(5),
        )
        root.addView(
            slider("Konturdicke", 25, 400, (trend.outlineThicknessDp * 100).roundToInt(), palette, { "Konturdicke · ${it / 100f} dp" }) {
                settings.saveTrendStyle(mode, settings.trendStyle(mode).copy(outlineThicknessDp = it / 100f))
            },
            params(5),
        )
        root.addView(
            slider("Deckkraft", 0, 100, (trend.alpha * 100).roundToInt(), palette, { "Deckkraft · $it %" }) {
                settings.saveTrendStyle(mode, settings.trendStyle(mode).copy(alpha = it / 100f))
            },
            params(5),
        )
        root.addView(
            button("Trendpfeil zurücksetzen", palette) {
                settings.resetTrendStyle(mode)
                render()
            },
            params(8),
        )

        addCategoryNavigation(palette)
        restoreScrollPosition(restoreScrollY)
    }

    private fun elementCard(title: String, palette: CgmAppearancePalette): LinearLayout =
        app.sugarlicious.uishared.WearSettingsUi.elementCard(this, title, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE), palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY)).also {
            categoryTitles += title
            if (selectedCategory == title) pageRoot.addView(it, params(10))
        }

    private fun graphColorRows(
        root: LinearLayout,
        c: WatchGraphColors,
        p: CgmAppearancePalette,
    ) {
        val defaults =
            app.sugarlicious.protocol.DirectToWatchGraphColorDefaults
                .create()

        fun add(
            title: String,
            value: Int,
            defaultColor: Int,
            update: (WatchGraphColors, Int) -> WatchGraphColors,
        ) = root.addView(colorRow(title, value, p, defaultColor) { settings.saveGraphColors(update(settings.graphColors(), it)) }, params(5))
        add("Hintergrund", c.graphBackground, defaults.graphBackground) { x, v -> x.copy(graphBackground = v) }
        add("LOW-Bereich", c.rangeLow, defaults.rangeLow) { x, v -> x.copy(rangeLow = v) }
        add("Zielbereich", c.rangeInRange, defaults.rangeInRange) { x, v -> x.copy(rangeInRange = v) }
        add("HIGH-Bereich", c.rangeHigh, defaults.rangeHigh) { x, v -> x.copy(rangeHigh = v) }
        add("LOW-Punkte", c.cgmLow, defaults.cgmLow) { x, v -> x.copy(cgmLow = v) }
        add("IN-RANGE-Punkte", c.cgmInRange, defaults.cgmInRange) { x, v -> x.copy(cgmInRange = v) }
        add("HIGH-Punkte", c.cgmHigh, defaults.cgmHigh) { x, v -> x.copy(cgmHigh = v) }
        add("Punktkontur", c.outline, defaults.outline) { x, v -> x.copy(outline = v) }
        add("HIGH-Linie", c.highLine, defaults.highLine) { x, v -> x.copy(highLine = v) }
        add("LOW-Linie", c.lowLine, defaults.lowLine) { x, v -> x.copy(lowLine = v) }
        add("Achsentext", c.axisLabel, defaults.axisLabel) { x, v -> x.copy(axisLabel = v) }
        add("Achsenmarken", c.axisTick, defaults.axisTick) { x, v -> x.copy(axisTick = v) }
        add("Jetzt-Linie", c.nowLine, defaults.nowLine) { x, v -> x.copy(nowLine = v) }
        add("Graph-Trennlinie", c.divider, defaults.divider) { x, v -> x.copy(divider = v) }
        add("Graphkontur", c.border, defaults.border) { x, v -> x.copy(border = v) }
        add("Zielwert", c.targetValue, defaults.targetValue) { x, v -> x.copy(targetValue = v) }
        add("Signalverlust", c.signalLoss, defaults.signalLoss) { x, v -> x.copy(signalLoss = v) }
    }

    private fun addCategoryNavigation(palette: CgmAppearancePalette) {
        if (selectedCategory != null) return
        val rows =
            categoryTitles.map { title ->
                app.sugarlicious.uishared.WearSettingsUi
                    .navigationRow(
                        this,
                        title,
                        null,
                        palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
                        palette.settingsArgb(CgmAppearanceRole.MENU_TEXT_SECONDARY),
                    ) {
                        selectedCategory = title
                        scrollView.scrollTo(0, 0)
                        render()
                    }.apply { tag = "settings-element-$title" }
            }
        rows.chunked(4).forEach { group ->
            pageRoot.addView(
                app.sugarlicious.uishared.WearSettingsUi
                    .navigationGroup(this, group, palette.settingsArgb(CgmAppearanceRole.MENU_SURFACE)),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 12.dp },
            )
        }
    }

    private fun navigateBack() {
        if (selectedCategory == null) {
            finish()
        } else {
            selectedCategory = null
            scrollView.scrollTo(0, 0)
            render()
        }
    }

    private fun topBar(p: CgmAppearancePalette) = cgmSettingsHeader(selectedCategory ?: "Vigil", p)

    private fun restoreScrollPosition(scrollY: Int) {
        val scheduledScrollY = scrollView.scrollY
        scrollView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    scrollView.viewTreeObserver.removeOnPreDrawListener(this)
                    val maxScroll = (pageRoot.measuredHeight - scrollView.height).coerceAtLeast(0)
                    if (scrollView.scrollY == scheduledScrollY) scrollView.scrollTo(0, scrollY.coerceAtMost(maxScroll))
                    return true
                }
            },
        )
    }

    private fun modeSelector(p: CgmAppearancePalette) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            listOf(AppearanceMode.LIGHT to "Hell", AppearanceMode.DARK to "Dunkel").forEach { (value, title) ->
                addView(
                    app.sugarlicious.uishared.WearSettingsUi.choice(this@CgmDirectToWatchSettingsActivity, title, mode == value, p.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), p.settingsArgb(CgmAppearanceRole.MENU_SURFACE)) {
                        settings.saveActiveAppearanceMode(value)
                        render()
                    },
                )
            }
        }

    private fun choiceRow(current: Int, p: CgmAppearancePalette) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            CgmDirectToWatchSettingsStore.HOUR_OPTIONS.forEach { hour ->
                addView(
                    app.sugarlicious.uishared.WearSettingsUi
                        .choice(this@CgmDirectToWatchSettingsActivity, "${hour}h", hour == current, p.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), p.settingsArgb(CgmAppearanceRole.MENU_SURFACE)) {
                            settings.saveGraphHours(hour)
                            render()
                        }.apply { tag = hour },
                )
            }
        }

    private fun glucoseUnitRow(current: GlucoseUnit, p: CgmAppearancePalette) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            listOf(GlucoseUnit.MG_DL to "mg/dL", GlucoseUnit.MMOL_L to "mmol/L").forEach { (unit, title) ->
                addView(
                    app.sugarlicious.uishared.WearSettingsUi
                        .choice(this@CgmDirectToWatchSettingsActivity, title, current == unit, p.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), p.settingsArgb(CgmAppearanceRole.MENU_SURFACE)) {
                            settings.saveGlucoseUnit(unit)
                            render()
                        }.apply { tag = unit },
                )
            }
        }

    private fun formatThreshold(
        valueMgDl: Int,
        unit: GlucoseUnit,
    ): String =
        if (unit == GlucoseUnit.MMOL_L) {
            String.format(java.util.Locale.GERMANY, "%.1f mmol/L", valueMgDl / 18.0)
        } else {
            "$valueMgDl mg/dL"
        }

    private fun numericThresholdRow(
        title: String,
        valueMgDl: Double,
        isHigh: Boolean,
        p: CgmAppearancePalette,
    ) = button("$title · ${formatThreshold(valueMgDl.roundToInt(), settings.glucoseUnit())}", p) {
        showTargetThresholdEditor(title, valueMgDl, isHigh)
    }.apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(12.dp, 0, 12.dp, 0)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showTargetThresholdEditor(
        title: String,
        currentMgDl: Double,
        isHigh: Boolean,
    ) {
        val restoreScrollY = scrollView.scrollY
        val unit = settings.glucoseUnit()
        val shown =
            if (unit ==
                GlucoseUnit.MMOL_L
            ) {
                String.format(java.util.Locale.US, "%.1f", currentMgDl / 18.0)
            } else {
                currentMgDl.roundToInt().toString()
            }

        fun updated(text: String): app.sugarlicious.model.CgmThresholds? {
            val entered = text.trim().replace(',', '.').toDoubleOrNull()
            val mgDl = entered?.let { if (unit == GlucoseUnit.MMOL_L) it * 18.0 else it }
            val current = settings.thresholds()
            return mgDl
                ?.let { if (isHigh) current.copy(highMgDl = it) else current.copy(lowMgDl = it) }
                ?.takeIf { it.isValid && it.lowMgDl >= 40.0 && it.veryHighMgDl <= 400.0 }
        }
        SharedNumberEditor.showText(
            activity = this,
            title = "Zielbereich · $title",
            current = shown,
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
            validate = { text ->
                if (updated(text) == null) {
                    if (isHigh) "Muss über dem Tief-Wert liegen" else "Muss unter dem Hoch-Wert liegen"
                } else {
                    null
                }
            },
            onValue = { text ->
                updated(text)?.let {
                    settings.saveThresholds(it)
                    render()
                }
            },
            onDismiss = { restoreScrollPosition(restoreScrollY) },
        )
    }

    // This listener only arbitrates parent scrolling and returns false, so the
    // native SeekBar retains its own click and accessibility semantics.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun slider(
        title: String,
        min: Int,
        max: Int,
        initial: Int,
        p: CgmAppearancePalette,
        format: (Int) -> String,
        save: (Int) -> Unit,
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(10.dp, 8.dp, 10.dp, 8.dp)
        val step = if (title == AppearanceTerminology.GRAPH_HISTORICAL_DOT_OUTLINE_WIDTH || title == AppearanceTerminology.GRAPH_CURRENT_DOT_OUTLINE_WIDTH) 5 else 1
        var selectedValue = initial.coerceIn(min, max)
        val value = label(format(selectedValue), 11f, p.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true)
        addView(value)
        value.setPadding(4.dp, 4.dp, 4.dp, 4.dp)
        value.setOnClickListener {
            SharedNumberEditor.show(this@CgmDirectToWatchSettingsActivity, title, selectedValue, min, max) { selected ->
                selectedValue = selected
                save(selected)
                render()
            }
        }
        addView(
            app.sugarlicious.uishared
                .ScrollSafeSeekBar(this@CgmDirectToWatchSettingsActivity)
                .apply {
                    app.sugarlicious.uishared.WearSettingsUi
                        .slider(this, p.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), p.settingsArgb(CgmAppearanceRole.MENU_BORDER), title)
                    this.max = max - min
                    progress = initial.coerceIn(min, max) - min
                    setOnSeekBarChangeListener(
                        object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(
                                bar: SeekBar?,
                                progress: Int,
                                fromUser: Boolean,
                            ) {
                                val selected = ((progress.toFloat() / step).roundToInt() * step + min).coerceIn(min, max)
                                if (bar?.progress != selected - min) bar?.progress = selected - min
                                selectedValue = selected
                                value.text = format(selected)
                                if (fromUser) save(selected)
                            }

                            override fun onStartTrackingTouch(bar: SeekBar?) = Unit

                            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
                        },
                    )
                }.let { slider ->
                    app.sugarlicious.uishared.WearSettingsUi.inlineSlider(slider, step) { raw ->
                        val selected = raw + min
                        selectedValue = selected
                        value.text = format(selected)
                        save(selected)
                    }
                },
        )
    }

    private fun toggle(
        title: String,
        checked: Boolean,
        p: CgmAppearancePalette,
        save: (Boolean) -> Unit,
    ) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(10.dp, 8.dp, 10.dp, 8.dp)
        addView(
            label(title, 11f, p.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(
            app.sugarlicious.uishared.ScrollSafeSwitch(this@CgmDirectToWatchSettingsActivity).apply {
                app.sugarlicious.uishared.WearSettingsUi
                    .toggle(this, p.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), p.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY))
                isChecked = checked
                setOnCheckedChangeListener {
                    _,
                    value,
                    ->
                    save(value)
                }
            },
        )
    }

    private fun colorRow(
        title: String,
        color: Int,
        p: CgmAppearancePalette,
        defaultColor: Int,
        save: (Int) -> Unit,
    ) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(10.dp, 8.dp, 10.dp, 8.dp)
        val swatch =
            View(this@CgmDirectToWatchSettingsActivity).apply {
                background =
                    rounded(color, p.settingsArgb(CgmAppearanceRole.MENU_BORDER), 10f)
            }
        addView(
            LinearLayout(this@CgmDirectToWatchSettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 11f, p.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(swatch, LinearLayout.LayoutParams(32.dp, 32.dp))
        setOnClickListener {
            SharedColorEditor.show(
                this@CgmDirectToWatchSettingsActivity,
                title,
                color,
                p.argb(
                    CgmAppearanceRole.MENU_SURFACE,
                ),
                p.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
                p.settingsArgb(CgmAppearanceRole.MENU_BORDER),
                defaultColor,
                onChange = { changed ->
                    save(changed)
                    swatch.background = rounded(changed, p.settingsArgb(CgmAppearanceRole.MENU_BORDER), 10f)
                },
                onReset = {},
            )
        }
    }

    private fun section(
        root: LinearLayout,
        title: String,
        p: CgmAppearancePalette,
    ) = root.addView(
        label(title, 9f, p.settingsArgb(CgmAppearanceRole.MENU_PRIMARY), true).apply {
            letterSpacing = 0f
            setPadding(16.dp, 16.dp, 16.dp, 8.dp)
        },
    )

    private fun button(
        title: String,
        p: CgmAppearancePalette,
        selected: Boolean = false,
        action: () -> Unit,
    ) = label(
        title,
        10f,
        if (selected) p.settingsArgb(CgmAppearanceRole.MENU_BACKGROUND) else p.settingsArgb(CgmAppearanceRole.MENU_TEXT_PRIMARY),
        true,
    ).apply {
        gravity =
            Gravity.CENTER
        textSize = 15f
        minimumHeight = 48.dp
        ; background =
            rounded(
                if (selected) p.settingsArgb(CgmAppearanceRole.MENU_PRIMARY) else p.settingsArgb(CgmAppearanceRole.MENU_SURFACE),
                p.settingsArgb(CgmAppearanceRole.MENU_BORDER),
                999f,
            )
        setOnClickListener { action() }
    }

    private fun label(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
    ) = TextView(this).apply {
        text = value
        includeFontPadding = false
        textSize =
            app.sugarlicious.uishared.WearSettingsUi
                .textSize(size)
        setTextColor(color)
        app.sugarlicious.uishared.SystemTypography
            .apply(this, bold)
    }

    private fun card(p: CgmAppearancePalette) = rounded(p.settingsArgb(CgmAppearanceRole.MENU_SURFACE), p.settingsArgb(CgmAppearanceRole.MENU_BORDER), 18f)

    private fun rounded(
        fill: Int,
        stroke: Int,
        radius: Float,
    ) = GradientDrawable().apply {
        setColor(fill)
        setStroke(0, stroke)
        cornerRadius =
            maxOf(radius, 26f) * resources.displayMetrics.density
    }

    private fun params(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin =
                top.dp
        }

    private val Int.dp get() = (this * resources.displayMetrics.density).toInt()
}
