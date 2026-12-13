package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.HAND_FILL_CONDITION
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.children
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.one
import app.sugarlicious.tools.maintenance.watchface.parseXml
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApeXOrbitPresentationTest {
    private val watchfaces = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces")

    @Test fun `outer complication ticks share the track centerline at every length`() {
        val quadrants = listOf("upper_left", "upper_right", "lower_right", "lower_left")
        for (face in listOf("apex", "orbit")) {
            val scene = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml")).need("Scene")
            for (quadrant in quadrants) {
                val groups = scene.all(".//Group[starts-with(@name,'outer-$quadrant-') and PartDraw/Line]").toMutableList()
                if (face == "apex" && quadrant == "upper_right") groups += scene.need(".//Group[@name='apex-uv-ticks']")
                if (face == "orbit" && quadrant == "lower_left") {
                    assertTrue(groups.isEmpty())
                    continue
                }
                assertTrue(groups.isNotEmpty(), "$face $quadrant")
                val arc = scene.one(".//Group[@name='outer-$quadrant-available-track']/PartDraw/Arc")
                    ?: scene.need(".//Group[@name='outer-$quadrant-ticks']/PartDraw[@name='progress-track']/Arc")
                val cx = arc.attr("centerX").toDouble()
                val cy = arc.attr("centerY").toDouble()
                for (line in groups.flatMap { it.all("PartDraw/Line") }) {
                    fun checkCenterline(coordinate: (String) -> Double) {
                        val x = (coordinate("startX") + coordinate("endX")) / 2
                        val y = (coordinate("startY") + coordinate("endY")) / 2
                        assertEquals(arc.attr("width").toDouble() / 2, hypot(x - cx, y - cy), 0.000002, "$face $quadrant")
                    }
                    checkCenterline { line.attr(it).toDouble() }
                    if (face == "orbit") {
                        fun alternatives(key: String) =
                            line.need("Transform[@target='$key']").attr("value").substringAfterLast(") == 77 ? ")

                        checkCenterline { key -> alternatives(key).substringBefore(" : ").toDouble() }
                        if (" ? " in alternatives("startX")) {
                            checkCenterline { key -> alternatives(key).substringAfterLast(" ? ").substringBefore(" : ").toDouble() }
                        }
                    }
                }
            }
        }
    }

    @Test fun `all interactive handsets have an offset shadow regardless of complication colours`() {
        for (face in listOf("apex", "orbit")) {
            val document = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            val styles =
                document.all(
                    "Scene//Group[(AnalogClock[HourHand and MinuteHand] or $HAND_FILL_CONDITION) and not(@name='native-hand-shadow' or @name='ambient-native-clock')]",
                )
            assertEquals(4, styles.size, face)
            for (style in styles) {
                val visibleLayer = style.need("AnalogClock[HourHand and MinuteHand] | $HAND_FILL_CONDITION")
                val primary = style.need("AnalogClock[HourHand and MinuteHand] | $HAND_FILL_CONDITION/Default/AnalogClock")
                val shadow = style.need("Group[@name='native-hand-shadow']")
                val siblings = style.children()
                assertEquals(siblings.indexOf(visibleLayer) - 1, siblings.indexOf(shadow), style.attr("name"))
                assertEquals("0", shadow.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
                assertNull(shadow.one("Transform[@target='alpha']"), style.attr("name"))
                val shadowClock = shadow.need("AnalogClock")
                assertEquals(listOf("HourHand", "MinuteHand"), shadowClock.children().map { it.tagName })
                assertEquals(primary.children().map { it.attr("resource") + "_shadow" }, shadowClock.children().map { it.attr("resource") })
                assertEquals(primary.attr("x").toInt() + 4, shadowClock.attr("x").toInt())
                assertEquals(primary.attr("y").toInt() + 8, shadowClock.attr("y").toInt())
                val geometry = listOf("x", "y", "width", "height", "pivotX", "pivotY", "angle")
                for ((hand, shadowHand) in primary.children().zip(shadowClock.children())) {
                    for (attribute in geometry) assertEquals(hand.attr(attribute), shadowHand.attr(attribute), "${style.attr("name")} $attribute")
                }
                assertTrue(shadowClock.children().all { it.attr("tintColor") == "#FF000000" })
            }
        }
    }

    @Test fun `seconds shadows follow the same enabled style and movement`() {
        for ((face, count) in mapOf("apex" to 12, "orbit" to 24)) {
            val root = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            val styles = root.all("Scene//Group[AnalogClock[SecondHand] and not(@name='native-second-hand-shadow')]")
            assertEquals(count, styles.size, face)
            for (style in styles) {
                val clock = style.need("AnalogClock[SecondHand]")
                val shadow = style.need("Group[@name='native-second-hand-shadow']")
                assertEquals(style.children().indexOf(clock) - 1, style.children().indexOf(shadow))
                assertEquals("0", shadow.need("Variant[@mode='AMBIENT']").attr("value"))
                val shadowClock = shadow.need("AnalogClock")
                assertEquals(clock.attr("x").toInt() + 4, shadowClock.attr("x").toInt())
                assertEquals(clock.attr("y").toInt() + 8, shadowClock.attr("y").toInt())
                val hand = clock.need("SecondHand")
                val shadowHand = shadowClock.need("SecondHand")
                assertEquals(hand.attr("resource") + "_shadow", shadowHand.attr("resource"))
                assertEquals(hand.children().map { it.tagName }, shadowHand.children().map { it.tagName })
                assertEquals(clock.children().map { it.tagName }, shadowClock.children().map { it.tagName })
            }
        }
    }

    @Test fun `dark handset uses the white rim and black center in both faces`() {
        for ((face, style, expression) in listOf(Triple("apex", "hand-style", "hand_style"), Triple("orbit", "hands", "hands"))) {
            val root = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            val dark = root.need("Scene//Group[@name='$style-2']")
            val ambient = root.need("Scene/Group[@name='ambient-native-clock']//Compare[@expression='${expression}_2']")
            for (layer in listOf(dark, ambient)) {
                val rim = layer.need("PartImage[@name='transparent-center-white']")
                assertEquals("#FFFFFFFF", rim.attr("tintColor"))
                assertEquals("24", rim.attr("width"))
                assertTrue(rim.all("Transform").isEmpty())
                assertEquals("14", layer.need("PartImage[@name='transparent-center-black']").attr("width"))
            }
            val transparent = root.need("Scene//Group[@name='$style-1']/PartDraw[@name='transparent-second-hand-black-dot']")
            val darkCap = dark.need("PartDraw[@name='transparent-second-hand-black-dot']")
            assertTrue(darkCap.isEqualNode(transparent))
        }
    }

    @Test fun `only Orbit ships the shared gray metal background texture`() {
        val apexResources = watchfaces.resolve("apex/src/main/res")
        val apex = parseXml(apexResources.resolve("raw/watchface.xml"))
        assertNull(apex.one("UserConfigurations/ListConfiguration[@id='originalMetalBackground']"))
        assertNull(apex.one("Scene/Group[@name='original-metal-background']"))
        Files.newDirectoryStream(apexResources.resolve("drawable-nodpi"), "orbit_metal_*").use { assertTrue(it.none()) }

        val res = watchfaces.resolve("orbit/src/main/res")
        val orbit = parseXml(res.resolve("raw/watchface.xml"))
        val images = orbit.all("Scene/Group[@name='original-metal-background']//Image").map { it.attr("resource") }
        assertEquals(listOf("orbit_metal_10"), images)
        assertNull(orbit.one("UserConfigurations/ListConfiguration[@id='originalMetalBackground']"))
        Files.newDirectoryStream(res.resolve("drawable-nodpi"), "orbit_metal_*").use { files ->
            assertEquals(setOf("orbit_metal_10.png"), files.map { it.fileName.toString() }.toSet())
        }
    }

    @Test fun `ApeX keeps an opaque backing below its inner complications`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val scene = face.need("Scene")
        val backing = scene.need("Group[@name='inset-erase-baked-circles']")
        val plates = backing.need("PartDraw[@name='erase-baked-circles']")
        assertNull(plates.one("Transform[@target='alpha']"))
        assertEquals("0", plates.need("Variant[@mode='AMBIENT']").attr("value"))
        assertEquals(listOf("#FF000000", "#FF000000", "#FF000000"), plates.all("Ellipse/Fill").map { it.attr("color") })
        val layers = scene.children()
        assertTrue(layers.indexOf(scene.need("Group[@name='inset-dial-decoration']")) < layers.indexOf(backing))
        for (id in listOf(4, 5, 6)) {
            assertTrue(layers.indexOf(backing) < layers.indexOf(scene.need("ComplicationSlot[@slotId='$id']")))
        }
    }

    @Test fun `fixed ApeX outer indices include a stroke at every hour`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val indices = face.need("Scene/Group[@name='fixed-outer-indices']")
        assertEquals("0", indices.need("Variant[@mode='AMBIENT']").attr("value"))
        val lines = indices.all("PartDraw[@name='outer-hour-ticks']/Line")
        assertEquals(12, lines.size)
        for ((hour, line) in lines.withIndex()) {
            val x = line.attr("startX").toDouble() - 256
            val y = 256 - line.attr("startY").toDouble()
            val angle = (Math.toDegrees(atan2(x, y)).roundToInt() + 360) % 360
            assertEquals(hour * 30, angle)
            assertEquals(240.0, hypot(x, y), 0.001)
        }
    }

    @Test fun `ApeX hour lines have four gray minute dots between every pair of hours`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val dots = face.need("Scene//Group[@name='minute-dots']")
        val positions =
            dots.all("PartDraw/Ellipse").map { dot ->
                val x = dot.attr("x").toDouble() + dot.attr("width").toDouble() / 2 - 256
                val y = 256 - dot.attr("y").toDouble() - dot.attr("height").toDouble() / 2
                ((Math.toDegrees(atan2(x, y)) / 6).roundToInt() + 60) % 60
            }
        assertEquals((0 until 60).filter { it % 5 != 0 }, positions.sorted())

        val shared = dots.need("PartDraw[not(@name)]")
        val additional = dots.need("PartDraw[@name='minute-dots-between-hour-lines']")
        assertEquals(26, shared.all("Ellipse").size)
        assertNull(shared.one("Transform"))
        assertEquals("[CONFIGURATION.indexStyle] == \"1\" ? 255 : 0", additional.need("Transform[@target='alpha']").attr("value"))
    }

    @Test fun `ApeX outer indices and minute dots use the selected light shade including white`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val dots = face.need("Scene//Group[@name='minute-dots']")
        val options = face.need("UserConfigurations/ListConfiguration[@id='indexColorAreas']").all("ListOption")
        assertEquals(listOf("plain", "large", "outer", "both"), options.map { it.attr("id") })
        val smallInk = dots.need("Transform[@target='tintColor']").attr("value")
        assertTrue(smallInk.endsWith("? [CONFIGURATION.indexInk.1] : #FF61646A"))
        assertTrue("!= #FFFFFFFF" !in smallInk)
        assertTrue(dots.all("PartDraw/Ellipse/Fill").all { it.attr("color") == "#FFFFFFFF" })
        val large = face.need("Scene//PartImage[@name='numeric-dial']/Transform[@target='tintColor']").attr("value")
        assertTrue("[CONFIGURATION.indexInk.2]" in large && "== \"large\"" in large && "== \"outer\"" !in large)
        val outer = face.need("Scene/Group[@name='fixed-outer-indices']/Transform[@target='tintColor']").attr("value")
        assertTrue("[CONFIGURATION.indexInk.1]" in outer && "== \"outer\"" in outer && "== \"large\"" !in outer)
        assertEquals(outer.substringBefore(" ? "), smallInk.substringBefore(" ? "))
    }

    @Test fun `ApeX index swatches pair the selected strong color with a lighter shade of the same hue`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val options = face.need("UserConfigurations/ColorConfiguration[@id='indexInk']")
        val red = options.need("ColorOption[@id='99']").attr("colors").split(' ')
        assertEquals("#FFFF0F0F", red[2])
        assertEquals("#FFFF5F5F", red[1])
        val white = options.need("ColorOption[@id='999']").attr("colors").split(' ')
        assertEquals(listOf("#FFFFFFFF", "#FFFFFFFF"), white.subList(1, 3))
    }
}
