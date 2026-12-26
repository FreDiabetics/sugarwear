package app.sugarwear

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.tiles.RequestBuilders
import app.sugarlicious.model.CgmGraphScaleMode
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GraphAxisScale
import app.sugarlicious.model.GraphBounds
import app.sugarlicious.model.GraphScaleAnchor
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.uishared.SharedWearCgmGraphRenderer
import app.sugarlicious.uishared.WearCgmGraphScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Canvas as ComposeCanvas

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CgmGraphTileTest {
    @Test fun `in app graph retains retired sensor dots as hollow contours`() {
        val palette = CgmAppearanceStore(context).load()
        val retired = reading("old", "old-session", 1, now - 40 * 60_000L, CgmReadingOrigin.LIVE)
        val active = reading("new", "new-session", 2, now - 2 * 60_000L, CgmReadingOrigin.LIVE)
        val view = CgmCollectorGraphView(context)
        view.bind(listOf(retired, active), palette, 3, now)
        view.layout(0, 0, 454, 220)
        val bitmap = android.graphics.Bitmap.createBitmap(454, 220, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            view.draw(android.graphics.Canvas(bitmap))
            val input = cgmSharedGraphInput(listOf(active), palette, CgmDirectToWatchSettingsStore(context), 3, now, styleOverride = CgmAppearanceStore(context).inAppGraphStyle())
            val density = context.resources.displayMetrics.density
            val scale =
                GraphAxisScale(
                    CgmGraphScaleMode.STATIC,
                    GraphBounds(WearCgmGraphScale.MINIMUM_MG_DL, input.maximumMgDl.toDouble()),
                    anchors =
                        listOf(
                            GraphScaleAnchor(70.0, 35.0 / 260.0),
                            GraphScaleAnchor(180.0, 110.0 / 260.0),
                        ),
                )
            val metrics = SharedWearCgmGraphRenderer.metrics(454, 220, density, input.thresholds, input.style, yScale = scale)
            val x = metrics.sampleXFor(input.timeWindow, retired.timestampEpochMs).toInt()
            val y = metrics.yFor(retired.glucoseMgDl).toInt()
            val radius = (input.style.dotRadiusDp.coerceIn(1.5f, 6f) * density).toInt()
            val background = bitmap.getPixel(x - radius - 4, y)
            assertEquals("Retired dots have no fill", background, bitmap.getPixel(x, y))
            assertTrue("Retired contour remains visible", (-1..1).any { dx -> bitmap.getPixel(x + radius + dx, y) != background })
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun `graph maximum survives store recreation and changes the tile cache key`() {
        val settings = CgmDirectToWatchSettingsStore(context)
        val palette = CgmAppearanceStore(context).load()
        val snapshot = CgmGraphTileSnapshot(emptyList(), palette, 2, now)
        assertEquals(400, settings.graphMaximumMgDl())
        assertTrue(cgmSharedGraphInput(emptyList(), palette, settings, 2, now).style.maximumScaleEnabled)
        assertTrue(cgmGraphTileGraphInput(snapshot, settings).style.maximumScaleEnabled)
        val mmol = app.sugarlicious.model.GlucoseUnit.MMOL_L
        settings.saveGlucoseUnit(mmol)
        assertEquals(mmol, cgmSharedGraphInput(emptyList(), palette, settings, 2, now).displayUnit)
        assertEquals(mmol, cgmGraphTileGraphInput(snapshot.copy(displayUnit = mmol), settings).displayUnit)
        assertTrue(snapshot.resourceVersion != snapshot.copy(displayUnit = mmol).resourceVersion)
        val adjusted = snapshot.copy(thresholds = snapshot.thresholds.copy(highMgDl = 190.0))
        assertEquals(190.0, cgmGraphTileGraphInput(adjusted, settings).thresholds.highMgDl, 0.0)
        assertTrue(snapshot.resourceVersion != adjusted.resourceVersion)
        listOf(200, 250, 300, 350, 400).forEach { maximum ->
            settings.saveGraphMaximumMgDl(maximum)
            val recreated = CgmDirectToWatchSettingsStore(context)
            assertEquals(maximum, recreated.graphMaximumMgDl())
            assertEquals(maximum, cgmSharedGraphInput(emptyList(), palette, recreated, 2, now).maximumMgDl)
            val changed = snapshot.copy(maximumMgDl = maximum)
            assertEquals(maximum, cgmGraphTileGraphInput(changed, recreated).maximumMgDl)
            if (maximum != snapshot.maximumMgDl) assertTrue(changed.resourceVersion != snapshot.resourceVersion)
        }
    }

    @Test fun `in app graph alarm button shows a tinted icon and remains accessible`() {
        var opened = false
        val target = cgmGraphAlarmMenuButton(context, Color.WHITE) { opened = true }
        assertTrue(target.drawable != null)
        assertEquals(Color.WHITE, target.imageTintList?.defaultColor)
        assertEquals(context.getString(R.string.cgm_graph_quick_settings_title), target.contentDescription)
        assertTrue(target.isClickable)
        assertTrue(target.performClick())
        assertTrue(opened)
    }

    @Test fun `graph tile header contains scale followed by CGM age and signed delta`() {
        val latest = reading("sensor", "session", 1, now - 4 * 60_000L, CgmReadingOrigin.LIVE)
        assertEquals("Diagramm · 2h · 4m · +1", cgmGraphHeader(context, 2, latest.copy(deltaMgDl = 1.0), now))
        assertEquals("Diagramm · 2h · 4m · -1", cgmGraphHeader(context, 2, latest.copy(deltaMgDl = -1.0), now))
        assertEquals("Diagramm · 2h · 4m · +0,5", cgmGraphHeader(context, 2, latest.copy(deltaMgDl = 9.0), now, app.sugarlicious.model.GlucoseUnit.MMOL_L))
        assertEquals("Diagramm · 2h · 4m", cgmGraphHeader(context, 2, latest, now))
        assertEquals("Diagramm · 2h", cgmGraphHeader(context, 2, null, now))
    }

    @Test fun `graph tile uses the overview header text and weight`() {
        val service = Robolectric.buildService(CgmGraphTileService::class.java).create().get()
        val device =
            DeviceParameters
                .Builder()
                .setScreenWidthDp(240)
                .setScreenHeightDp(240)
                .setScreenDensity(2f)
                .build()
        val request =
            RequestBuilders.TileRequest
                .Builder()
                .setDeviceConfiguration(device)
                .build()
        val snapshot = CgmGraphTileSnapshot(emptyList(), CgmAppearanceStore(context).load(), 2, now)
        val method = CgmGraphTileService::class.java.getDeclaredMethod("layout", RequestBuilders.TileRequest::class.java, CgmGraphTileSnapshot::class.java).apply { isAccessible = true }
        val root = method.invoke(service, request, snapshot) as androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
        val texts = textsIn(root)
        val header = texts.single { it.text!!.value == "Diagramm · 2h" }
        assertEquals(sugarWearTileWeight(true), header.fontStyle!!.weight!!.value)
        service.onDestroy()
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `collector tile uses one accessible circle image with value and unit`() {
        val timestamp = System.currentTimeMillis()
        val reading = reading("tile-header", "tile-session", 1, timestamp, CgmReadingOrigin.LIVE).copy(deltaMgDl = 5.0, trend = app.sugarlicious.model.Trend.FLAT)
        val state =
            app.sugarlicious.sensor.protocol
                .CgmPersistedState(
                    sensor = CgmSensor(reading.sensorId, reading.sessionId),
                    collectorEnabled = true,
                    lastReading = reading,
                )
        CgmSensorStateStore(context).save(state)
        kotlinx.coroutines.runBlocking {
            CgmReadingDatabase(context).let { database ->
                try {
                    database.insert(reading)
                } finally {
                    database.close()
                }
            }
        }
        val service = Robolectric.buildService(CgmCollectorTileService::class.java).create().get()
        try {
            val device =
                DeviceParameters
                    .Builder()
                    .setScreenWidthDp(226)
                    .setScreenHeightDp(226)
                    .setScreenDensity(2.125f)
                    .build()
            val request =
                RequestBuilders.TileRequest
                    .Builder()
                    .setDeviceConfiguration(device)
                    .build()
            val method = CgmCollectorTileService::class.java.getDeclaredMethod("onTileRequest", RequestBuilders.TileRequest::class.java).apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val future = method.invoke(service, request) as com.google.common.util.concurrent.ListenableFuture<androidx.wear.tiles.TileBuilders.Tile>
            val tile = future.get()
            val layout =
                tile.tileTimeline!!
                    .timelineEntries
                    .first()
                    .layout!!
            val root = layout.root!!
            assertTrue(textsIn(root).isEmpty())
            val circle = imagesIn(root).single { it.resourceId?.value == "sugarwear_glucose_circle" }
            val semantics = circle.modifiers?.semantics
            assertEquals("121, gleichbleibend, mg/dL", semantics?.contentDescription?.value)
            val resources = request.scope.collectResources()
            val inline = resources.idToImageMapping.getValue("sugarwear_glucose_circle").inlineResource!!
            val bitmap = BitmapFactory.decodeByteArray(inline.data, 0, inline.data.size)
            try {
                val center = bitmap.width / 2
                val radius = bitmap.width / 4
                val middle = center - radius..center + radius

                fun rowsWithColor(color: Int): List<Int> =
                    middle.filter { y ->
                        middle.any { x -> bitmap.getPixel(x, y) == color }
                    }

                val valueRows = rowsWithColor(Color.WHITE)
                // Antialiased edges of the white value can contain the same grey as the unit.
                val target = CgmAppearanceStore(context).load().argb(CgmAppearanceRole.MENU_SURFACE)
                assertEquals(target, bitmap.getPixel(center, middle.first))
                val sharedGray = overviewGlucoseInkColor(target)
                val unitRows = rowsWithColor(sharedGray).filter { it > valueRows.last() + 1 }
                assertTrue("The trend segment is white", (bitmap.width * 7 / 8 until bitmap.width).any { bitmap.getPixel(it, center) == Color.WHITE })
                val valueHeight = valueRows.last() - valueRows.first() + 1
                val unitHeight = unitRows.last() - unitRows.first() + 1
                val gap = unitRows.first() - valueRows.last()
                assertTrue("Unit height $unitHeight relative to value height $valueHeight", unitHeight < valueHeight * 0.5f)
                assertTrue("Unit starts $gap pixels below the value", gap.toFloat() / valueHeight in 0.22f..0.37f)
                assertEquals(center.toDouble(), (valueRows.first() + valueRows.last()) / 2.0, 2.0)
            } finally {
                bitmap.recycle()
            }
        } finally {
            service.onDestroy()
        }
    }

    private fun textsIn(element: androidx.wear.protolayout.LayoutElementBuilders.LayoutElement): List<androidx.wear.protolayout.LayoutElementBuilders.Text> =
        when (element) {
            is androidx.wear.protolayout.LayoutElementBuilders.Text -> listOf(element)
            is androidx.wear.protolayout.LayoutElementBuilders.Box -> element.contents.flatMap(::textsIn)
            is androidx.wear.protolayout.LayoutElementBuilders.Column -> element.contents.flatMap(::textsIn)
            is androidx.wear.protolayout.LayoutElementBuilders.Row -> element.contents.flatMap(::textsIn)
            else -> emptyList()
        }

    private fun imagesIn(element: androidx.wear.protolayout.LayoutElementBuilders.LayoutElement): List<androidx.wear.protolayout.LayoutElementBuilders.Image> =
        when (element) {
            is androidx.wear.protolayout.LayoutElementBuilders.Image -> listOf(element)
            is androidx.wear.protolayout.LayoutElementBuilders.Box -> element.contents.flatMap(::imagesIn)
            is androidx.wear.protolayout.LayoutElementBuilders.Column -> element.contents.flatMap(::imagesIn)
            else -> emptyList()
        }

    @Test fun `circle renders ring segment arrow and triangle in independent colors`() {
        val data =
            OverviewGlucoseCircleData(
                "123",
                "mg/dL",
                Color.WHITE,
                trend = app.sugarlicious.model.Trend.FLAT,
                isOutdated = false,
                showRing = true,
                range = CircleControl.TARGET,
            ).withCircleStyle(
                GlucoseCircleStyle(
                    mapOf(
                        CircleControl.RING_COLOR to Color.BLUE,
                        CircleControl.SEGMENT_COLOR to Color.RED,
                        CircleControl.ARROW_COLOR to Color.GREEN,
                        CircleControl.TRIANGLE_COLOR to Color.MAGENTA,
                        CircleControl.VALUE_COLOR to Color.YELLOW,
                        CircleControl.UNIT_COLOR to Color.CYAN,
                        CircleControl.TARGET to 0x55112233,
                        CircleControl.RING_WIDTH to 9,
                        CircleControl.VALUE_X to -4,
                        CircleControl.UNIT_Y to 4,
                    ),
                ),
            )
        val bitmap = Bitmap.createBitmap(348, 348, Bitmap.Config.ARGB_8888)
        try {
            CanvasDrawScope().draw(
                Density(2f),
                LayoutDirection.Ltr,
                ComposeCanvas(Canvas(bitmap)),
                Size(348f, 348f),
            ) { drawOverviewGlucoseCircle(data) }
            val colors = mutableSetOf<Int>()
            for (x in 0 until bitmap.width) for (y in 0 until bitmap.height) colors += bitmap.getPixel(x, y)
            for (ink in listOf(Color.BLUE, Color.RED, Color.GREEN, Color.MAGENTA, Color.YELLOW, Color.CYAN)) {
                assertTrue("Missing circle element $ink", ink in colors)
            }
            assertEquals(0x55, Color.alpha(bitmap.getPixel(174, 90)))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun `both units start the same distance below the digits regardless of the decimal comma`() {
        for (size in listOf(348, 276)) {
            val center = size / 2
            val positions =
                listOf("210" to "mg/dL", "11,7" to "mmol/L").map { (value, unit) ->
                    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                    try {
                        val data =
                            OverviewGlucoseCircleData(
                                value,
                                unit,
                                Color.WHITE,
                                trend = null,
                                isOutdated = false,
                                showRing = false,
                                valueScalePercent = OVERVIEW_GLUCOSE_MAX_TEXT_SCALE_PERCENT,
                            )
                        CanvasDrawScope().draw(
                            Density(2f),
                            LayoutDirection.Ltr,
                            ComposeCanvas(Canvas(bitmap)),
                            Size(size.toFloat(), size.toFloat()),
                        ) { drawOverviewGlucoseCircle(data) }
                        val rows = center - 70..center + 70
                        // For the decimal sample, measure the full-size digits to the left of the comma.
                        val digitColumns = (center - 80)..(if (',' in value) center else center + 80)
                        val digitBottom =
                            rows.last { y ->
                                digitColumns.any { x ->
                                    val pixel = bitmap.getPixel(x, y)
                                    Color.alpha(pixel) >= 32 && Color.red(pixel) > 200
                                }
                            }
                        val unitRed = Color.red(OVERVIEW_GLUCOSE_UNIT_COLOR)
                        val unitTop =
                            rows.first { y ->
                                (center - 70..center + 70).any { x ->
                                    val pixel = bitmap.getPixel(x, y)
                                    Color.alpha(pixel) >= 32 && Color.red(pixel) in (unitRed - 6)..(unitRed + 6)
                                }
                            }
                        digitBottom to unitTop
                    } finally {
                        bitmap.recycle()
                    }
                }
            val (mgDl, mmolL) = positions
            assertTrue("The unit starts below the digits", mgDl.second > mgDl.first)
            val context = "Ink positions on a $size px canvas ($mgDl versus $mmolL)"
            assertEquals(context, mmolL.first.toDouble(), mgDl.first.toDouble(), 1.0)
            assertEquals(context, mmolL.second.toDouble(), mgDl.second.toDouble(), 1.0)
            assertEquals(context, (mmolL.second - mmolL.first).toDouble(), (mgDl.second - mgDl.first).toDouble(), 1.0)
        }
    }

    @Test fun `high and low text keep a margin inside the filled circle`() {
        val colors =
            listOf(
                Triple("210", "mg/dL", SugarWearAlarmType.HIGH),
                Triple("HOCH", null, SugarWearAlarmType.HIGH),
                Triple("TIEF", null, SugarWearAlarmType.LOW),
            )
        val size = 348
        val center = size / 2
        val fillRadius = 113
        val boundaryHeights = mutableListOf<Int>()
        for ((value, unit, alarm) in colors) {
            val textRadius = if (unit == null) 104 else 112
            val isHigh = alarm == SugarWearAlarmType.HIGH
            val textColor = if (isHigh) Color.BLACK else Color.WHITE
            val paletteRole = if (isHigh) CgmAppearanceRole.GLUCOSE_HIGH else CgmAppearanceRole.GLUCOSE_LOW
            val data =
                OverviewGlucoseCircleData(
                    value,
                    unit,
                    textColor,
                    fillColor = paletteRole.defaultArgb,
                    trend = null,
                    isOutdated = false,
                    showRing = true,
                    valueScalePercent = OVERVIEW_GLUCOSE_MAX_TEXT_SCALE_PERCENT,
                )
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            try {
                CanvasDrawScope().draw(
                    Density(2f),
                    LayoutDirection.Ltr,
                    ComposeCanvas(Canvas(bitmap)),
                    Size(size.toFloat(), size.toFloat()),
                ) { drawOverviewGlucoseCircle(data) }
                var matchingPixels = 0
                var firstRow = fillRadius
                var lastRow = -fillRadius
                for (y in -fillRadius..fillRadius) {
                    for (x in -fillRadius..fillRadius) {
                        val radiusSquared = x * x + y * y
                        if (radiusSquared <= fillRadius * fillRadius && bitmap.getPixel(center + x, center + y) == textColor) {
                            assertTrue("$value text reaches the circle edge", radiusSquared <= textRadius * textRadius)
                            matchingPixels++
                            firstRow = minOf(firstRow, y)
                            lastRow = maxOf(lastRow, y)
                        }
                    }
                }
                assertTrue("$value text is visible", matchingPixels > 200)
                if (unit == null) boundaryHeights.add(lastRow - firstRow + 1)
            } finally {
                bitmap.recycle()
            }
        }
        assertEquals(boundaryHeights[0].toDouble(), boundaryHeights[1].toDouble(), 2.0)
    }

    private val context =
        androidx.test.core.app.ApplicationProvider
            .getApplicationContext<android.content.Context>()
    private val now = 20_000_000L

    @Test fun `rounded square sizing is responsive and safe on round watches`() {
        listOf(192 to 192, 227 to 227, 240 to 240, 220 to 180).forEach { (width, height) ->
            val spec = cgmSquareTileSpec(width, height)
            assertEquals(minOf(width, height) * 0.76f, spec.sideDp, 0.01f)
            assertTrue(spec.sideDp < minOf(width, height))
            assertTrue(spec.cornerRadiusDp > 0f)
            assertTrue(spec.cornerRadiusDp < spec.sideDp / 2f)
        }
    }

    @Test fun `graph tile uses measured time and preserves overlapping sensor sessions`() {
        val oldSession = reading("sensor-old", "session-old", 1, now - 40 * 60_000L, CgmReadingOrigin.LIVE)
        val backfill = reading("sensor-new", "session-new", 2, now - 20 * 60_000L, CgmReadingOrigin.BACKFILL)
        val live = reading("sensor-new", "session-new", 3, now - 2 * 60_000L, CgmReadingOrigin.LIVE)
        val input =
            cgmSharedGraphInput(
                readings = listOf(oldSession, live, backfill),
                palette = CgmAppearanceStore(context).load(),
                settings = CgmDirectToWatchSettingsStore(context),
                graphHours = 3,
                nowEpochMs = now,
            )

        assertEquals(listOf(oldSession.timestampEpochMs, backfill.timestampEpochMs, live.timestampEpochMs), input.history.map { it.measuredAtEpochMs })
        assertTrue(input.timeWindow.plotX(backfill.timestampEpochMs, 0f, 100f) < input.timeWindow.plotX(live.timestampEpochMs, 0f, 100f))
        assertEquals(cgmCollectorGraphWindow(now, 3), input.timeWindow)
    }

    @Test fun `graph tile moves scale and age out of the bitmap overlay`() {
        val snapshot =
            CgmGraphTileSnapshot(
                readings = listOf(reading("sensor", "session", 1, now - 3 * 60_000L, CgmReadingOrigin.LIVE)),
                palette = CgmAppearanceStore(context).load(),
                graphHours = 2,
                nowEpochMs = now,
            )

        assertEquals("", cgmGraphTileGraphInput(snapshot, CgmDirectToWatchSettingsStore(context)).topLeftLabel)
    }

    @Test fun `live copy wins over duplicate backfill without inventing a point`() {
        val backfill = reading("sensor", "session", 7, now - 5 * 60_000L, CgmReadingOrigin.BACKFILL)
        val live = backfill.copy(id = "live", origin = CgmReadingOrigin.LIVE, receivedAtEpochMs = now)
        val normalized = normalizeCgmLocalHistory(listOf(backfill, live))

        assertEquals(1, normalized.size)
        assertEquals(CgmReadingOrigin.LIVE, normalized.single().origin)
    }

    @Test fun `sequence metadata cannot create a second graph point for one measurement`() {
        val backfill = reading("sensor", "session", 7, now - 5 * 60_000L, CgmReadingOrigin.BACKFILL)
        val live = backfill.copy(id = "live", sequenceNumber = 7007, origin = CgmReadingOrigin.LIVE, receivedAtEpochMs = now)

        val input =
            cgmSharedGraphInput(
                readings = listOf(backfill, live),
                palette = CgmAppearanceStore(context).load(),
                settings = CgmDirectToWatchSettingsStore(context),
                graphHours = 3,
                nowEpochMs = now,
            )

        assertEquals(1, input.history.size)
    }

    @Test fun `both SugarWear tile providers are registered`() {
        val services =
            context.packageManager
                .queryIntentServices(
                    Intent("androidx.wear.tiles.action.BIND_TILE_PROVIDER").setPackage(context.packageName),
                    0,
                ).map { it.serviceInfo.name }
                .toSet()

        assertTrue(services.any { it.endsWith("CgmCollectorTileService") })
        assertTrue(services.any { it.endsWith("CgmGraphTileService") })
    }

    @Test fun `graph tile returns a square layout and an inline graph resource`() {
        val device =
            DeviceParameters
                .Builder()
                .setScreenWidthDp(192)
                .setScreenHeightDp(192)
                .setScreenDensity(2f)
                .build()
        val service = Robolectric.buildService(CgmGraphTileService::class.java).create().get()
        val request =
            RequestBuilders.TileRequest
                .Builder()
                .setDeviceConfiguration(device)
                .build()
        val tile = service.onTileRequest(request).get()
        val resources = request.scope.collectResources()

        assertTrue(tile.resourcesVersion.startsWith("g7-graph-17-glucose-units-400-MG_DL-"))
        assertTrue(request.scope.hasResources())
        val inline = resources.idToImageMapping.getValue("sugarwear_graph").inlineResource!!
        val content = cgmGraphTileContentSpec(192, 192)
        assertEquals((content.widthDp * 2f).roundToInt(), inline.widthPx)
        assertEquals((content.heightDp * 2f).roundToInt(), inline.heightPx)
        val decoded = BitmapFactory.decodeByteArray(inline.data, 0, inline.data.size)
        assertEquals(inline.widthPx, decoded.width)
        assertEquals(inline.heightPx, decoded.height)
        decoded.recycle()
        service.onDestroy()
    }

    @Test fun `backfill changes graph resource version even when latest reading is unchanged`() {
        val latest = reading("sensor", "session", 3, now - 60_000L, CgmReadingOrigin.LIVE)
        val base =
            CgmGraphTileSnapshot(
                readings = listOf(latest),
                palette = CgmAppearanceStore(context).load(),
                graphHours = 3,
                nowEpochMs = now,
            )
        val withBackfill =
            base.copy(
                readings = base.readings + reading("sensor", "session", 2, now - 6 * 60_000L, CgmReadingOrigin.BACKFILL),
            )

        assertTrue(base.resourceVersion != withBackfill.resourceVersion)
    }

    @Test fun `light dark and pure black tiles keep stale samples at the measured time on every ceiling`() {
        val appearance = CgmAppearanceStore(context)
        val dark = appearance.tileGraphPalette(app.sugarlicious.model.AppearanceMode.DARK)
        val light = appearance.tileGraphPalette(app.sugarlicious.model.AppearanceMode.LIGHT)
        val black = CgmAppearancePalette(mapOf(CgmAppearanceRole.GRAPH_BACKGROUND to Color.BLACK))
        val settings = CgmDirectToWatchSettingsStore(context)
        val sample = reading("sensor", "session", 1, now - 20 * 60_000L, CgmReadingOrigin.LIVE)
        val service = Robolectric.buildService(CgmGraphTileService::class.java).create().get()
        for (palette in listOf(light, dark, black)) {
            for (ceiling in listOf(200, 250, 300, 350, 400)) {
                val snapshot = CgmGraphTileSnapshot(listOf(sample), palette, 2, now, maximumMgDl = ceiling)
                val input = cgmGraphTileGraphInput(snapshot, settings)
                val metrics = renderMetrics(input, 240, 150)
                val x = metrics.sampleXFor(input.timeWindow, sample.timestampEpochMs).toInt()
                val y = metrics.yFor(sample.glucoseMgDl).toInt()
                val image = service.renderGraphBitmap(snapshot, 240, 150, 1f)
                assertEquals(input.palette.dotInRange, image.getPixel(x, y))
                assertTrue(x < metrics.plot.right - 10)
                image.recycle()
            }
        }
        service.onDestroy()
    }

    @Test fun `stored history produces visible graph dots at small and Galaxy round sizes`() {
        val palette = CgmAppearanceStore(context).load()
        val snapshot =
            CgmGraphTileSnapshot(
                readings =
                    listOf(
                        reading("sensor", "session", 1, now - 10 * 60_000L, CgmReadingOrigin.BACKFILL),
                        reading("sensor", "session", 2, now - 5 * 60_000L, CgmReadingOrigin.LIVE),
                        reading("sensor", "session", 3, now - 60_000L, CgmReadingOrigin.LIVE),
                    ),
                palette = palette,
                graphHours = 3,
                nowEpochMs = now,
            )
        val service = Robolectric.buildService(CgmGraphTileService::class.java).create().get()

        listOf(192 to 112, 454 to 220).forEach { (width, height) ->
            val bitmap = service.renderGraphBitmap(snapshot, width, height, 1f)
            val input =
                cgmSharedGraphInput(
                    snapshot.readings,
                    snapshot.palette,
                    CgmDirectToWatchSettingsStore(context),
                    snapshot.graphHours,
                    snapshot.nowEpochMs,
                )
            val metrics = renderMetrics(input, width, height)
            assertTrue(
                input.history.any { sample ->
                    val x = metrics.xFor(input.timeWindow, sample.measuredAtEpochMs).toInt().coerceIn(0, bitmap.width - 1)
                    val y = metrics.yFor(sample.valueMgDl).toInt().coerceIn(0, bitmap.height - 1)
                    val referenceX = (x - 15).coerceAtLeast(0)
                    bitmap.getPixel(x, y) != bitmap.getPixel(referenceX, y)
                },
            )
            bitmap.recycle()
        }
        service.onDestroy()
    }

    @Test fun `graph uses the overview inset and fits round tile heights`() {
        listOf(192 to 192, 227 to 227, 240 to 240, 220 to 180).forEach { (width, height) ->
            val side = minOf(width, height)
            val graph = cgmGraphTileContentSpec(width, height)
            assertEquals(side - 2f * CGM_OVERVIEW_HORIZONTAL_INSET_DP, graph.widthDp, 0.01f)
            assertEquals(minOf(CGM_OVERVIEW_GRAPH_HEIGHT_DP, side - 72).toFloat(), graph.heightDp, 0.01f)
        }
    }

    @Test fun `tile uses the overview appearance period and active alarm guides`() {
        val appearance = CgmAppearanceStore(context)
        val settings = CgmDirectToWatchSettingsStore(context)
        settings.saveGraphHours(3)
        appearance.setTileGraphHours(12)
        appearance.saveTileGraphColor(CgmAppearanceRole.GRAPH_BACKGROUND, Color.MAGENTA)
        appearance.save(CgmAppearanceRole.GRAPH_BACKGROUND, Color.CYAN)
        appearance.setInAppGraphTimeAxisEnabled(false)
        appearance.setInAppDotOutlineWidths(historical = 0.55f)
        appearance.setInAppDotOutlineWidths(current = 2.25f)
        val activeProfile = SugarWearAlarmProfile.NIGHT
        val profileRules =
            mapOf(
                SugarWearAlarmType.LOW to SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.LOW).copy(thresholdMgDl = 83.0),
                SugarWearAlarmType.HIGH to SugarWearAlarmDefaults.defaultRule(SugarWearAlarmType.HIGH).copy(thresholdMgDl = 195.0),
            )
        SugarWearAlarmMigration.writeSettings(context, SugarWearAlarmSettings(manualProfile = activeProfile, nightRules = profileRules))

        val service = Robolectric.buildService(CgmGraphTileService::class.java).create().get()
        try {
            val snapshot = kotlinx.coroutines.runBlocking { service.snapshot() }
            val input = cgmGraphTileGraphInput(snapshot, settings)
            assertEquals(3, snapshot.graphHours)
            assertEquals(Color.CYAN, input.palette.background)
            assertEquals(appearance.inAppGraphStyle().timeAxisEnabled, input.style.timeAxisEnabled)
            assertEquals(0.55f, input.style.historicalDotOutlineWidthDp, 0.001f)
            assertEquals(2.25f, input.style.currentDotOutlineWidthDp, 0.001f)
            assertTrue(input.compactLowRange)
            assertEquals(83.0, input.guideThresholds.lowMgDl, 0.0)
            assertEquals(195.0, input.guideThresholds.highMgDl, 0.0)
            val changed = snapshot.copy(guideThresholds = snapshot.guideThresholds.copy(highMgDl = 205.0))
            assertTrue(snapshot.resourceVersion != changed.resourceVersion)
        } finally {
            service.onDestroy()
        }
    }

    @Test fun `overview and tile draw the same plot pixels at matching dimensions`() {
        val appearance = CgmAppearanceStore(context)
        val palette = appearance.load()
        val readings =
            listOf(
                reading("sensor", "session", 1, now - 40 * 60_000L, CgmReadingOrigin.LIVE).copy(glucoseMgDl = 59.0),
                reading("sensor", "session", 2, now - 25 * 60_000L, CgmReadingOrigin.LIVE).copy(glucoseMgDl = 119.0),
                reading("sensor", "session", 3, now - 5 * 60_000L, CgmReadingOrigin.LIVE).copy(glucoseMgDl = 214.0),
            )
        val fingersticks = listOf(FingerstickEntry("journal", "8.0", "mmol/L", now - 18 * 60_000L))
        val snapshot =
            CgmGraphTileSnapshot(
                readings,
                palette,
                3,
                now,
                graphStyle = appearance.inAppGraphStyle(),
                guideThresholds = cgmGraphAlarmGuides(CgmAlarmSettingsStore.readActive(context, now)),
                bloodGlucoseMarkers = cgmGraphFingerstickMarkers(fingersticks),
            )
        val width = 400
        val height = 280
        val view = CgmCollectorGraphView(context)
        view.setFingersticks(fingersticks)
        view.bind(readings, palette, 3, now)
        view.layout(0, 0, width, height)
        val app = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val service = Robolectric.buildService(CgmGraphTileService::class.java).create().get()
        val tile = service.renderGraphBitmap(snapshot, width, height, context.resources.displayMetrics.density)
        try {
            view.draw(Canvas(app))
            // The surfaces behind the rounded corners are composed by different hosts.
            val appPlot = Bitmap.createBitmap(app, 24, 24, width - 48, height - 48)
            val tilePlot = Bitmap.createBitmap(tile, 24, 24, width - 48, height - 48)
            try {
                assertTrue(appPlot.sameAs(tilePlot))
            } finally {
                appPlot.recycle()
                tilePlot.recycle()
            }
        } finally {
            app.recycle()
            tile.recycle()
            service.onDestroy()
        }
    }

    private fun renderMetrics(input: app.sugarlicious.uishared.SharedWearCgmGraphInput, width: Int, height: Int): app.sugarlicious.uishared.SharedWearCgmGraphMetrics {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            checkNotNull(SharedWearCgmGraphRenderer.render(Canvas(bitmap), width, height, 1f, 1f, input))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun `outside the graph contour matches the tile while graph fills the contour`() {
        val palette = CgmAppearanceStore(context).load()
        val snapshot =
            CgmGraphTileSnapshot(
                readings = emptyList(),
                palette = palette,
                graphHours = 3,
                nowEpochMs = now,
            )
        val service = Robolectric.buildService(CgmGraphTileService::class.java).create().get()

        val bitmap = service.renderGraphBitmap(snapshot, 300, 180, 1f)

        assertEquals(palette.argb(CgmAppearanceRole.MENU_BACKGROUND), bitmap.getPixel(0, 0))
        assertTrue(
            bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) !=
                palette.argb(CgmAppearanceRole.MENU_BACKGROUND),
        )
        assertEquals(Color.alpha(bitmap.getPixel(0, 0)), 255)
        bitmap.recycle()
        service.onDestroy()
    }

    private fun reading(
        sensor: String,
        session: String,
        sequence: Long,
        measuredAt: Long,
        origin: CgmReadingOrigin,
    ) = CgmReading(
        id = "$sensor-$sequence-$origin",
        source = DataSourceId.DEXCOM_G7_WATCH,
        sensorId = sensor,
        sessionId = session,
        glucoseMgDl = 120.0 + sequence,
        timestampEpochMs = measuredAt,
        receivedAtEpochMs = now,
        sequenceNumber = sequence,
        status = CgmReadingStatus.VALID,
        origin = origin,
    )
}
