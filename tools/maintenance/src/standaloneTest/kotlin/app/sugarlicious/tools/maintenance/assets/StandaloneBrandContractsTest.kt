package app.sugarlicious.tools.maintenance.assets

import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** SugarWear's live brand contracts; source ownership remains in its repository. */
class StandaloneBrandContractsTest {
    private val root = Path.of(System.getProperty("maintenance.repositoryRoot"))

    @Test fun sugarwearUsesTheSourceSymbolInApp() {
        val symbol = parse(root.resolve("design-assets/sugarwear/adaptive108/foreground.svg")).documentElement
        val visible = symbol.all("path").single().getAttribute("d")
        val runtime = parse(root.resolve("ui-shared/src/main/res/drawable/ic_sugarwear_filled.xml")).documentElement
        val paths = runtime.all("path")
        assertEquals(1, paths.size)
        assertEquals(visible, paths.single().getAttributeNS(ANDROID, "pathData"))
        assertEquals("#FFFFFFFF", paths.single().getAttributeNS(ANDROID, "fillColor"))
    }

    @Test fun launcherBackgroundMatchesTheMasterAndKeepsTheSymbolSeparate() {
        val master = parse(root.resolve("design-assets/sugarwear/adaptive108/combined.svg")).documentElement
        val runtime = parse(root.resolve("app-sugarwear/src/main/res/drawable/sugarwear_launcher_background.xml")).documentElement
        if (master.all("image").isNotEmpty()) {
            assertEquals("bitmap", runtime.tagName)
            assertEquals("fill", runtime.getAttributeNS(ANDROID, "gravity"))
            val expectedFile = Files.createTempDirectory("sugarwear-source-raster").resolve("background.png")
            svgPng(Files.readString(root.resolve("design-assets/sugarwear/adaptive108/background.svg")), expectedFile, 432)
            val expected = ImageIO.read(expectedFile.toFile())
            val actual = ImageIO.read(root.resolve("app-sugarwear/src/main/res/drawable-nodpi/sugarwear_launcher_background_art.png").toFile())
            assertEquals(expected.width, actual.width)
            assertEquals(expected.height, actual.height)
            assertContentEquals(expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width), actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width))
        } else if (master.all("linearGradient").isNotEmpty()) {
            val source = master.all("linearGradient").single()
            val gradient = runtime.all("gradient").single()
            for ((svg, android) in listOf("x1" to "startX", "y1" to "startY", "x2" to "endX", "y2" to "endY")) assertEquals(source.getAttribute(svg), gradient.getAttributeNS(ANDROID, android))
            assertEquals(
                source.children().map { it.getAttribute("offset").toDouble() to it.getAttribute("stop-color").lowercase() },
                gradient.children().map { it.getAttributeNS(ANDROID, "offset").toDouble() to ("#" + it.getAttributeNS(ANDROID, "color").drop(3)).lowercase() },
            )
            assertEquals("M0,0H108V108H0Z", runtime.child("path").getAttributeNS(ANDROID, "pathData"))
        } else {
            val swatch = master.child("rect").getAttribute("fill")
            val backgroundPath = runtime.all("path").single()
            val fill = backgroundPath.getAttributeNS(ANDROID, "fillColor")
            assertEquals("#ff${swatch.drop(1)}".lowercase(), fill.lowercase())
        }
    }

    @Test fun adaptiveLayersCenterTheSourceOnTheLauncherCanvas() {
        val master = parse(root.resolve("design-assets/sugarwear/adaptive108/combined.svg")).documentElement
        val launcherSymbol = master.child("g")
        assertEquals("translate(54 54) scale(0.8) translate(-54 -54)", launcherSymbol.getAttribute("transform"))
        val source = launcherSymbol.child("path")
        val data = source.getAttribute("d")
        val directory = root.resolve("app-sugarwear/src/main/res/drawable")
        val runtime = parse(directory.resolve("ic_sensor_launcher_foreground.xml")).documentElement
        assertEquals("vector", runtime.tagName)
        for (dimension in listOf("viewportWidth", "viewportHeight")) assertEquals("108", runtime.getAttributeNS(ANDROID, dimension))
        val foreground = runtime.all("path").single()
        assertEquals(data, foreground.getAttributeNS(ANDROID, "pathData"))
        val sourceColor = source.getAttribute("fill").ifBlank { "#ffffff" }
        assertEquals("#ff${sourceColor.drop(1)}".lowercase(), foreground.getAttributeNS(ANDROID, "fillColor").lowercase())
        val monochromeVector = parse(directory.resolve("ic_sensor_launcher_monochrome.xml")).documentElement
        for (layer in listOf(runtime, monochromeVector)) {
            val group = layer.child("group")
            for (axis in listOf("X", "Y")) {
                assertEquals(0.8, group.getAttributeNS(ANDROID, "scale$axis").toDouble())
                assertEquals(54.0, group.getAttributeNS(ANDROID, "pivot$axis").toDouble())
                assertEquals(0.0, group.getAttributeNS(ANDROID, "translate$axis").toDoubleOrNull() ?: 0.0)
            }
        }
        val monochrome = monochromeVector.all("path").single()
        assertEquals(data, monochrome.getAttributeNS(ANDROID, "pathData"))
        assertEquals("#FFFFFFFF", monochrome.getAttributeNS(ANDROID, "fillColor"))
    }

    @Test fun collectorNotificationUsesMoreOfItsIconBoundsThanTheTile() {
        val directory = root.resolve("app-sugarwear/src/main/res/drawable")
        val tile = parse(directory.resolve("ic_tile_brand.xml")).documentElement.child("group")
        val collector = parse(directory.resolve("ic_cgm_collector_notification.xml")).documentElement.child("group")
        assertEquals(tile.child("path").getAttributeNS(ANDROID, "pathData"), collector.child("path").getAttributeNS(ANDROID, "pathData"))
        val tileScale = tile.getAttributeNS(ANDROID, "scaleY").toDouble()
        val collectorScale = collector.getAttributeNS(ANDROID, "scaleY").toDouble()
        assertEquals(1.30, collectorScale / tileScale, 0.000001)
    }
}
