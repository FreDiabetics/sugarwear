package app.sugarlicious.complications

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.PhotoImageComplicationData
import androidx.wear.watchface.complications.data.SmallImageComplicationData
import app.sugarlicious.model.CgmGraphSensorIdentity
import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.GlucoseSample
import app.sugarlicious.model.GraphTimeWindow
import app.sugarlicious.uishared.WearCgmGraphScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GraphImageDensityTest {
    @Test
    fun `Orbit and existing Apex provider render canonical semicircle dimensions`() {
        val orbit = Robolectric.buildService(OrbitGlucoseGraphComplication::class.java).create().get()
        val data = orbit.getPreviewData(ComplicationType.SMALL_IMAGE) as SmallImageComplicationData
        val bitmap = (data.smallImage.image.loadDrawable(orbit) as BitmapDrawable).bitmap
        org.junit.Assert.assertEquals(660, bitmap.width)
        org.junit.Assert.assertEquals(330, bitmap.height)
        org.junit.Assert.assertEquals(660 to 194, complicationImageSize(ProviderKind.GRAPH))
        val apex = preview("mdpi")
        org.junit.Assert.assertEquals(660, apex.width)
        org.junit.Assert.assertEquals(194, apex.height)
        assertTrue("existing Apex provider must retain real chart ink", whitePixels(apex) > 0)
        assertTrue(whitePixels(bitmap) > 0)
        assertTrue(ComplicationUpdatePlanner.allManagedProviders.contains(OrbitGlucoseGraphComplication::class.java))
    }

    @Test
    fun `only the native Orbit graph omits its threshold labels`() {
        val native = Robolectric.buildService(NativeOrbitGraphComplication::class.java).create().get()
        val nativeData = native.getPreviewData(ComplicationType.LONG_TEXT) as LongTextComplicationData
        val nativeGraph = (requireNotNull(nativeData.monochromaticImage).image.loadDrawable(native) as BitmapDrawable).bitmap
        val orbit = Robolectric.buildService(OrbitGlucoseGraphComplication::class.java).create().get()
        val standaloneData = orbit.getPreviewData(ComplicationType.SMALL_IMAGE) as SmallImageComplicationData
        val standaloneGraph = (standaloneData.smallImage.image.loadDrawable(orbit) as BitmapDrawable).bitmap

        fun hasLabelInk(bitmap: Bitmap): Boolean =
            (0 until bitmap.height).any { y ->
                (bitmap.width * 9 / 10 until bitmap.width - 1).any { x -> Color.alpha(bitmap.getPixel(x, y)) > 0 }
            }

        assertTrue("The standalone Orbit complication retains its labels", hasLabelInk(standaloneGraph))
        assertTrue("The built-in Orbit complication omits its labels", !hasLabelInk(nativeGraph))
        assertTrue(
            "The built-in Orbit complication retains its guides",
            (0 until nativeGraph.height).any { y -> (nativeGraph.width / 4..nativeGraph.width * 3 / 4).all { x -> Color.alpha(nativeGraph.getPixel(x, y)) > 0 } },
        )
        assertTrue("The built-in Orbit complication retains its data points", whitePixels(nativeGraph) > 0)
    }

    @Test
    fun `native Orbit keeps separate rows for custom ink white dots and tintable guides`() {
        val service = Robolectric.buildService(NativeOrbitGraphComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.LONG_TEXT) as LongTextComplicationData
        assertEquals("OrbitGraphAccent", data.title?.getTextAt(service.resources, java.time.Instant.EPOCH).toString())
        val bitmap = (requireNotNull(data.smallImage).image.loadDrawable(service) as BitmapDrawable).bitmap
        val profile = WatchfaceGraphProfile.ORBIT
        assertEquals(profile.width, bitmap.width)
        assertEquals(profile.height * 3, bitmap.height)
        val normalDots = profile.height until 2 * profile.height
        val normalGuides = 2 * profile.height until bitmap.height
        assertTrue(normalDots.all { y -> Color.alpha(bitmap.getPixel(0, y)) == 0 })
        assertTrue(normalDots.any { y -> (100..500).any { x -> bitmap.getPixel(x, y) == Color.WHITE } })
        val guides = normalGuides.filter { y -> bitmap.getPixel(bitmap.width / 2, y) == Color.WHITE }
        assertTrue(guides.isNotEmpty())
        assertEquals(1, guides.zipWithNext().count { (a, b) -> b - a > 1 })
        assertTrue(normalGuides.all { y -> Color.alpha(bitmap.getPixel(0, y)) == 0 && Color.alpha(bitmap.getPixel(bitmap.width - 1, y)) == 0 })
    }

    @Test
    fun `native Orbit keeps its graph when only the persistent monochromatic image is restored`() {
        val service = Robolectric.buildService(NativeOrbitLayeredGraphComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.LONG_TEXT) as LongTextComplicationData
        assertEquals("OrbitGraphLayers", data.title?.getTextAt(service.resources, java.time.Instant.EPOCH).toString())
        assertNull(data.smallImage)
        val image = requireNotNull(data.monochromaticImage)
        val bitmap = (image.image.loadDrawable(service) as BitmapDrawable).bitmap
        val ambient = (requireNotNull(image.ambientImage).loadDrawable(service) as BitmapDrawable).bitmap
        val profile = WatchfaceGraphProfile.ORBIT
        assertEquals(profile.width, bitmap.width)
        assertEquals(profile.height * 5, bitmap.height)
        assertTrue(bitmap.sameAs(ambient))
        val target = 4 * profile.height until 5 * profile.height
        assertTrue(target.any { y -> bitmap.getPixel(bitmap.width / 2, y) == Color.WHITE })
        assertTrue(target.all { y -> bitmap.getPixel(0, y) == Color.TRANSPARENT })
        val dots = 2 * profile.height until 3 * profile.height
        val guides = 3 * profile.height until 4 * profile.height
        assertTrue(dots.all { y -> Color.alpha(bitmap.getPixel(0, y)) == 0 })
        assertTrue(dots.any { y -> (100..500).any { x -> bitmap.getPixel(x, y) == Color.WHITE } })
        val whiteGuides = guides.filter { y -> bitmap.getPixel(bitmap.width / 2, y) == Color.WHITE }
        assertTrue(whiteGuides.isNotEmpty())
        assertEquals(1, whiteGuides.zipWithNext().count { (a, b) -> b - a > 1 })
        assertTrue(guides.all { y -> Color.alpha(bitmap.getPixel(0, y)) == 0 && Color.alpha(bitmap.getPixel(bitmap.width - 1, y)) == 0 })
    }

    @Test
    fun `fixed size graph bitmap does not magnify dots when device density increases`() {
        try {
            val normal = whitePixels(preview("mdpi"))
            val dense = whitePixels(preview("xhdpi"))
            assertTrue("preview must contain visible glucose dots", normal > 0)
            assertTrue("fixed pixel image changed with physical DPI: $normal to $dense", abs(normal - dense) <= normal * .05)
        } finally {
            RuntimeEnvironment.setQualifiers("mdpi")
        }
    }

    @Test
    fun `Pulse draws the missing trend dash in the arrow position`() {
        val service = Robolectric.buildService(NativePulseGraphComplication::class.java).create().get()
        val graph = Bitmap.createBitmap(172, 56, Bitmap.Config.ARGB_8888)
        val panel = service.renderPulsePanel(null, "-", graph)
        assertEquals(Color.WHITE, panel.getPixel(40, 56))
        assertEquals(Color.TRANSPARENT, panel.getPixel(40, 50))
    }

    @Test
    fun `compact charts deliver a single unclipped image in their dial aspect ratio`() {
        val profiles =
            mapOf(
                NativeAxisGraphComplication::class.java to WatchfaceGraphProfile.AXIS,
                NativePulseGraphComplication::class.java to WatchfaceGraphProfile.PULSE,
            )
        for ((provider, profile) in profiles) {
            val service = Robolectric.buildService(provider).create().get()
            val data = service.getPreviewData(ComplicationType.LONG_TEXT) as LongTextComplicationData
            val mask = (requireNotNull(data.monochromaticImage).image.loadDrawable(service) as BitmapDrawable).bitmap
            if (profile == WatchfaceGraphProfile.PULSE) {
                val layers = (requireNotNull(data.smallImage).image.loadDrawable(service) as BitmapDrawable).bitmap
                assertEquals(profile.width, layers.width)
                assertEquals(4 * profile.height, layers.height)
                assertTrue(whitePixels(Bitmap.createBitmap(layers, 0, 0, profile.width, profile.height)) > 0)
                assertTrue(whitePixels(Bitmap.createBitmap(layers, 0, profile.height, profile.width, profile.height)) > 0)
                assertTrue(whitePixels(Bitmap.createBitmap(layers, 0, 2 * profile.height, profile.width, profile.height)) > 0)
                assertEquals(0, whitePixels(Bitmap.createBitmap(layers, 0, 3 * profile.height, profile.width, profile.height)))
                assertEquals(175, mask.width)
                assertEquals(72 + profile.height, mask.height)
                assertTrue(whitePixels(Bitmap.createBitmap(mask, 0, 36, 81, 36)) > 0)
                assertTrue(whitePixels(Bitmap.createBitmap(mask, 94, 0, 81, 36)) > 0)
                assertTrue(whitePixels(Bitmap.createBitmap(mask, 0, 72, profile.width, profile.height)) > 0)
                val ambient = requireNotNull(data.monochromaticImage?.ambientImage).loadDrawable(service) as BitmapDrawable
                assertTrue(mask.sameAs(ambient.bitmap))
            } else {
                val bitmap = (requireNotNull(data.smallImage).image.loadDrawable(service) as BitmapDrawable).bitmap
                assertEquals(profile.width, bitmap.width)
                assertEquals(2 * profile.height, bitmap.height)
                assertTrue(bitmap.sameAs(mask))
                assertTrue(whitePixels(bitmap) > 0)
            }
        }
    }

    @Test
    fun `atlas delivers three distinct chart rows and a live value`() {
        val service = Robolectric.buildService(NativeAtlasGraphComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.LONG_TEXT) as LongTextComplicationData
        assertEquals("vor 2m", data.text.getTextAt(service.resources, java.time.Instant.now()).toString())
        val bitmap = (requireNotNull(data.monochromaticImage).image.loadDrawable(service) as BitmapDrawable).bitmap
        assertEquals(306, bitmap.width)
        assertEquals(448 + ATLAS_HEADER_HEIGHT, bitmap.height)
        assertTrue(whitePixels(Bitmap.createBitmap(bitmap, 0, 336, 306, ATLAS_HEADER_HEIGHT)) > 0)
        assertNull(data.smallImage)
        val rows = (0..2).map { Bitmap.createBitmap(bitmap, 0, it * 112, 306, 112) }
        assertTrue(rows.zipWithNext().all { (first, second) -> !first.sameAs(second) })
        assertTrue(rows.all { Color.alpha(it.getPixel(150, 84)) > 0 })
        assertTrue(rows.all { whitePixels(Bitmap.createBitmap(it, 206, 90, 100, 22)) == 0 })
    }

    @Test
    fun `Atlas uses completed minutes and hides missing or future ages`() {
        val now = 10_000_000L
        val resources = RuntimeEnvironment.getApplication().resources

        fun age(measuredAt: Long?) = atlasGraphAge(measuredAt, now).getTextAt(resources, java.time.Instant.ofEpochMilli(now)).toString()

        assertEquals("vor 0m", age(now))
        assertEquals("vor 4m", age(now - 299_999L))
        assertEquals("vor 5m", age(now - 300_000L))
        assertEquals("—", age(null))
        assertEquals("—", age(now + 1))
    }

    @Test
    fun `Atlas dots outline only the newest active sample at its actual measurement time`() {
        val now = 10_000_000L
        val window = GraphTimeWindow.live(now, 90 * 60_000L)
        val source = DataSourceId.DEXCOM_G7_WATCH
        val samples =
            listOf(
                GlucoseSample(120.0, now - 60 * 60_000L, source, sensorId = "active"),
                GlucoseSample(120.0, now - 45 * 60_000L, source, sensorId = "active"),
                GlucoseSample(120.0, now, source, sensorId = "retired"),
            )
        val thresholds = CgmThresholds(lowMgDl = 70.0, highMgDl = 180.0)
        val ratio = WearCgmGraphScale.complicationAxis(samples, thresholds).ratio(120.0)
        for (style in listOf(null, AtlasGraphStyle.DOTS)) {
            val bitmap = Bitmap.createBitmap(306, if (style == null) 448 + ATLAS_HEADER_HEIGHT else 112, Bitmap.Config.ARGB_8888)
            drawAtlasGraph(Canvas(bitmap), samples, window, thresholds, CgmGraphSensorIdentity(source, "active"), selectedStyle = style)
            val y = (if (style == null) 224 else 0) + (84 - 81 * ratio).toInt()
            assertEquals(if (style == null) 0 else 26, Color.alpha(bitmap.getPixel(153, y)))
            assertTrue((157..158).any { x -> Color.alpha(bitmap.getPixel(x, y)) > 150 })
            assertEquals(255, Color.alpha(bitmap.getPixel(103, y)))
            assertTrue(Color.alpha(bitmap.getPixel(300, y)) in 100..200)
        }
    }

    @Test
    fun `Atlas bars keep the target band without drawing alarm lines on the face or popup`() {
        fun plot(style: AtlasGraphStyle?, height: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(306, if (style == null) height * 4 + ATLAS_HEADER_HEIGHT else height, Bitmap.Config.ARGB_8888)
            drawAtlasGraph(
                canvas = Canvas(bitmap),
                history = emptyList(),
                window = GraphTimeWindow.live(10_000_000L, 90 * 60_000L),
                thresholds = CgmThresholds(lowMgDl = 80.0, highMgDl = 150.0),
                activeIdentity = null,
                selectedStyle = style,
                chartHeight = height.toFloat(),
            )
            return bitmap
        }

        fun band(bitmap: Bitmap, top: Int, height: Int) =
            (top until top + height - 31).map { Color.alpha(bitmap.getPixel(150, it)) }

        val face = plot(null, 112)
        val bars = band(face, 0, 112)
        val popup = band(plot(AtlasGraphStyle.BARS, 160), 0, 160)
        assertTrue(bars.all { it == 0 })
        val target = band(face, 336 + ATLAS_HEADER_HEIGHT, 112)
        for (row in listOf(target, popup)) {
            assertTrue(row.any { it == 26 })
            assertTrue(row.all { it <= 26 })
        }
        assertTrue(band(face, 112, 112).any { it > 42 })
        assertTrue(band(face, 224, 112).any { it > 42 })
    }

    @Test
    fun `changing the fixed graph ceiling leaves dynamic complications unchanged`() {
        val services =
            listOf(
                NativeApexGraphComplication::class.java to ComplicationType.LONG_TEXT,
                NativeOrbitGraphComplication::class.java to ComplicationType.LONG_TEXT,
                NativeOrbitLayeredGraphComplication::class.java to ComplicationType.LONG_TEXT,
                GlucoseGraphComplication::class.java to ComplicationType.SMALL_IMAGE,
                OrbitGlucoseGraphComplication::class.java to ComplicationType.SMALL_IMAGE,
                GlucoseGraphLargeComplication::class.java to ComplicationType.PHOTO_IMAGE,
            )
        services.forEach { (provider, type) ->
            val service = Robolectric.buildService(provider).create().get()

            fun images(maximum: Int): List<Bitmap> {
                DirectToWatchPreferences.saveGraphMaximumMgDl(service, maximum)
                val icons =
                    when (val data = service.getPreviewData(type)) {
                        is LongTextComplicationData -> listOfNotNull(requireNotNull(data.monochromaticImage).image, data.smallImage?.image)
                        is PhotoImageComplicationData -> listOf(data.photoImage)
                        is SmallImageComplicationData -> listOf(data.smallImage.image)
                        else -> error("Missing graph preview for ${provider.simpleName}")
                    }
                return icons.map { (it.loadDrawable(service) as BitmapDrawable).bitmap }
            }
            val large = images(400)
            val small = images(200)
            assertTrue(provider.simpleName, large.zip(small).all { (a, b) -> a.sameAs(b) })
        }
    }

    @Test
    fun `native Apex graph sends its three bands in one WFF image`() {
        val service = Robolectric.buildService(NativeApexGraphComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.LONG_TEXT) as LongTextComplicationData
        assertEquals("ApexGraphBands", data.title?.getTextAt(service.resources, java.time.Instant.EPOCH).toString())
        val bitmap = (requireNotNull(data.monochromaticImage).image.loadDrawable(service) as BitmapDrawable).bitmap
        assertEquals(660, bitmap.width)
        assertEquals(3 * 194, bitmap.height)
        assertTrue(whitePixels(bitmap) > 0)
        val target = Bitmap.createBitmap(bitmap, 0, 194, 660, 194)
        assertEquals(0, target.getPixel(0, 0))
        assertEquals(0, target.getPixel(0, 193))
        assertEquals(0, target.getPixel(0, 124))
        assertEquals(0, target.getPixel(659, 124))
        val shadedPixels =
            (0 until target.height).sumOf { y ->
                (0 until target.width).count { x -> target.getPixel(x, y) == 0x1AFFFFFF }
            }
        assertTrue("Expected a visible target band, got $shadedPixels pixels", shadedPixels > 1000)
    }

    @Test
    fun `Einfach Ultra sends three visible graph bands at twice the dial resolution`() {
        val service = Robolectric.buildService(NativeSimpleUltraGraphComplication::class.java).create().get()
        val data = service.getPreviewData(ComplicationType.LONG_TEXT) as LongTextComplicationData
        val image = requireNotNull(data.monochromaticImage)
        val bitmap = (image.image.loadDrawable(service) as BitmapDrawable).bitmap
        assertEquals(432, bitmap.width)
        assertEquals(4 * 120, bitmap.height)
        assertTrue(whitePixels(bitmap) > 0)
        assertTrue(ComplicationUpdatePlanner.allManagedProviders.contains(NativeSimpleUltraGraphComplication::class.java))
    }

    private fun preview(qualifiers: String): Bitmap {
        RuntimeEnvironment.setQualifiers(qualifiers)
        val service = Robolectric.buildService(GlucoseGraphComplication::class.java).create().get()
        service
            .getSharedPreferences("watch_display", android.content.Context.MODE_PRIVATE)
            .edit()
            .putInt("graph_color_cgm_in", Color.WHITE)
            .putInt("graph_color_cgm_low", Color.WHITE)
            .putInt("graph_color_cgm_high", Color.WHITE)
            .commit()
        val data = service.getPreviewData(ComplicationType.SMALL_IMAGE) as SmallImageComplicationData
        return (data.smallImage.image.loadDrawable(service) as BitmapDrawable).bitmap
    }

    private fun whitePixels(bitmap: Bitmap): Int {
        var count = 0
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (bitmap.getPixel(x, y) == Color.WHITE) count++
            }
        }
        return count
    }
}
