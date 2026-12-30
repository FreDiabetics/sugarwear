package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.APEX_REFERENCE_COLORS
import app.sugarlicious.tools.maintenance.watchface.ORBIT_DIAL_LIGHT_ALPHA
import app.sugarlicious.tools.maintenance.watchface.ORBIT_STOCK_GRAY
import app.sugarlicious.tools.maintenance.watchface.ULTRA_METALLIC_LIGHT
import app.sugarlicious.tools.maintenance.watchface.ULTRA_METALLIC_TILT
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.attrs
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.one
import app.sugarlicious.tools.maintenance.watchface.parseXml
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OrbitPresentationTest {
    private val resources = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces/orbit/src/main/res")
    private val face = parseXml(resources.resolve("raw/watchface.xml"))
    private val metallicMode = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
    private val accentColor = "[CONFIGURATION.normalAccent.0]"
    private val amoled = "[CONFIGURATION.orbitDisplayMode] == \"custom\""
    private val outerTrack = "[REFERENCE.orbitRailInk]"
    private val gradientEnabled = "(([CONFIGURATION.progressGradient] == \"TRUE\" || [CONFIGURATION.progressGradient] == \"indicatorGradient\"))"
    private val customGradient = "$gradientEnabled && !($metallicMode)"
    private val metallicGradient = "$gradientEnabled && ($metallicMode)"

    @Test fun ambientShowsWhiteHandsAndGlucoseWithoutAFullScreenFilter() {
        val scene = face.need("Scene")
        assertTrue(scene.all(".//PartDraw[@name='ambient-desaturate' or @name='ambient-dim']").isEmpty())
        val clock = scene.need("Group[@name='ambient-native-clock']")
        assertEquals(clock, scene.all("*").last())
        assertEquals("0", scene.need("Group[@name='hands']/Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
        assertEquals("255", clock.need("Variant[@target='alpha']").attr("value"))
        for (layer in scene.all("ComplicationSlot[@slotId='3' or @slotId='18']") + clock.all("Condition/Compare/AnalogClock")) {
            val dim = layer.need("Variant[@mode='AMBIENT' and @target='alpha']")
            assertEquals("204", dim.attr("value"))
            assertEquals("0.5", dim.attr("startOffset"))
            assertEquals("0.5", dim.attr("duration"))
        }
        for (choice in clock.all("Condition/Compare")) {
            val hands = choice.need("AnalogClock")
            val backing = choice.need("Group[@name='orbit-hand-backing']/AnalogClock")
            assertNull(backing.one("Variant[@target='alpha']"))
            assertEquals(hands.all("HourHand | MinuteHand").map { it.attr("resource") }, backing.all("HourHand | MinuteHand").map { it.attr("resource") })
            assertTrue(backing.all("HourHand | MinuteHand").all { it.attr("tintColor") == "#FF000000" })
            assertEquals("#FFFFFFFF", hands.need("HourHand").attr("tintColor"))
            assertEquals("#FFFFFFFF", hands.need("MinuteHand").attr("tintColor"))
            assertTrue(hands.all("SecondHand").isEmpty())
        }
        for (ink in listOf("orbitMetalInk", "orbitTertiary0")) {
            val variant = scene.need("PartDraw[@name='$ink']/Variant[@mode='AMBIENT' and @target='tintColor']")
            assertEquals("#FFFFFFFF", variant.attr("value"))
        }
        val glucose = scene.need("ComplicationSlot[@slotId='3']")
        val white = glucose.all(".//*[@name='ambient-glucose-ink']")
        assertEquals(8, white.size)
        assertTrue(glucose.all(".//PartText[Variant and .//Parameter[@expression='[COMPLICATION.TITLE]'] and Transform[@target='alpha']]").isEmpty())
        for (layer in white) {
            assertEquals("#FFFFFFFF", layer.attr("tintColor"))
            assertEquals("255", layer.need("Variant[@target='alpha']").attr("value"))
            assertEquals("0", layer.need("preceding-sibling::*[1]/Variant[@target='alpha']").attr("value"))
        }
        val dots = scene.all("ComplicationSlot[@slotId='18']//PartImage[contains(@name,'dots')]")
        assertTrue(dots.isNotEmpty())
        for (part in dots) {
            val tint = part.need("Variant[@mode='AMBIENT' and @target='tintColor']")
            assertEquals("#FFFFFFFF", tint.attr("value"))
            assertEquals("0", tint.attr("startOffset"))
            assertEquals("1", tint.attr("duration"))
        }
        val indices = scene.all("Group[@name='dial']/Group[@name='indices' or @name='minute-markers']")
        assertEquals(2, indices.size)
        assertTrue(indices.all { it.need("Variant[@target='alpha']").attr("value") == "204" })

        val background = scene.need("Group[@name='dial']/Group[@name='upper-graph']")
        assertEquals("0", background.need("Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
        assertEquals(listOf("graph-panel", "graph-grid"), background.all("PartImage").map { it.attr("name") })
        val graph = scene.need("ComplicationSlot[@slotId='18']//Group[@name='graph-mode-only']")
        assertEquals("255", graph.need("Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
        graph.need(".//PartImage[@renderMode='MASK']")
        scene.need("ComplicationSlot[@slotId='3']/Complication[@type='RANGED_VALUE']//PartText[.//Parameter[@expression='[COMPLICATION.TEXT]']]")
    }

    @Test fun graphHasSquareBottomCornersAboveTheLowerArcs() {
        val scene = face.need("Scene")
        val graph = scene.need("ComplicationSlot[Complication/Group[@name='graph-mode-only']]")
        val policy = graph.need("DefaultProviderPolicy")
        assertTrue(policy.attr("primaryProvider").endsWith(".NativeOrbitLayeredGraphComplication"))
        assertTrue(policy.attr("secondaryProvider").endsWith(".NativeOrbitGraphComplication"))
        val panel = scene.need("Group[@name='dial']/Group[@name='upper-graph']/PartImage[@name='graph-panel']")
        val dimensions = listOf("x", "y", "width", "height")
        assertEquals(listOf("95", "93", "322", "161"), dimensions.map(panel::attr))
        val bottom = panel.attr("y").toInt() + panel.attr("height").toInt()
        for (arc in scene.all("ComplicationSlot[@slotId='4' or @slotId='5']/BoundingArc")) {
            assertTrue(arc.attr("centerY").toInt() - bottom >= 2)
        }
        assertEquals("[REFERENCE.orbitInsetSurface]", panel.need("Transform[@target='tintColor']").attr("value"))
        assertEquals(dimensions.map(panel::attr), dimensions.map(graph.need("BoundingBox")::attr))
        val layers = scene.all("*")
        assertTrue(layers.indexOf(graph) < layers.indexOf(scene.need("ComplicationSlot[@slotId='10']")))
        val mask = graph.need(".//PartImage[@renderMode='MASK']")
        val asset = panel.need("Image").attr("resource")
        assertEquals(asset, mask.need("Image").attr("resource"))
        val image = ImageIO.read(resources.resolve("drawable-nodpi/$asset.png").toFile())
        val bottomRow = image.height - 1
        val shoulder = image.width / 40

        fun alpha(x: Int, y: Int) = image.getRGB(x, y) ushr 24

        assertEquals(panel.attr("height").toInt() * 2, image.height)
        assertTrue((0 until image.width).all { x -> alpha(x, bottomRow) == 255 }, "The flat base reaches both square corners")
        assertEquals(0, alpha(0, bottomRow - 30))
        assertEquals(0, alpha(image.width - 1, bottomRow - 30))
        for (x in listOf(shoulder, image.width - 1 - shoulder)) {
            assertEquals(0, alpha(x, 0), "The upper arc still leaves the shoulders transparent")
        }
        // A 660 x 330 source graph puts its highest outer dots at 16% and 84%
        // of the width and 36% of the height. Include the latest dot's outer stroke.
        for (fraction in listOf(.16, .84)) {
            val centerX = fraction * image.width
            val centerY = .36 * image.height
            val radius = 17.0
            for (x in (centerX - radius).toInt()..(centerX + radius).toInt()) {
                for (y in (centerY - radius).toInt()..(centerY + radius).toInt()) {
                    if (hypot(x + .5 - centerX, y + .5 - centerY) <= radius) {
                        assertEquals(255, alpha(x, y), "The panel mask clips an outer graph dot at $x,$y")
                    }
                }
            }
        }
        val chartImages = graph.all(".//PartImage[Image[starts-with(@resource,'[COMPLICATION.')]]")
        val layouts =
            mapOf(
                "normal-graph-image" to (2 to 1),
                "custom-range-image" to (2 to 0),
                "normal-accent-guides" to (3 to 2),
                "normal-accent-dots" to (3 to 1),
                "custom-accent-range-image" to (3 to 0),
                "normal-layered-guides" to (5 to 3),
                "normal-layered-dots" to (5 to 2),
                "custom-layered-base" to (5 to 0),
                "custom-layered-range" to (5 to 1),
                "graph-target-range" to (5 to 4),
            )
        val packedImages = chartImages.filter { it.attr("name") in layouts }
        assertEquals(layouts.keys, packedImages.map { it.attr("name") }.toSet())
        val packedHeight = panel.attr("height").toInt()
        for (image in packedImages) {
            assertEquals(panel.attr("x"), image.attr("x"))
            assertEquals(panel.attr("width"), image.attr("width"))
            val (rows, selectedRow) = layouts.getValue(image.attr("name"))
            assertEquals(packedHeight * rows, image.attr("height").toInt())
            assertEquals(panel.attr("y").toInt() - selectedRow * packedHeight, image.attr("y").toInt())
        }
        val layered = graph.need(".//Compare[@expression='orbit_layered_normal']")
        assertEquals("#FF313131", layered.need("PartImage[@name='graph-target-range']").attr("tintColor"))
        assertEquals("#FF3E3E3E", graph.need(".//Compare[@expression='orbit_layered_custom']/PartImage[@name='graph-target-range']").attr("tintColor"))
        val guideInk = layered.need("Group[@name='normal-graph-guide-ink']")
        assertEquals("${app.sugarlicious.tools.maintenance.watchface.ORBIT_BUNT} ? #FFFFFFFF : $accentColor", guideInk.need("Transform[@target='tintColor']").attr("value"))
        assertEquals("normal-layered-guides", guideInk.need("PartImage").attr("name"))
        assertEquals("", layered.need("PartImage[@name='normal-layered-dots']").attr("tintColor"))
        for (image in packedImages.filter { "layered" in it.attr("name") }) {
            assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE]", image.need("Image").attr("resource"))
        }
        for (part in listOf(mask) + (chartImages - packedImages.toSet())) {
            assertEquals(dimensions.map(panel::attr), dimensions.map(part::attr))
        }
        assertTrue(scene.all(".//PartDraw[@name='graph-rounded-corners']").isEmpty())
    }

    @Test fun performanceGridIsClippedToThePanelAndBehindTheGraph() {
        val scene = face.need("Scene")
        val layer = scene.need("Group[@name='dial']/Group[@name='upper-graph']")
        val panel = layer.need("PartImage[@name='graph-panel']")
        val grid = layer.need("PartImage[@name='graph-grid']")
        assertTrue(layer.all("PartImage").indexOf(panel) < layer.all("PartImage").indexOf(grid))
        assertTrue(scene.all("*").indexOf(scene.need("Group[@name='dial']")) < scene.all("*").indexOf(scene.need("ComplicationSlot[@slotId='18']")))
        assertEquals("26", grid.attr("alpha"))
        for (key in listOf("x", "y", "width", "height")) assertEquals(panel.attr(key), grid.attr(key))
        val image = ImageIO.read(resources.resolve("drawable-nodpi/${grid.need("Image").attr("resource")}.png").toFile())
        val mask = ImageIO.read(resources.resolve("drawable-nodpi/${panel.need("Image").attr("resource")}.png").toFile())
        val middle = image.width / 2
        // Sample halfway between two radial lines, at the center of each row.
        val angle = Math.toRadians(3.075)
        for (row in -4..6) {
            val radius = (68.8 + row * 12.8) * middle / 151
            val x = (middle + radius * kotlin.math.sin(angle)).toInt()
            val y = (middle - radius * kotlin.math.cos(angle)).toInt()
            assertEquals(row % 2 == 0, image.getRGB(x, y) ushr 24 > 0, "Incorrect grid fill in row $row")
        }
        assertTrue((0..10).any { image.getRGB(middle, it) ushr 24 > 0 })
        assertTrue(
            (0 until image.height).all { y ->
                (0 until image.width).all { x -> mask.getRGB(x, y) ushr 24 != 0 || image.getRGB(x, y) ushr 24 == 0 }
            },
        )
    }

    @Test fun graphTapClearsDeltaStepsAndTheHandsCenter() {
        val scene = face.need("Scene")
        val dimensions = listOf("x", "y", "width", "height")
        val targets = scene.all("Group[@name='native-graph-popup-tap']//PartDraw[Launch]")
        val bounds = targets.first()
        assertEquals(listOf("141", "139", "230", "89"), dimensions.map(bounds::attr))
        for (target in targets) {
            assertEquals(dimensions.map(bounds::attr), dimensions.map(target::attr))
            val rect = target.need("Rectangle")
            assertEquals(listOf("0", "0", bounds.attr("width"), bounds.attr("height")), dimensions.map(rect::attr))
        }

        val left = bounds.attr("x").toDouble()
        val top = bounds.attr("y").toDouble()
        val right = left + bounds.attr("width").toDouble()
        val bottom = top + bounds.attr("height").toDouble()
        val corners = listOf(left to top, right to top, left to bottom, right to bottom)
        for (slot in listOf("10", "7")) {
            val arc = scene.need("ComplicationSlot[@slotId='$slot']/BoundingArc")
            val innerRadius = arc.attr("width").toDouble() / 2 - arc.attr("thickness").toDouble() - arc.attr("outlinePadding").toDouble()
            val centerX = arc.attr("centerX").toDouble()
            val centerY = arc.attr("centerY").toDouble()
            assertTrue(corners.all { (x, y) -> hypot(x - centerX, y - centerY) < innerRadius }, "The graph tap overlaps slot $slot")
        }
        assertTrue(bottom < scene.need(".//PartDraw[@name='native-hands-center-tap']").attr("y").toDouble())
    }

    @Test fun centerBatteryBackingFollowsTheProgressArc() {
        val dial = face.need("Scene/Group[@name='dial']")
        val panel = dial.need("Group[@name='upper-graph']/PartImage[@name='graph-panel']")
        val disc = dial.need("Group[@name='center-disc']")
        val surface = disc.need("PartDraw[@name='center-backing']/Arc")
        val baseline = panel.attr("y").toInt() + panel.attr("height").toInt()
        assertEquals(baseline, surface.attr("centerY").toInt())
        assertEquals("256", surface.attr("centerX"))
        assertEquals("90", surface.attr("startAngle"))
        assertEquals("270", surface.attr("endAngle"))
        assertEquals("CLOCKWISE", surface.attr("direction"))
        assertEquals("BUTT", surface.need("Stroke").attr("cap"))
        assertEquals(surface.attr("width"), surface.need("Stroke").attr("thickness"))
        assertEquals(surface.attr("height"), surface.attr("width"))
        val layers = dial.all("Group")
        assertTrue(layers.indexOf(disc) < layers.indexOf(dial.need("Group[@name='upper-graph']")))
        assertNull(disc.one(".//Ellipse | PartImage[@name='center-backing']"))
        val backing = disc.need("Group[@name='center-disc-graph']/PartDraw/Arc")
        val track = dial.need("Group[@name='battery']//PartDraw[1]/Arc")
        for (coordinate in listOf("centerX", "centerY", "width", "height", "startAngle", "endAngle", "direction")) {
            assertEquals(track.attr(coordinate), backing.attr(coordinate), coordinate)
        }
        val backingStroke = backing.need("Stroke")
        val trackStroke = track.need("Stroke")
        assertEquals("ROUND", backingStroke.attr("cap"))
        assertEquals(8.0, backingStroke.attr("thickness").toDouble() - trackStroke.attr("thickness").toDouble(), 0.001)
    }

    @Test fun editorOffersMetallicBlackAndAmoled() {
        val settings = face.need("UserConfigurations")
        val mode = settings.need("ListConfiguration[@id='orbitDisplayMode']")
        assertEquals("normal", mode.attr("defaultValue"))
        val options = mode.all("ListOption")
        assertEquals(listOf("normal", "black", "custom"), options.map { it.attr("id") })
        val strings = parseXml(resources.resolve("values/outer_progress.xml"))
        assertEquals(
            listOf("Metallic", "Schwarz einfarbig", "AMOLED"),
            options.map { option -> strings.need("string[@name='${option.attr("displayName")}']").textContent },
        )
        assertTrue(settings.all("*[@id='originalMetalBackground']").isEmpty())
        val background = face.need("Scene/Group[@name='original-metal-background']/Condition")
        assertEquals(metallicMode, background.need("Expressions/Expression").textContent)
        val custom = face.need("Scene/PartDraw[@name='custom-color-background']")
        assertEquals("$amoled ? 24 : 0", custom.need("Transform[@target='alpha']").attr("value"))
        for (id in listOf("primary", "secondary", "tertiary")) {
            val color = settings.need("ColorConfiguration[@id='$id']")
            assertEquals("70", color.attr("defaultValue"))
            assertTrue("#FFFF5F0D" in color.need("ColorOption[@id='70']").attr("colors"))
        }
    }

    @Test fun metallicUsesTheFourthHandsAndOneStrongSwatchPerPalette() {
        val settings = face.need("UserConfigurations")
        val hands = settings.need("ListConfiguration[@id='apexHands']")
        val fourth = hands.need("ListOption[@id='3']").attr("id")
        assertEquals(fourth, hands.attr("defaultValue"))
        for (flavor in settings.all("Flavors/Flavor")) {
            assertEquals(fourth, flavor.need("Configuration[@id='apexHands']").attr("optionId"))
            assertTrue(flavor.all("Configuration[@id='originalMetalBackground']").isEmpty())
        }
        val primary = settings.need("ColorConfiguration[@id='primary']")
        val accent = settings.need("ColorConfiguration[@id='normalAccent']")
        assertEquals("stock", accent.attr("defaultValue"))
        val strongColors = primary.all("ColorOption").associate { it.attr("id") to it.attr("colors").split(" ").last() }
        val metallicColors = accent.all("ColorOption").associate { it.attr("id") to it.attr("colors") }
        assertEquals(listOf("stock", "74", "70", "7", "72", "18", "26", "58", "34", "36", "39", "40", "sage", "999"), metallicColors.keys.toList())
        assertEquals(strongColors.filterKeys { it in metallicColors } + ("sage" to "#FFCCE4DF") + ("stock" to "#FFFF5F00"), metallicColors)
        assertEquals("#FFB7F297", metallicColors["72"])
        assertEquals("#FFFF5F0D", metallicColors["70"])
        val seconds = face.all("Scene/Group[@name='hands']//Group[starts-with(@name,'seconds-motion-') and AnalogClock/SecondHand]")
        assertEquals(30, seconds.size)
        for (hand in seconds) {
            val secondsColor =
                when (hand.attr("name").split("-")[4]) {
                    "0" -> "#FFFFFFFF"
                    "1" -> "$metallicMode ? $accentColor : [REFERENCE.orbitTertiary1]"
                    "2" -> "#FFFF4040"
                    else -> error("Unknown seconds color: ${hand.attr("name")}")
                }
            val tint = hand.need("Transform[@target='tintColor']").attr("value")
            if (hand.attr("name").split("-")[4] == "1") {
                assertContains(tint, "#FFFF1111")
                assertContains(tint, "[REFERENCE.orbitTertiary1]")
            } else {
                assertEquals(secondsColor, tint)
            }
            val shadow = hand.need("Group[@name='native-second-hand-shadow']")
            val resource = hand.need("AnalogClock/SecondHand").attr("resource")
            assertEquals("${resource}_shadow", shadow.need("AnalogClock/SecondHand").attr("resource"))
            assertEquals("0", shadow.need("Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
        }
    }

    @Test fun customHandSetUsesOriginalHubShading() {
        val hands = face.need("Scene/Group[@name='hands']//Group[@name='hands-3']")
        val hub = hands.need("PartImage[@name='custom-hub-4']")
        assertTrue(hub.attr("tintColor").isEmpty())
        assertTrue(hub.all("Transform").isEmpty())
        assertTrue(hands.all("PartImage[@name='custom-hub-4-gray']").isEmpty())
        val resource = hub.need("Image").attr("resource")
        val image = ImageIO.read(resources.resolve("drawable-nodpi/$resource.png").toFile())
        assertEquals(0xFFA5A5A5.toInt(), image.getRGB(image.width / 2 + 9, image.height / 2))
    }

    @Test fun standardAndTransparentHandsUseTheSameCenterArtwork() {
        val hands = face.need("Scene/Group[@name='hands']")
        val standard = hands.need(".//Group[@name='hands-0']")
        val transparent = hands.need(".//Group[@name='hands-1']")
        for (hub in listOf("hand-hub-below-seconds", "hand-hub-without-seconds")) {
            val reference = standard.all("Group[@name='$hub']/PartImage")
            val actual = transparent.all("Group[@name='$hub']/PartImage")
            assertEquals(2, reference.size)
            assertEquals(2, actual.size)
            assertTrue(reference.zip(actual).all { (left, right) -> left.isEqualNode(right) })
        }
    }

    @Test fun removedBackgroundAndDarkAccentAreAbsentFromTheScene() {
        assertTrue(face.all(".//Transform[contains(@value,'originalMetalBackground')]").isEmpty())
        assertTrue(face.all(".//Expression[contains(text(),'originalMetalBackground')]").isEmpty())
        assertTrue(face.all(".//Reference[@name='orbitNormalDarkAccent']").isEmpty())
    }

    @Test fun handSetTwoUsesEachFacesAccentAndFill() {
        val palette = face.all("UserConfigurations/ColorConfiguration[@id='normalAccent']/ColorOption").map { it.attr("colors") }
        for ((module, handSetting) in mapOf("orbit" to "apexHands", "apex" to "handStyle")) {
            val document = parseXml(Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces/$module/src/main/res/raw/watchface.xml"))
            val settings = document.need("UserConfigurations")
            assertEquals(
                listOf("0", "15", "1", "2", "3", "ultra_progress", "ultra_analog", "balance"),
                settings.all("ListConfiguration[@id='$handSetting']/ListOption").map { it.attr("id") },
            )
            assertEquals("TRUE", settings.need("BooleanConfiguration[@id='hourMinuteColor']").attr("defaultValue"))
            if (module == "apex") {
                val accent = document.need("Scene/PartDraw[@name='apexHandSetTwoFill']/Transform").attr("value")
                assertTrue("[CONFIGURATION.indexInk.1]" in accent)
                assertTrue("[CONFIGURATION.indexInk.2]" !in accent)
                assertTrue("[CONFIGURATION.metallicAccent.0]" in accent)
            } else {
                assertEquals(palette, settings.all("ColorConfiguration[@id='normalAccent']/ColorOption").map { it.attr("colors") })
            }
            val choice = document.need(".//Condition[Expressions/Expression[@name='metallic_hand_fill']]")
            val enabled = if (module == "apex") APEX_REFERENCE_COLORS else "!($amoled)"
            assertEquals("[CONFIGURATION.$handSetting] == \"15\" && $enabled", choice.need("Expressions/Expression").textContent)
            for ((tag, resource) in mapOf("HourHand" to "hour_hand_transparent", "MinuteHand" to "minute_hand_transparent")) {
                assertEquals(resource, choice.need("Default/AnalogClock/$tag").attr("resource"))
                val layers = choice.all("Compare/AnalogClock/$tag")
                assertEquals(listOf(resource, "${resource}_metallic_fill"), layers.map { it.attr("resource") })
                val fillColor = if (module == "orbit") "[REFERENCE.orbitActiveInk]" else "[REFERENCE.apexHandSetTwoFill]"
                assertEquals(fillColor, layers.last().attr("tintColor"))
            }
            assertTrue(choice.all(".//SecondHand").isEmpty())
        }
    }

    @Test fun orbitHandColorsPreserveOriginalBlackAndUltraHands() {
        val strongColor = face.need("Scene//PartDraw[Reference[@name='orbitTertiary2']]")
        assertContains(strongColor.need("Transform[@target='tintColor']").attr("value"), "[CONFIGURATION.tertiary.2]")
        val layers = face.all("Scene/Group[@name='hands']//Group[@name='hour-minute-color']")
        assertEquals(4, layers.size)
        for (layer in layers) {
            if (layer.one(".//HourHand[@resource='hour_hand_tblack']") != null) {
                assertNull(layer.one("PartDraw[@name='hour-minute-color-fill']"))
                assertTrue(!layer.need(".//HourHand[@resource='hour_hand_tblack']").hasAttribute("tintColor"))
                continue
            }
            val fill = layer.need("PartDraw[@name='hour-minute-color-fill']")
            val switch = "[CONFIGURATION.hourMinuteColor] == \"TRUE\""
            val condition = if (layer.all("Condition/Expressions/Expression[@name='metallic_hand_fill']").isEmpty()) switch else "$switch && [CONFIGURATION.apexHands] != \"15\""
            assertEquals(
                "($condition) ? [REFERENCE.orbitTertiary2] : #FFFFFFFF",
                fill.need("Rectangle/Fill/Transform[@target='color']").attr("value"),
            )
            assertEquals("MODULATE", fill.attr("blendMode"))
            assertTrue(layer.all(".//SecondHand").isEmpty())
        }
    }

    @Test fun metallicBackgroundSelectsStockDialsAndPreservesCustomSwatches() {
        val settings = face.need("UserConfigurations")
        val accent = settings.need("ColorConfiguration[@id='normalAccent']")
        val background = settings.need("ColorConfiguration[@id='metallicBackground']")
        val accents = accent.all("ColorOption").associate { it.attr("id") to it.attr("colors") }
        val backgrounds = background.all("ColorOption").associate { it.attr("id") to it.attr("colors") }
        assertEquals("gray", background.attr("defaultValue"))
        assertEquals(mapOf("gray" to "#FF808080", "sage" to "#FF729789") + accents.filterKeys { it !in setOf("999", "sage", "stock") }, backgrounds.filterKeys { it !in setOf("brown", "taupe", "bunt") })
        assertEquals("bunt", backgrounds.keys.last())
        assertEquals("bunt", settings.all("ColorConfiguration[@id='orbitBlack']/ColorOption").last().attr("id"))
        assertEquals(10, settings.all("ColorConfiguration[@id='orbitBlack']/ColorOption").size)
        val dial = face.need("Scene/Group[@name='original-metal-background']/Condition/Compare/Condition")
        val branches = dial.all("Compare")
        val choices =
            mapOf(
                "74" to "02",
                "70" to "03",
                "7" to "05",
                "72" to "06",
                "18" to "06",
                "26" to "07",
                "58" to "08",
                "34" to "07",
                "36" to "09",
                "39" to "01",
                "40" to "01",
                "sage" to "07",
                "brown" to "04",
                "taupe" to "05",
                "bunt" to "10",
            )
        val custom = setOf("7", "18", "26", "34", "40", "sage")
        assertEquals(choices.size, branches.size)
        assertEquals(ORBIT_STOCK_GRAY, dial.need("Default/PartImage/Image").attr("resource"))
        for ((id, source) in choices) {
            val selection = "orbit_metallic_dial_$id"
            val branch = dial.need("Compare[@expression='$selection']")
            val body = branch.need("PartImage[@name='metallic-dial-texture']")
            assertEquals("ultra_metal_bg_$source", body.need("Image").attr("resource"))
            val tint = branch.one("PartDraw[@name='metallic-dial-color']")
            assertEquals(id in custom, tint != null, id)
            if (tint != null) {
                assertEquals("COLOR", tint.attr("blendMode"))
                assertEquals(backgrounds.getValue(id), tint.need("Ellipse/Fill").attr("color"))
            }
        }
        assertTrue(dial.all(".//Gyro").isEmpty())
    }

    @Test fun onlyTheOriginalLightMovesAndOrbitMetallicInsetsStayBlack() {
        val scene = face.need("Scene")
        val background = scene.need("Group[@name='original-metal-background']/Condition/Compare")
        val dialLight = background.need("PartImage[@name='$ULTRA_METALLIC_LIGHT']")
        assertTrue(dialLight.all("Variant[@target='angle']").isEmpty())
        assertEquals(listOf(dialLight), scene.all(".//PartImage[@name='$ULTRA_METALLIC_LIGHT']"))
        assertEquals(ULTRA_METALLIC_TILT, dialLight.need("Gyro").attr("angle"))
        assertEquals(ORBIT_DIAL_LIGHT_ALPHA.toString(), dialLight.attr("alpha"))
        assertEquals("0", dialLight.need("Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
        assertEquals(listOf("0.5", "0.5"), listOf(dialLight.attr("pivotX"), dialLight.attr("pivotY")))
        assertTrue(scene.all(".//Group[@name='metallic-graph-light' or @name='metallic-complication-light']").isEmpty())

        val graph = scene.need("Group[@name='dial']/Group[@name='upper-graph']/PartImage[@name='graph-panel']")
        val surface = "[REFERENCE.orbitInsetSurface]"
        assertEquals(surface, graph.need("Transform[@target='tintColor']").attr("value"))
        val disc = scene.need("Group[@name='dial']/Group[@name='center-disc']")
        assertEquals(surface, disc.need("Transform[@target='tintColor']").attr("value"))
        assertEquals("#FFFFFFFF", disc.need("PartDraw[@name='center-backing']/Arc/Stroke").attr("color"))
        val palette = scene.need("PartDraw[@name='orbitInsetSurface']/Transform[@target='tintColor']").attr("value")
        assertContains(palette, "[CONFIGURATION.primary.0] == #FFD4DAB6 ? #FF2D2E27")
        val slots = scene.all("ComplicationSlot[@slotId='3' or @slotId='4' or @slotId='5']")
        for (complication in slots.flatMap { it.all("Complication[@type!='EMPTY']") }) {
            val paint = complication.need("*[1]").need(".//Ellipse/Fill | .//Arc/Stroke")
            val base = paint.attr("color")
            val transform = paint.one("Transform[@target='color']")
            if (transform == null) {
                assertEquals("#FF000000", base)
            } else if (complication.need("*[1]").attr("name").startsWith("inner-")) {
                assertEquals("#FFFFFFFF", transform.attr("value"))
            } else {
                assertTrue(transform.attr("value").startsWith("$amoled ? "))
            }
        }
    }

    @Test fun curvedShortTextIconsLeadTheArcAndUseTheComplicationImage() {
        for (slotId in listOf("4", "5")) {
            val complication = face.need("Scene/ComplicationSlot[@slotId='$slotId']/Complication[@type='SHORT_TEXT']")
            val content = complication.need("Condition/Compare/Group[@name='centered-curved-complication-content']")
            val withIcon = content.need("PartText/TextCircular")
            val font = withIcon.need("Font")
            val image = content.need("PartImage[@name='curved-complication-icon']")
            assertEquals("0.5", content.attr("pivotX"))
            assertEquals("0.5", content.attr("pivotY"))
            val correction = content.need("Transform[@target='angle']").attr("value")
            assertTrue(correction.contains("clamp("))
            assertTrue(correction.contains("textLength([COMPLICATION.TEXT])"))
            assertTrue(correction.contains("textLength([COMPLICATION.TITLE])"))
            assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE]", image.need("Image").attr("resource"))
            assertEquals(image.attr("width"), image.attr("height"))
            assertTrue(image.attr("height").toDouble() / font.attr("size").toDouble() in 0.85..0.95)
            assertEquals("START", withIcon.attr("align"))
            assertEquals("COUNTER_CLOCKWISE", withIcon.attr("direction"))
            val size = image.attr("width").toDouble()
            val x = image.attr("x").toDouble() + size / 2 - withIcon.attr("centerX").toDouble()
            val y = image.attr("y").toDouble() + size / 2 - withIcon.attr("centerY").toDouble()
            val radius = withIcon.attr("width").toDouble() / 2
            val iconAngle = Math.toDegrees(kotlin.math.atan2(x, -y))
            val halfIconAngle = Math.toDegrees(kotlin.math.asin(size / 2 / radius))
            assertTrue(kotlin.math.abs(kotlin.math.hypot(x, y) - radius) < 1)
            assertTrue(kotlin.math.abs(image.attr("angle").toDouble() - (iconAngle - 180)) < 1)
            assertTrue(iconAngle - halfIconAngle > withIcon.attr("startAngle").toDouble())
            assertTrue(complication.all(".//InlineImage").isEmpty())
            assertTrue(complication.all("Condition/Default/PartImage").isEmpty())
        }
    }

    @Test fun curvedComplicationBackingsAreContinuousInEveryMode() {
        val backings = face.all("Scene/ComplicationSlot[@slotId='4' or @slotId='5']//Group[contains(@name,'-background')]")
        assertEquals(4, backings.size)
        for (backing in backings) {
            assertEquals(1, backing.all("PartDraw/Arc").size)
            assertTrue(backing.all(".//Line").isEmpty(), backing.attr("name"))
            assertEquals("[REFERENCE.orbitInsetSurface]", backing.need("Transform[@target='tintColor']").attr("value"))
        }
    }

    @Test fun metallicProgressUsesOpaqueBlackTracksAndOneSolidAccent() {
        val scene = face.need("Scene")
        val track = scene.need("Group[@name='outer-upper_left-available-track']/PartDraw[@name='progress-track']")
        assertContains(track.need("Transform[@target='alpha']").attr("value"), "? 80 : 255")
        assertEquals(outerTrack, track.need("Arc/Stroke/Transform[@target='color']").attr("value"))
        val gap = scene.need("ComplicationSlot[@slotId='7']/Complication[@type='RANGED_VALUE']//Group[@name='outer-upper_right-gap']")
        assertContains(gap.need("PartDraw[@name='filled-progress']/Arc/Stroke/Transform[@target='color']").attr("value"), "[REFERENCE.orbitActiveInk]")
        assertContains(gap.need("PartDraw[@name='filled-progress-local-gradient']/Transform[@target='alpha']").attr("value"), customGradient)
        val steps = gap.need("ancestor::Complication")
        assertEquals("#FF000000", scene.need("PartDraw[@name='metallic-outer-progress-frames']/Arc[@startAngle='16.5']/Stroke").attr("color"))
        val caption = steps.need("PartText//Font")
        assertEquals("[REFERENCE.orbitOuterTextInk]", caption.attr("color"))
        assertContains(scene.need("PartDraw[@name='orbitOuterTextInk']/Transform[@target='tintColor']").attr("value"), "[REFERENCE.orbitSecondary0]")
        assertContains(steps.need("Group[@name='step-icon-theme-ink']//Fill/Transform[@target='color']").attr("value"), "[REFERENCE.orbitSecondary0]")
    }

    @Test fun grayMetallicUsesBrightOrangeWhiteTextAndAGrayLowerLeftTrack() {
        val scene = face.need("Scene")

        fun assertGrayValue(path: String, value: String) {
            assertTrue(scene.need(path).attr("value").startsWith("$metallicMode ? $value :"), path)
        }

        assertEquals("$amoled ? [REFERENCE.orbitPrimary1] : [REFERENCE.orbitActiveInk]", scene.need("PartDraw[@name='orbitMetalInk']/Transform[@target='tintColor']").attr("value"))
        for (reference in listOf("orbitMinuteInk", "orbitOuterTextInk")) {
            assertContains(scene.need("PartDraw[@name='$reference']/Transform[@target='tintColor']").attr("value"), "$metallicMode ? #FFFFFFFF :")
        }
        val battery = "Group[@name='dial']/Group[@name='battery']//Group[@name='battery-progress-fill']/PartDraw[1]"
        assertEquals("$amoled ? [REFERENCE.orbitPrimary1] : [REFERENCE.orbitActiveInk]", scene.need("$battery/Arc/Stroke/Transform[@target='color']").attr("value"))
        val steps = "ComplicationSlot[@slotId='7']/Complication[@type='RANGED_VALUE']"
        assertContains(scene.need("$steps/Group[@name='step-icon-theme-ink']//Fill/Transform[@target='color']").attr("value"), "[REFERENCE.orbitActiveInk]")
        assertContains(scene.need("$steps//Group[@name='outer-upper_right-ticks']/PartDraw[@name='tick-0']//Stroke/Transform[@target='color']").attr("value"), "[REFERENCE.orbitActiveInk]")
        val dial = scene.need("Group[@name='dial']")
        assertTrue(dial.all("Group[@name='minute-markers']//Stroke").all { it.attr("color") == "[REFERENCE.orbitMinuteInk]" })
        for (index in dial.all("Group[@name='indices']//PartImage[@name='hour-indices']")) {
            assertContains(index.need("Transform[@target='tintColor']").attr("value"), "#FFFFFFFF")
        }
        for (font in scene.all(".//Font[not(ancestor::Group[@name='date-capsule'] or ancestor::PartText[@name='ambient-glucose-value' or @name='ambient-readout'])]")) {
            if (font.attr("color") != "[REFERENCE.orbitOuterTextInk]") {
                assertContains(font.need("Transform[@target='color']").attr("value"), "#FFFFFFFF")
            }
        }
        for ((slotId, textCount) in mapOf("3" to 7, "4" to 4, "5" to 4)) {
            val slot = scene.need("ComplicationSlot[@slotId='$slotId']")
            val texts = slot.all("Complication//PartText[not(@name='ambient-glucose-value' or @name='ambient-readout')]//Font")
            assertEquals(textCount, texts.size)
            for (text in texts) {
                assertContains(text.need("Transform[@target='color']").attr("value"), "#FFFFFFFF")
            }
        }
        for (track in listOf("round-track", "round-goal-track")) {
            val base = "ComplicationSlot[@slotId='3']/Complication/Group[@name='$track']"
            assertEquals("$amoled ? [REFERENCE.orbitPrimary1] : #FFFFFFFF", scene.need("$base/Transform[@target='tintColor']").attr("value"))
            assertEquals(
                "[REFERENCE.orbitCircleTrack]",
                scene.need("$base/PartDraw/Arc/Stroke/Transform[@target='color']").attr("value"),
            )
        }
        val glucose = scene.need("ComplicationSlot[@slotId='3']/Complication[@type='RANGED_VALUE']")
        val ring = glucose.need(".//Group[@name='round-solid']/PartDraw/Transform[@target='tintColor']")
        val icon = glucose.need(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']/Transform[@target='tintColor']")
        for (paint in listOf(ring, icon)) {
            assertContains(paint.attr("value"), "? (#FF26DF66) :")
        }
    }

    @Test fun outerIconsStayUprightAndInsideTheTintMask() {
        for (id in listOf("10", "7", "11")) {
            val slot = face.need("Scene/ComplicationSlot[@slotId='$id']")
            for (art in slot.all("Complication[@type!='EMPTY']")) {
                val icon = art.need(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
                assertEquals("0", icon.attr("angle"))
                assertEquals("26", icon.attr("width"))
                assertEquals("26", icon.attr("height"))
                val mask = icon.one("ancestor::Group[@name='step-icon-theme-ink']")
                if (mask != null) {
                    assertEquals("40", mask.attr("width"))
                    assertEquals("40", mask.attr("height"))
                    assertEquals("7", icon.attr("x"))
                    assertEquals("7", icon.attr("y"))
                }
                if (art.attr("type") == "SHORT_TEXT") continue
                val caption = art.need(".//PartText[TextCircular]")
                for (axis in listOf("x", "y")) {
                    assertContains((mask ?: icon).need("Transform[@target='$axis']").attr("value"), "ticks")
                    assertContains(caption.need("Transform[@target='$axis']").attr("value"), "textLength(")
                }
            }
        }
    }

    @Test fun outerCaptionsUseTheSameRadiusAndTextPalette() {
        val outerSlots = "Scene/ComplicationSlot[@slotId='10' or @slotId='7' or @slotId='11']/Complication"
        val allOuterCaptions = face.all("$outerSlots/PartText/TextCircular | $outerSlots/Condition/Default/PartText/TextCircular")
        val diameter = allOuterCaptions.first().attr("width")
        assertEquals(7, allOuterCaptions.size)
        for (caption in allOuterCaptions) {
            assertEquals(diameter, caption.attr("width"))
            assertEquals(diameter, caption.attr("height"))
            assertEquals("[REFERENCE.orbitOuterTextInk]", caption.need("Font").attr("color"))
        }
    }

    @Test fun orbitKeepsTheOriginalSweepAndUsesTheApexIndicatorOnAllThreeInnerSlots() {
        val scene = face.need("Scene")
        val arcs = scene.all("PartDraw[@name='metallic-outer-progress-frames']/Arc")
        assertEquals(setOf("443.73"), arcs.map { it.attr("width") }.toSet())
        assertEquals(listOf(57.0, 57.0, 63.0), arcs.map { it.attr("endAngle").toDouble() - it.attr("startAngle").toDouble() })
        assertEquals(listOf(315.0, 45.0, 135.0), arcs.map { (it.attr("startAngle").toDouble() + it.attr("endAngle").toDouble()) / 2 })
        for (id in listOf("4", "5")) {
            val slot = scene.need("ComplicationSlot[@slotId='$id']")
            for (type in listOf("SHORT_TEXT", "RANGED_VALUE", "MONOCHROMATIC_IMAGE")) {
                val background = slot.need("Complication[@type='$type']//Arc/Stroke[@cap='BUTT']")
                assertEquals("37.333", background.attr("thickness"))
                if (id == "4") {
                    val panel = scene.need(".//PartImage[@name='graph-panel']")
                    val diameter = background.need("..").attr("width").toDouble() + background.attr("thickness").toDouble()
                    assertEquals(panel.attr("width").toDouble(), diameter, 0.001)
                }
                val mask = background.need("../../../PartDraw[@renderMode='MASK']/Rectangle")
                assertEquals("258", mask.attr("x"))
                assertEquals("263", mask.attr("y"))
            }
        }
        for (id in listOf("3", "4", "5")) {
            val art = scene.need("ComplicationSlot[@slotId='$id']/Complication[@type='RANGED_VALUE']")
            val arcs = art.all(".//Group[contains(@name,'-fill')]/Group/PartDraw/Arc")
            assertTrue(arcs.isNotEmpty())
            for (arc in arcs) {
                assertTrue(arc.attr("startAngle") != arc.attr("endAngle"))
                assertContains(arc.need("Transform[@target='endAngle']").attr("value"), "[COMPLICATION.RANGED_VALUE_VALUE]")
            }
            val mask = art.need(".//PartDraw[@renderMode='MASK' and contains(@name,'-indicator')]")
            val dot = mask.need("Ellipse")
            assertEquals(2, mask.all("Arc").size)
            for (cap in mask.all("Arc/Stroke")) {
                assertEquals(dot.attr("width"), cap.attr("thickness"))
                assertEquals("ROUND", cap.attr("cap"))
            }
            assertTrue(mask.all("ancestor::Group[1]//PartText").isEmpty())
            assertTrue(mask.all("ancestor::Group[1]//PartImage").isEmpty())
        }
    }

    @Test fun outerProgressStylesUseTheSameFrameAndContrastingNormalColors() {
        val scene = face.need("Scene")
        val tickRails =
            scene.all("Group[contains(@name,'-available-track')]/PartDraw[@name='progress-track']") +
                scene.all("ComplicationSlot[@slotId='7']//Group[contains(@name,'-ticks')]/PartDraw[@name='progress-track']")
        assertEquals(4, tickRails.size)
        for (rail in tickRails) {
            assertContains(rail.need("Arc/Stroke/Transform[@target='color']").attr("value"), outerTrack)
            assertEquals("($amoled ? 80 : 255)", rail.need("Transform[@target='alpha']").attr("value"))
        }
        val frames = scene.need("PartDraw[@name='metallic-outer-progress-frames']")
        assertEquals("$metallicMode ? 255 : 0", frames.need("Transform[@target='alpha']").attr("value"))
        assertEquals("0", frames.need("Variant[@mode='AMBIENT']").attr("value"))
        val arcs = frames.all("Arc")
        assertEquals(3, arcs.size)
        val positions = mapOf("10" to "upper_left", "7" to "upper_right", "11" to "lower_right")
        for ((index, entry) in positions.entries.withIndex()) {
            val (id, position) = entry
            val slot = scene.need("ComplicationSlot[@slotId='$id']")
            val track = arcs[index]
            assertTrue(frames in slot.all("preceding-sibling::PartDraw"))
            for (art in slot.all("Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']")) {
                val styles = art.all("Condition/Compare/Group[starts-with(@name,'outer-')]")
                assertTrue(styles.size >= 3)
                for (style in styles) {
                    if ("-cgm-" in style.attr("name")) {
                        assertContains(style.need("Transform[@target='alpha']").attr("value"), "[COMPLICATION.TEXT] == \"-\"")
                    } else {
                        assertTrue(style.all("Transform[@target='alpha']").isEmpty())
                    }
                    val kind = style.attr("name").substringAfterLast('-')
                    val gate = style.need("ancestor::Condition[1]/Expressions/Expression").textContent
                    assertContains(gate, "[CONFIGURATION.outer_progress_$position] == \"$kind\"")
                }
                val indicator = art.need(".//Group[contains(@name,'-indicator')]/PartDraw[contains(@name,'value-indicator')]/Ellipse")
                val stroke = track.need("Stroke")
                assertEquals("#FF000000", stroke.attr("color"))
                assertEquals(art.need(".//PartDraw[@name='full-progress-bar']/Arc/Stroke").attr("thickness"), indicator.attr("width"))
                for (coordinate in indicator.all("Transform[@target='x' or @target='y']")) {
                    assertContains(coordinate.attr("value"), "221.865 *")
                }
                for (paint in art.all(".//Group[contains(@name,'-gap') or contains(@name,'-indicator')]/PartDraw[@name='filled-progress' or @name='full-progress-bar']/Arc")) {
                    assertEquals(track.attrs(), paint.attrs())
                    val barStroke = paint.need("Stroke")
                    assertEquals(stroke.attr("cap"), barStroke.attr("cap"))
                    assertEquals(3.482, (stroke.attr("thickness").toDouble() - barStroke.attr("thickness").toDouble()) / 2, 0.001)
                    val color = barStroke.need("Transform[@target='color']").attr("value")
                    assertContains(color, "[REFERENCE.orbitActiveInk]")
                }
                val remainders = art.all(".//Group[contains(@name,'-gap')]/PartDraw[starts-with(@name,'remain') or @name='zero-track']/Arc/Stroke")
                assertTrue(remainders.isNotEmpty())
                for (paint in remainders) {
                    assertContains(paint.need("Transform[@target='color']").attr("value"), outerTrack)
                    assertContains(paint.need("ancestor::PartDraw/Transform[@target='alpha']").attr("value"), "$amoled ? 80 : 255")
                }
                if (id != "7") {
                    val availableTrack = scene.need("Group[@name='outer-$position-available-track']")
                    val rail = availableTrack.need("PartDraw[@name='progress-track']")
                    assertTrue(frames in availableTrack.all("preceding-sibling::PartDraw"))
                    assertEquals(rail.need("Arc").attrs(), track.attrs())
                }
                for (overlay in art.all(".//Group[contains(@name,'-gap') or contains(@name,'-indicator') or contains(@name,'-ticks')]/PartDraw[contains(@name,'-gradient')]")) {
                    val name = overlay.attr("name")
                    val alpha = overlay.need("Transform[@target='alpha']").attr("value")
                    when {
                        name.endsWith("-metallic-gradient") -> assertContains(alpha, metallicGradient)
                        else -> assertContains(alpha, customGradient)
                    }
                }
            }
        }
    }

    @Test fun metallicAccentChangesOnlyInkAndTheGraphPopupTarget() {
        val scene = face.need("Scene")
        val references = scene.all(".//*[@*[contains(.,'$accentColor')]]")
        assertTrue(references.isNotEmpty())
        for (reference in references) {
            assertTrue(reference.tagName == "Transform" && reference.attr("target") in setOf("color", "tintColor"))
        }
        val selectors = scene.all(".//Expression[contains(text(),'$accentColor')]")
        assertTrue(selectors.isNotEmpty())
        for (selector in selectors) {
            val comparison = selector.need("../../Compare[@expression='${selector.attr("name")}']")
            val hitArea = comparison.all("*").single()
            hitArea.need("Launch")
            assertEquals("#01000000", hitArea.need("Rectangle/Fill").attr("color"))
        }
    }

    @Test fun metallicUsesGrayBatteryTrackAndNormalUsesStrongBatteryFill() {
        val scene = face.need("Scene")
        val dial = scene.need("Group[@name='dial']")
        val batteryTrack = dial.need("Group[@name='battery']/Group[@name='battery-graph']/PartDraw[1]")
        assertEquals("$amoled ? 54 : 255", batteryTrack.need("Transform[@target='alpha']").attr("value"))
        assertEquals("$amoled ? [REFERENCE.orbitPrimary0] : [REFERENCE.orbitCircleTrack]", batteryTrack.need("Arc/Stroke/Transform[@target='color']").attr("value"))
        val batteryFill = dial.need("Group[@name='battery']//Group[@name='battery-progress-fill']")
        assertEquals("255", batteryFill.attr("alpha"))
        val date = dial.need("Group[@name='indices']/Group[@name='date-capsule']")
        val digits = date.all("Condition/Compare/PartImage")
        assertEquals(14, digits.size)
        for (part in digits + date.need("PartDraw/RoundRectangle")) {
            assertEquals(256.0, part.attr("y").toDouble() + part.attr("height").toDouble() / 2, .001)
        }
        assertEquals("$amoled ? 56 : 255", date.need("PartDraw/Transform[@target='alpha']").attr("value"))
        assertEquals("$amoled ? [REFERENCE.orbitPrimary1] : [REFERENCE.orbitInsetSurface]", date.need("PartDraw/RoundRectangle/Fill/Transform[@target='color']").attr("value"))
        for (digit in digits) {
            assertEquals("$metallicMode ? #FFFFFFFF : [REFERENCE.orbitSecondary0]", digit.need("Transform[@target='tintColor']").attr("value"))
            assertTrue(Files.exists(resources.resolve("drawable-nodpi/${digit.need("Image").attr("resource")}.png")))
        }
        assertEquals("#FF000000", date.need("PartDraw/RoundRectangle/Fill").attr("color"))
        assertTrue(digits.all { it.attr("tintColor") == "#FFFFFFFF" })
        assertTrue(date.all("PartDraw/RoundRectangle/Stroke").isEmpty())
    }

    @Test fun opaqueTicksUseTwoNeighboursOnlyForDelta() {
        val scene = face.need("Scene")
        val ticks = scene.all("ComplicationSlot/Complication//Group[contains(@name,'-ticks')]/PartDraw[Line and not(contains(@name,'-gradient'))]")
        assertEquals(70, ticks.size)
        val outlines = scene.all(".//Group[@name='orbit-tick-outlines']/PartDraw/Line/Stroke")
        assertEquals(ticks.size, outlines.size)
        assertTrue(outlines.all { it.attr("thickness") == "10.67" })
        for (tick in ticks) {
            assertEquals("255", tick.attr("alpha"))
            assertNull(tick.one("Transform[@target='alpha']"))
            val line = tick.need("Line")
            assertEquals("5.69", line.need("Stroke").attr("thickness"))
            val paint = line.need("Stroke/Transform[@target='color']").attr("value")
            assertContains(paint, "[REFERENCE.orbitActiveInk]")

            fun lengths(axis: String): List<Double> {
                val value = line.need("Transform[@target='start$axis']").attr("value")
                val starts = Regex("""(?:[?]|:) (-?\d+\.\d+)""").findAll(value).map { it.groupValues[1].toDouble() }.toList()
                assertEquals(3, starts.size)
                assertEquals(line.attr("start$axis").toDouble(), starts.last(), 0.000001)
                return starts.map { line.attr("end$axis").toDouble() - it }
            }
            val lengths = lengths("X").zip(lengths("Y")) { x, y -> kotlin.math.hypot(x, y) }
            assertEquals(24.0, lengths[0], 0.001)
            assertEquals(17.0, lengths[1], 0.001)
            assertEquals(10.0, lengths[2], 0.001)
            val group = tick.need("ancestor::Group[1]")
            assertNull(group.one("PartDraw[@name='${tick.attr("name")}-local-gradient']"))
            val bar = group.need("ancestor::Complication//PartDraw[@name='full-progress-bar']/Arc/Stroke/Transform[@target='color']")
            assertEquals(bar.attr("value"), paint)
            val index = tick.attr("name").substringAfterLast('-').toInt()
            val start = line.need("Transform[@target='startX']").attr("value")
            val medium = start.substringAfter(" : ((").substringBefore(") ? ")
            if (tick.attr("name").startsWith("delta-")) {
                val active = start.removePrefix("(").substringBefore(" == $index) ? ")
                assertEquals("abs($active - $index) == 1", medium)
            } else {
                val position = if (tick.attr("name").startsWith("age-")) index else index + 1
                assertContains(medium, ">= 3 && ")
                assertTrue(medium.endsWith(" == ${position + 1}"), medium)
            }
        }
        assertTrue(scene.all("Group[@name='outer-upper_left-delta-scale' or @name='outer-lower_right-age-scale']").isEmpty())
    }
}
