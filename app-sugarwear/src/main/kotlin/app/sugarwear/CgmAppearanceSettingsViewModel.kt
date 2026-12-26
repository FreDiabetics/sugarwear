package app.sugarwear

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.sugarlicious.model.AppearanceMode
import app.sugarlicious.model.TrendArrowStyle
import app.sugarlicious.uishared.SharedWearCgmGraphStyle

internal data class CgmAppearanceSettingsSnapshot(
    val activeMode: AppearanceMode,
    val glucoseScalePercent: Int,
    val trendScalePercent: Int,
    val tileGlucoseScalePercent: Int,
    val circleStyle: GlucoseCircleStyle,
    val historicalDotOutlineEnabled: Boolean,
    val currentDotOutlineEnabled: Boolean,
    val graphHours: Int,
    val inAppGraphStyle: SharedWearCgmGraphStyle,
    val load: Map<AppearanceMode, CgmAppearancePalette>,
    val trendArrowStyle: Map<AppearanceMode, TrendArrowStyle>,
    val tileTrendArrowStyle: Map<AppearanceMode, TrendArrowStyle>,
    val tileGlucosePalette: Map<AppearanceMode, CgmAppearancePalette>,
)

@dagger.hilt.android.lifecycle.HiltViewModel
internal class CgmAppearanceSettingsViewModel(
    app: Application,
    private val createDependency: () -> CgmAppearanceStore = { CgmAppearanceStore(app) },
) : AndroidViewModel(app) {
    @javax.inject.Inject
    constructor(app: Application, dependency: dagger.Lazy<CgmAppearanceStore>) : this(app, { dependency.get() })

    private val store by lazy(createDependency)

    private fun snapshot() =
        CgmAppearanceSettingsSnapshot(
            activeMode = store.activeMode(),
            glucoseScalePercent = store.glucoseScalePercent(),
            trendScalePercent = store.trendScalePercent(),
            tileGlucoseScalePercent = store.tileGlucoseScalePercent(),
            circleStyle = store.glucoseCircleStyle(),
            historicalDotOutlineEnabled = store.historicalDotOutlineEnabled(),
            currentDotOutlineEnabled = store.currentDotOutlineEnabled(),
            graphHours = store.graphHours(),
            inAppGraphStyle = store.inAppGraphStyle(),
            load = AppearanceMode.entries.associateWith { store.load(it) },
            trendArrowStyle = AppearanceMode.entries.associateWith { store.trendArrowStyle(it) },
            tileTrendArrowStyle = AppearanceMode.entries.associateWith { store.tileTrendArrowStyle(it) },
            tileGlucosePalette = AppearanceMode.entries.associateWith { store.tileGlucosePalette(it) },
        )

    private val worker = CgmSettingsWorker(viewModelScope, read = ::snapshot)
    val state = worker.state

    fun refresh() {
        worker.submit()
    }

    fun activeMode(): AppearanceMode = worker.snapshot().activeMode

    fun glucoseScalePercent(): Int = worker.snapshot().glucoseScalePercent

    fun trendScalePercent(): Int = worker.snapshot().trendScalePercent

    fun tileGlucoseScalePercent(): Int = worker.snapshot().tileGlucoseScalePercent

    fun historicalDotOutlineEnabled(): Boolean = worker.snapshot().historicalDotOutlineEnabled

    fun currentDotOutlineEnabled(): Boolean = worker.snapshot().currentDotOutlineEnabled

    fun graphHours(): Int = worker.snapshot().graphHours

    fun inAppGraphStyle(): SharedWearCgmGraphStyle = worker.snapshot().inAppGraphStyle

    fun load(mode: AppearanceMode = activeMode()): CgmAppearancePalette = worker.snapshot().load.getValue(mode)

    fun trendArrowStyle(mode: AppearanceMode = activeMode()): TrendArrowStyle = worker.snapshot().trendArrowStyle.getValue(mode)

    fun tileTrendArrowStyle(mode: AppearanceMode = activeMode()): TrendArrowStyle = worker.snapshot().tileTrendArrowStyle.getValue(mode)

    fun tileGlucosePalette(mode: AppearanceMode = activeMode()): CgmAppearancePalette = worker.snapshot().tileGlucosePalette.getValue(mode)

    fun setActiveMode(mode: AppearanceMode) {
        worker.submit({ store.setActiveMode(mode) })
    }

    fun saveTrendArrowStyle(
        mode: AppearanceMode,
        style: TrendArrowStyle,
    ) {
        val baseline = trendArrowStyle(mode)
        worker.submit({ store.saveTrendArrowStyle(mode, mergeCgmTrendStyleEdit(baseline, style, store.trendArrowStyle(mode))) })
    }

    fun resetTrendArrowStyle(mode: AppearanceMode) {
        worker.submit({ store.resetTrendArrowStyle(mode) })
    }

    fun setGlucoseScalePercent(value: Int) {
        worker.submit({ store.setGlucoseScalePercent(value) })
    }

    fun setTrendScalePercent(value: Int) {
        worker.submit({ store.setTrendScalePercent(value) })
    }

    fun circleStyle(): GlucoseCircleStyle = worker.snapshot().circleStyle

    fun saveCircleControl(mode: AppearanceMode, control: CircleControl, value: Int?) {
        worker.submit({ store.saveCircleControl(mode, control, value) })
    }

    fun setTileGlucoseScalePercent(value: Int) {
        worker.submit({ store.setTileGlucoseScalePercent(value) })
    }

    fun saveTileTrendArrowStyle(
        mode: AppearanceMode,
        style: TrendArrowStyle,
    ) {
        val baseline = tileTrendArrowStyle(mode)
        worker.submit({ store.saveTileTrendArrowStyle(mode, mergeCgmTrendStyleEdit(baseline, style, store.tileTrendArrowStyle(mode))) })
    }

    fun resetTileTrendArrowStyle(mode: AppearanceMode) {
        worker.submit({ store.resetTileTrendArrowStyle(mode) })
    }

    fun saveTileGlucoseColor(
        mode: AppearanceMode,
        role: CgmAppearanceRole,
        argb: Int,
    ) {
        worker.submit({ store.saveTileGlucoseColor(mode, role, argb) })
    }

    fun resetTileGlucoseAppearance(mode: AppearanceMode) {
        worker.submit({ store.resetTileGlucoseAppearance(mode) })
    }

    fun setHistoricalDotOutlineEnabled(value: Boolean) {
        worker.submit({ store.setHistoricalDotOutlineEnabled(value) })
    }

    fun setCurrentDotOutlineEnabled(value: Boolean) {
        worker.submit({ store.setCurrentDotOutlineEnabled(value) })
    }

    fun setInAppDotOutlineWidths(historical: Float? = null, current: Float? = null) {
        worker.submit({ store.setInAppDotOutlineWidths(historical, current) })
    }

    fun save(
        role: CgmAppearanceRole,
        argb: Int,
    ) {
        worker.submit({ store.save(role, argb) })
    }

    fun save(
        mode: AppearanceMode,
        role: CgmAppearanceRole,
        argb: Int,
    ) {
        worker.submit({ store.save(mode, role, argb) })
    }

    fun reset(role: CgmAppearanceRole) {
        worker.submit({ store.reset(role) })
    }

    fun reset(
        mode: AppearanceMode,
        role: CgmAppearanceRole,
    ) {
        worker.submit({ store.reset(mode, role) })
    }

    fun resetAll() {
        worker.submit({ store.resetAll() })
    }

    fun setGraphHours(hours: Int) {
        worker.submit({ store.setGraphHours(hours) })
    }

    fun setInAppGraphTimeAxisEnabled(value: Boolean) {
        worker.submit({ store.setInAppGraphTimeAxisEnabled(value) })
    }

    fun setInAppGraphBorderEnabled(value: Boolean) {
        worker.submit({ store.setInAppGraphBorderEnabled(value) })
    }
}
