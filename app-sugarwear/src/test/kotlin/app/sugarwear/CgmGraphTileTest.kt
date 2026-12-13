package app.sugarwear

import android.content.Intent
import android.graphics.Color
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.ResourceBuilders.IMAGE_FORMAT_RGB_565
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
        val snapshot = CgmGraphTileSnapshot(emptyList(), palette, CgmStatusPillState.CONNECTED, 2, now)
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
        assertEquals("Verlauf 2h · 4m · +1", cgmGraphTileHeaderLabel(2, latest.copy(deltaMgDl = 1.0), now))
        assertEquals("Verlauf 2h · 4m · -1", cgmGraphTileHeaderLabel(2, latest.copy(deltaMgDl = -1.0), now))
        assertEquals("Verlauf 2h · 4m", cgmGraphTileHeaderLabel(2, latest, now))
        assertEquals("Verlauf 2h", cgmGraphTileHeaderLabel(2, null, now))
    }

    @Test fun `graph title is regular and scale metadata is bold`() {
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
        val snapshot = CgmGraphTileSnapshot(emptyList(), CgmAppearanceStore(context).load(), CgmStatusPillState.CONNECTED, 2, now)
        val method = CgmGraphTileService::class.java.getDeclaredMethod("layout", RequestBuilders.TileRequest::class.java, CgmGraphTileSnapshot::class.java).apply { isAccessible = true }
        val root = method.invoke(service, request, snapshot) as androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
        val texts = textsIn(root)
        val title = texts.single { it.text!!.value == "Verlauf" }
        val metadata = texts.single { it.text!!.value.trim() == "2h" }
        assertEquals(sugarWearTileWeight(false), title.fontStyle!!.weight!!.value)
        assertEquals(sugarWearTileWeight(true), metadata.fontStyle!!.weight!!.value)
        service.onDestroy()
    }

    @Test
    @Config(shadows = [PausedOverviewCredentialShadow::class])
    fun `collector tile shows only the bold grey unit below the white value`() {
        val timestamp = System.currentTimeMillis()
        val reading = reading("tile-header", "tile-session", 1, timestamp, CgmReadingOrigin.LIVE).copy(deltaMgDl = 5.0)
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
            val texts = textsIn(layout.root!!)
            assertTrue(texts.none { it.text!!.value == "Gewebeglukose" })
            val title = texts.single { it.text!!.value == "Glukose" }
            assertEquals(400, title.fontStyle!!.weight!!.value)
            assertEquals(listOf("Glukose", "121", "mg/dL"), texts.map { it.text!!.value })
            val value = texts.single { it.text!!.value == "121" }
            val unit = texts.single { it.text!!.value == "mg/dL" }
            assertEquals(0xFFFFFFFF.toInt(), value.fontStyle!!.color!!.argb)
            assertEquals(OVERVIEW_GLUCOSE_UNIT_COLOR, unit.fontStyle!!.color!!.argb)
            assertEquals(700, unit.fontStyle!!.weight!!.value)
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
                pillState = CgmStatusPillState.CONNECTED,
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

    @Test fun `graph empty states are explicit and history remains visible while stale`() {
        assertEquals("Keine Daten", cgmGraphEmptyLabel(CgmStatusPillState.CONNECTED, false))
        assertEquals("Signalverlust", cgmGraphEmptyLabel(CgmStatusPillState.SIGNAL_LOSS, false))
        assertEquals("Sensorfehler", cgmGraphEmptyLabel(CgmStatusPillState.SENSOR_ERROR, false))
        assertEquals("Kein aktiver Sensor", cgmGraphEmptyLabel(CgmStatusPillState.NO_ACTIVE_SENSOR, false))
        assertEquals("", cgmGraphEmptyLabel(CgmStatusPillState.SIGNAL_LOSS, true))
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

        assertTrue(tile.resourcesVersion.startsWith("g7-graph-15-fixed-scale-400-MG_DL-"))
        assertTrue(request.scope.hasResources())
        val inline = resources.idToImageMapping.getValue("sugarwear_graph").inlineResource!!
        val content = cgmGraphTileContentSpec(192, 192)
        assertEquals(IMAGE_FORMAT_RGB_565, inline.format)
        assertEquals((content.widthDp * 2f).toInt(), inline.widthPx)
        assertEquals((content.heightDp * 2f).toInt(), inline.heightPx)
        assertEquals(inline.widthPx * inline.heightPx * 2, inline.data.size)
        service.onDestroy()
    }

    @Test fun `backfill changes graph resource version even when latest reading is unchanged`() {
        val latest = reading("sensor", "session", 3, now - 60_000L, CgmReadingOrigin.LIVE)
        val base =
            CgmGraphTileSnapshot(
                readings = listOf(latest),
                palette = CgmAppearanceStore(context).load(),
                pillState = CgmStatusPillState.CONNECTED,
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
                val snapshot = CgmGraphTileSnapshot(listOf(sample), palette, CgmStatusPillState.SIGNAL_LOSS, 2, now, maximumMgDl = ceiling)
                val input = cgmGraphTileGraphInput(snapshot, settings)
                val metrics = SharedWearCgmGraphRenderer.metrics(240, 150, 1f, input.thresholds, input.style, ceiling)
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
                pillState = CgmStatusPillState.CONNECTED,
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
            val metrics = SharedWearCgmGraphRenderer.metrics(width, height, 1f, input.thresholds, input.style)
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

    @Test fun `graph fills the existing tile contour without an inner surface`() {
        listOf(192 to 192, 227 to 227, 240 to 240, 220 to 180).forEach { (width, height) ->
            val square = cgmSquareTileSpec(width, height)
            val graph = cgmGraphTileContentSpec(width, height)
            assertEquals(square.sideDp, graph.widthDp, 0.01f)
            assertEquals(square.sideDp - 21f, graph.heightDp, 0.01f)
            assertEquals(square.cornerRadiusDp, graph.cornerRadiusDp, 0.01f)
            assertEquals(0f, graph.outerPaddingDp, 0f)
        }
    }

    @Test fun `tile graph settings and colors are independent from in app graph`() {
        val appearance = CgmAppearanceStore(context)
        val inApp = CgmDirectToWatchSettingsStore(context)
        appearance.resetTileGraph()
        assertTrue(appearance.tileGraphStyle().timeAxisEnabled)
        inApp.saveGraphHours(3)

        appearance.setTileGraphHours(12)
        appearance.saveTileGraphStyle(appearance.tileGraphStyle().copy(dotRadiusDp = 5f, timeAxisEnabled = true))
        appearance.saveTileGraphColor(CgmAppearanceRole.GRAPH_BACKGROUND, Color.MAGENTA)

        assertEquals(12, appearance.tileGraphHours())
        assertEquals(3, inApp.graphHours())
        assertEquals(5f, appearance.tileGraphStyle().dotRadiusDp, 0f)
        assertTrue(appearance.tileGraphStyle().timeAxisEnabled)
        assertEquals(Color.MAGENTA, appearance.tileGraphPalette().argb(CgmAppearanceRole.GRAPH_BACKGROUND))
        assertTrue(Color.MAGENTA != appearance.load().argb(CgmAppearanceRole.GRAPH_BACKGROUND))
    }

    @Test fun `outside the graph contour matches the tile while graph fills the contour`() {
        val palette = CgmAppearanceStore(context).load()
        val snapshot =
            CgmGraphTileSnapshot(
                readings = emptyList(),
                palette = palette,
                pillState = CgmStatusPillState.SIGNAL_LOSS,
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
