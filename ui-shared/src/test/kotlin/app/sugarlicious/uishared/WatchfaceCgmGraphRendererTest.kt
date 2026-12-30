package app.sugarlicious.uishared

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import app.sugarlicious.model.CgmQuality
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GraphTimeWindow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchfaceCgmGraphRendererTest {
    @Test
    fun `fixed target spans the guide width and extends below the low guide without samples`() {
        val guides = CgmThresholds(lowMgDl = 80.0, highMgDl = 150.0)

        fun render(layer: WatchfaceGraphLayer): Bitmap {
            val bitmap = Bitmap.createBitmap(660, 194, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(bitmap),
                bitmap.width,
                bitmap.height,
                emptyList(),
                GraphTimeWindow.live(10_000_000L, WatchfaceCgmGraphRenderer.HISTORY_MS),
                guides,
                dynamicScale = true,
                semicircle = true,
                alwaysShowThresholdGuides = true,
                layer = layer,
                showFixedTarget = true,
            )
            return bitmap
        }

        val low = render(WatchfaceGraphLayer.BELOW_RANGE)
        val high = render(WatchfaceGraphLayer.ABOVE_RANGE)
        val target = render(WatchfaceGraphLayer.IN_RANGE)

        fun rows(image: Bitmap) = (0 until image.height).filter { Color.alpha(image.getPixel(330, it)) > 0 }
        val band = rows(target)
        assertTrue(band.first() < rows(high).first())
        assertTrue(band.last() > rows(low).last())
        val y = rows(low).first()
        for (x in 0 until target.width) {
            assertEquals(Color.alpha(low.getPixel(x, y)) > 0, Color.alpha(target.getPixel(x, y)) > 0)
        }
    }

    @Test
    fun `compact plots honor the alarm limits and always use the last ninety minutes`() {
        val now = 1_800_000_000_000L
        val minute = 60_000L
        val samples =
            listOf(
                GlucoseSample(105.0, now - 91 * minute),
                GlucoseSample(85.0, now - 90 * minute),
                GlucoseSample(110.0, now - 45 * minute),
                GlucoseSample(155.0, now - 5 * minute),
            )
        val thresholds = CgmThresholds(lowMgDl = 85.0, highMgDl = 155.0)
        val ink = WatchfaceGraphRangeInk.compact(Color.RED, Color.YELLOW)

        fun render(hours: Int, readings: List<GlucoseSample>): Bitmap {
            val bitmap = Bitmap.createBitmap(212, 74, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(bitmap),
                bitmap.width,
                bitmap.height,
                readings,
                GraphTimeWindow.live(now, hours * 60 * minute),
                thresholds,
                rangeInk = ink,
                dynamicScale = true,
            )
            return bitmap
        }
        val result = render(1, samples)
        assertTrue(result.sameAs(render(6, samples.drop(1))))
        val pixels = IntArray(result.width * result.height)
        result.getPixels(pixels, 0, result.width, 0, 0, result.width, result.height)
        assertTrue(Color.RED in pixels)
        assertTrue(Color.WHITE in pixels)
        assertTrue(Color.YELLOW in pixels)
    }

    @Test
    fun `native graph renders both complication layers with the same pixels as separate passes`() {
        val thresholds = CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)
        for (height in listOf(194, 330)) {
            for (latest in listOf(78.0, 130.0, 170.0)) {
                val samples =
                    listOf(
                        GlucoseSample(latest, now),
                        GlucoseSample(215.0, now - 60 * minute),
                        GlucoseSample(130.0, now - 6 * minute),
                        GlucoseSample(65.0, now - 50 * minute),
                        GlucoseSample(144.0, now - 90 * minute),
                        GlucoseSample(230.0, now - 91 * minute),
                    )
                val window = GraphTimeWindow.live(now, 90 * minute)

                fun bitmap() = Bitmap.createBitmap(660, height, Bitmap.Config.ARGB_8888)
                val base = bitmap()
                val tint = bitmap()
                val expectedBase = bitmap()
                val expectedTint = bitmap()
                WatchfaceCgmGraphRenderer.render(
                    Canvas(base),
                    660,
                    height,
                    samples,
                    window,
                    thresholds,
                    semicircle = true,
                    dynamicScale = true,
                    inRangeCanvas = Canvas(tint),
                )
                WatchfaceCgmGraphRenderer.render(
                    Canvas(expectedBase),
                    660,
                    height,
                    samples,
                    window,
                    thresholds,
                    semicircle = true,
                    dynamicScale = true,
                )
                WatchfaceCgmGraphRenderer.render(
                    Canvas(expectedTint),
                    660,
                    height,
                    samples,
                    window,
                    thresholds,
                    semicircle = true,
                    dynamicScale = true,
                    inRangeColor = Color.WHITE,
                    layer = WatchfaceGraphLayer.IN_RANGE,
                )
                assertTrue("base $height/$latest", base.sameAs(expectedBase))
                assertTrue("tint $height/$latest", tint.sameAs(expectedTint))
            }
        }
    }

    private val now = 50_000_000L
    private val minute = 60_000L

    @Test
    fun `Apex band masks each draw one threshold line or the target dots`() {
        val width = 660
        val height = 194
        val thresholds = CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)
        val history = listOf(GlucoseSample(68.0, now - 60 * minute), GlucoseSample(172.0, now - 40 * minute), GlucoseSample(120.0, now))

        fun rows(layer: WatchfaceGraphLayer, guides: CgmThresholds = thresholds): List<Int> {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(bitmap),
                width,
                height,
                history,
                GraphTimeWindow.live(now, 90 * minute),
                guides,
                pointColorThresholds = thresholds,
                layer = layer,
                semicircle = true,
                dynamicScale = true,
            )
            assertTrue((0 until width).any { x -> (0 until height).any { y -> bitmap.getPixel(x, y) == Color.WHITE } })
            return (0 until height).filter { Color.alpha(bitmap.getPixel(width / 3, it)) > 127 }
        }
        val low = rows(WatchfaceGraphLayer.BELOW_RANGE)
        val high = rows(WatchfaceGraphLayer.ABOVE_RANGE)
        assertTrue(low.isNotEmpty() && high.isNotEmpty())
        assertTrue(low.first() > high.last())
        assertTrue(rows(WatchfaceGraphLayer.IN_RANGE).isEmpty())
        val alarmGuides = thresholds.copy(lowMgDl = 90.0, highMgDl = 170.0)
        assertTrue(rows(WatchfaceGraphLayer.BELOW_RANGE, alarmGuides).first() < low.first())
        assertTrue(rows(WatchfaceGraphLayer.ABOVE_RANGE, alarmGuides).first() < high.first())
    }

    @Test
    fun `popup colors only the samples outside the configured target range`() {
        val bitmap = Bitmap.createBitmap(380, 260, Bitmap.Config.ARGB_8888)
        val red = 0xFFFF4137.toInt()
        val yellow = 0xFFFEBA18.toInt()
        val target = CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)
        val samples = listOf(GlucoseSample(66.0, now - 60 * minute), GlucoseSample(120.0, now - 42 * minute), GlucoseSample(171.0, now))
        WatchfaceCgmGraphRenderer.render(
            Canvas(bitmap),
            bitmap.width,
            bitmap.height,
            samples,
            GraphTimeWindow.live(now, 90 * minute),
            target,
            targetLines = false,
            showThresholdLabels = true,
            showMaximum = true,
            showTimeAxis = true,
            rangeInk = WatchfaceGraphRangeInk(red, Color.WHITE, yellow),
        )
        for (color in listOf(red, Color.WHITE, yellow)) {
            assertTrue((0 until bitmap.width).any { x -> (0 until bitmap.height).any { y -> bitmap.getPixel(x, y) == color } })
        }
        assertTrue((0 until bitmap.width).any { x -> (230 until bitmap.height).any { y -> bitmap.getPixel(x, y) == Color.LTGRAY } })
    }

    @Test
    fun `Orbit current marker has opaque black interior and retains its light outline`() {
        val bitmap = Bitmap.createBitmap(660, 330, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(Canvas(bitmap), 660, 330, listOf(GlucoseSample(120.0, now)), GraphTimeWindow.live(now, 90 * minute), CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0), targetLines = false, semicircle = true)
        assertEquals(Color.BLACK, bitmap.getPixel(554, 263))
        assertTrue((540..568).any { x -> Color.red(bitmap.getPixel(x, 263)) > 220 && Color.alpha(bitmap.getPixel(x, 263)) == 255 })
    }

    @Test
    fun `Orbit has readable right labels above high and below low while ApeX has none`() {
        val bitmap = Bitmap.createBitmap(660, 330, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(Canvas(bitmap), 660, 330, listOf(GlucoseSample(120.0, now)), GraphTimeWindow.live(now, 90 * minute), CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0), semicircle = true)

        fun count(left: Int, top: Int, right: Int, bottom: Int) = (left until right).sumOf { x -> (top until bottom).count { y -> Color.alpha(bitmap.getPixel(x, y)) > 128 } }
        assertTrue("high label must be visible above its guide", count(500, 195, 660, 237) > 100)
        assertTrue("low label must be visible beneath its guide", count(540, 288, 660, 329) > 100)
        val apex = Bitmap.createBitmap(660, 330, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(Canvas(apex), 660, 330, listOf(GlucoseSample(120.0, now)), GraphTimeWindow.live(now, 90 * minute), CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0), semicircle = true, showThresholdLabels = false)
        assertTrue("ApeX has no high label", (500 until 660).all { x -> (195 until 237).all { y -> Color.alpha(apex.getPixel(x, y)) == 0 } })
        assertTrue("ApeX has no low label", (540 until 660).all { x -> (288 until 329).all { y -> Color.alpha(apex.getPixel(x, y)) == 0 } })
    }

    @Test
    fun `complication guides keep symmetric clearance inside both face panels`() {
        for (height in listOf(194, 306)) {
            val bitmap = Bitmap.createBitmap(660, height, Bitmap.Config.ARGB_8888)
            val dots = Bitmap.createBitmap(660, height, Bitmap.Config.ARGB_8888)
            val history = listOf(GlucoseSample(120.0, now - 90 * minute), GlucoseSample(120.0, now))
            val window = GraphTimeWindow.live(now, 90 * minute)
            val thresholds = CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)
            WatchfaceCgmGraphRenderer.render(
                Canvas(bitmap),
                bitmap.width,
                bitmap.height,
                history,
                window,
                thresholds,
                semicircle = true,
                showThresholdLabels = false,
                drawSamples = false,
            )
            WatchfaceCgmGraphRenderer.render(
                Canvas(dots),
                dots.width,
                dots.height,
                history,
                window,
                thresholds,
                targetLines = false,
                semicircle = true,
                showThresholdLabels = false,
            )
            val dotColumns = (0 until dots.width).filter { x -> (0 until height).any { Color.alpha(dots.getPixel(x, it)) > 128 } }
            val rows = (0 until height).filter { Color.alpha(bitmap.getPixel(330, it)) > 128 }
            assertTrue(rows.isNotEmpty())
            assertTrue(rows.zipWithNext().any { (first, next) -> next - first > 1 })
            for (row in rows) {
                val ink = (0 until bitmap.width).filter { Color.alpha(bitmap.getPixel(it, row)) > 128 }
                val fromEdge = ink.first()
                assertTrue(fromEdge >= 85)
                assertTrue(fromEdge <= dotColumns.first() && ink.last() >= dotColumns.last())
                assertTrue(kotlin.math.abs(fromEdge - (bitmap.width - 1 - ink.last())) <= 1)
            }
        }
    }

    @Test
    fun `Apex cap retains samples inside original circle curvature above middle complications`() {
        val bitmap = Bitmap.createBitmap(660, 194, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(
            Canvas(bitmap),
            660,
            194,
            (0..18).map { GlucoseSample(if (it % 2 == 0) 250.0 else 50.0, now - (18 - it) * 5 * minute) },
            GraphTimeWindow.live(now, 90 * minute),
            CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0),
            targetLines = false,
            semicircle = true,
            showThresholdLabels = false,
        )
        var visible = 0
        for (x in 0 until bitmap.width) {
            for (y in 0 until bitmap.height) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 128) {
                    visible++
                    assertTrue("cap ink outside original circular curvature", (x - 330.0) * (x - 330.0) + (y - 330.0) * (y - 330.0) <= 330.0 * 330.0)
                }
            }
        }
        assertTrue("cap must retain genuine samples", visible > 100)
    }

    @Test
    fun `semicircle layout retains all sample dots inside the watchface mask without bending glucose levels`() {
        val bitmap = Bitmap.createBitmap(660, 330, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(
            Canvas(bitmap),
            660,
            330,
            (0..18).map { GlucoseSample(120.0, now - (18 - it) * 5 * minute) },
            GraphTimeWindow.live(now, 90 * minute),
            CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0),
            targetLines = false,
            semicircle = true,
        )
        val visibleColumns = mutableListOf<Int>()
        for (x in 0 until 660) {
            val pixels = (0 until 330).filter { Color.alpha(bitmap.getPixel(x, it)) > 128 }
            if (pixels.isNotEmpty()) visibleColumns.add(x)
            pixels.forEach { y ->
                assertTrue("dot outside upper circular mask at $x,$y", (x - 330.0) * (x - 330.0) + (y - 330.0) * (y - 330.0) <= 330.0 * 330.0)
            }
        }
        assertTrue("history must occupy most of the chart width", visibleColumns.last() - visibleColumns.first() > 400)
        val centers = listOf(106, 230, 330, 430).map { x -> (0 until 330).filter { Color.alpha(bitmap.getPixel(x, it)) > 128 }.average() }
        assertTrue("equal glucose values must stay on a straight horizontal level", centers.all { it.isFinite() } && centers.max() - centers.min() < 1)
    }

    @Test
    fun `both range guides remain clearly visible at watchface size`() {
        val bitmap = render(listOf(GlucoseSample(120.0, now)))
        assertTrue((81..91).count { Color.alpha(bitmap.getPixel(0, it)) > 128 } >= 3)
        assertTrue((123..133).count { Color.alpha(bitmap.getPixel(0, it)) > 128 } >= 3)
    }

    @Test
    fun `range lines reach image edges but every range area stays transparent over black`() {
        val bitmap = render(listOf(GlucoseSample(120.0, now)))
        assertEquals(0, Color.alpha(bitmap.getPixel(0, 80)))
        assertEquals(0, Color.alpha(bitmap.getPixel(399, 80)))
        assertEquals(Color.rgb(184, 184, 184), bitmap.getPixel(0, 85))
        assertEquals(Color.rgb(120, 120, 120), bitmap.getPixel(399, 128))
    }

    @Test
    fun `dots use opaque light medium and dark tones for target high and low`() {
        val bitmap = render(listOf(GlucoseSample(60.0, now - 90 * minute), GlucoseSample(120.0, now - 60 * minute), GlucoseSample(220.0, now - 30 * minute), GlucoseSample(120.0, now)))
        assertEquals(Color.rgb(120, 120, 120), bitmap.getPixel(9, 132))
        assertEquals(Color.WHITE, bitmap.getPixel(136, 109))
        assertEquals(Color.rgb(184, 184, 184), bitmap.getPixel(264, 70))
    }

    @Test
    fun `watchface always renders ninety minutes and ignores older samples regardless of legacy setting`() {
        val recent = (0..18).map { GlucoseSample(100.0 + it, now - (18 - it) * 5 * minute) }
        val old = GlucoseSample(1000.0, now - 100 * minute)
        assertTrue(render(recent + old, 6 * 60 * minute).sameAs(render(recent, 90 * minute)))
        assertTrue(render(recent, 5 * minute).sameAs(render(recent, 90 * minute)))
    }

    @Test
    fun `empty or invalid data leaves a transparent image rather than a fake graph or loading panel`() {
        val bitmap = render(listOf(GlucoseSample(120.0, now, quality = CgmQuality.INVALID)))
        assertTrue((0 until bitmap.height).all { y -> (0 until bitmap.width).all { x -> Color.alpha(bitmap.getPixel(x, y)) == 0 } })
    }

    @Test
    fun `measured dots stay visible and separated while current ring and outer transparency are retained`() {
        val bitmap = render((0..12).map { GlucoseSample(120.0, now - (12 - it) * 5 * minute) })
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(200, 139))
        assertEquals("no fill between genuine dots", 0, Color.alpha(bitmap.getPixel(24, 70)))
        val historicalHeight = (101..117).count { Color.alpha(bitmap.getPixel(136, it)) > 128 }
        assertTrue("historical dots must be larger than the previous 2.7-unit dots", historicalHeight >= 12)
        val currentPixels = (99..119).filter { Color.alpha(bitmap.getPixel(391, it)) > 0 }
        val currentHeight = currentPixels.last() - currentPixels.first() + 1
        assertTrue("current ring must be larger than historical dots", currentHeight > historicalHeight)
        assertEquals("current marker remains hollow", 0, Color.alpha(bitmap.getPixel(390, 109)))
    }

    @Test
    fun `signal gaps remain empty and latest point drifts left instead of being pinned to now`() {
        val bitmap = render(listOf(GlucoseSample(120.0, now - 60 * minute), GlucoseSample(120.0, now - 5 * minute)))
        assertTrue((99..119).all { Color.alpha(bitmap.getPixel(280, it)) < 128 })
        assertTrue((386 until bitmap.width).all { x -> (99..119).all { y -> Color.alpha(bitmap.getPixel(x, y)) < 128 } })
    }

    @Test
    fun `ApeX and Orbit keep threshold lines as samples move out of the rolling window`() {
        val samples = listOf(GlucoseSample(64.0, now - 60 * minute), GlucoseSample(120.0, now - 5 * minute), GlucoseSample(210.0, now))
        val later = now + 91 * minute
        for (layer in listOf(WatchfaceGraphLayer.ALL, WatchfaceGraphLayer.BELOW_RANGE, WatchfaceGraphLayer.ABOVE_RANGE)) {
            fun graph(history: List<GlucoseSample>, timestamp: Long): Bitmap {
                val bitmap = Bitmap.createBitmap(660, 330, Bitmap.Config.ARGB_8888)
                WatchfaceCgmGraphRenderer.render(
                    Canvas(bitmap),
                    bitmap.width,
                    bitmap.height,
                    history,
                    GraphTimeWindow.live(timestamp, 90 * minute),
                    CgmThresholds(),
                    semicircle = true,
                    layer = layer,
                    dynamicScale = true,
                    alwaysShowThresholdGuides = true,
                )
                return bitmap
            }

            val empty = graph(emptyList(), later)
            assertFalse(graph(samples, now).sameAs(graph(samples, now + 5 * minute)))
            assertTrue(graph(samples, later).sameAs(empty))
            assertTrue((0 until empty.height).any { Color.alpha(empty.getPixel(empty.width / 2, it)) > 0 })
        }
    }

    @Test
    fun `ApeX keeps an earlier dot whole when the newest ring overlaps it across color bands`() {
        val earlier = GlucoseSample(179.0, now - minute)
        val later = GlucoseSample(185.0, now)
        val bitmap = Bitmap.createBitmap(660, 194, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(
            Canvas(bitmap),
            bitmap.width,
            bitmap.height,
            listOf(earlier, later),
            GraphTimeWindow.live(now, 90 * minute),
            CgmThresholds(),
            semicircle = true,
            layer = WatchfaceGraphLayer.IN_RANGE,
            alwaysShowThresholdGuides = true,
        )
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        // A filled circle with a radius of 3.1 scaled units covers about 230 pixels.
        assertTrue(pixels.count { Color.alpha(it) >= 128 } >= 210)
    }

    @Test
    fun `separate complication guides leave the historical dot and current ring clear at both limits`() {
        val thresholds = CgmThresholds(lowMgDl = 80.0, highMgDl = 160.0)
        val samples = listOf(GlucoseSample(80.0, now - 45 * minute), GlucoseSample(160.0, now))
        val dots = Bitmap.createBitmap(660, 194, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(
            Canvas(dots),
            dots.width,
            dots.height,
            samples,
            GraphTimeWindow.live(now, 90 * minute),
            thresholds,
            semicircle = true,
            dynamicScale = true,
            showThresholdLabels = false,
            targetLines = false,
        )
        val ringColumns =
            (400 until dots.width).filter { x ->
                (0 until dots.height).any { y -> Color.alpha(dots.getPixel(x, y)) > 127 }
            }
        val center = (ringColumns.first() + ringColumns.last()) / 2
        for (layer in listOf(WatchfaceGraphLayer.BELOW_RANGE, WatchfaceGraphLayer.ABOVE_RANGE, WatchfaceGraphLayer.ALL)) {
            val bitmap = Bitmap.createBitmap(660, 194, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(bitmap),
                bitmap.width,
                bitmap.height,
                samples,
                GraphTimeWindow.live(now, 90 * minute),
                thresholds,
                layer = layer,
                semicircle = true,
                dynamicScale = true,
                showThresholdLabels = false,
                alwaysShowThresholdGuides = true,
                drawSamples = false,
            )
            val guideRows = (0 until bitmap.height).filter { Color.alpha(bitmap.getPixel(270, it)) > 127 }
            assertTrue(guideRows.isNotEmpty())
            if (layer != WatchfaceGraphLayer.ABOVE_RANGE) {
                assertEquals(0, Color.alpha(bitmap.getPixel(330, guideRows.last())))
            }
            if (layer != WatchfaceGraphLayer.BELOW_RANGE) {
                assertEquals(0, Color.alpha(bitmap.getPixel(center, guideRows.first())))
            }
        }
    }

    @Test
    fun `both ApeX threshold bands have the same solid stroke before downsampling`() {
        fun opaqueRows(layer: WatchfaceGraphLayer): Int {
            val bitmap = Bitmap.createBitmap(660, 194, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(bitmap),
                bitmap.width,
                bitmap.height,
                emptyList(),
                GraphTimeWindow.live(now, 90 * minute),
                CgmThresholds(),
                semicircle = true,
                showThresholdLabels = false,
                layer = layer,
                dynamicScale = true,
                alwaysShowThresholdGuides = true,
            )
            return (0 until bitmap.height).count { Color.alpha(bitmap.getPixel(bitmap.width / 2, it)) == 255 }
        }

        val high = opaqueRows(WatchfaceGraphLayer.ABOVE_RANGE)
        assertTrue(high >= 8)
        assertEquals(high, opaqueRows(WatchfaceGraphLayer.BELOW_RANGE))
    }

    @Test
    fun `sensor change is not joined even if timestamps are adjacent`() {
        val bitmap = render(listOf(GlucoseSample(120.0, now - 5 * minute, sensorId = "old"), GlucoseSample(120.0, now, sensorId = "new")))
        assertTrue((99..119).all { Color.alpha(bitmap.getPixel(379, it)) < 128 })
    }

    @Test
    fun `subtle threshold guides labels and duration give context without a filled graph panel`() {
        val bitmap = render(listOf(GlucoseSample(120.0, now)))
        assertEquals("high boundary is clearly visible", 255, Color.alpha(bitmap.getPixel(200, 85)))
        assertEquals("low boundary is clearly visible", 255, Color.alpha(bitmap.getPixel(200, 128)))
        assertEquals("no numeric scale lane at the left", 0, Color.alpha(bitmap.getPixel(0, 80)))
        assertEquals("no target area fill", 0, Color.alpha(bitmap.getPixel(200, 70)))
        assertTrue("watchface graph has no time label", (0 until 300).all { x -> (0..14).all { y -> Color.alpha(bitmap.getPixel(x, y)) == 0 } })
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(200, 139))
    }

    @Test
    fun `new readings never change the selected watchface scale`() {
        val stable = GlucoseSample(120.0, now - 60 * minute)
        WearCgmGraphScale.maximumOptionsMgDl.forEach { maximum ->
            fun image(history: List<GlucoseSample>): Bitmap {
                val bitmap = Bitmap.createBitmap(400, 140, Bitmap.Config.ARGB_8888)
                WatchfaceCgmGraphRenderer.render(
                    Canvas(bitmap),
                    400,
                    140,
                    history,
                    GraphTimeWindow.live(now, 90 * minute),
                    CgmThresholds(),
                    targetLines = false,
                    maximumMgDl = maximum,
                )
                return bitmap
            }
            val first = image(listOf(stable, GlucoseSample(130.0, now)))
            val second = image(listOf(stable, GlucoseSample(350.0, now)))
            val expectedY = (140.0 * (maximum - 120.0) / (maximum - 40.0)).roundToInt()
            assertEquals(Color.WHITE, first.getPixel(136, expectedY))
            assertEquals(first.getPixel(136, expectedY), second.getPixel(136, expectedY))
        }
    }

    @Test
    fun `popup shows converted labels on opposite sides and omits a guide above the ceiling`() {
        fun image(high: Double, unit: app.sugarlicious.model.GlucoseUnit): Bitmap {
            val result = Bitmap.createBitmap(320, 220, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(result),
                320,
                220,
                listOf(GlucoseSample(115.0, now)),
                GraphTimeWindow.live(now, 90 * minute),
                CgmThresholds(lowMgDl = 75.0, highMgDl = high),
                maximumMgDl = 200,
                showThresholdLabels = true,
                displayUnit = unit,
            )
            return result
        }
        val mg = image(190.0, app.sugarlicious.model.GlucoseUnit.MG_DL)
        val mmol = image(190.0, app.sugarlicious.model.GlucoseUnit.MMOL_L)
        val guideRows = (0 until mg.height).filter { Color.alpha(mg.getPixel(10, it)) > 100 }
        val high = guideRows.first()
        val low = guideRows.last()

        fun labelDiff(rows: IntRange) = rows.any { y -> (210 until mg.width).any { x -> mg.getPixel(x, y) != mmol.getPixel(x, y) } }
        assertTrue(labelDiff(0 until high))
        assertTrue(labelDiff(low + 1 until mg.height))

        fun labelColumns(rows: IntRange) =
            (260 until mg.width).filter { x -> rows.any { y -> Color.alpha(mg.getPixel(x, y)) > 128 } }

        val highColumns = labelColumns(0 until high)
        val lowColumns = labelColumns(low + 1 until mg.height)
        assertTrue(kotlin.math.abs(highColumns.first() - lowColumns.first()) <= 3)
        assertTrue(highColumns.last() > lowColumns.last() + 5)
        assertTrue(highColumns.last() > mg.width - 12)
        val hidden = image(220.0, app.sugarlicious.model.GlucoseUnit.MG_DL)
        assertTrue((0 until low - 4).all { y -> Color.alpha(hidden.getPixel(10, y)) == 0 })
    }

    @Test
    fun `empty popup shows both muted scale endpoints in the same right column`() {
        fun image(maximum: Int): Bitmap {
            val result = Bitmap.createBitmap(320, 220, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(result),
                result.width,
                result.height,
                emptyList(),
                GraphTimeWindow.live(now, 90 * minute),
                CgmThresholds.DEFAULT,
                maximumMgDl = maximum,
                showThresholdLabels = true,
                showMaximum = true,
            )
            return result
        }
        val high = image(400)
        val low = image(200)
        assertTrue(!high.sameAs(low))
        for (image in listOf(high, low)) {
            fun ink(rows: IntRange) =
                (250 until image.width).filter { x ->
                    rows.any { y -> Color.alpha(image.getPixel(x, y)) >= 120 }
                }
            val top = ink(18..46)
            val bottom = ink(175..210)
            assertTrue(top.isNotEmpty() && bottom.isNotEmpty())
            assertTrue(kotlin.math.abs(top.first() - bottom.first()) <= 3)
            assertTrue((0 until image.width).all { x -> (55..165).all { y -> Color.alpha(image.getPixel(x, y)) == 0 } })
        }
    }

    @Test
    fun `complication tint and base share the history-dependent scale`() {
        val history = listOf(GlucoseSample(120.0, now - 60 * minute), GlucoseSample(130.0, now))
        val outlier = GlucoseSample(320.0, now - 30 * minute)

        fun image(samples: List<GlucoseSample>, layer: WatchfaceGraphLayer): Bitmap {
            val result = Bitmap.createBitmap(660, 330, Bitmap.Config.ARGB_8888)
            WatchfaceCgmGraphRenderer.render(
                Canvas(result),
                result.width,
                result.height,
                samples,
                GraphTimeWindow.live(now, 90 * minute),
                CgmThresholds.DEFAULT,
                semicircle = true,
                showThresholdLabels = false,
                layer = layer,
                dynamicScale = true,
            )
            return result
        }

        fun referenceDotY(samples: List<GlucoseSample>): Double {
            val base = image(samples, WatchfaceGraphLayer.ALL)
            val tint = image(samples, WatchfaceGraphLayer.IN_RANGE)
            val referenceRows = mutableListOf<Int>()
            for (y in 0 until tint.height) {
                for (x in 0 until tint.width) {
                    if (tint.getPixel(x, y) != Color.WHITE) continue
                    assertEquals(Color.WHITE, base.getPixel(x, y))
                    if (x < tint.width / 2) referenceRows += y
                }
            }
            assertTrue(referenceRows.isNotEmpty())
            return referenceRows.average()
        }
        assertTrue(referenceDotY(history + outlier) > referenceDotY(history) + 10)
        val baseline = image(history, WatchfaceGraphLayer.ALL)
        assertTrue(baseline.sameAs(image(history + outlier.copy(measuredAtEpochMs = now - 91 * minute), WatchfaceGraphLayer.ALL)))
    }

    private fun render(history: List<GlucoseSample>, duration: Long = 60 * minute): Bitmap {
        val bitmap = Bitmap.createBitmap(400, 140, Bitmap.Config.ARGB_8888)
        WatchfaceCgmGraphRenderer.render(Canvas(bitmap), 400, 140, history, GraphTimeWindow.live(now, duration), CgmThresholds())
        return bitmap
    }
}
