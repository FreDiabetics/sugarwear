package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.APEX_METALLIC_ACCENT
import app.sugarlicious.tools.maintenance.watchface.APEX_METALLIC_SAGE
import app.sugarlicious.tools.maintenance.watchface.BRUSHED_METAL
import app.sugarlicious.tools.maintenance.watchface.BRUSHED_METAL_TILT
import app.sugarlicious.tools.maintenance.watchface.HAND_FILL_CONDITION
import app.sugarlicious.tools.maintenance.watchface.HAND_SET_FOUR_SECOND_HAND
import app.sugarlicious.tools.maintenance.watchface.OriginalUltraHands
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.children
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.one
import app.sugarlicious.tools.maintenance.watchface.parseXml
import app.sugarlicious.tools.maintenance.watchface.restoreApexAmbientPaint
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApeXOrbitPresentationTest {
    private val watchfaces = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces")

    @Test fun eachFaceUsesItsOwnAmbientTiming() {
        for (face in listOf("apex", "orbit")) {
            val scene = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml")).need("Scene")
            val clock = scene.need("Group[@name='ambient-native-clock']")
            val hands = scene.need("Group[@name='hands' or @name='inset-hands-and-indicators']")
            val fade = hands.need("Variant[@target='alpha']")
            val reveal = clock.need("Variant[@target='alpha']")
            for (variant in listOf(fade, reveal)) {
                assertEquals("1", variant.attr("duration"))
                assertEquals("0", variant.attr("startOffset"))
                assertEquals("CUBIC_BEZIER", variant.attr("interpolation"))
                assertEquals("0.33 0 0.67 1", variant.attr("controls"))
            }
            val slot = if (face == "apex") "6" else "3"
            val values = scene.all("ComplicationSlot[@slotId='$slot']//PartText[not(ancestor::Group[@name='apex-normal-palette']) and .//Parameter[contains(@expression,'[COMPLICATION.TEXT]')]]")
            assertTrue(values.isNotEmpty())
            for (pair in values.chunked(2)) {
                val (live, ambient) = pair
                assertEquals("0", live.need("Variant[@target='alpha']").attr("value"))
                assertEquals("255", ambient.need("Variant[@target='alpha']").attr("value"))
                assertEquals("0", ambient.attr("alpha"))
                val white = ambient.need(".//Font")
                assertEquals("#FFFFFFFF", white.attr("color"))
                assertNull(white.one("Transform[@target='color']"))
                assertEquals(live.need(".//Template").textContent, ambient.need(".//Template").textContent)
            }
            for (second in scene.all(".//SecondHand")) {
                val hide = second.need("Variant[@target='alpha']")
                assertEquals("0", hide.attr("value"))
                assertEquals("0.5", hide.attr("duration"))
            }
            val surface = if (face == "apex") "apex-metallic-background" else "original-metal-background"
            val background = scene.need(".//Group[@name='$surface']/Variant[@target='alpha']")
            assertEquals("0.85", background.attr("duration"))
            assertEquals("CUBIC_BEZIER", background.attr("interpolation"))
            for (shadow in scene.all(".//Group[@name='native-hand-shadow' or @name='native-second-hand-shadow']/Variant[@target='alpha']")) {
                assertEquals("0.85", shadow.attr("duration"))
            }
        }
    }

    @Test fun `short progress ticks are centered and all lengths share their outer endpoint`() {
        val quadrants = listOf("upper_left", "upper_right", "lower_right", "lower_left")
        for ((face, shortLength) in mapOf("apex" to 10.24, "orbit" to 10.0)) {
            val scene = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml")).need("Scene")
            for (quadrant in quadrants) {
                val groups = scene.all(".//Group[starts-with(@name,'outer-$quadrant-') and PartDraw/Line]").toMutableList()
                if (face == "apex" && quadrant == "upper_right") groups += scene.need(".//Group[@name='apex-uv-ticks']")
                if (face == "orbit" && quadrant == "lower_left") continue
                assertTrue(groups.isNotEmpty(), "$face $quadrant")
                val arc =
                    scene.one(".//Group[@name='outer-$quadrant-available-track']/PartDraw/Arc")
                        ?: scene.one(".//Group[@name='outer-$quadrant-ticks']/PartDraw[@name='progress-track']/Arc")
                        ?: scene.need(".//Group[@name='outer-$quadrant-indicator']//PartDraw[@name='full-progress-bar']/Arc")
                val cx = arc.attr("centerX").toDouble()
                val cy = arc.attr("centerY").toDouble()
                val radius = arc.attr("width").toDouble() / 2
                for (line in groups.flatMap { it.all("PartDraw/Line") }) {
                    val endX = line.attr("endX").toDouble()
                    val endY = line.attr("endY").toDouble()
                    val dx = line.attr("startX").toDouble() - endX
                    val dy = line.attr("startY").toDouble() - endY
                    val halfShort = shortLength / (2 * hypot(dx, dy))
                    assertEquals(radius, hypot(endX + dx * halfShort - cx, endY + dy * halfShort - cy), 0.000002, "$face $quadrant")
                    assertEquals(radius + shortLength / 2, hypot(endX - cx, endY - cy), 0.000002, "$face $quadrant")
                    assertNull(line.one("Transform[@target='endX' or @target='endY']"))
                }
            }
        }
    }

    @Test fun `all interactive handsets have an offset shadow regardless of complication colours`() {
        for (face in listOf("apex", "orbit")) {
            val document = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            val styles =
                document.all(
                    "Scene//Group[(AnalogClock[HourHand and MinuteHand] or $HAND_FILL_CONDITION) and not(@name='native-hand-shadow' or @name='apex-solid-contour' or ancestor-or-self::Group[@name='ambient-native-clock'])]",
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
                assertEquals(primary.attr("x"), shadowClock.attr("x"))
                assertEquals(primary.attr("y"), shadowClock.attr("y"))
                assertEquals(4.0 * 512 / 360, shadow.need("Transform[@target='y']").attr("value").toDouble(), 0.000001)
                val geometry = listOf("x", "y", "width", "height", "pivotX", "pivotY", "angle")
                for ((hand, shadowHand) in primary.children().zip(shadowClock.children())) {
                    for (attribute in geometry) assertEquals(hand.attr(attribute), shadowHand.attr(attribute), "${style.attr("name")} $attribute")
                }
                assertTrue(shadowClock.children().all { it.attr("tintColor") == "#FF000000" })
            }
        }
    }

    @Test fun `original Ultra hour and minute styles share Hand set 1 seconds and use prepared shadows`() {
        for (face in listOf("apex", "orbit")) {
            val res = watchfaces.resolve("$face/src/main/res")
            val root = parseXml(res.resolve("raw/watchface.xml"))
            val apex = face == "apex"
            val config = if (apex) "handStyle" else "apexHands"
            val sharedName = if (apex) "hand-style-0" else "hands-0"
            val shared = root.need("Scene//Group[@name='$sharedName']")
            val compare = shared.parentNode as org.w3c.dom.Element
            val selector = (compare.parentNode as org.w3c.dom.Element).need("Expressions/Expression[@name='${compare.attr("expression")}']")
            val seconds = shared.need("Condition[Expressions/Expression[@name='use_minimal_analog_seconds']]")
            assertEquals(setOf("second_hand", "second_hand_shadow"), seconds.all("Default//SecondHand").map { it.attr("resource") }.toSet())
            assertEquals(setOf("minimal_analog_seconds", "minimal_analog_seconds_shadow"), seconds.all("Compare//SecondHand").map { it.attr("resource") }.toSet())
            for (variant in OriginalUltraHands.entries) {
                assertTrue("[CONFIGURATION.$config] == \"${variant.id}\"" in selector.textContent)
                val option = root.need("UserConfigurations/ListConfiguration[@id='$config']/ListOption[@id='${variant.id}']")
                assertTrue(Files.isRegularFile(res.resolve("drawable-nodpi/${option.attr("icon")}.png")))
                val prefix = if (apex) "hand-style" else "hands"
                val style = shared.need("Group[@name='$prefix-${variant.id}']")
                assertTrue(style.all(".//SecondHand").isEmpty())
                val ambient = root.need("Scene/Group[@name='ambient-native-clock']/Condition/Compare[@expression='ambient_hand_${variant.id}']")
                for ((part, tag) in listOf("hour" to "HourHand", "minute" to "MinuteHand")) {
                    val asset = variant.resource(part)
                    val mainClock = if (variant == OriginalUltraHands.PROGRESS) "Condition/Default/AnalogClock/$tag" else "AnalogClock/$tag"
                    val hand = style.need(mainClock)
                    assertEquals(asset, hand.attr("resource"))
                    val ambientAsset = if (variant == OriginalUltraHands.PROGRESS) "${asset}_metallic" else asset
                    assertEquals(ambientAsset, ambient.need("AnalogClock/$tag").attr("resource"))
                    val shadow = style.need("Group[@name='original-$part-shadow']")
                    assertEquals("0", shadow.need("Variant[@mode='AMBIENT']").attr("value"))
                    assertEquals(4.0 * 512 / 360, shadow.need("Transform[@target='y']").attr("value").toDouble(), 0.000001)
                    val handLayer =
                        if (variant == OriginalUltraHands.PROGRESS) {
                            style.need("Condition[Default/AnalogClock/$tag]")
                        } else {
                            hand.parentNode as org.w3c.dom.Element
                        }
                    assertEquals(style.children().indexOf(shadow) + 1, style.children().indexOf(handLayer))
                    val shadowHand = shadow.need("AnalogClock/$tag")
                    assertEquals("${asset}_shadow", shadowHand.attr("resource"))
                    for (attribute in listOf("x", "y", "width", "height", "pivotX", "pivotY")) {
                        assertEquals(hand.attr(attribute), shadowHand.attr(attribute))
                    }
                    val drawing = ImageIO.read(res.resolve("drawable-nodpi/$asset.png").toFile())
                    val shadowArt = ImageIO.read(res.resolve("drawable-nodpi/${asset}_shadow.png").toFile())
                    assertEquals(480, drawing.width)
                    assertEquals(drawing.width, shadowArt.width)
                    assertEquals(drawing.height, shadowArt.height)
                }
            }
        }
    }

    @Test fun `seconds shadows follow the same enabled style and movement`() {
        for ((face, count) in mapOf("apex" to 24, "orbit" to 31)) {
            val root = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            val styles = root.all("Scene//Group[AnalogClock[SecondHand] and not(@name='native-second-hand-shadow')]")
            assertEquals(count, styles.size, face)
            for (style in styles) {
                val clock = style.need("AnalogClock[SecondHand]")
                if (style.attr("name").startsWith("balance-seconds")) {
                    val hands = clock.all("SecondHand")
                    assertEquals(listOf("base_hands_sec_shadow", "base_hands_sec"), hands.map { it.attr("resource") })
                    assertEquals("0", hands.first().need("Variant[@mode='AMBIENT']").attr("value"))
                    assertTrue(hands.first().need("Sweep | Tick").isEqualNode(hands.last().need("Sweep | Tick")))
                    continue
                }
                val shadow = style.need("Group[@name='native-second-hand-shadow']")
                assertEquals(style.children().indexOf(clock) - 1, style.children().indexOf(shadow))
                assertEquals("0", shadow.need("Variant[@mode='AMBIENT']").attr("value"))
                val shadowClock = shadow.need("AnalogClock")
                assertEquals(clock.attr("x"), shadowClock.attr("x"))
                assertEquals(clock.attr("y"), shadowClock.attr("y"))
                assertEquals(4.0 * 512 / 360, shadow.need("Transform[@target='y']").attr("value").toDouble(), 0.000001)
                val hand = clock.need("SecondHand")
                val shadowHand = shadowClock.need("SecondHand")
                assertEquals(hand.attr("resource") + "_shadow", shadowHand.attr("resource"))
                assertEquals(hand.children().map { it.tagName }, shadowHand.children().map { it.tagName })
                assertEquals(clock.children().map { it.tagName }, shadowClock.children().map { it.tagName })
            }
        }
    }

    @Test fun `handsets share their top dots and use the same hub in AOD and with seconds off`() {
        for (face in listOf("apex", "orbit")) {
            val root = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            val apex = face == "apex"
            val style = if (apex) "hand-style" else "hands"
            val expression = style.replace('-', '_')
            val ambient = root.need("Scene/Group[@name='ambient-native-clock']/Condition")
            val standardCenter = ambient.need("Compare[@expression='${expression}_0']")
            val standard = standardCenter.all("PartDraw | PartImage")
            val originalCustom = ambient.need("Compare[@expression='${expression}_3']/PartImage[Image[@resource='orbit_custom_hub_4']]")
            for (id in listOf("ultra_progress", "ultra_analog")) {
                val original = ambient.need("Compare[@expression='ambient_hand_$id']/PartImage")
                assertTrue(originalCustom.isEqualNode(original), face)
            }
            assertSameArtwork(standard, ambient.need("Compare[@expression='${expression}_1']").all("PartDraw | PartImage"))
            val fourthCenter = ambient.need("Compare[@expression='${expression}_2']/PartDraw[@name='hand-set-four-hub']")
            assertEquals(listOf("24", "14"), fourthCenter.all("Ellipse").map { it.attr("width") }, face)
            assertEquals(listOf("#FFB3B3B3", "#FF000000"), fourthCenter.all("Ellipse/Fill").map { it.attr("color") }, face)
            val standardCircles = if (apex) standardCenter.all("PartDraw/Ellipse") else standard
            val bounds = listOf("x", "y", "width", "height")
            assertEquals(fourthCenter.all("Ellipse").map { dot -> bounds.map(dot::attr) }, standardCircles.map { dot -> bounds.map(dot::attr) }, face)

            val secondsSetting = if (apex) "secondStyle" else "secondSweep"
            val off = if (apex) "2" else "3"
            val shared = root.need("Scene//Group[@name='$style-0']")
            val transparent = root.need("Scene//Group[@name='$style-1']")
            val dark = root.need("Scene//Group[@name='$style-2']")
            val cap = "PartDraw[@name='transparent-second-hand-black-dot']"
            for (variant in listOf(shared, transparent, dark)) {
                val hub = variant.need("Group[@name='hand-hub-without-seconds']")
                assertSameArtwork(if (variant == dark) listOf(fourthCenter) else standard, hub.all("PartDraw | PartImage"))
                assertContains(hub.need("Transform[@target='alpha']").attr("value"), "[CONFIGURATION.$secondsSetting] == \"$off\"")
                val secondsGroup = variant.children().last { it.all(".//SecondHand").isNotEmpty() }
                assertTrue(variant.children().indexOf(secondsGroup) < variant.children().indexOf(hub))
            }
            assertTrue(shared.need("$cap/Ellipse").isEqualNode(transparent.need("$cap/Ellipse")), face)
            assertEquals("10", shared.need("$cap/Ellipse").attr("width"))
            assertTrue(transparent.need(cap) == transparent.children().last(), face)
            assertNull(dark.one(cap), face)
            val ultraHub = shared.need("Group[@name='ultra-styles-hand-hub']")
            val sharedSeconds = shared.need("*[.//SecondHand]")
            assertTrue(shared.children().indexOf(ultraHub) < shared.children().indexOf(sharedSeconds), face)
            assertTrue(shared.children().indexOf(sharedSeconds) < shared.children().indexOf(shared.need(cap)), face)
            assertEquals("[CONFIGURATION.$secondsSetting] != \"$off\" ? 255 : 0", shared.need(cap).need("Transform").attr("value"), face)
            assertTrue(originalCustom.isEqualNode(ultraHub.need("PartImage")), face)
            val setting = if (apex) "handStyle" else "apexHands"
            assertEquals(
                "[CONFIGURATION.$setting] == \"ultra_progress\" || [CONFIGURATION.$setting] == \"ultra_analog\" ? 255 : 0",
                ultraHub.need("Transform[@target='alpha']").attr("value"),
            )

            val customStyle = root.need("Scene//Group[@name='$style-3']")
            val customHub = customStyle.need("PartImage[Image/@resource='orbit_custom_hub_4']")
            val customSeconds = customStyle.need("*[.//SecondHand]")
            assertTrue(originalCustom.isEqualNode(customHub), face)
            assertTrue(customStyle.children().indexOf(customHub) < customStyle.children().indexOf(customSeconds), face)
            assertTrue(customStyle.children().indexOf(customSeconds) < customStyle.children().indexOf(customStyle.need(cap)), face)
            assertTrue(shared.need("$cap/Ellipse").isEqualNode(customStyle.need("$cap/Ellipse")), face)
            assertEquals(shared.need(cap).need("Transform").attr("value"), customStyle.need(cap).need("Transform").attr("value"), face)
            assertEquals(sharedSeconds.all("Compare//SecondHand").map { it.attr("resource") }, customSeconds.all(".//SecondHand").map { it.attr("resource") }, face)
        }
    }

    private fun assertSameArtwork(expected: List<Element>, actual: List<Element>) {
        assertEquals(expected.size, actual.size)
        assertTrue(expected.zip(actual).all { (left, right) -> left.isEqualNode(right) })
    }

    @Test fun `hand set four keeps its original seconds ring separate from the static black cap`() {
        for (face in listOf("apex", "orbit")) {
            val root = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            val style = if (face == "apex") "hand-style" else "hands"
            val live = ".//SecondHand[not(ancestor::Group[@name='native-second-hand-shadow'])]"
            val restored = root.need("Scene//Group[@name='$style-1']").all(live)
            val fourth = root.need("Scene//Group[@name='$style-2']")
            val original = fourth.all(live)
            assertEquals(if (face == "apex") 4 else 6, restored.size, face)
            assertEquals(restored.size, original.size, face)
            assertTrue(restored.all { it.attr("resource") == "second_hand_transparent" }, face)
            assertTrue(original.all { it.attr("resource") == HAND_SET_FOUR_SECOND_HAND }, face)
            val liveHub = fourth.need("Group[@name='hand-hub-below-seconds']")
            assertNull(liveHub.one("PartImage[@name='transparent-center-black']"), face)
            assertEquals(listOf("#FFB3B3B3"), liveHub.all("PartDraw/Ellipse/Fill").map { it.attr("color") }, face)
            assertNull(fourth.one("PartDraw[@name='transparent-second-hand-black-dot']"), face)
        }
    }

    @Test fun `ApeX keeps subtle brushing on the custom Sage dial`() {
        val apexResources = watchfaces.resolve("apex/src/main/res")
        val apex = parseXml(apexResources.resolve("raw/watchface.xml"))
        assertNull(apex.one("UserConfigurations/ListConfiguration[@id='originalMetalBackground']"))
        assertNull(apex.one("Scene/Group[@name='original-metal-background']"))
        Files.newDirectoryStream(apexResources.resolve("drawable-nodpi"), "orbit_metal_*").use { assertTrue(it.none()) }
        val layer = apex.need("Scene/Condition/Compare/Group[@name='apex-metallic-background']/PartImage[@name='$BRUSHED_METAL']")
        assertEquals("$APEX_METALLIC_SAGE ? 255 : 0", layer.need("Transform[@target='alpha']").attr("value"))
        assertEquals(BRUSHED_METAL_TILT, layer.need("Gyro").attr("angle"))
        assertEquals(listOf("0.5", "0.5"), listOf(layer.attr("pivotX"), layer.attr("pivotY")))
    }

    @Test fun `ApeX rotates each single color metallic surface beneath its stationary foreground`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val scene = face.need("Scene")
        val background = scene.need("Condition/Compare/Group[@name='apex-metallic-background']")
        val insets = scene.need("Group[@name='inset-erase-baked-circles']/Group[@name='apex-reference-circle-textures']")
        val graphBacking = scene.need("Group[@name='inset-graph-panel-backing']")
        val graph = graphBacking.need("Group[@name='graph-panel-textures']")
        val mask = graph.need("PartImage[@renderMode='MASK']")
        assertNull(mask.one("Gyro"))
        assertEquals("apex_graph_panel", mask.need("Image").attr("resource"))

        val palette = face.all("UserConfigurations/ColorConfiguration[@id='$APEX_METALLIC_ACCENT']/ColorOption")
        assertEquals(16, palette.size)
        for (color in palette) {
            val id = color.attr("id")
            val dial = background.one(".//PartImage[@name='apex_dial_$id']")
            if (id == "apex_salbei") assertNull(dial)
            val plates = insets.all("Condition/Compare[@expression='apex_dial_$id']/PartImage")
            assertEquals(3, plates.size, id)
            val graphTexture = graph.need("Condition/Compare[@expression='graph_metallic_$id']/PartImage")
            for (surface in listOfNotNull(dial, graphTexture) + plates) {
                val tilt =
                    when {
                        id == "apex_salbei" -> BRUSHED_METAL_TILT
                        surface == dial -> "[ACCELEROMETER_IS_SUPPORTED] ? -1.33333 * [ACCELEROMETER_ANGLE_XY] : 0"
                        else -> "[ACCELEROMETER_IS_SUPPORTED] ? 2.22222 * [ACCELEROMETER_ANGLE_XY] : 0"
                    }
                assertEquals(tilt, surface.need("Gyro").attr("angle"), id)
                assertEquals(listOf("0.5", "0.5"), listOf(surface.attr("pivotX"), surface.attr("pivotY")))
            }
            val textureSize = graphTexture.attr("width").toInt()
            val maskRadius = hypot(mask.attr("width").toDouble(), mask.attr("height").toDouble()) / 2
            assertEquals(textureSize.toString(), graphTexture.attr("height"))
            assertTrue(textureSize / 2.0 > maskRadius)
        }
        for (group in listOf(background, insets, graph)) {
            assertEquals("0", group.need("Variant[@mode='AMBIENT']").attr("value"))
            assertEquals("0.33 0 0.67 1", group.need("Variant[@mode='AMBIENT']").attr("controls"))
        }
        val light = background.need(".//PartImage[@name='sugarwear_ultra_metallic_light']")
        assertNull(light.one("Variant[@target='angle']"))
        val progress = scene.need("PartDraw[@name='apexAmbientProgress']")
        assertEquals("0", progress.attr("alpha"))
        assertEquals("255", progress.need("Variant[@target='alpha']").attr("value"))
        assertContains(scene.need("PartDraw[@name='apexOuterTrackInk']/Transform").attr("value"), "colorArgb(")
        assertTrue(scene.children().indexOf(graphBacking) < scene.children().indexOf(scene.need("ComplicationSlot[@slotId='7']")))
    }

    @Test fun `ApeX Sage has three gentle reflections with fine radial grooves`() {
        val image = ImageIO.read(watchfaces.resolve("apex/src/main/res/drawable-nodpi/$BRUSHED_METAL.png").toFile())
        val center = image.width / 2.0

        fun ray(degrees: Double): List<Int> {
            val angle = Math.toRadians(degrees)
            return (147..231).map { radius ->
                val x = (center + radius * cos(angle)).toInt()
                val y = (center + radius * sin(angle)).toInt()
                val pixel = image.getRGB(x, y)
                val alpha = pixel ushr 24
                if (pixel and 0xFFFFFF == 0) -alpha else alpha
            }
        }

        for (highlight in listOf(30.0, 150.0, 270.0)) {
            val glints = ray(highlight)
            val shadows = ray(highlight + 60)
            assertTrue(glints.average() in 13.0..18.0)
            assertTrue(glints.max() - glints.min() in 5..12)
            assertTrue(shadows.average() in -14.0..-10.0)
        }

        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        assertTrue(pixels.all { it ushr 24 <= 22 })
    }

    @Test fun `ApeX keeps an opaque backing below its inner complications`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val scene = face.need("Scene")
        val backing = scene.need("Group[@name='inset-erase-baked-circles']")
        val plates = backing.need("Condition/Default/PartDraw[@name='erase-baked-circles']")
        assertNull(plates.one("Transform[@target='alpha']"))
        assertNull(plates.one("Variant[@mode='AMBIENT']"))
        assertEquals("0", backing.need("Condition/Compare/PartDraw/Variant").attr("value"))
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
        assertEquals("#FFFFFFFF", face.need("Scene/PartDraw[@name='apexAmbientDial']/Variant[@mode='AMBIENT']").attr("value"))
        assertNull(face.one("UserConfigurations/ListConfiguration[@id='outerIndexBrightness']"))
        val alpha = indices.need("Transform[@target='alpha']").attr("value")
        assertTrue(alpha.endsWith("[CONFIGURATION.outerIndexRing] == \"colored\" ? 255 : 0"))
        for (resource in listOf("original_outer_hour_markers", "original_outer_indices")) {
            val choice = indices.need("Condition[Compare/PartImage/Image/@resource='$resource']")
            val expression = choice.need("Expressions/Expression")
            assertEquals("[CONFIGURATION.complicationColorStyle] == \"metallic\"", expression.textContent)
            val metallic = choice.need("Compare[@expression='${expression.attr("name")}']/PartImage")
            val standard = choice.need("Default/PartImage")
            for (image in listOf(metallic, standard)) {
                assertEquals(resource, image.need("Image").attr("resource"))
                assertEquals("512", image.attr("width"))
                assertEquals("255", image.need("Transform[@target='alpha']").attr("value"))
                if (resource == "original_outer_hour_markers") assertEquals("outer-hour-markers", image.attr("name"))
            }
            assertEquals("#FFFFFFFF", metallic.need("Variant[@mode='AMBIENT' and @target='tintColor']").attr("value"))
            assertNull(standard.one("Variant[@target='tintColor']"))
        }
    }

    @Test fun `ApeX hour lines have four minute dots between every pair of hours`() {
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
        assertEquals(additional.need("Transform[@target='alpha']").attr("value"), shared.need("Transform[@target='alpha']").attr("value"))
        assertEquals("ultra_analog_index_num_dot", dots.need("PartImage[@name='inner-minute-markers']/Image").attr("resource"))
        for (dot in dots.all("PartDraw/Ellipse")) {
            val diameter = dot.attr("width").toDouble()
            assertEquals(diameter, dot.attr("height").toDouble())
            val x = dot.attr("x").toDouble() + diameter / 2 - 256
            val y = dot.attr("y").toDouble() + diameter / 2 - 256
            assertEquals(214.8, hypot(x, y), .001)
        }
        assertEquals("[CONFIGURATION.indexStyle] == \"lines_colored\" ? 255 : 0", additional.need("Transform[@target='alpha']").attr("value"))
    }

    @Test fun `ApeX hour and outer index styles independently select the active mode ink`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val settings = face.need("UserConfigurations")
        assertEquals(listOf("numbers_colored", "lines_colored"), settings.all("ListConfiguration[@id='indexStyle']/ListOption").map { it.attr("id") })
        assertEquals(listOf("off", "colored"), settings.all("ListConfiguration[@id='outerIndexRing']/ListOption").map { it.attr("id") })
        val scene = face.need("Scene")
        scene.restoreApexAmbientPaint()
        assertNull(scene.one("Group[@name='compass-indices']"))
        val numberInk = scene.need(".//PartImage[@name='numeric-dial']/Transform[@target='tintColor']").attr("value")
        val lineInk = scene.need(".//Group[@name='hour-lines']/Transform[@target='tintColor']").attr("value")
        assertEquals(numberInk, lineInk)
        assertContains(numberInk, "[REFERENCE.apexEvenHour]")
        assertContains(scene.need(".//PartImage[@name='numeric-dial-odd']/Transform[@target='tintColor']").attr("value"), "[REFERENCE.apexOddHour]")
        val outer = scene.need("Group[@name='fixed-outer-indices']")
        assertContains(outer.need("PartImage[@name='outer-hour-markers']/Transform[@target='tintColor']").attr("value"), "[REFERENCE.apexOuterHour]")
        assertContains(outer.need("PartImage[Image/@resource='original_outer_indices']/Transform[@target='tintColor']").attr("value"), "[REFERENCE.apexOuterMinor]")
        val dots = scene.need(".//Group[@name='minute-dots']")
        assertContains(dots.need("Transform[@target='tintColor']").attr("value"), "[REFERENCE.apexMinuteDot]")
        assertTrue(dots.all("PartDraw/Ellipse/Fill").all { it.attr("color") == "#FFFFFFFF" })
    }
}
