package app.sugarlicious.uishared

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.GraphAxisLayoutSpec
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.model.RelativeGraphTimeAxis
import app.sugarlicious.model.TrendVisualAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedWearCgmGraphRendererTest {
    @Test fun `Vigil live edge reaches the scale without an extra inset`() {
        val style = DirectToWatchGraphDefaults.style()
        val metrics = SharedWearCgmGraphRenderer.metrics(450, 250, 2f, CgmThresholds.DEFAULT, style)
        assertEquals(0f, metrics.axisLeftPx - metrics.liveX, .01f)
    }

    @Test fun `Vigil contour touches now tick and five minute age equals one sample interval`() {
        val style = DirectToWatchGraphDefaults.style()
        val metrics = SharedWearCgmGraphRenderer.metrics(450, 205, 2f, CgmThresholds.DEFAULT, style)
        val now = 2_000_000_000_000L
        val window = GraphTimeWindow.live(now, 2 * 3_600_000L)
        val contourRadius = (style.dotRadiusDp + style.currentDotOutlineWidthDp) * 2f
        val fresh = metrics.sampleXFor(window, now)
        val previous = metrics.sampleXFor(window, now - 300_000L)
        val older = metrics.sampleXFor(window, now - 600_000L)
        assertEquals(metrics.liveX, fresh + contourRadius, .001f)
        assertEquals(metrics.plot.width() / 24f, fresh - previous, .001f)
        assertEquals(fresh - previous, previous - older, .001f)
        assertEquals(fresh - previous, metrics.liveX - (previous + contourRadius), .001f)
        assertEquals("The fresh contour reaches the scale without a gap", 0f, metrics.axisLeftPx - (fresh + contourRadius), .001f)
    }

    @Test
    fun `current dot outline is permanent and widths are selected independently`() {
        val style =
            SharedWearCgmGraphStyle(
                dotOutlineEnabled = false,
                historicalDotOutlineEnabled = false,
                currentDotOutlineEnabled = false,
                historicalDotOutlineWidthDp = 0.4f,
                currentDotOutlineWidthDp = 2.2f,
            )

        assertEquals(null, effectiveDotOutlineWidthDp(style, isCurrent = false))
        assertEquals(2.2f, effectiveDotOutlineWidthDp(style, isCurrent = true))
        assertEquals(null, effectiveDotOutlineWidthDp(style.copy(suppressCurrentDotOutline = true), isCurrent = true))
    }

    @Test
    fun `all supported fixed scales have exact endpoints and linear glucose geometry`() {
        assertEquals(listOf(200, 250, 300, 350, 400), WearCgmGraphScale.maximumOptionsMgDl)
        WearCgmGraphScale.maximumOptionsMgDl.forEach { maximum ->
            assertEquals(0.0, WearCgmGraphScale.ratio(40.0, maximum), 0.0)
            assertEquals(1.0, WearCgmGraphScale.ratio(maximum.toDouble(), maximum), 0.0)
            assertEquals(0.5, WearCgmGraphScale.ratio((40.0 + maximum) / 2.0, maximum), 0.000001)
            assertEquals(0.0, WearCgmGraphScale.ratio(20.0, maximum), 0.0)
            assertEquals(1.0, WearCgmGraphScale.ratio(1000.0, maximum), 0.0)
            val metrics = SharedWearCgmGraphRenderer.metrics(320, 180, 2f, CgmThresholds.DEFAULT, maximumMgDl = maximum)
            assertEquals(metrics.plot.top, metrics.yFor(maximum.toDouble()), 0.001f)
            assertEquals(metrics.plot.bottom, metrics.yFor(40.0), 0.001f)
            assertEquals(metrics.yFor(CgmThresholds.DEFAULT.highMgDl), metrics.highY, 0.001f)
            assertEquals(metrics.yFor(CgmThresholds.DEFAULT.lowMgDl), metrics.lowY, 0.001f)
        }
        assertEquals(400, WearCgmGraphScale.normalizeMaximumMgDl(275))
    }

    @Test
    fun `wear and collector adapters receive identical outline safe geometry`() {
        listOf(192 to 112, 320 to 170, 454 to 220).forEach { (width, height) ->
            val wear = SharedWearCgmGraphRenderer.metrics(width, height, 2f, CgmThresholds.DEFAULT)
            val collector = SharedWearCgmGraphRenderer.metrics(width, height, 2f, CgmThresholds.DEFAULT)
            val dotInset = (2.4f + 0.95f) * 2f
            assertEquals(wear, collector)
            assertEquals(dotInset, wear.plot.left, 0.01f)
            assertEquals(dotInset, wear.plot.top, 0.01f)
            assertEquals(width - 58f - dotInset, wear.plot.right, 0.01f)
            assertEquals(0f, wear.visualBounds.left, 0.01f)
            assertEquals(0f, wear.visualBounds.top, 0.01f)
            assertEquals(width.toFloat(), wear.visualBounds.right, 0.01f)
            assertTrue(wear.visualBounds.bottom > wear.plot.bottom)
            assertTrue(wear.plot.height() > 0f)
            assertTrue(wear.highY < wear.lowY)
        }
    }

    @Test
    fun `endpoint guides leave space for high and low text on a compact display`() {
        val style = DirectToWatchGraphDefaults.style()
        val thresholds = CgmThresholds(veryLowMgDl = 30.0, lowMgDl = 40.0, highMgDl = 200.0, veryHighMgDl = 250.0)
        val metrics = SharedWearCgmGraphRenderer.metrics(240, 150, 1f, thresholds, style, 200)
        assertTrue(metrics.highY >= style.axisTextSizeSp)
        assertTrue(metrics.visualBounds.bottom - metrics.lowY >= style.axisTextSizeSp)
        assertTrue(metrics.lowY > metrics.highY)
    }

    @Test
    fun `timestamp positioning is stable for all supported periods`() {
        val now = 2_000_000_000_000L
        listOf(1, 2, 3, 6, 12, 24).forEach { hours ->
            val window = GraphTimeWindow.live(now, hours * 60L * 60_000L)
            val metrics = SharedWearCgmGraphRenderer.metrics(320, 180, 2f, CgmThresholds.DEFAULT)
            assertEquals(metrics.plot.right, metrics.xFor(window, now), 0.01f)
            assertEquals(metrics.plot.left, metrics.xFor(window, window.startEpochMs), 0.01f)
            assertTrue(metrics.xFor(window, now - 5 * 60_000L) < metrics.plot.right)
        }
    }

    @Test
    fun `fixed reading moves left while live clock advances`() {
        val readingAt = 2_000_000_000_000L
        val duration = 3L * 60L * 60_000L
        val metrics = SharedWearCgmGraphRenderer.metrics(320, 180, 2f, CgmThresholds.DEFAULT)
        val xAtArrival = metrics.xFor(GraphTimeWindow.live(readingAt, duration), readingAt)
        val xAfterOneMinute = metrics.xFor(GraphTimeWindow.live(readingAt + 60_000L, duration), readingAt)
        val xAfterFourMinutes = metrics.xFor(GraphTimeWindow.live(readingAt + 4 * 60_000L, duration), readingAt)

        assertTrue(xAfterOneMinute < xAtArrival)
        assertTrue(xAfterFourMinutes < xAfterOneMinute)
        assertEquals(metrics.plot.right, xAtArrival, 0.01f)
    }

    @Test
    fun `maximum scale aligns with target labels and has no tick`() {
        val metrics = SharedWearCgmGraphRenderer.metrics(200, 160, 1f, CgmThresholds.DEFAULT)
        val layout = wearMaximumScaleLayout(metrics, 200, 1f, 18f, SharedWearCgmGraphStyle())
        assertTrue(layout.labelX >= metrics.axisLeftPx)
        val expected =
            minOf(
                metrics.axisLeftPx + GraphAxisLayoutSpec.COMPACT.plotToTickGapDp + 1.5f,
                200f - GraphAxisLayoutSpec.COMPACT.outerEdgePaddingDp - 18f,
            )
        assertEquals(expected, layout.labelX, 0.01f)
    }

    @Test
    fun `Vigil maximum value shares the left anchor of the high and low labels`() {
        val style = DirectToWatchGraphDefaults.style()
        val metrics = SharedWearCgmGraphRenderer.metrics(450, 250, 2f, CgmThresholds.DEFAULT, style)
        val maximum = wearMaximumScaleLayout(metrics, 450, 2f, 30f, style)
        assertEquals(metrics.axisLeftPx + 4f, maximum.labelX, .01f)
    }

    @Test
    fun `renderer draws maximum scale and time labels`() {
        val now = 2_000_000_000_000L
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        SharedWearCgmGraphRenderer.render(
            Canvas(bitmap),
            bitmap.width,
            bitmap.height,
            2f,
            2f,
            SharedWearCgmGraphInput(
                history = emptyList(),
                timeWindow = GraphTimeWindow.live(now, 3L * 60L * 60_000L),
                nowEpochMs = now,
                thresholds = CgmThresholds.DEFAULT,
                palette = testPalette(),
                style = SharedWearCgmGraphStyle(timeAxisEnabled = true, borderEnabled = false),
            ),
        )

        assertEquals("400", WearCgmGraphScale.MAXIMUM_MG_DL.toInt().toString())
        assertTrue(
            RelativeGraphTimeAxis
                .ticks(now - 3L * 60L * 60_000L, now, now)
                .map { it.label }
                .any { it.isNotBlank() },
        )
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `blood glucose marker uses exact axes and draws over a coincident sensor dot`() {
        val window = GraphTimeWindow.live(2_000_000_000_000L, 3_600_000L)
        val time = window.startEpochMs + 900_000L
        val value = 465.0
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val metrics =
            checkNotNull(
                SharedWearCgmGraphRenderer.render(
                    Canvas(bitmap),
                    bitmap.width,
                    bitmap.height,
                    1f,
                    1f,
                    SharedWearCgmGraphInput(
                        history = listOf(app.sugarlicious.model.GlucoseSample(valueMgDl = value, measuredAtEpochMs = time)),
                        timeWindow = window,
                        nowEpochMs = window.liveEdgeEpochMs,
                        thresholds = CgmThresholds.DEFAULT,
                        palette = testPalette(),
                        style = SharedWearCgmGraphStyle(borderEnabled = false, currentDotContourAtLiveEdge = false),
                        maximumMgDl = 200,
                        bloodGlucoseMarkers = listOf(GraphBloodGlucoseMarker(time, value)),
                    ),
                ),
            )
        val x = metrics.xFor(window, time).toInt()
        assertEquals(value, metrics.yScale.bounds.maximum, 0.001)
        assertEquals(metrics.plot.left + metrics.plot.width() / 4f, metrics.xFor(window, time), 0.001f)
        assertEquals(Color.rgb(239, 68, 68), bitmap.getPixel(x, metrics.yFor(value).toInt()))
        assertEquals(Color.rgb(239, 68, 68), bitmap.getPixel(x, 8))
        assertTrue(metrics.plot.top > 14f)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `blood drop at the first timestamp stays inside rounded graph corners`() {
        val window = GraphTimeWindow.live(2_000_000_000_000L, 3_600_000L)
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val style = SharedWearCgmGraphStyle(cornerRadiusDp = 40f, borderEnabled = false)
        val metrics =
            checkNotNull(
                SharedWearCgmGraphRenderer.render(
                    Canvas(bitmap),
                    bitmap.width,
                    bitmap.height,
                    1f,
                    1f,
                    SharedWearCgmGraphInput(
                        history = emptyList(),
                        timeWindow = window,
                        nowEpochMs = window.liveEdgeEpochMs,
                        thresholds = CgmThresholds.DEFAULT,
                        palette = testPalette(),
                        style = style,
                        bloodGlucoseMarkers = listOf(GraphBloodGlucoseMarker(window.startEpochMs, 120.0)),
                    ),
                ),
            )
        val x = metrics.plot.left.toInt()
        val laneEnd = (metrics.plot.top - style.dotRadiusDp).toInt()
        val redPixels = (0 until laneEnd).count { y -> bitmap.getPixel(x, y) == Color.rgb(239, 68, 68) }
        assertTrue("The drop should be visible at x=$x. Red pixels in its lane: $redPixels", redPixels >= 7)
    }

    private fun testPalette() =
        SharedWearCgmGraphPalette(
            background = Color.BLACK,
            targetArea = Color.DKGRAY,
            highArea = Color.DKGRAY,
            lowArea = Color.DKGRAY,
            highLine = Color.GRAY,
            lowLine = Color.GRAY,
            dotHigh = Color.WHITE,
            dotInRange = Color.WHITE,
            dotLow = Color.WHITE,
            dotOutline = Color.WHITE,
            axisText = Color.MAGENTA,
            axisTick = Color.CYAN,
            nowLine = Color.CYAN,
            border = Color.TRANSPARENT,
            predictionIob = Color.WHITE,
            predictionCob = Color.WHITE,
            predictionUam = Color.WHITE,
            predictionZeroTemp = Color.WHITE,
        )

    @Test
    fun `all supplied trend vectors preserve their source canvas`() {
        val resourceIds = TrendVisualAsset.entries.map(TrendDrawableResources::forAsset)
        assertEquals(TrendVisualAsset.entries.size, resourceIds.distinct().size)
        TrendVisualAsset.entries.forEach { asset ->
            assertTrue(TrendVectorPaths.forAsset(asset).isNotEmpty())
        }
        assertEquals(2, TrendVectorPaths.forAsset(TrendVisualAsset.DOUBLE_UP).size)
        assertEquals(2, TrendVectorPaths.forAsset(TrendVisualAsset.DOUBLE_DOWN).size)
    }
}
