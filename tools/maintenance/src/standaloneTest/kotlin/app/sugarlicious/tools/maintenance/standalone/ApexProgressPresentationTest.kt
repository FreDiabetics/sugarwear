package app.sugarlicious.tools.maintenance.standalone
import app.sugarlicious.tools.maintenance.watchface.ACCENT_ENABLED
import app.sugarlicious.tools.maintenance.watchface.APEX_AMOLED_STYLE
import app.sugarlicious.tools.maintenance.watchface.APEX_BUILT_IN_PALETTE
import app.sugarlicious.tools.maintenance.watchface.APEX_COLORED_RING
import app.sugarlicious.tools.maintenance.watchface.APEX_INSET_SCALE
import app.sugarlicious.tools.maintenance.watchface.APEX_IOB_SOURCE
import app.sugarlicious.tools.maintenance.watchface.APEX_METALLIC_LIGHT_SURFACE
import app.sugarlicious.tools.maintenance.watchface.APEX_METALLIC_SAGE
import app.sugarlicious.tools.maintenance.watchface.APEX_NATIVE_PALETTE
import app.sugarlicious.tools.maintenance.watchface.APEX_NORMAL_STYLE
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTER_REFERENCE_INK
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTER_TRACK_ALPHA
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTLINE_ALPHA
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTLINE_THICKNESS
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTLINE_TINT
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTLINE_VISIBILITY
import app.sugarlicious.tools.maintenance.watchface.APEX_REFERENCE_DIAL
import app.sugarlicious.tools.maintenance.watchface.APEX_SOLID_SAGE
import app.sugarlicious.tools.maintenance.watchface.APEX_SOLID_WHITE
import app.sugarlicious.tools.maintenance.watchface.EDITOR_ACCENT
import app.sugarlicious.tools.maintenance.watchface.GRAPH_ARC_RADIUS
import app.sugarlicious.tools.maintenance.watchface.WEAR_ROUNDED_DELTA
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.attrs
import app.sugarlicious.tools.maintenance.watchface.children
import app.sugarlicious.tools.maintenance.watchface.complicationArtwork
import app.sugarlicious.tools.maintenance.watchface.deltaTickRange
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.one
import app.sugarlicious.tools.maintenance.watchface.parseXml
import app.sugarlicious.tools.maintenance.watchface.restoreApexAmbientPaint
import app.sugarlicious.tools.maintenance.watchface.restoreApexComplicationPaint
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApexProgressPresentationTest {
    private val resources = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces/apex/src/main/res")
    private val rawFace by lazy { parseXml(resources.resolve("raw/watchface.xml")) }
    private val face by lazy {
        parseXml(resources.resolve("raw/watchface.xml")).also {
            it.need("Scene").restoreApexAmbientPaint()
            restoreApexComplicationPaint(it)
        }
    }

    @Test fun `ambient transition dims the visible layers without a full screen filter`() {
        val scene = rawFace.need("Scene")
        assertNull(scene.one("Group[@name='apex-ambient-filter']"))
        val clock = scene.need("Group[@name='ambient-native-clock']")
        assertEquals(clock, scene.all("*").last())
        val solidFour = clock.need("Condition/Compare[@expression='ambient_solid_hand_set_four']/AnalogClock")
        assertNull(solidFour.one("Variant[@target='alpha']"))
        assertEquals(
            listOf("hour_hand_tblack_solid_aod", "minute_hand_tblack_solid_aod"),
            solidFour.all("HourHand | MinuteHand").map { it.attr("resource") },
        )
        assertTrue(solidFour.all("HourHand | MinuteHand").none { it.hasAttribute("tintColor") })
        val visible =
            scene.all("ComplicationSlot[@slotId='6' or @slotId='7']") +
                clock.all("Condition/Compare[not(@expression='ambient_solid_hand_set_four')]/AnalogClock")
        for (layer in visible) {
            val dim = layer.need("Variant[@mode='AMBIENT' and @target='alpha']")
            assertEquals("204", dim.attr("value"))
            assertEquals("0.5", dim.attr("startOffset"))
            assertEquals("0.5", dim.attr("duration"))
        }
        val progress = scene.need("PartDraw[@name='apexAmbientProgress']/Variant")
        assertEquals("0.5", progress.attr("duration"))
        assertEquals("0", progress.attr("startOffset"))
        val colors = scene.all("ComplicationSlot[@slotId='6' or @slotId='7']//Variant[@target='tintColor']")
        assertTrue(colors.isNotEmpty())
        assertTrue(colors.all { it.attr("value") == "#FFFFFFFF" && it.attr("duration") == "0.5" })
        assertTrue(colors.all { it.one("ancestor::Group[@name='apex-normal-palette']") == null })
        val glucose = scene.need("ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']")
        assertTrue(glucose.all(".//Group[@name='apex-provider-palette' or @name='apex-user-palette']//PartText[@name='ambient-glucose-value']").isNotEmpty())
        assertNull(glucose.one(".//Group[@name='apex-normal-palette']//PartText[@name='ambient-glucose-value']"))
    }

    @Test fun `glucose indicator masks only the ring in every palette`() {
        val slot = face.all("Scene/ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']").single()
        val rings = slot.all(".//Group[@name='glucose-ring']")
        assertEquals(3, rings.size)
        for (ring in rings) {
            assertEquals(1, ring.all("Group[@name='progress-fill-6']").size)
            assertEquals(1, ring.all(".//PartDraw[@renderMode='MASK']").size)
            assertTrue(ring.all(".//PartText | .//PartImage").isEmpty())
        }
    }

    @Test fun `ApeX masks keep empty caps away from the circular dot`() {
        val masks = face.all("Scene//PartDraw[@renderMode='MASK' and Ellipse and Arc]")
        assertEquals(24, masks.size)
        for (mask in masks) {
            val marker = mask.need("Ellipse")
            assertEquals(marker.attr("width"), marker.attr("height"))
            for (arc in mask.all("Arc")) {
                val stroke = arc.need("Stroke")
                assertEquals(marker.attr("width"), stroke.attr("thickness"))
                val visible = stroke.need("Transform[@target='color']").attr("value").substringBefore(" ? #FFFFFFFF")
                val center = arc.need("Transform[@target='centerX']").attr("value")
                assertEquals("$visible ? ${arc.attr("centerX")} : -${arc.attr("width")}", center)
            }
        }
    }

    @Test fun `normal weather icons use the provider pixels in every short text slot`() {
        val face = face
        val palettes = face.all("Scene/ComplicationSlot/Complication[@type='SHORT_TEXT']//Group[@name='apex-normal-palette']")
        assertEquals(7, palettes.size)
        for (palette in palettes) {
            val weather = palette.need(".//Condition[Expressions/Expression[@name='apex_weather_provider_icon']]")
            val gate = weather.need("Expressions/Expression").textContent
            for (label in listOf("Wetter", "Weather", "°", "°C", "°F")) {
                assertContains(gate, "\"$label\"")
            }
            val weatherAccent = weather.need("Compare/Condition")
            val weatherIcon = weatherAccent.need("Default/PartImage")
            val tintedIcon = weatherAccent.need("Compare/PartImage")
            val regularIcon = weather.need("Default/PartImage")
            assertEquals(ACCENT_ENABLED, weatherAccent.need("Expressions/Expression").textContent)
            assertEquals(if (palette.need("ancestor::ComplicationSlot").attr("slotId") in setOf("4", "5", "6")) "[REFERENCE.apexAmoledDetailAccent]" else EDITOR_ACCENT, tintedIcon.attr("tintColor"))
            for (icon in listOf(weatherIcon, tintedIcon, regularIcon)) {
                assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE]", icon.need("Image").attr("resource"))
            }
            assertEquals(
                regularIcon.all("Variant[@mode='AMBIENT']").map { it.attr("value") },
                weatherIcon.all("Variant[@mode='AMBIENT']").map { it.attr("value") },
            )
            assertTrue(weatherIcon.attr("tintColor").isEmpty() || weatherIcon.attr("tintColor") == "[REFERENCE.apexAmoledDetailAccent]")
            val middle = palette.need("ancestor::ComplicationSlot").attr("slotId") in setOf("4", "5", "6")
            val expected = if (middle) "[REFERENCE.apexAmoledDetailAccent]" else "#FFFFFFFF"
            assertContains(weatherIcon.need("Transform[@target='tintColor']").attr("value").outsideReferenceDial(), expected)
            assertTrue("WEATHER.CONDITION" !in regularIcon.need("Transform[@target='tintColor']").attr("value"))
        }
        val custom = face.all("Scene/ComplicationSlot/Complication[@type='SHORT_TEXT']//Group[@name='apex-user-palette']")
        assertEquals(7, custom.size)
        for (palette in custom) {
            assertTrue(palette.all(".//Expression[@name='apex_weather_provider_icon']").isEmpty())
        }
    }

    @Test fun `numeric dial uses native minute marks without the old background template`() {
        val scene = face.need("Scene")
        assertTrue(scene.all(".//Image[@resource='sugarlicious_analog_template']").isEmpty())
        assertTrue(scene.all(".//PartDraw[@name='remove-baked-minute-dots']").isEmpty())
        assertEquals(48, scene.all(".//Group[@name='minute-dots']/PartDraw/Ellipse").size)
        scene.need(".//PartImage[@name='numeric-dial']/Image")
        scene.need(".//Group[@name='hour-lines']")
    }

    @Test fun `the lower trend arrow fits its canvas`() {
        val icons = face.all("Scene/ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']//PartImage")
        assertTrue(icons.isNotEmpty())
        for (icon in icons) {
            fun trend(key: String) =
                icon
                    .need("Transform[@target='$key']")
                    .attr("value")
                    .substringAfterLast(" ? ")
                    .substringBefore(" : ")
                    .toInt()
            val origin = icon.need("ancestor::Group[@name='complication-origin']")
            assertEquals(64, trend("height"))
            assertEquals(50, trend("y") + trend("height") / 2 - origin.attr("width").toInt() / 2)
            assertEquals(trend("height"), trend("width"))
            assertTrue(trend("y") + trend("height") <= origin.attr("height").toInt())
        }
    }

    @Test fun `all middle captions and icons share their backing center including dynamic trend sizes`() {
        val dial = face
        val backings = dial.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
        for ((id, backing) in listOf("4", "5", "6").zip(backings)) {
            val slot = dial.need("Scene/ComplicationSlot[@slotId='$id']")
            val center = backing.attr("x").toDouble() + backing.attr("width").toDouble() / 2
            for (part in slot.all(".//PartText | .//PartImage[not(ancestor::Group[@name='white-weather-mask'])] | .//Group[@name='white-weather-mask']")) {
                val origin = part.one("ancestor::Group[@name='complication-origin']") ?: slot
                val left = origin.attr("x").toDouble()
                assertEquals(center, left + part.attr("x").toDouble() + part.attr("width").toDouble() / 2, .001)
                val x = part.one("Transform[@target='x']") ?: continue
                val width = part.need("Transform[@target='width']")
                val positions = x.attr("value").substringAfterLast(" ? ").split(" : ")
                val widths = width.attr("value").substringAfterLast(" ? ").split(" : ")
                for ((position, size) in positions.zip(widths)) {
                    assertEquals(center, left + position.toDouble() + size.toDouble() / 2, .001)
                }
            }
        }
    }

    @Test fun `both side gauges use the measured arc and centered value and icon positions`() {
        val dial = face
        for (id in listOf("4", "5")) {
            val ranged = dial.need("Scene/ComplicationSlot[@slotId='$id']/Complication[@type='RANGED_VALUE']")
            val tracks = ranged.all(".//Arc[@direction='CLOCKWISE' and @startAngle='222' and @endAngle='498' and not(Transform[@target='endAngle'])]")
            assertEquals(4, tracks.size)
            for (palette in ranged.all(".//Group[Group[@name='progress-gap-$id']]")) {
                val value = palette.need(".//PartText[.//Parameter[@expression='[COMPLICATION.TEXT]']]")
                assertEquals("34", value.need("Text/Font").attr("size"))
                assertEquals("39", value.attr("y"))
                val icon = palette.need("PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
                assertEquals("30", icon.attr("height"))
                assertEquals("84", icon.attr("y"))
                val remaining = palette.need("Group[@name='progress-gap-$id']//Arc")
                assertEquals("498", remaining.attr("startAngle"))
                assertEquals("222", remaining.attr("endAngle"))
                assertContains(remaining.need("Transform[@target='endAngle']").attr("value"), "276 *")
            }
        }
    }

    @Test fun `inner tracks and indicator match the measured Samsung battery rings`() {
        val dial = face
        val scale = 480.0 / dial.attr("width").toDouble()
        val backings = dial.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
        for ((index, id) in listOf("4", "5", "6").withIndex()) {
            val bottom = id == "6"
            val backing = backings[index]
            assertEquals(if (bottom) 132.0 else 103.0, backing.attr("width").toDouble() * scale, .001)
            val slot = dial.need("Scene/ComplicationSlot[@slotId='$id']")
            val tracks = slot.all("Complication[@type='RANGED_VALUE']//Arc[@startAngle!='0' and (Stroke or WeightedStroke)]")
            assertTrue(tracks.isNotEmpty())
            for (arc in tracks) {
                assertTrue(arc.attr("startAngle") != arc.attr("endAngle"))
                val diameter = arc.attr("width").toDouble() * scale
                val paint = arc.need("Stroke | WeightedStroke")
                val thickness = paint.attr("thickness").toDouble() * scale
                assertEquals(if (bottom) 124.4 else 97.7, diameter + thickness, .001)
                assertEquals(if (bottom) 100.9 else 78.9, diameter - thickness, .001)
                val origin = arc.need("ancestor::Group[@name='complication-origin']")
                val cx = origin.attr("x").toDouble() + arc.attr("centerX").toDouble()
                val cy = origin.attr("y").toDouble() + arc.attr("centerY").toDouble()
                assertEquals(listOf(140.0, 340.0, 240.0)[index], cx * scale, .5)
                assertEquals(if (bottom) 324.0 else 240.0, cy * scale, .5)
            }
            if (bottom) {
                val dot = slot.need(".//PartDraw[@name='glucose-indicator']/Ellipse")
                assertEquals(11.75, dot.attr("width").toDouble() * scale, .001)
            }
        }
    }

    @Test fun `middle outlines retain their original sizes and fit their clipping ovals`() {
        val face = face
        assertTrue(face.all("Scene/Group[@name='inset-erase-baked-circles']/Transform[@target='scaleX' or @target='scaleY']").isEmpty())
        val slots = face.all("Scene/ComplicationSlot[@slotId='4' or @slotId='5' or @slotId='6']")
        assertEquals(3, slots.size)
        for (slot in slots) {
            val oval = slot.need("BoundingOval")
            val clipRadius = oval.attr("width").toDouble() / 2
            assertEquals(oval.attr("width"), oval.attr("height"))
            val clipX = slot.attr("x").toDouble() + oval.attr("x").toDouble() + clipRadius
            val clipY = slot.attr("y").toDouble() + oval.attr("y").toDouble() + clipRadius
            val outlines = slot.all(".//PartDraw[@name='apex-inner-outline']/Arc")
            assertEquals(6, outlines.size)
            for (outline in outlines) {
                val origin = outline.need("ancestor::Group[@name='complication-origin']")
                val inset = outline.need("ancestor::Group[@name='inset-complication']")
                assertTrue(inset.all("Transform[@target='scaleX' or @target='scaleY']").isEmpty())
                val x = origin.attr("x").toDouble() + outline.attr("centerX").toDouble()
                val y = origin.attr("y").toDouble() + outline.attr("centerY").toDouble()
                val outlineRadius = (outline.attr("width").toDouble() + outline.need("Stroke").attr("thickness").toDouble()) / 2
                assertTrue(hypot(x - clipX, y - clipY) + outlineRadius < clipRadius, "slot ${slot.attr("slotId")}")
            }
        }
    }

    @Test fun `the graph mask rounds both lower corners inside the circular cap`() {
        val mask = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']/PartImage[@renderMode='MASK']")
        val asset = mask.need("Image").attr("resource")
        val image = ImageIO.read(resources.resolve("drawable-nodpi/$asset.png").toFile())
        assertEquals(2 * mask.attr("width").toInt(), image.width)
        assertEquals(2 * mask.attr("height").toInt(), image.height)
        for (x in listOf(2, image.width - 3)) {
            assertEquals(255, image.getRGB(if (x == 2) 84 else image.width - 85, image.height - 20) ushr 24)
            assertEquals(0, image.getRGB(x, image.height - 1) ushr 24)
        }
        val center = face.attr("width").toDouble() / 2
        val firstCenterPixel = (0 until image.height).first { image.getRGB(image.width / 2, it) ushr 24 >= 128 }
        val visibleTop = mask.attr("y").toDouble() + firstCenterPixel / 2.0
        val radius = GRAPH_ARC_RADIUS
        assertEquals(center - radius, visibleTop, .5)
        for (x in listOf(80, 190, image.width / 2, image.width - 191, image.width - 81)) {
            val displayX = mask.attr("x").toDouble() + (x + .5) / 2
            val expectedY = radius - kotlin.math.sqrt(radius * radius - (displayX - center) * (displayX - center))
            val firstPixel = (0 until image.height).first { image.getRGB(x, it) ushr 24 >= 128 }
            assertEquals(expectedY, firstPixel / 2.0 - firstCenterPixel / 2.0, .6)
        }
    }

    @Test fun `the three middle contours share color thickness and centering on their backings`() {
        val face = face
        val backings = face.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
        assertEquals(3, backings.size)
        for ((slotId, backing) in listOf("4", "5", "6").zip(backings)) {
            val arcs = face.all("Scene/ComplicationSlot[@slotId='$slotId']//PartDraw[@name='apex-inner-outline']/Arc")
            assertEquals(6, arcs.size)
            for (arc in arcs) {
                val origin = arc.need("ancestor::Group[@name='complication-origin']")
                val diameter = backing.attr("width").toDouble()
                assertEquals(backing.attr("x").toDouble() + diameter / 2, origin.attr("x").toDouble() + arc.attr("centerX").toDouble(), .001)
                assertEquals(backing.attr("y").toDouble() + diameter / 2, origin.attr("y").toDouble() + arc.attr("centerY").toDouble(), .001)
                val stroke = arc.need("Stroke")
                val thickness = stroke.attr("thickness").toDouble()
                assertEquals(diameter, arc.attr("width").toDouble() + thickness, .001)
                assertEquals(diameter, arc.attr("height").toDouble() + thickness, .001)
                assertEquals(APEX_OUTLINE_THICKNESS, thickness)
                if (arc.one("ancestor::Group[@name='apex-provider-palette']") != null) {
                    assertEquals("#FFFFFFFF", stroke.attr("color"))
                } else {
                    assertContains(stroke.need("Transform").attr("value"), APEX_OUTLINE_TINT)
                }
            }
        }
    }

    @Test fun `the graph contour sits behind the plot and follows the backing and mask`() {
        val face = face
        val origin = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']/..")
        val backingGroup = face.need("Scene/Group[@name='inset-graph-panel-backing']")
        val outlineGroup = face.need("Scene/Group[@name='inset-graph-panel-outline']")
        val backing = backingGroup.need("PartImage[@name='graph-panel-backing']")
        val outline = outlineGroup.need("PartImage[@name='graph-panel-outline']")
        assertEquals(256.0, outline.attr("x").toDouble() + outline.attr("width").toDouble() / 2, .001)
        assertEquals("77", outline.attr("y"))
        val scene = face.need("Scene").all("*")
        val graphSlot = origin.need("ancestor::ComplicationSlot")
        assertTrue(scene.indexOf(face.need("Scene/Group[@name='inset-dial-background']")) < scene.indexOf(backingGroup))
        assertTrue(scene.indexOf(backingGroup) < scene.indexOf(outlineGroup))
        assertTrue(scene.indexOf(outlineGroup) < scene.indexOf(graphSlot))
        assertTrue(scene.indexOf(graphSlot) < scene.indexOf(face.need("Scene/Group[@name='inset-dial-decoration']")))
        val clippingImage = origin.need(".//PartImage[@name='graph-panel-mask']")
        for (attribute in listOf("x", "y", "width", "height")) assertEquals(backing.attr(attribute), clippingImage.attr(attribute))
        assertEquals(backing.need("Image").attr("resource"), clippingImage.need("Image").attr("resource"))
        assertEquals("#FF000000", backing.attr("tintColor"))
        assertEquals(APEX_OUTLINE_ALPHA, outline.attr("alpha").toInt())
        assertEquals("$APEX_AMOLED_STYLE ? 55 : 0", APEX_OUTLINE_VISIBILITY)
        assertEquals(APEX_OUTLINE_VISIBILITY, outline.need("Transform[@target='alpha']").attr("value"))
        for (frame in face.all("Scene//PartDraw[@name='apex-inner-outline']")) {
            assertEquals(APEX_OUTLINE_VISIBILITY, frame.need("Transform[@target='alpha']").attr("value"))
        }
        val image = ImageIO.read(resources.resolve("drawable-nodpi/apex_graph_panel_outline.png").toFile())
        val mask = ImageIO.read(resources.resolve("drawable-nodpi/apex_graph_panel.png").toFile())
        val x = image.width / 2
        val firstMask = (0..15).first { mask.getRGB(x, it) ushr 24 >= 128 }
        val firstStroke = (0..15).first { image.getRGB(x, it) ushr 24 >= 128 }
        assertEquals(firstMask, firstStroke)
        val upperStroke = (0..15).sumOf { image.getRGB(x, it) ushr 24 } / 255.0
        assertEquals(APEX_OUTLINE_THICKNESS * 2, upperStroke, 0.02)
        val lowerStroke = (image.height - 16 until image.height).sumOf { image.getRGB(x, it) ushr 24 } / 255.0
        assertEquals(APEX_OUTLINE_THICKNESS * 2, lowerStroke, 0.02)
    }

    @Test fun `the graph tints both out-of-range bands and keeps in-range dots white`() {
        val graph = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']")
        val colors = face.need("Scene/PartDraw[@name='apexGraphRangeInk']/Transform[@target='tintColor']").attr("value")
        assertTrue("complicationColorStyle" in colors)
        assertTrue(
            Regex("#FF[0-9A-F]{6}")
                .findAll(colors)
                .map { it.value }
                .toSet()
                .size > 15,
        )
        for ((band, fallback) in listOf(0 to "#FFFF4137", 2 to "#FFFEBA18")) {
            val image = graph.need(".//Group[@name='graph-band-$band']/PartImage")
            assertEquals(fallback, image.attr("tintColor"))
            assertEquals(
                "[REFERENCE.apexGraphRangeInk] == #00000000 ? $fallback : [REFERENCE.apexGraphRangeInk]",
                image.need("Transform[@target='tintColor']").attr("value"),
            )
        }
        val inRange = graph.need(".//Group[@name='graph-band-1']/PartImage")
        assertEquals("#FFFFFFFF", inRange.attr("tintColor"))
        assertTrue(inRange.all("Transform").isEmpty())
    }

    @Test fun `the original circle positions leave room for the graph and the lower progress ring`() {
        val face = face
        val backings = face.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
        val lower = backings.last()
        val lowerRadius = lower.attr("width").toDouble() / 2
        val lowerX = lower.attr("x").toDouble() + lowerRadius
        val lowerY = lower.attr("y").toDouble() + lowerRadius
        val graph = face.need("Scene/Group[@name='inset-graph-panel-backing']/PartImage")
        val graphBottom = graph.attr("y").toDouble() + graph.attr("height").toDouble() - 2
        for (side in backings.dropLast(1)) {
            val radius = side.attr("width").toDouble() / 2
            val centerX = side.attr("x").toDouble() + radius
            val top = side.attr("y").toDouble()
            val toLower = hypot(lowerX - centerX, lowerY - (top + radius)) - lowerRadius - radius
            assertEquals(14.5, toLower, .5)
            assertEquals(18.0, top - graphBottom, .5)
            assertTrue(toLower > 0 && top > graphBottom)
        }
    }

    @Test fun `the long delta tick follows the last illuminated threshold in both directions`() {
        val expected = listOf(-10..-10, -9..-9, -8..-7, -6..-5, -4..-4, -3..-1, 0..0, 1..3, 4..4, 5..6, 7..8, 9..9, 10..10)
        assertEquals(expected, (0..12).map(::deltaTickRange))
    }

    @Test fun `tick modes never draw a continuous fallback track`() {
        val scene = face.need("Scene")
        val ticks = scene.all(".//Group[contains(@name,'-ticks')]")
        assertTrue(ticks.isNotEmpty())
        assertTrue(ticks.all { it.all(".//PartDraw[@name='progress-track']").isEmpty() })
        val tracks = scene.all(".//Group[contains(@name,'-available-track') and not(starts-with(@name,'inset-'))]")
        assertTrue(tracks.isNotEmpty())
        for (track in tracks) {
            val name = track.attr("name")
            val alpha = track.need("Transform[@target='alpha']").attr("value")
            if (name.endsWith("-available-track-art")) {
                assertContains(alpha, "indicator")
                assertTrue("ticks" !in alpha)
            } else if (!name.contains("-empty-track-")) {
                assertEquals("0", alpha)
            }
        }
    }

    @Test fun `missing values keep the age and delta underlays short`() {
        for (name in listOf("outer-upper_left-delta-scale", "outer-lower_right-age-scale")) {
            val scale = face.need("Scene/ComplicationSlot/Complication[@type='RANGED_VALUE']//Group[@name='apex-bunt-underlay-$name']")
            for (line in scale.all(".//Line")) {
                for (axis in listOf("X", "Y")) {
                    val expression = line.need("Transform[@target='start$axis']").attr("value")
                    assertContains(expression, "[COMPLICATION.TEXT] != \"-\"")
                    assertTrue(expression.endsWith(" : " + line.attr("start$axis")))
                }
            }
        }
    }

    @Test fun `delta ticks have short base lengths and a moving highlight including zero`() {
        val inactive = face.need("Scene//Group[@name='outer-upper_left-delta-scale']")
        val inactiveMarkers = inactive.all("PartDraw[Line]")
        assertEquals(13, inactiveMarkers.size)
        inactiveMarkers.forEach { assertEquals(10.24, length(it), 0.001) }
        val groups = face.all("Scene/ComplicationSlot[@slotId='10']//Group[starts-with(@name,'outer-upper_left') and PartDraw/Line]")
        assertEquals(6, groups.size)
        for (group in groups) {
            val markers =
                (0..12).map {
                    val tick = "PartDraw[@name='delta-tick-$it']"
                    group.need("$tick | Condition/Default/$tick")
                }
            val name = "apexTickIndex_10_${group.attr("name").replace('-', '_')}_sage"
            val carrier = group.need("ancestor::Complication/PartDraw[@name='$name']")
            val calculation = carrier.need("Transform[@target='alpha']").attr("value")
            if (group.attr("name").endsWith("-cgm-ticks")) {
                assertContains(calculation, "$WEAR_ROUNDED_DELTA < 0 ? 6 -")
                assertContains(calculation, "abs($WEAR_ROUNDED_DELTA) == 10 ? 6")
                assertContains(calculation, "floor((abs($WEAR_ROUNDED_DELTA) + 1) / 2)")
            } else {
                assertContains(calculation, "clamp(floor(12 *")
            }
            val reference = "[REFERENCE.$name]"
            for ((index, marker) in markers.withIndex()) {
                assertMovingTick(marker, "$reference == $index", "abs($reference - $index) == 1")
            }
            val hidden = group.all(".//PartDraw[@name='delta-zero-highlight' or contains(@name,'-local-gradient')]")
            assertTrue(hidden.isNotEmpty())
            for (marker in hidden) {
                assertEquals(10.24, length(marker), 0.001)
                assertEquals("0", marker.need("Transform[@target='alpha']").attr("value"))
            }
        }
    }

    @Test fun `both outer progress bars move the long and adjacent ticks with the value`() {
        for (name in listOf("outer-upper_right-ticks", "outer-lower_left-ticks", "apex-uv-ticks")) {
            val groups = face.all("Scene/ComplicationSlot/Complication//Group[@name='$name']")
            assertTrue(groups.isNotEmpty())
            for (group in groups) {
                val uv = name == "apex-uv-ticks"
                val complication = group.need("ancestor::Complication")
                val kind = if (uv) "uv" else "progress"
                val carrier = complication.need("PartDraw[starts-with(@name,'apexTickIndex_') and contains(@name,'_$kind')]")
                val reference = "[REFERENCE.${carrier.need("Reference").attr("name")}]"
                val calculation = carrier.need("Transform[@target='alpha']").attr("value")
                assertContains(calculation, "clamp(floor(")
                if (uv) assertContains(calculation, "[COMPLICATION.RANGED_VALUE_MAX] > 0 ?")
                for (marker in group.all(".//PartDraw[Line]")) {
                    val index =
                        marker
                            .attr("name")
                            .removeSuffix("-local-gradient")
                            .substringAfterLast('-')
                            .toInt()
                    val position = if (uv) 9 - index else index + 1
                    if (marker.attr("name").endsWith("-local-gradient")) {
                        assertEquals("0", marker.need("Transform[@target='alpha']").attr("value"))
                    } else {
                        val minimum = if (uv) 2 else 3
                        assertMovingTick(marker, "$reference == $position", "$reference >= $minimum && $reference == ${position + 1}")
                    }
                }
            }
        }
    }

    @Test fun `ApeX settings with list options have individual previews`() {
        for (config in face.all("UserConfigurations/ListConfiguration")) {
            val icons = config.all("ListOption").map { it.attr("icon") }
            assertEquals(icons.size, icons.toSet().size, config.attr("id"))
            for (icon in icons) {
                assertTrue(icon.isNotBlank(), config.attr("id"))
                assertTrue(Files.newDirectoryStream(resources.resolve("drawable-nodpi"), "$icon.*").use { it.any() }, icon)
            }
        }
    }

    @Test fun `ApeX normal style reads glucose state without changing the existing slot`() {
        val face = face
        val style = face.need("UserConfigurations/ListConfiguration[@id='complicationColorStyle']")
        assertEquals("custom", style.attr("defaultValue"))
        assertEquals(listOf("black", "normal", "metallic", "custom"), style.all("ListOption").map { it.attr("id") })
        val slot = face.need("Scene/ComplicationSlot[@slotId='6']")
        assertTrue(slot.need("DefaultProviderPolicy").attr("primaryProvider").endsWith(".ApexGlucoseRangeComplication"))
        val ranged = slot.need("Complication[@type='RANGED_VALUE']")
        val curve = ranged.need(".//Group[@name='apex-provider-palette']//Group[@name='progress-solid-6']//Stroke/Transform[@target='color']").attr("value")
        assertTrue("ApexGlucoseLow\") ? #FFFF3931" in curve)
        assertTrue("ApexGlucoseTarget\") ? #FF26DF66" in curve)
        assertTrue("ApexGlucoseHigh\") ? #FFFFD040" in curve)
        assertTrue("#FF9E9E9E" in curve)
        val normal = ranged.need(".//Compare/Group[@name='apex-normal-palette']")
        val normalOutline = normal.need("PartDraw[@name='apex-inner-outline']/Arc/Stroke/Transform")
        assertContains(normalOutline.attr("value"), "[REFERENCE.apexAmoledDetailInk1]")
        assertContains(normalOutline.attr("value"), APEX_OUTLINE_TINT)
        val customOutline = ranged.need(".//Group[@name='apex-user-palette']/PartDraw[@name='apex-inner-outline']/Arc/Stroke/Transform")
        assertEquals(APEX_OUTLINE_TINT, customOutline.attr("value"))
        val rangeText = ranged.need(".//Group[@name='apex-provider-palette']//PartText//Font/Transform[@target='color']").attr("value")
        assertContains(rangeText, "ApexGlucoseTarget\") ? #FFFFFFFF")
        assertContains(rangeText, "[COMPLICATION.RANGED_VALUE_MAX] < 23))) ? #FFFFFFFF")
        assertContains(rangeText, "ApexGlucoseLow\") ? #FFFF3931")
        assertContains(rangeText, "ApexGlucoseHigh\") ? #FFFFD040")
        val valueFonts = ".//PartText[not(@name='ambient-glucose-value')]//Font[.//Parameter[contains(@expression,'[COMPLICATION.TEXT]')]]"
        val normalValueFonts = ranged.need(".//Group[@name='apex-provider-palette']").all(valueFonts)
        assertTrue(normalValueFonts.isNotEmpty())
        for (font in normalValueFonts) {
            val displayColor = font.need("Transform[@target='color']").attr("value")
            assertContains(displayColor, "ApexGlucose")
            assertTrue("#FFFFFFFF" in displayColor || "[REFERENCE.apexComplicationPaint_6_RANGED_VALUE_" in displayColor)
        }
    }

    @Test fun `middle titles and icons share the detail accent outside Bunt`() {
        val detail = "($APEX_NORMAL_STYLE ? #FFFAFAFA : ($APEX_REFERENCE_DIAL ? [REFERENCE.apexInnerReferenceIcon] : [REFERENCE.apexAmoledDetailAccent]))"
        for (slot in listOf("4", "5", "6")) {
            val short = face.need("Scene/ComplicationSlot[@slotId='$slot']/Complication[@type='SHORT_TEXT']")
            assertEquals(APEX_NATIVE_PALETTE, short.need(".//Expression[@name='apex_provider_palette']").textContent)
            for (palette in listOf("apex-normal-palette", "apex-user-palette", "apex-provider-palette")) {
                val group = short.need(".//Group[@name='$palette']")
                val titles = group.all(".//Font[not(ancestor::PartText[@name='ambient-glucose-value' or @name='ambient-readout']) and .//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]]")
                val icons = group.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]' and not(@renderMode='MASK')]")
                // The bottom slot keeps its icon in AOD, so it has no separate ambient title.
                assertEquals(slot != "6", titles.isNotEmpty())
                assertTrue(icons.isNotEmpty())
                for (element in titles + icons) {
                    val target = if (element.tagName == "Font") "color" else "tintColor"
                    val tint = element.one("Transform[@target='$target']")?.attr("value")
                    assertEquals(palette != "apex-provider-palette", tint == "($APEX_SOLID_WHITE || $APEX_SOLID_SAGE) ? #FFFFFFFF : ($detail)")
                    if (palette != "apex-provider-palette") assertEquals("[REFERENCE.apexAmoledDetailAccent]", element.attr(target))
                }
                if (slot == "4") {
                    assertTrue(titles.all { it.attr("size") == "30" && it.attr("weight") == "BOLD" })
                }
            }
        }
    }

    @Test fun `bottom ranged value shows only its value and trend in both palettes`() {
        val setting = face.need("UserConfigurations/ListConfiguration[@id='progressGradient']")
        assertEquals(listOf("FALSE", "TRUE"), setting.all("ListOption").map { it.attr("id") })
        val shape = face.need("UserConfigurations/ListConfiguration[@id='referenceProgress']")
        assertEquals(listOf("FALSE", "indicator"), shape.all("ListOption").map { it.attr("id") })
        val slot = face.need("Scene/ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']")
        val palettes = slot.all(".//Group[@name='apex-normal-palette' or @name='apex-user-palette']")
        assertEquals(2, palettes.size)
        for (palette in palettes) {
            assertTrue(palette.all(".//PartText//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]").isEmpty())
            val valueParts = palette.all(".//PartText[.//Parameter[contains(@expression,'[COMPLICATION.TEXT]')]]")
            assertTrue(valueParts.isNotEmpty())
            palette.need(".//PartImage[Image[@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']]")
            palette.need(".//Group[@name='progress-solid-6']")
        }
    }

    @Test fun `each Apex complication type chooses a complete palette before reading provider data`() {
        val face = face
        for (content in face.all("Scene/ComplicationSlot[@isCustomizable='TRUE']/Complication[@type='SHORT_TEXT' or @type='RANGED_VALUE' or @type='GOAL_PROGRESS']")) {
            val mode = content.need("Group[@name='inset-complication']/Group[@name='complication-origin']/Condition[Expressions/Expression[@name='apex_normal_palette']]")
            assertEquals(APEX_BUILT_IN_PALETTE, mode.need("Expressions/Expression[@name='apex_normal_palette']").textContent)
            val normal = mode.need("Compare/Group[@name='apex-normal-palette']")
            val custom = mode.need("Default/Group[@name='apex-user-palette']")
            assertTrue(
                normal.all(".//*[@color or @tintColor or @value]").none { node ->
                    listOf("materialAccent", "materialSubTheme", "indexInk").any { id ->
                        listOf("color", "tintColor", "value").any {
                            node
                                .attr(it)
                                .contains("[CONFIGURATION.$id")
                        }
                    }
                },
            )
            for (outline in normal.all(".//PartDraw[@name='apex-inner-outline']//Stroke/Transform[@target='color']")) {
                assertContains(outline.attr("value"), APEX_OUTLINE_TINT)
            }
            if (content.need("ancestor::ComplicationSlot").attr("slotId") != "6") {
                assertTrue(custom.all(".//Transform[contains(@value, 'ApexGlucoseHigh') and @target='color']").isEmpty())
            }
        }
    }

    @Test fun `Bunt uses provider images and range ramps in all Bunt palettes`() {
        val scene = face.need("Scene")
        val ramp = "[COMPLICATION.RANGED_VALUE_COLORS]"
        assertTrue(scene.all(".//Font[contains(@color,'$ramp')]").isEmpty())
        assertTrue(scene.all(".//Transform[(@target='color' or @target='tintColor') and contains(@value,'$ramp')]").isEmpty())
        val settings = face.need("UserConfigurations")
        assertTrue(settings.all("*[@id='individualComplicationColors']").isEmpty())
        val choices = scene.all(".//Compare[@expression='apex_provider_palette']")
        assertEquals(15, choices.size)
        for (choice in choices) {
            assertEquals(APEX_NATIVE_PALETTE, choice.need("../Expressions/Expression[@name='apex_provider_palette']").textContent)
            val icons = choice.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
            assertTrue(icons.all { !it.hasAttribute("tintColor") })
            for (icon in icons.filter { it.one("ancestor::Compare[@expression='apex_weather_provider_icon']") != null }) {
                assertTrue(icon.one("Transform[@target='tintColor']") == null)
            }
            val type = choice.need("ancestor::Complication").attr("type")
            if (type != "SHORT_TEXT") {
                val ramp = if (type == "GOAL_PROGRESS") "GOAL_PROGRESS_COLORS" else "RANGED_VALUE_COLORS"
                val strokes = choice.all(".//WeightedStroke")
                assertTrue(strokes.isNotEmpty())
                assertTrue(strokes.all { it.attr("colors") == "[COMPLICATION.$ramp]" })
            }
        }
        val accent = scene.need("PartDraw[@name='apexEditorAccent']/Transform").attr("value")
        assertTrue(accent.startsWith("$APEX_NATIVE_PALETTE ? #FF000000"))
        assertTrue(accent.endsWith(": [CONFIGURATION.materialAccent.0])))"))
    }

    @Test fun `Metallic Bunt colors muted progress and CGM tick underlays`() {
        val scene = face.need("Scene")
        for ((slot, label, name, ink) in listOf(
            listOf("10", "Delta", "delta", "#FF9E46CD"),
            listOf("11", "Alter", "age", "#FFFF5D99"),
        )) {
            val ranged = scene.need("ComplicationSlot[@slotId='$slot']/Complication[@type='RANGED_VALUE']")
            val provider = ranged.need(".//Group[@name='apex-provider-palette']")
            val index = if (slot == "10") 0 else 1
            val tick = provider.need(".//PartDraw[@name='$name-tick-$index']/Line/Stroke/Transform[@target='color']").attr("value")
            assertContains(tick, APEX_NATIVE_PALETTE)
            assertContains(tick, "\"$label\"")
            assertContains(tick, ink)
            val underlay = provider.need("Group[starts-with(@name,'apex-bunt-underlay-') and contains(@name,'-scale')]")
            assertContains(underlay.need("Transform[@target='alpha']").attr("value"), APEX_NATIVE_PALETTE)
            assertEquals("77", underlay.need(".//PartDraw[Line/Stroke]").attr("alpha"))
            assertTrue(underlay.all(".//Line/WeightedStroke").isNotEmpty())
            if (slot == "10") {
                val text = provider.need(".//Font/Transform[@target='color']").attr("value")
                val icon = provider.need(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']/Transform[@target='tintColor']").attr("value")
                assertContains(text, "\"Δ\") ? #FF9DC600")
                assertContains(icon, "\"Δ\") ? #FF9E46CD")
                val track = provider.need(".//Compare[@expression='apex_delta_track']//PartDraw[Arc/Stroke/SweepGradient]")
                assertEquals("77", track.attr("alpha"))
                val tones = track.need("Arc/Stroke/SweepGradient").attr("colors").split(" ")
                val half = listOf("#FF9E46CD", "#FFE64D40", "#FFE64D40", "#FFFFB901", "#FFFFB901", "#FF9DC600")
                assertEquals(half + "#FF9DC600" + half.reversed(), tones)
                for ((i, tone) in tones.withIndex()) {
                    val stroke = underlay.need(".//PartDraw[@name='delta-tick-$i']/Line/Stroke/Transform[@target='color']")
                    assertContains(stroke.attr("value"), "\"Δ\") ? $tone")
                }
            }
            val base = provider.need(".//PartDraw[@name='remainder-after-progress']/Arc/Stroke/Transform[@target='color']")
            assertContains(base.attr("value"), APEX_NATIVE_PALETTE)
        }
    }

    @Test fun `ApeX bar and complication labels use the measured Ultra Analog layout`() {
        val sections =
            mapOf(
                "10" to listOf("3", "360", "9.5"),
                "1" to listOf("6", "90", "7.5"),
                "11" to listOf("5", "180", "8.5"),
                "3" to listOf("6", "271", "9.5"),
            )
        val scene = face.need("Scene")
        for ((slot, layout) in sections) {
            val ranged = scene.need("ComplicationSlot[@slotId='$slot']/Complication[@type='RANGED_VALUE']")
            val inset = ranged.need("Group[@name='inset-complication']")
            val correction = if (slot == "10" || slot == "11") 3 else 0
            assertEquals(correction, inset.attr("angle").toInt())
            val artwork = ranged.need(".//Group[@name='apex-user-palette']")
            val bar = artwork.need("Group[starts-with(@name,'outer-') and contains(@name,'-indicator')]")
            assertEquals(layout[0], bar.attr("angle"))
            assertEquals("403.3956", bar.need("PartDraw[@name='full-progress-bar']/Arc").attr("width"))
            val icon = artwork.need(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
            assertEquals(listOf("26", "26"), listOf(icon.attr("width"), icon.attr("height")))
            for (axis in listOf("x", "y")) {
                val position = icon.need("Transform[@target='$axis']").attr("value")
                assertContains(position, "$APEX_IOB_SOURCE ? ")
                if (slot == "10" && axis == "y") {
                    assertContains(position, " ? 210 : 213)")
                } else {
                    assertTrue(position.endsWith(" : ${icon.attr(axis)}"))
                }
                assertTrue("[COMPLICATION.RANGED_VALUE_VALUE]" !in position)
            }
            if (slot == "3" || slot == "10") {
                val opposite = if (slot == "3") "1" else "11"
                val reference = scene.need("ComplicationSlot[@slotId='$opposite']/Complication[@type='RANGED_VALUE']//Group[@name='apex-user-palette']//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
                for (axis in listOf("x", "y")) {
                    val expression = icon.need("Transform[@target='$axis']").attr("value")
                    val coordinate = if (slot == "10" && axis == "x") icon.attr(axis) else expression.substringAfterLast(" ? ").substringBefore(" : ")
                    assertEquals(512 - icon.attr("width").toInt(), coordinate.toInt() + reference.attr(axis).toInt())
                }
            }
            val track = bar.need("PartDraw[@name='full-progress-bar']/Arc")
            val start = track.attr("startAngle").toInt()
            val end = track.attr("endAngle").toInt()
            assertEquals(48, end - start)
            val axis = mapOf("1" to 45, "11" to 135, "3" to 225, "10" to 315).getValue(slot)
            assertEquals(axis, (start + end) / 2 + bar.attr("angle").toInt() + correction)
            val iconAngle = Math.toDegrees(kotlin.math.atan2(icon.attr("x").toDouble() - 243, 243 - icon.attr("y").toDouble()))
            val gap = (start + bar.attr("angle").toInt() - iconAngle + 360) % 360
            assertEquals(layout[2].toDouble(), gap, 0.2, "slot $slot")
            val trackEnd = end + bar.attr("angle").toInt()
            val captions = scene.all("ComplicationSlot[@slotId='$slot']/Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']//TextCircular")
            assertTrue(captions.isNotEmpty())
            for (text in captions) {
                val clockwise = text.attr("direction") == "CLOCKWISE"
                assertEquals(if (clockwise) "START" else "END", text.attr("align"))
                val anchor = text.attr(if (clockwise) "startAngle" else "endAngle").toInt()
                assertEquals(4, anchor - trackEnd, "slot $slot")
                assertEquals(layout[1], text.attr(if (clockwise) "endAngle" else "startAngle"))
                assertTrue(text.all(".//Font").all { it.attr("size") == "22" })
            }
        }
    }

    @Test fun `AMOLED backs each outer scale with exactly one aligned black arc`() {
        val scene = face.need("Scene")
        for (slot in listOf("1", "3", "10", "11")) {
            val palettes = scene.all("ComplicationSlot[@slotId='$slot']/Complication//Group[@name='apex-normal-palette']")
            for (palette in palettes) {
                val groups = palette.all("Group")
                val scales = groups.filter { it.attr("name").endsWith("-indicator") }
                for (indicator in scales) {
                    val prefix = indicator.attr("name").removeSuffix("-indicator")
                    val full = indicator.need(".//PartDraw[@name='full-progress-bar']/Arc")
                    for (suffix in listOf("gap", "indicator", "ticks")) {
                        val scale = palette.need("Group[@name='$prefix-$suffix']")
                        val layer = groups.take(groups.indexOf(scale)).last { it.attr("name") != "apex-outer-underlay" }
                        assertEquals("apex-amoled-underlay", layer.attr("name"))
                        assertEquals(scale.need("Transform[@target='alpha']").attr("value"), layer.need("Transform[@target='alpha']").attr("value"))
                        for (key in listOf("angle", "pivotX", "pivotY", "x", "y", "width", "height")) {
                            assertEquals(scale.attr(key), layer.attr(key), "$slot $suffix $key")
                        }
                        val black = layer.all("PartDraw").single()
                        assertEquals("$APEX_AMOLED_STYLE ? 255 : 0", black.need("Transform[@target='alpha']").attr("value"))
                        assertEquals("#FF000000", black.need("Arc/Stroke").attr("color"))
                        assertEquals("ROUND", black.need("Arc/Stroke").attr("cap"))
                        val arc = black.need("Arc")
                        assertEquals(full.attrs(), arc.attrs())
                        assertTrue(arc.all("Transform").isEmpty())
                        assertEquals(full.need("Stroke | WeightedStroke").attr("thickness"), arc.need("Stroke").attr("thickness"))
                    }
                }
            }
        }
    }

    @Test fun `Sage tick settings cannot hide the unfilled progress segments`() {
        val scene = face.need("Scene")
        val track = scene.need("PartDraw[@name='apexOuterTrackInk']/Transform").attr("value")
        assertContains(track, "[CONFIGURATION.solidAccent.0] == #FFE1ECE9) ? #FFB7CCC5")
        val normal = "ComplicationSlot/Complication//Group[@name='apex-normal-palette']"
        val gaps = scene.all("$normal/Group[starts-with(@name,'outer-') and contains(@name,'-gap')]")
        assertEquals(7, gaps.size)
        for (gap in gaps) {
            val visibility = gap.need("Transform[@target='alpha']").attr("value")
            assertContains(visibility, "== \"gap\" ? 255 : 0")
            val segments = gap.all("PartDraw[starts-with(@name,'remainder-') or starts-with(@name,'remaining-') or @name='zero-track']")
            assertTrue(segments.isNotEmpty(), gap.attr("name"))
            for (segment in segments) {
                val ink = segment.need("Arc/Stroke/Transform[@target='color']").attr("value")
                assertTrue(ink.startsWith("$APEX_REFERENCE_DIAL ? [REFERENCE.apexOuterTrackInk]"), segment.attr("name"))
                assertContains(segment.need("Transform[@target='alpha']").attr("value"), APEX_OUTER_TRACK_ALPHA)
            }
        }
        for (id in listOf("4", "5", "6")) {
            val gap = scene.need("$normal/Group[@name='progress-gap-$id']")
            assertContains(gap.need("Transform[@target='alpha']").attr("value"), "$APEX_AMOLED_STYLE ? 55 : 112")
            assertTrue(!gap.need("PartDraw").hasAttribute("alpha"))
        }
        for (gap in gaps + scene.all("$normal/Group[starts-with(@name,'progress-gap-')]")) {
            for (transform in gap.all(".//Transform")) {
                val value = transform.attr("value")
                assertTrue("apexTickIndex_" !in value && "== \"ticks\"" !in value, gap.attr("name"))
            }
        }
    }

    @Test fun `indicator and tick backgrounds use the current palette without masking the track`() {
        val scene = face.need("Scene")
        val rails = scene.all("Group[starts-with(@name,'apex-tick-rail-')]")
        assertEquals(4, rails.size)
        for (rail in rails) {
            val enabled = rail.need("Transform[@target='alpha']").attr("value")
            val quadrant = rail.attr("name").removePrefix("apex-tick-rail-")
            assertEquals("[CONFIGURATION.outer_progress_$quadrant] == \"ticks\" ? 255 : 0", enabled)
            val backing = rail.need("PartDraw")
            assertEquals("38", backing.attr("alpha"))
            assertEquals("77", backing.need("Transform[@target='alpha']").attr("value"))
            assertEquals(APEX_OUTER_REFERENCE_INK, backing.need("Arc/Stroke").attr("color"))
            assertEquals("ROUND", backing.need("Arc/Stroke").attr("cap"))
        }
        for (slot in listOf("1", "3", "10", "11")) {
            val artwork = scene.need("ComplicationSlot[@slotId='$slot']/Complication[@type='RANGED_VALUE']//Group[@name='apex-normal-palette']")
            val layers = artwork.all("Group[@name='apex-outer-underlay']")
            assertTrue(layers.isNotEmpty())
            for (layer in layers) {
                val stroke = layer.need("PartDraw/Arc/Stroke")
                assertEquals("[REFERENCE.apexOuterTrackInk]", stroke.attr("color"))
                val alpha = layer.need("PartDraw/Transform[@target='alpha']").attr("value")
                val ticks = layer.one("Group[@name='apex-track-marks']")
                if (ticks == null) {
                    assertContains(alpha, "[CONFIGURATION.metallicAccent.0] == #FFB6C620")
                    assertTrue(alpha.endsWith(": 0"))
                    continue
                }
                assertEquals("$APEX_AMOLED_STYLE ? 55 : 0", alpha)
                assertEquals("0", ticks.need("Transform[@target='alpha']").attr("value"))
                val marks = ticks.all("PartDraw[Line]")
                assertTrue(marks.isNotEmpty())
                for (mark in marks) {
                    val tint = mark.need("Line/Stroke/Transform[@target='color']").attr("value")
                    assertEquals("[REFERENCE.apexInactiveTick]", tint)
                }
            }
            val provider = scene.need("ComplicationSlot[@slotId='$slot']/Complication[@type='RANGED_VALUE']//Group[@name='apex-provider-palette']")
            val marks = provider.all("Group[@name='apex-outer-underlay']/Group[@name='apex-track-marks']")
            assertTrue(marks.isNotEmpty())
            for (scale in marks) {
                assertTrue(scale.all("PartDraw/Line/Stroke").isNotEmpty())
            }
        }
    }

    @Test fun `ApeX complication ink only reads the palette of the active mode`() {
        val scene = face.need("Scene")
        val scopes = scene.all("ComplicationSlot[not(@slotId='7')]")
        for (slot in scopes) {
            assertTrue(
                slot.all(".//*[@color or @tintColor or @value]").none { node ->
                    listOf("color", "tintColor", "value").any {
                        "[CONFIGURATION.materialAccent." in node.attr(it)
                    }
                },
            )
        }
        for (role in 0..2) {
            val ink = scene.need("PartDraw[@name='apexComplicationInk$role']/Transform").attr("value")
            assertEquals(
                "$APEX_NATIVE_PALETTE ? #FFFFFFFF : ([CONFIGURATION.complicationColorStyle] == \"custom\" ? [CONFIGURATION.materialAccent.$role] : $EDITOR_ACCENT)",
                ink,
            )
        }
        for (role in 0..2) {
            assertEquals(
                "$APEX_AMOLED_STYLE ? [CONFIGURATION.materialSubTheme.$role] : [REFERENCE.apexComplicationInk$role]",
                scene.need("PartDraw[@name='apexAmoledDetailInk$role']/Transform").attr("value"),
            )
        }
        val detail = scene.need("PartDraw[@name='apexAmoledDetailAccent']/Transform").attr("value")
        assertTrue(detail.startsWith("$APEX_AMOLED_STYLE ? [CONFIGURATION.materialSubTheme.1] : "))
        assertContains(detail, "[CONFIGURATION.blackAccent.0] == #FF779DC1 ? #FFFAFAFA")
        val outerIndices = scene.need("PartDraw[@name='apexOuterMinor']/Transform[@target='tintColor']")
        val hourLines = scene.need("PartDraw[@name='apexEvenHour']/Transform[@target='tintColor']")
        assertContains(outerIndices.attr("value"), "#FF61646A")
        assertContains(hourLines.attr("value"), "[CONFIGURATION.indexInk.0]")
        for (slot in listOf("4", "5")) {
            val middle = scene.need("ComplicationSlot[@slotId='$slot']/Complication[@type='SHORT_TEXT']")
            assertTrue(
                middle.all(".//Group[@name='apex-normal-palette']//Transform").any {
                    "[REFERENCE.apexAmoledDetailAccent]" in it.attr("value")
                },
            )
        }
        val indicators = scopes.flatMap { it.all(".//Group[contains(@name,'-indicator')]") }
        assertTrue(indicators.isNotEmpty())
        for (indicator in indicators) {
            val mask = indicator.need("PartDraw[@renderMode='MASK']")
            assertEquals("#FFFFFFFF", mask.need("Ellipse/Fill").attr("color"))
            assertNull(mask.one("Ellipse/Fill/Transform"))
            assertTrue(indicator.one(".//PartDraw[@name='full-progress-bar']/Arc/Stroke | .//PartDraw[@name='full-progress-bar']/Arc/WeightedStroke") != null)
        }
    }

    @Test fun `Apex patterns are selectable in every mode and use the active ink in both solid modes`() {
        val scene = face.need("Scene")
        val dial = scene.need("Group[@name='inset-dial-background']")
        val layers = scene.all("*")
        assertTrue(layers.indexOf(scene.need("Group[@name='apex-metallic-background']")) < layers.indexOf(dial))
        assertTrue(layers.indexOf(dial) < layers.indexOf(scene.need("Group[@name='inset-graph-panel-backing']")))
        val base = dial.need("Group/Group[@name='background-base']")
        assertTrue(dial.all(".//Transform[@target='scaleX' or @target='scaleY']").isEmpty())
        assertTrue(dial.all("descendant-or-self::*[@scaleX or @scaleY]").isEmpty())
        assertEquals("ultra_analog_index_bg_02", base.need("PartImage/Image").attr("resource"))
        assertEquals("[REFERENCE.apexDialBase]", base.need("Transform[@target='tintColor']").attr("value"))
        assertContains(base.need("Transform[@target='alpha']").attr("value"), "[CONFIGURATION.backgroundPattern] != \"0\"")
        for ((name, option) in listOf("background-web" to "1", "background-target" to "2")) {
            val pattern = dial.need("Group/Group[@name='$name']")
            if (name == "background-web") {
                val image = pattern.need("PartImage")
                val fill = base.need("PartImage")
                for ((key, size) in mapOf("x" to -8, "y" to -8, "width" to 528, "height" to 528)) {
                    assertEquals(size.toString(), image.attr(key))
                    assertEquals(image.attr(key), fill.attr(key))
                    val circleSize = if (key == "x" || key == "y") 0 else 512
                    assertEquals("[CONFIGURATION.backgroundPattern] == \"1\" ? $size : $circleSize", fill.need("Transform[@target='$key']").attr("value"))
                }
                assertEquals("ultra_analog_index_bg_01", image.need("Image").attr("resource"))
                assertTrue(pattern.all("PartDraw").isEmpty())
            } else {
                val circles = pattern.all("PartDraw/Ellipse")
                assertEquals(6, circles.size)
                assertTrue(circles.all { it.need("Stroke").attr("color") == "#FFFFFFFF" })
                val radii = circles.map { it.attr("width").toDouble() * 480 / 1024 }
                for ((index, expected) in listOf(37.4, 65.4, 94.55, 120.0, 150.6, 178.6).withIndex()) {
                    assertEquals(expected, radii[index], .01)
                }
                val outerStroke =
                    circles
                        .last()
                        .need("Stroke")
                        .attr("thickness")
                        .toDouble() * 480 / 512
                assertEquals(179.35, radii.last() + outerStroke / 2, .01)
            }
            val visibility = pattern.need("Transform[@target='alpha']").attr("value")
            assertContains(visibility, "[CONFIGURATION.backgroundPattern] == \"$option\"")
            assertContains(visibility, "? 255 : 0")
            assertEquals("[REFERENCE.apexDialWeb]", pattern.need("Transform[@target='tintColor']").attr("value"))
        }
        for (resource in listOf("ultra_analog_index_bg_01", "ultra_analog_index_bg_02")) {
            val image = ImageIO.read(resources.resolve("drawable-nodpi/$resource.png").toFile())
            assertEquals(480, image.width)
            assertEquals(480, image.height)
            val visible = (0 until image.width).filter { image.getRGB(it, 240) ushr 24 != 0 }
            assertEquals(60, visible.first())
            assertEquals(419, visible.last())
        }
    }

    @Test fun `reference palettes give outer scales and inner readouts distinct inks`() {
        val scene = face.need("Scene")
        val outer = scene.need("ComplicationSlot[@slotId='1']/Complication[@type='RANGED_VALUE']")
        val strokes = outer.all(".//Group[@name='apex-user-palette']//Group[@name='apex-uv-ticks']//Stroke")
        assertTrue(strokes.isNotEmpty())
        assertTrue(strokes.all { it.need("Transform[@target='color']").attr("value").startsWith("$APEX_REFERENCE_DIAL ? $APEX_OUTER_REFERENCE_INK :") })

        val inner = scene.need("ComplicationSlot[@slotId='5']/Complication[@type='SHORT_TEXT']")
        val fonts = inner.all(".//Group[@name='apex-normal-palette']//Font[not(ancestor::PartText[@name='ambient-readout'])]")
        assertTrue(fonts.isNotEmpty())
        val values = fonts.filter { it.one(".//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]") == null }
        assertTrue(values.isNotEmpty())
        assertTrue(values.all { it.need("Transform[@target='color']").attr("value").startsWith("$APEX_REFERENCE_DIAL ? [REFERENCE.apexInnerReferenceValue] :") })
        val icons = inner.all(".//Group[@name='apex-normal-palette']//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]' and not(@renderMode='MASK')]")
        val mask = inner.need(".//Group[@name='white-weather-mask']")
        assertEquals("#FFFFFFFF", mask.need("PartDraw/Rectangle/Fill").attr("color"))
        assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE]", mask.need("PartImage[@renderMode='MASK']/Image").attr("resource"))
        assertTrue(icons.isNotEmpty())
        assertTrue(icons.all { it.need("Transform[@target='tintColor']").attr("value").contains("[REFERENCE.apexInnerReferenceIcon]") })
        val tint = scene.need(".//Group[@name='minute-dots']/Transform[@target='tintColor']").attr("value")
        assertEquals("[REFERENCE.apexMinuteDot]", tint)
    }

    @Test fun `bottom glucose uses the range ink only in Bunt and the selected theme otherwise`() {
        val glucose = face.need("Scene/ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']")
        val icon = "PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']"
        for (role in listOf("apex-normal-palette", "apex-user-palette")) {
            val tint = glucose.need(".//Group[@name='$role']/$icon/Transform[@target='tintColor']").attr("value")
            assertContains(tint, "[REFERENCE.apexAmoledDetailInk1]")
            assertContains(tint, "[REFERENCE.apexInnerReferenceIcon]")
            assertTrue("ApexGlucoseTarget" !in tint, role)
            val paint = glucose.need(".//Group[@name='$role']//Group[@name='progress-solid-6']//Stroke/Transform[@target='color']").attr("value")
            val arc = paint
            assertTrue(arc.startsWith("$APEX_NORMAL_STYLE ? #FFFAFAFA : "), role)
            assertContains(arc, "[REFERENCE.apexInnerReferenceIcon]")
            val gap = glucose.need(".//Group[@name='$role']/Group[@name='progress-gap-6']")
            assertContains(gap.need("Transform[@target='alpha']").attr("value"), "$APEX_AMOLED_STYLE ? 55 : 112")
            assertTrue(gap.all("PartDraw[@alpha]").isEmpty())
            assertContains(arc, if (role == "apex-normal-palette") "[REFERENCE.apexAmoledDetailInk2]" else "[REFERENCE.apexAmoledDetailInk1]")
            assertTrue("ApexGlucoseLow" !in arc && "ApexGlucoseTarget" !in arc && "ApexGlucoseHigh" !in arc, role)
        }
        val native = glucose.need(".//Group[@name='apex-provider-palette']/$icon")
        assertContains(native.need("Transform[@target='tintColor']").attr("value"), "ApexGlucoseTarget")
    }

    @Test fun `Metallic Silver uses a readable complication accent independent of the outer index`() {
        val scene = face.need("Scene")
        val accent = scene.need("PartDraw[@name='apexEditorAccent']/Transform").attr("value")
        assertContains(accent, "$APEX_METALLIC_LIGHT_SURFACE ? #FFFAFAFA")
        val indices = scene.need("PartDraw[@name='apexReferenceIndex']/Transform").attr("value")
        assertContains(indices, "[CONFIGURATION.metallicAccent.0] == #FFE3E3E3) ? #FF3A3A3A")
    }

    @Test fun `Metallic Sage shares readable text with the other metallic colors`() {
        val scene = face.need("Scene")
        val mode = APEX_REFERENCE_DIAL
        assertContains(mode, "[CONFIGURATION.complicationColorStyle] == \"metallic\" && [CONFIGURATION.metallicAccent.0] != #FFB6C620")
        assertTrue(APEX_METALLIC_SAGE !in mode)
        val label = scene.need("ComplicationSlot[@slotId='5']//Group[@name='apex-user-palette']//Font/Transform[@target='color']")
        assertTrue(label.attr("value").startsWith("$APEX_REFERENCE_DIAL ? [REFERENCE.apexInnerReferenceValue]"))
    }

    private fun String.outsideReferenceDial(): String =
        if (startsWith("$APEX_REFERENCE_DIAL ? ")) substringAfter(" : (").dropLast(1) else this

    @Test fun `Metallic Sage still colors its empty tracks`() {
        val scene = face.need("Scene")
        val outer = scene.need("ComplicationSlot[@slotId='10']")
        val track = outer.need(".//Group[@name='apex-user-palette']//PartDraw[@name='remainder-after-progress']/Arc/Stroke/Transform[@target='color']").attr("value")
        assertTrue("#FF729789 ? #FF9FC7B5" in track)
    }

    @Test fun `UV marks use their own scale and leave the battery profile available`() {
        val face = face
        val content = face.need("Scene/ComplicationSlot[@slotId='1']/Complication[@type='RANGED_VALUE']").complicationArtwork()
        val uv = content.need(".//Group[@name='apex-uv-ticks']")
        val markers = uv.all("PartDraw[Line]")
        assertEquals(10, markers.size)
        for (marker in content.all(".//Group[@name='apex-uv-ticks']//PartDraw[Line]")) {
            val alpha = marker.need("Transform[@target='alpha']").attr("value")
            assertEquals("255", alpha)
        }
        markers.forEach { assertEquals(10.24, length(it), 0.001) }
        val uvVisibility = uv.need("Transform[@target='alpha']").attr("value")
        assertTrue("UV-Index" in uvVisibility)
        assertTrue("[COMPLICATION.RANGED_VALUE_MAX] == 10 && [COMPLICATION.TITLE] == \"\"" in uvVisibility)
        assertTrue("!= \"U\"" in uvVisibility)
        assertTrue(uv.all("PartDraw/Arc").isEmpty())
        assertEquals(10, content.all(".//Group[@name='outer-upper_right-ticks']/PartDraw[Line and not(contains(@name,'local-gradient'))]").size)
    }

    @Test fun `graph keeps the three raster slices aligned in every palette`() {
        val graph = face.need("Scene/ComplicationSlot[@slotId='7']//Compare[@expression='apex_graph_bands']")
        val offsets = listOf("0", "-89", "-178")
        for ((band, offset) in offsets.withIndex()) {
            val image = graph.need("Group[@name='graph-band-$band']").all(".//PartImage").single()
            assertEquals(offset, image.attr("y"))
            assertEquals("267", image.attr("height"))
        }
    }

    @Test fun `editor shares repeated therapy validation within each complication`() {
        val complications = face.all("Scene/ComplicationSlot[@slotId!='5']/Complication[.//Expression[@name='therapyValue']]")
        assertTrue(complications.isNotEmpty())
        for (complication in complications) {
            val predicates = complication.all(".//Expression[@name='therapyValue']").map { it.textContent }
            assertTrue(predicates.all { it.startsWith("[REFERENCE.apexTherapy_") })
            for (predicate in predicates.distinct()) {
                val name = predicate.substringAfter("[REFERENCE.").substringBefore(']')
                val carrier = complication.need("PartDraw[Reference/@name='$name']")
                assertEquals("alpha", carrier.need("Reference").attr("source"))
                val validation = carrier.need("Transform[@target='alpha']").attr("value")
                assertTrue("[COMPLICATION." in validation && validation.endsWith("? 255 : 0"))
            }
        }
    }

    @Test fun `right-middle text uses inline provider conditions in both palettes`() {
        val slot = face.need("Scene/ComplicationSlot[@slotId='5']")
        for (type in listOf("SHORT_TEXT", "RANGED_VALUE")) {
            val complication = slot.need("Complication[@type='$type']")
            val predicates = complication.all(".//Expression[@name='therapyValue']")
            assertTrue(predicates.isNotEmpty())
            assertTrue(predicates.all { "[COMPLICATION." in it.textContent && "[REFERENCE." !in it.textContent })
        }
    }

    @Test fun `ApeX popup opens with the same range colors as the small graph`() {
        val face = face
        val tap = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='native-graph-popup-tap']")
        val url = "app://sugarwear.watchface-graph/apex?color=FFFFFFFF"
        val insetScale = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='inset-complication']/Transform[@target='scaleX']").attr("value")
        assertEquals("($insetScale) != 1", tap.need("Condition/Expressions/Expression[@name='apex_graph_popup_inset']").textContent)
        val paths = mapOf("Condition/Default/Condition" to "", "Condition/Compare[@expression='apex_graph_popup_inset']/Condition" to "&inset=1")
        for ((path, suffix) in paths) {
            val palette = tap.need(path)
            assertEquals("$url&low=FFFF4137&high=FFFEBA18&outline=FFFFFFFF&background=FF000000$suffix", palette.need("Default/PartDraw/Launch").attr("target"))
            val targets = palette.all("Compare").associate { it.attr("expression") to it.need("PartDraw/Launch").attr("target") }
            val themed = targets.filterKeys { !it.endsWith("_individual") }
            assertEquals(138, themed.size)
            for ((name, target) in themed) {
                val expression = palette.need("Expressions/Expression[@name='$name']").textContent
                assertTrue("complicationColorStyle" in expression, name)
                val values =
                    java.net
                        .URI(target)
                        .rawQuery
                        .split('&')
                        .associate { it.substringBefore('=') to it.substringAfter('=') }
                assertTrue(listOf("color", "low", "high", "outline", "background").all { values[it]?.matches(Regex("FF[0-9A-F]{6}")) == true }, name)
                assertEquals("FFFFFFFF", values["color"], name)
                if (name == "graph_metallic_ultra_analog_metallic_15") {
                    assertEquals("FFFF4137", values["low"])
                    assertEquals("FFFEBA18", values["high"])
                } else {
                    assertEquals(values["low"], values["high"], name)
                    assertEquals(values["low"], values["outline"], name)
                    if (name == "graph_black_ultra_analog_solid_black_12") assertEquals("FFFFFFFF", values["low"], name)
                    if (name == "graph_normal_ultra_analog_solid_color_12") assertEquals("FFFFFFFF", values["low"], name)
                    if (name in setOf("graph_metallic_ultra_analog_metallic_13", "graph_metallic_ultra_analog_metallic_14")) {
                        assertEquals("FFFF5F0D", values["low"], name)
                    }
                }
                val texture = face.one("Scene//Group[@name='graph-panel-textures']//Compare[@expression='$name']/PartImage/Image")
                val expectedTexture = texture?.attr("resource")?.removeSuffix("_small")?.substringAfterLast('_')
                assertEquals(expectedTexture, values["texture"], name)
                if (name.startsWith("graph_black_") || name.startsWith("graph_amoled_")) {
                    assertEquals("FF000000", values["background"], name)
                }
                if (name == "graph_normal_ultra_analog_solid_color_12") assertEquals("FF3A3A3A", values["background"])
                assertEquals(suffix.isNotEmpty(), "inset" in values, name)
            }
        }
    }

    @Test fun `the graph cannot consume taps on the Delta or age arcs`() {
        val graph = face.need("Scene/ComplicationSlot[@slotId='7']")
        val bounds = listOf("x", "y", "width", "height")
        val touch = graph.need("BoundingBox")
        assertEquals(listOf("85", "77", "342", "108"), bounds.map(touch::attr))
        val targets = graph.all(".//Group[@name='native-graph-popup-tap']//PartDraw[Launch]")
        assertTrue(targets.isNotEmpty())
        for (target in targets) {
            assertEquals(listOf("185", "139", "142", "42"), bounds.map(target::attr))
            val rectangle = target.need("Rectangle")
            assertEquals(listOf("0", "0", "142", "42"), bounds.map(rectangle::attr))
        }
    }

    private fun assertMovingTick(marker: Element, selected: String, adjacent: String) {
        val parts = marker.children()
        val alpha = parts.first { it.tagName == "Transform" && it.attr("target") == "alpha" }
        assertEquals("255", alpha.attr("value"))
        val line = parts.first { it.tagName == "Line" }
        assertEquals(10.24, lineLength(line), 0.001)
        val transforms = line.children().filter { it.tagName == "Transform" }
        val coordinates =
            listOf("X", "Y").map { axis ->
                val expression = transforms.first { it.attr("target") == "start$axis" }.attr("value")
                assertTrue(expression.startsWith("$APEX_COLORED_RING ? "))
                val values = expression.removePrefix("$APEX_COLORED_RING ? ").split(" : (($selected) ? ")
                assertEquals(2, values.size)
                values.map { branch ->
                    assertContains(branch, "($adjacent) ? ")
                    val long = branch.substringAfter("($selected) ? ").substringBefore(" : ").toDouble()
                    val medium = branch.substringAfter("($adjacent) ? ").substringBefore(" : ").toDouble()
                    val end = line.attr("end$axis").toDouble()
                    assertTrue(branch.endsWith(" : ${line.attr("start$axis")}))"))
                    listOf(long - end, medium - end)
                }
            }
        for ((branch, scale) in listOf(APEX_INSET_SCALE, 1.0).withIndex()) {
            for ((tick, pixels) in listOf(20.0, 15.0).withIndex()) {
                val length = hypot(coordinates[0][branch][tick], coordinates[1][branch][tick])
                assertEquals(pixels * 512 / 480, length * scale, 0.001)
            }
        }
    }

    private fun length(tick: Element): Double = lineLength(tick.children().first { it.tagName == "Line" })

    private fun lineLength(line: Element): Double =
        hypot(
            line.attr("endX").toDouble() - line.attr("startX").toDouble(),
            line.attr("endY").toDouble() - line.attr("startY").toDouble(),
        )
}
