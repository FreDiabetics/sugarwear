package app.sugarwear

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.inset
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
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.ModifiersBuilders.Background
import androidx.wear.protolayout.ModifiersBuilders.Border
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ModifiersBuilders.Corner
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ModifiersBuilders.Padding
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.ResourceBuilders.AndroidImageResourceByResId
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.ResourceBuilders.InlineImageResource
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import app.sugarlicious.model.ArgbContrast
import app.sugarlicious.model.GlucoseTrendSizing
import app.sugarlicious.model.SugarWearTypography
import app.sugarlicious.sensor.protocol.CgmReadingStatus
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

internal fun sugarWearTileFontFamily(manufacturer: String): String =
    if (manufacturer.equals("samsung", ignoreCase = true)) "sec" else "sans-serif"

class CgmCollectorTileService : TileService() {
    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deviceVendorOneTypefaces =
        CgmTileTypefaceCache { bold ->
            app.sugarlicious.uishared.loadDeviceTileTypeface(this, bold)
        }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        deviceVendorOneTypefaces.clear()
    }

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
        val reading =
            CgmReadingDatabase(this@CgmCollectorTileService).let { database ->
                try {
                    database.getLatest()
                } finally {
                    database.close()
                }
            }
        val persistedState = CgmSensorStateStore(this).read()
        val credentialsPresent = CgmCredentialStore(this).read() != null
        val pillState = deriveCgmStatusPillState(persistedState, credentialsPresent, lastValidReading = reading)
        val colorStore = CgmGraphColorStore(this)
        val appearanceStore = CgmAppearanceStore(this)
        val palette = appearanceStore.tileGlucosePalette()
        val logoColor = appearanceStore.load().argb(CgmAppearanceRole.MENU_SURFACE)
        val presentation =
            overviewGlucoseCircleData(
                reading,
                colorStore.readThresholds(),
                System.currentTimeMillis(),
                lowColor = palette.argb(CgmAppearanceRole.GLUCOSE_LOW),
                highColor = palette.argb(CgmAppearanceRole.GLUCOSE_HIGH),
                alarm = CgmAlarmCoordinator.pendingNotices(this).firstOrNull { it.type.usesGlucoseReading },
            )
        val warning = cgmWearTileWarning(this, persistedState, pillState, reading?.status == CgmReadingStatus.VALID, includeGlucoseAlarms = false)
        val device = requestParams.deviceConfiguration
        val square = cgmSquareTileSpec(device.screenWidthDp, device.screenHeightDp)
        val screenSide = minOf(device.screenWidthDp, device.screenHeightDp).takeIf { it > 0 } ?: 192
        val circleSide = centeredGlucoseCircleSideDp(screenSide.toFloat())
        val cardHeight = if (warning == null) circleSide else square.sideDp
        val density = device.screenDensity.takeIf { it > 0f } ?: resources.displayMetrics.density
        val glucoseScalePercent = appearanceStore.tileGlucoseScalePercent()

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
                            if (warning != null) {
                                setBackground(
                                    Background
                                        .Builder()
                                        .setColor(argb(palette.argb(CgmAppearanceRole.MENU_SURFACE)))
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
                        )
                    } else {
                        glucoseCircle(requestParams.scope, presentation, circleSide, density, glucoseScalePercent)
                    },
                ).build()

        val content =
            if (warning != null) {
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
        val token = listOf(presentation, warning, logoColor, circleSide, density, glucoseScalePercent, CgmAppearanceRole.entries.map { palette.argb(it) }, resources.configuration.fontScale, resources.configuration.densityDpi).hashCode()
        return RenderedTile(root, "$RESOURCES_VERSION-$token")
    }

    private fun glucoseCircle(
        scope: ProtoLayoutScope,
        data: OverviewGlucoseCircleData,
        side: Float,
        density: Float,
        glucoseScalePercent: Int,
    ): LayoutElementBuilders.LayoutElement {
        val scale = (side - 2f * OVERVIEW_GLUCOSE_RING_OUTSET_DP) / OVERVIEW_GLUCOSE_CIRCLE_DP
        val valueScale = GlucoseTrendSizing.scaleFactor(glucoseScalePercent)
        val glyphLimit = if (data.value.length > 3) 36f else OVERVIEW_GLUCOSE_VALUE_SP
        val valueSize = minOf(OVERVIEW_GLUCOSE_VALUE_SP * valueScale, glyphLimit) * scale
        return Box
            .Builder()
            .setWidth(dp(side))
            .setHeight(dp(side))
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .apply {
                if (data.showRing) {
                    val pixels = (side * density).roundToInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
                    try {
                        CanvasDrawScope().draw(
                            Density(density),
                            LayoutDirection.Ltr,
                            Canvas(bitmap.asImageBitmap()),
                            Size(pixels.toFloat(), pixels.toFloat()),
                        ) {
                            inset(OVERVIEW_GLUCOSE_RING_OUTSET_DP * density) {
                                drawOverviewGlucoseRing(data)
                            }
                        }
                        addContent(
                            Image
                                .Builder(scope)
                                .setImageResource(inlineTileBitmap(bitmap), "glucose-ring-${data.trend}-${data.ringColor}-${data.fillColor}-$pixels")
                                .setWidth(dp(side))
                                .setHeight(dp(side))
                                .build(),
                        )
                    } finally {
                        bitmap.recycle()
                    }
                }
                addContent(text(scope, data.value, valueSize, data.valueColor, bold = true))
                data.unit?.let { unit ->
                    addContent(
                        Box
                            .Builder()
                            .setWidth(dp(side))
                            .setHeight(dp(side))
                            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_BOTTOM)
                            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                            .setModifiers(
                                Modifiers
                                    .Builder()
                                    .setPadding(Padding.Builder().setBottom(dp(OVERVIEW_GLUCOSE_RING_OUTSET_DP + (20f + OVERVIEW_GLUCOSE_UNIT_LIFT_DP) * scale)).build())
                                    .build(),
                            ).addContent(text(scope, unit, OVERVIEW_GLUCOSE_UNIT_SP * scale, OVERVIEW_GLUCOSE_UNIT_COLOR, bold = true))
                            .build(),
                    )
                }
            }.build()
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

    /** DeviceVendor's Tile host ignores installed FlipFont families in native ProtoLayout text. */
    private fun deviceVendorOneText(
        scope: ProtoLayoutScope,
        value: String,
        size: Float,
        color: Int,
        bold: Boolean,
    ): LayoutElementBuilders.LayoutElement? {
        if (!android.os.Build.MANUFACTURER
                .equals("samsung", ignoreCase = true)
        ) {
            return null
        }
        val face = deviceVendorOneTypefaces.get(bold) ?: return null
        val bitmap = app.sugarlicious.uishared.renderDeviceTileTextBitmap(this, face, value, size, color)
        val density = resources.displayMetrics.density
        val image = inlineTileBitmap(bitmap)
        val id = "samsung_one_${value.hashCode()}_${size}_${color}_${bold}_${resources.configuration.fontScale}"
        val result =
            Image
                .Builder(scope)
                .setImageResource(image, id)
                .setWidth(dp(bitmap.width / density))
                .setHeight(dp(bitmap.height / density))
                .setModifiers(
                    Modifiers
                        .Builder()
                        .setSemantics(
                            androidx.wear.protolayout.ModifiersBuilders.Semantics
                                .Builder()
                                .setContentDescription(value)
                                .build(),
                        ).build(),
                ).build()
        bitmap.recycle()
        return result
    }

    private fun text(
        scope: ProtoLayoutScope,
        value: String,
        size: Float,
        color: Int,
        bold: Boolean,
    ): LayoutElementBuilders.LayoutElement =
        deviceVendorOneText(scope, value, size, color, bold) ?: Text
            .Builder()
            .setText(value)
            .setMaxLines(1)
            .setFontStyle(
                FontStyle
                    .Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .setWeight(sugarWearTileWeight(bold))
                    .setPreferredFontFamilies(sugarWearTileFontFamily(android.os.Build.MANUFACTURER))
                    .build(),
            ).build()

    companion object {
        private const val RESOURCES_VERSION = "g7-collector-36-alarm-center"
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
