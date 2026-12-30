package app.sugarwear

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.TypedValue
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders.Background
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ModifiersBuilders.Padding
import androidx.wear.protolayout.ModifiersBuilders.Semantics
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.ResourceBuilders.InlineImageResource
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.GlucoseUnit
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.uishared.GraphBloodGlucoseMarker
import app.sugarlicious.uishared.SharedWearCgmGraphRenderer
import app.sugarlicious.uishared.WearCgmGraphScale
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal data class CgmGraphTileSnapshot(
    val readings: List<CgmReading>,
    val palette: CgmAppearancePalette,
    val graphHours: Int,
    val nowEpochMs: Long,
    val graphStyle: app.sugarlicious.uishared.SharedWearCgmGraphStyle =
        app.sugarlicious.uishared.DirectToWatchGraphDefaults
            .style(),
    val activeHistoryIdentity: Pair<String, String>? = null,
    val maximumMgDl: Int = WearCgmGraphScale.MAXIMUM_MG_DL.toInt(),
    val displayUnit: GlucoseUnit = GlucoseUnit.MG_DL,
    val thresholds: CgmThresholds = CgmThresholds.DEFAULT,
    val guideThresholds: CgmThresholds = thresholds,
    val bloodGlucoseMarkers: List<GraphBloodGlucoseMarker> = emptyList(),
    val latest: CgmReading? = null,
) {
    val resourceVersion: String
        get() = "g7-graph-17-glucose-units-$maximumMgDl-$displayUnit-${thresholds.hashCode()}-${guideThresholds.hashCode()}-${cgmGraphHistoryFingerprint(readings)}-${activeHistoryIdentity.hashCode()}-${nowEpochMs / CGM_GRAPH_TILE_FRESHNESS_INTERVAL_MS}-${palette.hashCode()}-$graphHours-${graphStyle.hashCode()}-${bloodGlucoseMarkers.hashCode()}"
}

internal data class CgmGraphTileContentSpec(
    val widthDp: Float,
    val heightDp: Float,
)

internal fun cgmGraphTileContentSpec(
    screenWidthDp: Int,
    screenHeightDp: Int,
): CgmGraphTileContentSpec {
    val screenSide = minOf(screenWidthDp, screenHeightDp).takeIf { it > 0 } ?: 192
    val width = (screenSide - 2 * CGM_OVERVIEW_HORIZONTAL_INSET_DP).coerceAtLeast(1).toFloat()
    val height = (screenSide - TILE_GRAPH_VERTICAL_INSET_DP).coerceIn(1, CGM_OVERVIEW_GRAPH_HEIGHT_DP).toFloat()
    return CgmGraphTileContentSpec(width, height)
}

/** Cache identity covers the complete canonical graph, including late BACKFILL rows. */
internal fun cgmGraphHistoryFingerprint(readings: List<CgmReading>): String =
    normalizeCgmGraphHistory(readings)
        .fold(1L) { hash, reading ->
            var next = hash * 31L + reading.sensorId.hashCode()
            next = next * 31L + reading.sessionId.hashCode()
            next = next * 31L + reading.timestampEpochMs
            next = next * 31L + reading.glucoseMgDl.toBits()
            next = next * 31L + reading.status.ordinal
            next
        }.toULong()
        .toString(16)

internal fun cgmGraphTileGraphInput(
    snapshot: CgmGraphTileSnapshot,
    settings: CgmDirectToWatchSettingsStore,
) = cgmSharedGraphInput(
    readings = snapshot.readings,
    palette = snapshot.palette,
    settings = settings,
    graphHours = snapshot.graphHours,
    nowEpochMs = snapshot.nowEpochMs,
    styleOverride = snapshot.graphStyle,
    maximumMgDl = snapshot.maximumMgDl,
    displayUnit = snapshot.displayUnit,
    thresholds = snapshot.thresholds,
    outsideClipColor = snapshot.palette.argb(CgmAppearanceRole.MENU_BACKGROUND),
    activeIdentity = cgmGraphHistoryIdentity(snapshot.activeHistoryIdentity),
    guideThresholds = snapshot.guideThresholds,
    bloodGlucoseMarkers = snapshot.bloodGlucoseMarkers,
)

class CgmGraphTileService : TileService() {
    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    public override fun onTileRequest(requestParams: RequestBuilders.TileRequest): SettableFuture<Tile> {
        val future = SettableFuture.create<Tile>()
        tileScope.launch {
            runCatching {
                advanceGraphHours(requestParams.currentState.lastClickableId)
                val snapshot = snapshot()
                val device = requestParams.deviceConfiguration
                val renderConfig =
                    listOf(device.screenWidthDp, device.screenHeightDp, device.screenDensity, resources.configuration.fontScale)
                Tile
                    .Builder()
                    .setResourcesVersion("${snapshot.resourceVersion}-${renderConfig.hashCode()}")
                    .setFreshnessIntervalMillis(CGM_GRAPH_TILE_FRESHNESS_INTERVAL_MS)
                    .setTileTimeline(Timeline.fromLayoutElement(layout(requestParams, snapshot)))
                    .build()
            }.onSuccess(future::set).onFailure(future::setException)
        }
        return future
    }

    override fun onDestroy() {
        tileScope.cancel()
        super.onDestroy()
    }

    private fun advanceGraphHours(clickId: String) {
        if (!clickId.startsWith(GRAPH_PERIOD_CLICK_PREFIX)) return
        val settings = CgmDirectToWatchSettingsStore(this)
        val hours = settings.graphHours()
        if (clickId == "$GRAPH_PERIOD_CLICK_PREFIX$hours") {
            settings.saveGraphHours(nextDirectGraphHours(hours))
        }
    }

    private fun layout(
        requestParams: RequestBuilders.TileRequest,
        snapshot: CgmGraphTileSnapshot,
    ): LayoutElementBuilders.LayoutElement {
        val device = requestParams.deviceConfiguration
        val palette = snapshot.palette
        val titleColor = palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY)
        val contentSpec = cgmGraphTileContentSpec(device.screenWidthDp, device.screenHeightDp)
        val graphWidth = contentSpec.widthDp
        val cardHeight = contentSpec.heightDp
        val graphHeight = contentSpec.heightDp
        val density = device.screenDensity.takeIf { it > 0f } ?: resources.displayMetrics.density
        val graphResource = renderGraph(snapshot, graphWidth, graphHeight, density)
        val graphImage =
            Image
                .Builder(requestParams.scope)
                .setImageResource(graphResource, GRAPH_RESOURCE_ID)
                .setWidth(dp(graphWidth))
                .setHeight(dp(graphHeight))
                .build()
        val card =
            Box
                .Builder()
                .setWidth(dp(graphWidth))
                .setHeight(dp(cardHeight))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(graphImage)
                .build()

        val period =
            Box
                .Builder()
                .setWidth(dp((graphWidth - GRAPH_MENU_WIDTH_DP).coerceAtLeast(1f)))
                .setHeight(dp(TILE_GRAPH_HEADER_HEIGHT_DP))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_LEFT)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(
                    Modifiers
                        .Builder()
                        .setPadding(Padding.Builder().setStart(dp(12f)).build())
                        .setClickable(
                            Clickable
                                .Builder()
                                .setId("$GRAPH_PERIOD_CLICK_PREFIX${snapshot.graphHours}")
                                .setOnClick(ActionBuilders.LoadAction.Builder().build())
                                .build(),
                        ).build(),
                ).addContent(
                    label(cgmGraphHeader(this, snapshot.graphHours, snapshot.latest, snapshot.nowEpochMs, snapshot.displayUnit), 11f, titleColor),
                ).build()
        val header =
            Row
                .Builder()
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .addContent(period)
                .addContent(graphSettingsButton(requestParams, titleColor, density))
                .build()
        val content =
            Column
                .Builder()
                .setWidth(dp(graphWidth))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_LEFT)
                .addContent(header)
                .addContent(card)
                .build()

        return Box
            .Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                Modifiers
                    .Builder()
                    .setBackground(Background.Builder().setColor(argb(palette.argb(CgmAppearanceRole.MENU_BACKGROUND))).build())
                    .setClickable(
                        Clickable
                            .Builder()
                            .setId(OPEN_GRAPH_CLICK_ID)
                            .setOnClick(ActionBuilders.launchAction(ComponentName(this, CgmWatchActivity::class.java)))
                            .build(),
                    ).build(),
            ).addContent(content)
            .build()
    }

    private fun graphSettingsButton(
        requestParams: RequestBuilders.TileRequest,
        color: Int,
        density: Float,
    ): Box {
        val iconSizeDp = 24f
        val iconSizePx = (iconSizeDp * density).roundToInt().coerceAtLeast(1)
        val bitmap = createBitmap(iconSizePx, iconSizePx, Bitmap.Config.ARGB_8888)
        val icon = checkNotNull(ContextCompat.getDrawable(this, R.drawable.ic_graph_more)).mutate()
        icon.setBounds(0, 0, iconSizePx, iconSizePx)
        icon.setTint(color)
        icon.draw(Canvas(bitmap))
        val resource = bitmap.toGraphTileResource()
        val label = getString(R.string.cgm_graph_quick_settings_title)
        val action =
            ActionBuilders.launchAction(
                ComponentName(this, CgmWatchActivity::class.java),
                mapOf(CgmWatchActivity.EXTRA_OPEN_GRAPH_SETTINGS to ActionBuilders.booleanExtra(true)),
            )
        return Box
            .Builder()
            .setWidth(dp(GRAPH_MENU_WIDTH_DP))
            .setHeight(dp(TILE_GRAPH_HEADER_HEIGHT_DP))
            .setModifiers(
                Modifiers
                    .Builder()
                    .setClickable(
                        Clickable
                            .Builder()
                            .setId(GRAPH_MENU_CLICK_ID)
                            .setOnClick(action)
                            .build(),
                    ).setSemantics(Semantics.Builder().setContentDescription(label).build())
                    .build(),
            ).addContent(
                Image
                    .Builder(requestParams.scope)
                    .setImageResource(resource, GRAPH_MENU_RESOURCE_ID)
                    .setWidth(dp(iconSizeDp))
                    .setHeight(dp(iconSizeDp))
                    .build(),
            ).build()
    }

    internal suspend fun snapshot(): CgmGraphTileSnapshot {
        val now = System.currentTimeMillis()
        val appearance = CgmAppearanceStore(this)
        val state = CgmSensorStateStore(this).read()
        val (readings, latestStored) =
            CgmReadingDatabase(this).let { database ->
                try {
                    database.getGraphHistory(now) to database.latestOverviewReading(state, now)
                } finally {
                    database.close()
                }
            }
        val settings = CgmDirectToWatchSettingsStore(this)
        val hours = settings.graphHours()
        return CgmGraphTileSnapshot(
            readings = readings,
            palette = appearance.load(),
            graphHours = hours,
            nowEpochMs = now,
            activeHistoryIdentity = state.sensor?.let { CgmHistoryIdentityStore(this).canonical(it.sensorId, it.sessionId ?: it.sensorId) },
            graphStyle = appearance.inAppGraphStyle().copy(suppressCurrentDotOutline = G7CalibrationStateStore(this).hideOutline(cgmGraphLatestLive(readings))),
            maximumMgDl = settings.graphMaximumMgDl(),
            displayUnit = settings.glucoseUnit(),
            thresholds = settings.thresholds(),
            guideThresholds = cgmGraphAlarmGuides(CgmAlarmSettingsStore.readActive(this, now)),
            bloodGlucoseMarkers = loadFingerstickMarkers(now, hours),
            latest = latestOverviewGlucoseReading(state, latestStored, now),
        )
    }

    private fun loadFingerstickMarkers(now: Long, hours: Int): List<GraphBloodGlucoseMarker> =
        try {
            val since = cgmCollectorGraphWindow(now, hours).startEpochMs
            FingerstickJournal(this).use { cgmGraphFingerstickMarkers(it.entries(since)) }
        } catch (error: android.database.SQLException) {
            android.util.Log.w("SugarWear", "Unable to load fingerstick graph markers", error)
            emptyList()
        }

    private fun renderGraph(
        snapshot: CgmGraphTileSnapshot,
        widthDp: Float,
        heightDp: Float,
        density: Float,
    ): ImageResource {
        val widthPx = (widthDp * density).roundToInt().coerceAtLeast(1)
        val heightPx = (heightDp * density).roundToInt().coerceAtLeast(1)
        return renderGraphBitmap(snapshot, widthPx, heightPx, density).toGraphTileResource()
    }

    private fun Bitmap.toGraphTileResource(): ImageResource =
        try {
            val data = ByteArrayOutputStream().apply { compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
            ImageResource
                .Builder()
                .setInlineResource(
                    InlineImageResource
                        .Builder()
                        .setData(data)
                        .setWidthPx(width)
                        .setHeightPx(height)
                        .build(),
                ).build()
        } finally {
            recycle()
        }

    internal fun renderGraphBitmap(
        snapshot: CgmGraphTileSnapshot,
        widthPx: Int,
        heightPx: Int,
        density: Float,
    ): Bitmap {
        val bitmap = createBitmap(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val settings = CgmDirectToWatchSettingsStore(this)
        SharedWearCgmGraphRenderer.render(
            Canvas(bitmap),
            widthPx,
            heightPx,
            density,
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, resources.displayMetrics) * density / resources.displayMetrics.density,
            cgmGraphTileGraphInput(snapshot, settings),
        )
        return bitmap
    }

    private fun label(
        value: String,
        sizeSp: Float,
        color: Int,
    ): Text =
        Text
            .Builder()
            .setText(value)
            .setMaxLines(1)
            .setFontStyle(
                FontStyle
                    .Builder()
                    .setSize(
                        androidx.wear.protolayout.DimensionBuilders
                            .sp(sizeSp),
                    ).setColor(argb(color))
                    .setWeight(sugarWearTileWeight(true))
                    .build(),
            ).build()

    companion object {
        private const val GRAPH_RESOURCE_ID = "sugarwear_graph"
        private const val GRAPH_MENU_RESOURCE_ID = "sugarwear_graph_menu"
        private const val GRAPH_MENU_CLICK_ID = "open_sugarwear_graph_settings"
        private const val GRAPH_PERIOD_CLICK_PREFIX = "sugarwear_graph_period_"
        private const val GRAPH_MENU_WIDTH_DP = 36f
        private const val OPEN_GRAPH_CLICK_ID = "open_sugarwear_graph"
    }
}

internal const val CGM_GRAPH_TILE_FRESHNESS_INTERVAL_MS = 5L * 60_000L
private const val TILE_GRAPH_HEADER_HEIGHT_DP = 24f
private const val TILE_GRAPH_VERTICAL_INSET_DP = 72
