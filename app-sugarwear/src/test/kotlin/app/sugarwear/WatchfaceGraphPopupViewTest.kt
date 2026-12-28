package app.sugarwear

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import app.sugarlicious.complications.COMPLICATION_CGM_THRESHOLD_PREFERENCES
import app.sugarlicious.complications.WatchfaceGraphProfile
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmPersistedState
import app.sugarlicious.sensor.protocol.CgmReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchfaceGraphPopupViewTest {
    @Test
    fun `ApeX renders the selected metallic colors across the full popup`() {
        val plate = Bitmap.createBitmap(535, 535, Bitmap.Config.ARGB_8888)
        plate.eraseColor(Color.BLACK)
        for (x in 268 until plate.width) {
            for (y in 0 until plate.height) plate.setPixel(x, y, Color.BLUE)
        }
        val popup = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        val paint = apexMetallicPaint(plate, 480, 480)
        Canvas(popup).drawPaint(paint)
        assertEquals(Color.BLUE, popup.getPixel(460, 240))
        assertEquals(Color.BLACK, popup.getPixel(20, 240))
        assertEquals(Color.BLUE, popup.getPixel(465, 40))
        assertEquals(Color.BLACK, popup.getPixel(15, 40))
        plate.recycle()
        popup.recycle()
    }

    @Test
    fun `ApeX uses the panel color when a texture is unavailable`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val link = "app://sugarwear.watchface-graph/apex?color=FFFFFFFF&background=FF3A3A3A"
        for (texture in listOf(null, "01", "13", "sage")) {
            val uri = Uri.parse(link + (texture?.let { "&texture=$it" } ?: ""))
            val target = requireNotNull(GraphPopupTarget.parse(uri))
            assertEquals(texture, target.texture)
            val view = WatchfaceGraphPopupView(context, target).apply { layout(0, 0, 320, 320) }
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            assertEquals(0xFF3A3A3A.toInt(), bitmap.getPixel(160, 160))
            bitmap.recycle()
        }
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("$link&texture=other")))
    }

    @Test
    fun `dial graph popups reserve a right column for both alarm limits`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val now = 50_000_000L
        val readings = listOf(reading(120.0, now - 30 * 60_000L), reading(124.0, now))
        val state = CgmOverviewState(CgmOverviewSnapshot(CgmPersistedState(), false, readings, null), now)
        for (name in listOf("axis", "pulse", "atlas")) {
            val uri = Uri.parse("app://sugarwear.watchface-graph/$name?color=FFF48923&background=FF000000")
            val target = requireNotNull(GraphPopupTarget.parse(uri))
            val view =
                WatchfaceGraphPopupView(context, target).apply {
                    layout(0, 0, 365, 320)
                    update(state)
                }
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val highInk = if (name == "atlas") target.argb else Color.WHITE
            val lowInk = if (name == "atlas") target.argb else Color.LTGRAY
            val highLabel = (326..362).any { x -> (20..159).any { y -> bitmap.getPixel(x, y) == highInk } }
            val lowLabel = (326..362).any { x -> (160..299).any { y -> bitmap.getPixel(x, y) == lowInk } }
            assertTrue("$name high limit", highLabel)
            assertTrue("$name low limit", lowLabel)
            bitmap.recycle()
        }
    }

    @Test
    fun `SugarWear graph popups preserve the palette and use their native slot bounds`() {
        fun target(name: String) =
            requireNotNull(
                GraphPopupTarget.parse(Uri.parse("app://sugarwear.watchface-graph/$name?color=FFF48823&background=FF40483C")),
            )
        val atlas = target("atlas")
        val pulse = target("pulse")
        val axis = target("axis")
        assertEquals(Rect(100.5f, 96.75f, 259.5f, 152.25f), graphPopupComplicationBounds(axis, 360f, 360f))
        assertEquals(0xFF40483C.toInt(), atlas.backgroundArgb)
        assertEquals(0xFFF48823.toInt(), atlas.rangeInk?.guideColor)
        assertEquals(android.graphics.Color.WHITE, pulse.rangeInk?.target)
        assertEquals(pulse.argb, pulse.rangeInk?.low)
        assertEquals(pulse.argb, pulse.rangeInk?.high)
        val pair = requireNotNull(GraphPopupTarget.parse(Uri.parse("app://sugarwear.watchface-graph/pulse?color=FFFF6E00&low=FF590B11&background=FF1E1E1E")))
        assertEquals(0xFF590B11.toInt(), pair.rangeInk?.low)
        assertEquals(0xFFFF6E00.toInt(), pair.rangeInk?.high)
        assertEquals(Color.WHITE, pair.rangeInk?.target)
        assertEquals(android.graphics.Color.WHITE, axis.rangeInk?.target)
        val uri = "app://sugarwear.watchface-graph/atlas?color=FFF48823&background=FF40483C"
        for (style in app.sugarlicious.complications.AtlasGraphStyle.entries) {
            assertEquals(style, GraphPopupTarget.parse(Uri.parse("$uri&style=${style.name.lowercase()}"))?.atlasStyle)
        }
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("$uri&style=unknown")))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("$uri&style=dots&style=line")))
        val themed = requireNotNull(GraphPopupTarget.parse(Uri.parse("$uri&title=FFFFFFFF&value=FF10704B")))
        assertEquals(android.graphics.Color.WHITE, themed.atlasTitleArgb)
        assertEquals(0xFF10704B.toInt(), themed.atlasValueArgb)
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("$uri&value=FF10704B&value=FFFFFFFF")))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("$uri&title=00FFFFFF")))
        assertEquals(Rect(65.25f, 132f, 294.75f, 216f), graphPopupComplicationBounds(atlas, 360f, 360f))
        assertEquals(Rect(115.5f, 210f, 244.5f, 252f), graphPopupComplicationBounds(pulse, 360f, 360f))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("app://sugarwear.watchface-graph/atlas?color=00000000&background=FF40483C")))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("app://sugarwear.watchface-graph/pulse?color=FFFFFFFF&color=FFFFFFFF&background=FF40483C")))
    }

    @Test
    fun `ApeX popup uses the watchface accent for both out-of-range bands and the outline`() {
        val green = 0xFF00AA66.toInt()
        val accent = "app://sugarwear.watchface-graph/apex?color=FFFFFFFF&low=FF00AA66&high=FF00AA66&outline=FF00AA66"
        val target = requireNotNull(GraphPopupTarget.parse(Uri.parse(accent)))
        val ink = requireNotNull(target.rangeInk)
        assertEquals(green, ink.low)
        assertEquals(green, ink.high)
        assertEquals(Color.WHITE, ink.target)
        assertEquals(green, target.outlineArgb)
    }

    @Test
    fun `Einfach Ultra popup uses the dial palette and returns to the graph slot`() {
        val link = "app://sugarwear.watchface-graph/simpleultra?color=FFFAFAFA&low=FFFF4137&high=FFFEBA18&outline=FFFF5F0D&background=FF1C1C1C"
        val target = requireNotNull(GraphPopupTarget.parse(Uri.parse(link)))
        assertEquals(WatchfaceGraphProfile.SIMPLEULTRA, target.profile)
        assertEquals(0xFFFAFAFA.toInt(), target.argb)
        assertEquals(0xFFFF5F0D.toInt(), target.outlineArgb)
        assertEquals(0xFF1C1C1C.toInt(), target.backgroundArgb)
        val ink = requireNotNull(target.rangeInk)
        assertEquals(0xFFFF4137.toInt(), ink.low)
        assertEquals(target.argb, ink.target)
        assertEquals(0xFFFEBA18.toInt(), ink.high)
        assertEquals(Rect(72f, 65f, 288f, 125f), graphPopupComplicationBounds(target, 360f, 360f))
        assertEquals(Rect(96f, 65f, 384f, 125f), graphPopupComplicationBounds(target, 480f, 360f))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("$link&color=FFFFFFFF")))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse("$link&texture=01")))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse(link.replace("FFFAFAFA", "00FAFAFA"))))
        assertEquals(null, GraphPopupTarget.parse(Uri.parse(link.replace("&high=FFFEBA18", ""))))
    }

    @Test
    fun `normal Orbit uses white points and outline with the selected guide accent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(CgmDirectToWatchSettingsStore(context).saveThresholds(CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)))
        val target = requireNotNull(GraphPopupTarget.parse(Uri.parse("app://sugarwear.watchface-graph/orbit?style=normal&accent=FF00AA66")))
        val now = 50_000_000L
        val samples = listOf(reading(60.0, now - 60 * 60_000L), reading(180.0, now - 30 * 60_000L), reading(120.0, now))
        val view =
            WatchfaceGraphPopupView(context, target).apply {
                layout(0, 0, 320, 220)
                update(CgmOverviewState(CgmOverviewSnapshot(CgmPersistedState(), false, samples, null), now))
            }
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            val green = 0xFF00AA66.toInt()
            val guides = (25 until 195).filter { bitmap.getPixel(20, it) == green }
            assertEquals(2, guides.zipWithNext().count { (a, b) -> b - a > 1 } + 1)
            for (columns in listOf(52..122, 150..205, 223..278)) {
                assertTrue("A white sample must appear at $columns", columns.any { x -> (25 until 195).any { y -> y !in guides && bitmap.getPixel(x, y) == Color.WHITE } })
            }
            assertEquals(Color.WHITE, target.outlineArgb)
            assertEquals(Color.BLACK, bitmap.getPixel(20, 40))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun `popup returns to the small graph on each face including the inset ApeX layout`() {
        fun bounds(link: String): Rect {
            val target = requireNotNull(GraphPopupTarget.parse(Uri.parse("app://sugarwear.watchface-graph/$link")))
            return graphPopupComplicationBounds(target, 512f, 512f)
        }

        assertEquals(Rect(91f, 91f, 421f, 244f), bounds("orbit?color=FFFFFFFF"))
        val apex = bounds("apex?color=FFFFFFFF")
        assertEquals(256f, apex.center.x, 0.001f)
        assertEquals(131f, apex.center.y, 0.001f)
        assertEquals(338f, apex.width, 0.001f)
        assertEquals(104f, apex.height, 0.001f)
        val inset = bounds("apex?color=FFFFFFFF&inset=1")
        assertEquals(256f, inset.center.x, 0.001f)
        assertEquals(94.93f, inset.top, 0.001f)
        assertEquals(307.58f, inset.width, 0.001f)
        assertEquals(94.64f, inset.height, 0.001f)
    }

    @Test
    fun `editor colors follow popup ranges while guides follow the active alarm profile`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val displayThresholds = CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)
        assertTrue(CgmDirectToWatchSettingsStore(context).saveThresholds(displayThresholds))
        val colorStore = CgmGraphColorStore(context)
        val now = 50_000_000L
        val samples = listOf(reading(165.0, now - 60 * 60_000L), reading(165.0, now))
        val snapshot = CgmOverviewSnapshot(CgmPersistedState(), false, samples, null)
        val target = requireNotNull(GraphPopupTarget.parse(Uri.parse("app://sugarwear.watchface-graph/orbit?color=FFFFFF00&inRange=FFFF00FF&outline=FF00FFFF")))
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = WatchfaceGraphPopupView(activity, target)
            activity.setContentView(view)
            view.apply {
                layout(0, 0, 320, 220)
                update(CgmOverviewState(snapshot, now))
            }

            fun render(pointHigh: Double): Bitmap {
                colorStore.saveThresholds(displayThresholds.copy(highMgDl = pointHigh))
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                view.layout(0, 0, 320, 220)
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
                return image
            }

            fun containsColor(image: Bitmap, columns: IntRange, color: Int) =
                columns.any { x -> (40..180).any { y -> image.getPixel(x, y) == color } }

            val day = SugarWearAlarmDefaults.defaultSettings()
            val night =
                day.rules +
                    mapOf(
                        SugarWearAlarmType.LOW to day.ruleFor(SugarWearAlarmType.LOW).copy(thresholdMgDl = 90.0),
                        SugarWearAlarmType.HIGH to day.ruleFor(SugarWearAlarmType.HIGH).copy(thresholdMgDl = 210.0),
                    )
            val settings = day.copy(nightRules = night)
            SugarWearAlarmMigration.writeSettings(context, settings)
            val inRange = render(180.0)
            val outside = render(160.0)
            try {
                for (columns in listOf(50..150, 210..310)) {
                    assertTrue("Editor in-range color on dot or ring", containsColor(inRange, columns, Color.MAGENTA))
                    assertTrue("Editor base color on dot or ring", containsColor(outside, columns, Color.YELLOW))
                }
                val highGuide = Color.rgb(184, 184, 0)
                val guideRows = (0 until view.height).filter { inRange.getPixel(20, it) == highGuide }
                assertTrue(guideRows.isNotEmpty())
                assertEquals(guideRows, (0 until view.height).filter { outside.getPixel(20, it) == highGuide })

                SugarWearAlarmMigration.writeSettings(context, settings.copy(manualProfile = SugarWearAlarmProfile.NIGHT))
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val updated = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(updated))
                    val nightHigh = (0 until view.height).filter { updated.getPixel(20, it) == highGuide }
                    val lowGuide = Color.rgb(120, 120, 0)
                    val dayLow = (0 until view.height).filter { outside.getPixel(20, it) == lowGuide }
                    val nightLow = (0 until view.height).filter { updated.getPixel(20, it) == lowGuide }
                    assertTrue(nightHigh.first() < guideRows.first())
                    assertTrue(nightLow.first() < dayLow.first())
                    assertTrue(containsColor(updated, 50..150, Color.YELLOW))
                } finally {
                    updated.recycle()
                }
            } finally {
                inRange.recycle()
                outside.recycle()
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `ApeX and Orbit popup dots use the compact low range`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val alarms = SugarWearAlarmDefaults.defaultSettings()
        SugarWearAlarmMigration.writeSettings(
            context,
            alarms.copy(
                rules =
                    alarms.rules +
                        mapOf(
                            SugarWearAlarmType.LOW to alarms.ruleFor(SugarWearAlarmType.LOW).copy(thresholdMgDl = 100.0),
                            SugarWearAlarmType.HIGH to alarms.ruleFor(SugarWearAlarmType.HIGH).copy(thresholdMgDl = 160.0),
                        ),
            ),
        )
        assertTrue(CgmDirectToWatchSettingsStore(context).saveThresholds(CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)))
        assertTrue(
            context
                .getSharedPreferences(COMPLICATION_CGM_THRESHOLD_PREFERENCES, Context.MODE_PRIVATE)
                .edit()
                .putFloat("threshold_low", 80f)
                .putFloat("threshold_high", 160f)
                .commit(),
        )
        val now = 50_000_000L
        val samples =
            listOf(
                reading(40.0, now - 75 * 60_000L),
                reading(80.0, now - 45 * 60_000L),
                reading(120.0, now - 15 * 60_000L),
                reading(120.0, now),
            )
        val snapshot = CgmOverviewSnapshot(CgmPersistedState(), false, samples, null)
        for (profile in listOf("apex", "orbit")) {
            val colors = if (profile == "apex") "color=FFFFFFFF&low=FFFF4137&high=FFFEBA18" else "color=FF00FFFF&inRange=FF00FFFF&outline=FFFFFFFF"
            val uri = Uri.parse("app://sugarwear.watchface-graph/$profile?$colors")
            val view =
                WatchfaceGraphPopupView(context, requireNotNull(GraphPopupTarget.parse(uri))).apply {
                    layout(0, 0, 320, 220)
                    update(CgmOverviewState(snapshot, now))
                }
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            assertEquals(Color.BLACK, image.getPixel(20, 40))
            assertEquals(Color.BLACK, image.getPixel(20, image.height - 35))
            val centers =
                listOf(20..84, 105..182, 198..255).mapIndexed { index, columns ->
                    val dotColor =
                        if (profile == "orbit") {
                            Color.CYAN
                        } else if (index == 0) {
                            0xFFFF4137.toInt()
                        } else {
                            Color.WHITE
                        }
                    val rows =
                        (25 until image.height - 26).filter { y ->
                            image.getPixel(8, y) != dotColor && columns.any { x -> image.getPixel(x, y) == dotColor }
                        }
                    assertTrue("$profile: sample visible", rows.isNotEmpty())
                    // A guide can cross the sample. Measure the dot from its outer edges.
                    (rows.first() + rows.last()) / 2.0
                }
            val lower = centers[0] - centers[1]
            val upper = centers[1] - centers[2]
            assertTrue("$profile: 40 and 80 have separate positions", lower > 0)
            assertEquals("$profile: compact interval $centers", upper * (0.03 * 320.0 / (0.97 * 40.0)), lower, 1.0)
        }
    }

    private fun reading(value: Double, measuredAt: Long) =
        CgmReading(
            id = "popup-$measuredAt",
            source = DataSourceId.DEXCOM_G7_WATCH,
            sensorId = "sensor",
            sessionId = "session",
            glucoseMgDl = value,
            timestampEpochMs = measuredAt,
            receivedAtEpochMs = measuredAt,
        )
}
