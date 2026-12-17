package app.sugarwear

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.ColorFilter
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders.Background
import androidx.wear.protolayout.ModifiersBuilders.Border
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ModifiersBuilders.Corner
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ModifiersBuilders.Padding
import androidx.wear.protolayout.ModifiersBuilders.Semantics
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.ResourceBuilders.AndroidImageResourceByResId
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.ResourceBuilders.InlineImageResource
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import app.sugarlicious.model.ArgbContrast
import app.sugarlicious.model.SugarWearTypography
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.roundToInt

internal data class CgmTileStatusPresentation(
    val label: String,
    val color: Int,
)

internal fun cgmTileStatusPresentation(
    status: CgmStatusPillState,
    palette: CgmAppearancePalette? = null,
): CgmTileStatusPresentation {
    val color =
        when (status) {
            CgmStatusPillState.CONNECTED -> palette?.argb(CgmAppearanceRole.MENU_PRIMARY) ?: CGM_TILE_ACCENT
            CgmStatusPillState.SIGNAL_LOSS -> android.graphics.Color.WHITE
            CgmStatusPillState.SENSOR_ERROR -> palette?.argb(CgmAppearanceRole.GLUCOSE_ERROR) ?: CGM_TILE_ERROR
            CgmStatusPillState.PAUSED, CgmStatusPillState.NO_ACTIVE_SENSOR -> palette?.argb(CgmAppearanceRole.GLUCOSE_NO_SOURCE) ?: CGM_TILE_TEXT_SECONDARY
        }
    return CgmTileStatusPresentation(status.title.uppercase(Locale.GERMANY), color)
}

internal fun tileForegroundFor(backgroundArgb: Int): Int = if (ArgbContrast.isLight(backgroundArgb, threshold = 0.50)) CGM_TILE_TEXT_DARK else CGM_TILE_TEXT_PRIMARY

internal fun sugarWearTileWeight(emphasized: Boolean): Int = SugarWearTypography.protoWeight(emphasized)

class CgmCollectorTileService : TileService() {
    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): SettableFuture<Tile> {
        val future = SettableFuture.create<Tile>()
        tileScope.launch {
            runCatching {
                val rendered = layout(requestParams)
                Tile
                    .Builder()
                    .setResourcesVersion(rendered.version)
                    .setFreshnessIntervalMillis(60_000L)
                    .setTileTimeline(Timeline.fromLayoutElement(rendered.element))
                    .build()
            }.onSuccess(future::set)
                .onFailure(future::setException)
        }
        return future
    }

    override fun onDestroy() {
        tileScope.cancel()
        super.onDestroy()
    }

    private data class RenderedTile(
        val element: LayoutElementBuilders.LayoutElement,
        val version: String,
    )

    private suspend fun layout(requestParams: RequestBuilders.TileRequest): RenderedTile {
        val persistedState = CgmSensorStateStore(this).read()
        val now = System.currentTimeMillis()
        val reading =
            CgmReadingDatabase(this@CgmCollectorTileService).let { database ->
                try {
                    database.latestOverviewReading(persistedState, now)
                } finally {
                    database.close()
                }
            }
        val credentialsPresent = CgmCredentialStore(this).read() != null
        val pillState = deriveCgmStatusPillState(persistedState, credentialsPresent, lastValidReading = reading)
        val colorStore = CgmGraphColorStore(this)
        val appearanceStore = CgmAppearanceStore(this)
        val palette = appearanceStore.tileGlucosePalette()
        val appPalette = appearanceStore.load()
        val logoColor = appPalette.argb(CgmAppearanceRole.MENU_SURFACE)
        val glucoseScalePercent = appearanceStore.tileGlucoseScalePercent()
        val latestReading = latestOverviewGlucoseReading(persistedState, reading, now)
        val alarmSettings = CgmAlarmSettingsStore.readActive(this, now)
        val presentation =
            overviewGlucoseCircleData(
                latestReading,
                colorStore.readThresholds(),
                now,
                lowColor = appPalette.argb(CgmAppearanceRole.GLUCOSE_LOW),
                highColor = appPalette.argb(CgmAppearanceRole.GLUCOSE_HIGH),
                alarm = CgmAlarmCoordinator.overviewNotices(this).firstOrNull { it.type.usesGlucoseReading },
                displayUnit = CgmDirectToWatchSettingsStore(this).glucoseUnit(),
                targetColor = appPalette.argb(CgmAppearanceRole.MENU_SURFACE),
                alarmSettings = alarmSettings,
            ).copy(valueScalePercent = glucoseScalePercent)
        val warmup = CgmWarmupPolicy.evaluate(persistedState, reading, now)
        val warmingUp = warmup != CgmWarmupPresentation.NotWarmingUp
        val warning = cgmWearTileWarning(this, persistedState, pillState, latestReading != null, includeGlucoseAlarms = false, warmingUp = warmingUp)
        val signalLossFill =
            if (warning == cgmAlarmTitle(SugarWearAlarmType.SIGNAL_LOSS)) overviewGlucoseRangeFill(latestReading, alarmSettings, appPalette) else null
        val showStatusCard = warning != null || warmingUp
        val device = requestParams.deviceConfiguration
        val square = cgmSquareTileSpec(device.screenWidthDp, device.screenHeightDp)
        val screenSide = minOf(device.screenWidthDp, device.screenHeightDp).takeIf { it > 0 } ?: 192
        val circleSide = centeredGlucoseCircleSideDp(screenSide.toFloat())
        val cardHeight = if (showStatusCard) square.sideDp else circleSide
        val density = device.screenDensity.takeIf { it > 0f } ?: resources.displayMetrics.density

        val valueCard =
            Box
                .Builder()
                .setWidth(dp(cardHeight))
                .setHeight(dp(cardHeight))
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(
                    Modifiers
                        .Builder()
                        .apply {
                            if (showStatusCard) {
                                setBackground(
                                    Background
                                        .Builder()
                                        .setColor(argb(signalLossFill ?: palette.argb(CgmAppearanceRole.MENU_SURFACE)))
                                        .setCorner(Corner.Builder().setRadius(dp(square.cornerRadiusDp)).build())
                                        .build(),
                                )
                                setBorder(
                                    Border
                                        .Builder()
                                        .setColor(argb(palette.argb(CgmAppearanceRole.MENU_BORDER)))
                                        .setWidth(dp(1f))
                                        .build(),
                                )
                                setPadding(
                                    Padding
                                        .Builder()
                                        .setStart(dp(square.innerPaddingDp))
                                        .setEnd(dp(square.innerPaddingDp))
                                        .setTop(dp(square.innerPaddingDp))
                                        .setBottom(dp(square.innerPaddingDp))
                                        .build(),
                                )
                            }
                        }.build(),
                ).addContent(
                    if (warning != null) {
                        glucoseTileWarning(
                            requestParams.scope,
                            warning,
                            square.sideDp - 2f * square.innerPaddingDp,
                            calibrationFailure = warning.startsWith(getString(R.string.fingerstick_calibration_failure)),
                            foregroundColor = signalLossFill?.let(::overviewGlucoseInkColor),
                        )
                    } else if (warmingUp) {
                        warmupContent(warmup, palette, square.sideDp - 2f * square.innerPaddingDp)
                    } else {
                        glucoseCircle(requestParams.scope, presentation, circleSide, density)
                    },
                ).build()

        val content =
            if (showStatusCard) {
                valueCard
            } else {
                val logo =
                    Image
                        .Builder(requestParams.scope)
                        .setImageResource(
                            ImageResource
                                .Builder()
                                .setAndroidResourceByResId(AndroidImageResourceByResId.Builder().setResourceId(R.drawable.sugarwear_wordmark).build())
                                .build(),
                            "sugarwear-wordmark",
                        ).setWidth(dp(GLUCOSE_WORDMARK_WIDTH_DP.toFloat()))
                        .setHeight(dp(GLUCOSE_WORDMARK_HEIGHT_DP.toFloat()))
                        .setColorFilter(ColorFilter.Builder().setTint(argb(logoColor)).build())
                        .build()
                Column
                    .Builder()
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(logo)
                    .addContent(Spacer.Builder().setHeight(dp(GLUCOSE_WORDMARK_GAP_DP.toFloat())).build())
                    .addContent(valueCard)
                    // Equal space above and below the circle keeps it at the display center.
                    .addContent(Spacer.Builder().setHeight(dp((GLUCOSE_WORDMARK_HEIGHT_DP + GLUCOSE_WORDMARK_GAP_DP).toFloat())).build())
                    .build()
            }

        val root =
            Box
                .Builder()
                .setWidth(expand())
                .setHeight(expand())
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setModifiers(
                    Modifiers
                        .Builder()
                        .setBackground(Background.Builder().setColor(argb(palette.argb(CgmAppearanceRole.MENU_BACKGROUND))).build())
                        .setClickable(
                            Clickable
                                .Builder()
                                .setId(OPEN_COLLECTOR_CLICK_ID)
                                .setOnClick(
                                    ActionBuilders.launchAction(
                                        ComponentName(this, CgmWatchActivity::class.java),
                                    ),
                                ).build(),
                        ).build(),
                ).addContent(content)
                .build()
        val token = listOf(presentation, warning, signalLossFill, warmup, logoColor, circleSide, density, CgmAppearanceRole.entries.map { palette.argb(it) }, resources.configuration.fontScale, resources.configuration.densityDpi).hashCode()
        return RenderedTile(root, "$RESOURCES_VERSION-$token")
    }

    private fun warmupContent(
        warmup: CgmWarmupPresentation,
        palette: CgmAppearancePalette,
        widthDp: Float,
    ): Column {
        fun label(value: String, sizeSp: Float, color: Int, emphasized: Boolean): Text =
            Text
                .Builder()
                .setText(value)
                .setMaxLines(2)
                .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                .setFontStyle(
                    LayoutElementBuilders.FontStyle
                        .Builder()
                        .setSize(sp(sizeSp))
                        .setColor(argb(color))
                        .setWeight(sugarWearTileWeight(emphasized))
                        .build(),
                ).build()

        return Column
            .Builder()
            .setWidth(dp(widthDp))
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .apply {
                if (warmup is CgmWarmupPresentation.CountingDown) {
                    addContent(label(warmup.remainingMinutes.toString(), CgmWarmupTokens.COUNTDOWN_TEXT_SP, getColor(R.color.sugarwear_system_accent), true))
                    addContent(label(getString(R.string.cgm_warmup_minutes), CgmWarmupTokens.DESCRIPTION_TEXT_SP, palette.argb(CgmAppearanceRole.MENU_TEXT_SECONDARY), false))
                    addContent(Spacer.Builder().setHeight(dp(CgmWarmupTokens.TEXT_SPACING_DP.toFloat())).build())
                }
                addContent(label(getString(R.string.cgm_warmup_title), CgmWarmupTokens.TITLE_TEXT_SP, palette.argb(CgmAppearanceRole.MENU_TEXT_PRIMARY), true))
            }.build()
    }

    private fun glucoseCircle(
        scope: ProtoLayoutScope,
        data: OverviewGlucoseCircleData,
        side: Float,
        density: Float,
    ): Image {
        val pixels = (side * density).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
        return try {
            CanvasDrawScope().draw(
                Density(density),
                LayoutDirection.Ltr,
                Canvas(bitmap.asImageBitmap()),
                Size(pixels.toFloat(), pixels.toFloat()),
            ) {
                drawOverviewGlucoseCircle(data)
            }
            Image
                .Builder(scope)
                .setImageResource(inlineTileBitmap(bitmap), "sugarwear_glucose_circle")
                .setWidth(dp(side))
                .setHeight(dp(side))
                .setModifiers(
                    Modifiers
                        .Builder()
                        .setSemantics(Semantics.Builder().setContentDescription(data.spokenReading()).build())
                        .build(),
                ).build()
        } finally {
            bitmap.recycle()
        }
    }

    private fun inlineTileBitmap(bitmap: Bitmap): ImageResource {
        val bytes =
            ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        return ImageResource
            .Builder()
            .setInlineResource(
                InlineImageResource
                    .Builder()
                    .setData(bytes)
                    .setWidthPx(bitmap.width)
                    .setHeightPx(bitmap.height)
                    .build(),
            ).build()
    }

    companion object {
        private const val RESOURCES_VERSION = "g7-collector-56-warmup-accent"
        private const val OPEN_COLLECTOR_CLICK_ID = "open_g7_watch_collector"

        fun requestUpdate(context: Context) {
            TileService.getUpdater(context).requestUpdate(CgmCollectorTileService::class.java)
            TileService.getUpdater(context).requestUpdate(CgmGraphTileService::class.java)
        }
    }
}

internal fun withTileAlpha(
    color: Int,
    alpha: Int,
): Int = (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)

internal const val CGM_TILE_BACKGROUND = 0xFF181818.toInt()
internal const val CGM_TILE_CARD_BACKGROUND = 0xFF242424.toInt()
internal const val CGM_TILE_CARD_BORDER = 0xFF404040.toInt()
internal const val CGM_TILE_TEXT_PRIMARY = 0xFFF5F5F5.toInt()
internal const val CGM_TILE_TEXT_SECONDARY = 0xFFB5B5B5.toInt()
internal const val CGM_TILE_TEXT_DARK = 0xFF181818.toInt()
internal const val CGM_TILE_ACCENT = 0xFF6DE892.toInt()
internal const val CGM_TILE_WARNING = 0xFFFFC107.toInt()
internal const val CGM_TILE_ERROR = 0xFFFF5C69.toInt()
