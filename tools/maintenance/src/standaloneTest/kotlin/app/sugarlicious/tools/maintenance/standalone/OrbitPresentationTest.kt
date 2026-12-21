package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.BRUSHED_METAL
import app.sugarlicious.tools.maintenance.watchface.BRUSHED_METAL_TILT
import app.sugarlicious.tools.maintenance.watchface.SECONDS_CENTER_CONDITION
import app.sugarlicious.tools.maintenance.watchface.ULTRA_METALLIC_LIGHT
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.attrs
import app.sugarlicious.tools.maintenance.watchface.children
import app.sugarlicious.tools.maintenance.watchface.copy
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.one
import app.sugarlicious.tools.maintenance.watchface.parseXml
import app.sugarlicious.tools.maintenance.watchface.remove
import org.w3c.dom.Element
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrbitPresentationTest {
    private val resources = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces/orbit/src/main/res")
    private val face = parseXml(resources.resolve("raw/watchface.xml"))
    private val metallicMode = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
    private val accentColor = "[CONFIGURATION.normalAccent.0]"
    private val metallicRemainder = "#FF191919"
    private val customMode = "[CONFIGURATION.orbitDisplayMode] != \"normal\""
    private val gradientEnabled = "([CONFIGURATION.progressGradient] == \"TRUE\")"
    private val customGradient = "$gradientEnabled && !($metallicMode)"
    private val metallicGradient = "$gradientEnabled && ($metallicMode)"

    @Test fun graphAndItsTapAreaEndAboveTheCurvedSlots() {
        val scene = face.need("Scene")
        val graph = scene.need("ComplicationSlot[Complication/Group[@name='graph-mode-only']]")
        val policy = graph.need("DefaultProviderPolicy")
        assertTrue(policy.attr("primaryProvider").endsWith(".NativeOrbitLayeredGraphComplication"))
        assertTrue(policy.attr("secondaryProvider").endsWith(".NativeOrbitGraphComplication"))
        val panel = scene.need("Group[@name='dial']/Group[@name='upper-graph']/PartImage[@name='graph-panel']")
        val dimensions = listOf("x", "y", "width", "height")
        assertEquals(listOf("91", "91", "330", "153"), dimensions.map(panel::attr))
        val bottom = panel.attr("y").toInt() + panel.attr("height").toInt()
        for (arc in scene.all("ComplicationSlot[@slotId='4' or @slotId='5']/BoundingArc")) {
            assertTrue(
                arc.attr("centerY").toInt() - bottom >= 8,
                "The graph must leave a visible gap above each lower complication",
            )
        }
        assertEquals("$metallicMode ? #FF000000 : #FF101010", panel.need("Transform[@target='tintColor']").attr("value"))
        val mask = graph.need(".//PartImage[@renderMode='MASK']")
        val asset = panel.need("Image").attr("resource")
        assertEquals(asset, mask.need("Image").attr("resource"))
        val image = ImageIO.read(resources.resolve("drawable-nodpi/$asset.png").toFile())
        val bottomRow = image.height - 1
        val shoulder = image.width / 40

        fun alpha(x: Int, y: Int) = image.getRGB(x, y) ushr 24

        assertEquals(255, alpha(image.width / 2, bottomRow))
        for (x in listOf(shoulder, image.width - 1 - shoulder)) {
            assertEquals(255, alpha(x, bottomRow), "The graph is full width at the bottom corners")
            assertEquals(255, alpha(x, bottomRow - shoulder), "The graph is full width above the bottom corners")
            assertEquals(0, alpha(x, 0), "The upper arc still leaves the shoulders transparent")
        }
        val chartImages = graph.all(".//PartImage[Image[starts-with(@resource,'[COMPLICATION.')]]")
        val layouts =
            mapOf(
                "normal-graph-image" to (2 to 1),
                "custom-range-image" to (2 to 0),
                "normal-accent-guides" to (3 to 2),
                "normal-accent-dots" to (3 to 1),
                "custom-accent-range-image" to (3 to 0),
                "normal-layered-guides" to (4 to 3),
                "normal-layered-dots" to (4 to 2),
                "custom-layered-base" to (4 to 0),
                "custom-layered-range" to (4 to 1),
            )
        val packedImages = chartImages.filter { it.attr("name") in layouts }
        assertEquals(layouts.size, packedImages.size)
        val packedHeight = panel.attr("height").toInt()
        for (image in packedImages) {
            assertEquals(panel.attr("x"), image.attr("x"))
            assertEquals(panel.attr("width"), image.attr("width"))
            val (rows, selectedRow) = layouts.getValue(image.attr("name"))
            assertEquals(packedHeight * rows, image.attr("height").toInt())
            assertEquals(panel.attr("y").toInt() - selectedRow * packedHeight, image.attr("y").toInt())
        }
        val layered = graph.need(".//Compare[@expression='orbit_layered_normal']")
        val guideInk = layered.need("Group[@name='normal-graph-guide-ink']")
        assertEquals(accentColor, guideInk.need("Transform[@target='tintColor']").attr("value"))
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

    @Test fun graphTapClearsDeltaStepsAndTheHandsCenter() {
        val scene = face.need("Scene")
        val bounds = scene.need("ComplicationSlot[@slotId='18']/BoundingBox")
        val dimensions = listOf("x", "y", "width", "height")
        assertEquals(listOf("141", "139", "230", "89"), dimensions.map(bounds::attr))
        val targets = scene.all("Group[@name='native-graph-popup-tap']//PartDraw[Launch]")
        assertTrue(targets.isNotEmpty())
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
        val backing = dial.need("Group[@name='center-disc']//PartDraw/Arc")
        val track = dial.need("Group[@name='battery']//PartDraw[1]/Arc")
        for (coordinate in listOf("centerX", "centerY", "width", "height", "startAngle", "endAngle", "direction")) {
            assertEquals(track.attr(coordinate), backing.attr(coordinate), coordinate)
        }
        val backingStroke = backing.need("Stroke")
        val trackStroke = track.need("Stroke")
        assertEquals("ROUND", backingStroke.attr("cap"))
        assertEquals(8.0, backingStroke.attr("thickness").toDouble() - trackStroke.attr("thickness").toDouble(), 0.001)
    }

    @Test fun editorOffersOnlyMetallicAndNormalWithoutABackgroundSetting() {
        val settings = face.need("UserConfigurations")
        val mode = settings.need("ListConfiguration[@id='orbitDisplayMode']")
        assertEquals("normal", mode.attr("defaultValue"))
        val options = mode.all("ListOption")
        assertEquals(listOf("normal", "custom"), options.map { it.attr("id") })
        val strings = parseXml(resources.resolve("values/outer_progress.xml"))
        assertEquals(
            listOf("Metallic", "Normal"),
            options.map { option -> strings.need("string[@name='${option.attr("displayName")}']").textContent },
        )
        assertTrue(settings.all("*[@id='originalMetalBackground']").isEmpty())
        val background = face.need("Scene/Group[@name='original-metal-background']/Condition")
        assertEquals(listOf(BRUSHED_METAL, ULTRA_METALLIC_LIGHT), background.all("Compare/PartImage/Image").map { it.attr("resource") })
        assertEquals(metallicMode, background.need("Expressions/Expression").textContent)
        val custom = face.need("Scene/PartDraw[@name='custom-color-background']")
        assertEquals("$customMode ? 24 : 0", custom.need("Transform[@target='alpha']").attr("value"))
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
        assertEquals(primary.attr("defaultValue"), accent.attr("defaultValue"))
        val strongColors = primary.all("ColorOption").associate { it.attr("id") to it.attr("colors").split(" ").last() }
        val metallicColors = accent.all("ColorOption").associate { it.attr("id") to it.attr("colors") }
        assertEquals(listOf("74", "70", "7", "72", "18", "26", "58", "34", "36", "39", "40", "sage", "999"), metallicColors.keys.toList())
        assertEquals(strongColors.filterKeys { it in metallicColors } + ("sage" to "#FFCCE4DF"), metallicColors)
        assertEquals("#FFB7F297", metallicColors["72"])
        assertEquals("#FFFF5F0D", metallicColors["70"])
        val seconds = face.all("Scene/Group[@name='hands']//Group[starts-with(@name,'seconds-motion-') and (AnalogClock/SecondHand or $SECONDS_CENTER_CONDITION)]")
        assertEquals(24, seconds.size)
        for (hand in seconds) {
            val secondsColor =
                when (hand.attr("name").split("-")[4]) {
                    "0" -> "#FFFFFFFF"
                    "1" -> "$metallicMode ? $accentColor : [REFERENCE.orbitTertiary1]"
                    "2" -> "#FFFF4040"
                    else -> error("Unknown seconds color: ${hand.attr("name")}")
                }
            assertEquals(secondsColor, hand.need("Transform[@target='tintColor']").attr("value"))
            val artwork = hand.one(SECONDS_CENTER_CONDITION)
            val layers = artwork?.all("Compare/Group | Default/Group") ?: listOf(hand)
            for (layer in layers) {
                val shadow = layer.need("Group[@name='native-second-hand-shadow']")
                val resource = layer.need("AnalogClock/SecondHand").attr("resource")
                assertEquals("${resource}_shadow", shadow.need("AnalogClock/SecondHand").attr("resource"))
                assertEquals("0", shadow.need("Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
            }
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
        val transparentHands = hands.need(".//Group[@name='hands-1']")
        val standardHands = hands.need(".//Group[@name='hands-0']")
        val sharedLayers = "*[not(@name='hour-minute-color' or starts-with(@name,'hands-ultra_'))]"
        val standardLayers = standardHands.all(sharedLayers)
        val transparentLayers = transparentHands.all(sharedLayers)
        assertEquals(transparentLayers.map { it.tagName }, standardLayers.map { it.tagName })
        for ((standard, transparent) in standardLayers.zip(transparentLayers)) {
            if (standard.tagName != "Condition") assertSameCenterArtwork(standard, transparent)
        }
        val ambient = face.need("Scene/Group[@name='ambient-native-clock']/Condition")
        val standardAmbient = ambient.all("Compare[@expression='hands_0']/PartImage")
        val transparentAmbient = ambient.all("Compare[@expression='hands_1']/PartImage")
        assertEquals(2, standardAmbient.size)
        assertEquals(2, transparentAmbient.size)
        for ((standard, transparent) in standardAmbient.zip(transparentAmbient)) {
            assertSameCenterArtwork(standard, transparent)
        }
    }

    private fun assertSameCenterArtwork(standard: Element, transparent: Element) {
        val standardArtwork = standard.copy()
        val transparentArtwork = transparent.copy()
        if (transparent.attr("name") in setOf("transparent-center-black", "transparent-second-hand-black-dot")) {
            standardArtwork.one("Transform[@target='alpha']")?.remove()
            transparentArtwork.one("Transform[@target='alpha']")?.remove()
        }
        assertTrue(standardArtwork.isEqualNode(transparentArtwork))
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
                listOf("0", "15", "1", "2", "3", "ultra_progress", "ultra_analog"),
                settings.all("ListConfiguration[@id='$handSetting']/ListOption").map { it.attr("id") },
            )
            assertEquals("TRUE", settings.need("BooleanConfiguration[@id='hourMinuteColor']").attr("defaultValue"))
            if (module == "apex") {
                val accent = document.need("Scene/PartDraw[@name='apexHandSetTwoFill']/Transform").attr("value")
                assertEquals(
                    "[CONFIGURATION.complicationColorStyle] == \"metallic\" ? [CONFIGURATION.metallicAccent.0] : " +
                        "([CONFIGURATION.complicationColorStyle] == \"black\" ? [CONFIGURATION.blackAccent.0] : " +
                        "([CONFIGURATION.complicationColorStyle] == \"normal\" ? [REFERENCE.apexSolidSurface] : [CONFIGURATION.materialAccent.2]))",
                    accent,
                )
            } else {
                assertEquals(palette, settings.all("ColorConfiguration[@id='normalAccent']/ColorOption").map { it.attr("colors") })
            }
            val choice = document.need(".//Condition[Expressions/Expression[@name='metallic_hand_fill']]")
            assertEquals(
                "[CONFIGURATION.$handSetting] == \"15\" && [CONFIGURATION.hourMinuteColor] == \"TRUE\"",
                choice.need("Expressions/Expression").textContent,
            )
            for ((tag, resource) in mapOf("HourHand" to "hour_hand_transparent", "MinuteHand" to "minute_hand_transparent")) {
                assertEquals(resource, choice.need("Default/AnalogClock/$tag").attr("resource"))
                val layers = choice.all("Compare/AnalogClock/$tag")
                assertEquals(listOf(resource, "${resource}_metallic_fill"), layers.map { it.attr("resource") })
                val fillColor = if (module == "orbit") "[REFERENCE.orbitPrimary2]" else "[REFERENCE.apexHandSetTwoFill]"
                assertEquals(fillColor, layers.last().attr("tintColor"))
            }
            assertTrue(choice.all(".//SecondHand").isEmpty())
        }
    }

    @Test fun allOrbitHandSetsFollowTheModeWhenHandColorIsEnabled() {
        val strongColor = face.need("Scene//PartDraw[Reference[@name='orbitPrimary2']]")
        assertEquals(
            "$customMode ? [CONFIGURATION.primary.2] : $accentColor",
            strongColor.need("Transform[@target='tintColor']").attr("value"),
        )
        val layers = face.all("Scene/Group[@name='hands']//Group[@name='hour-minute-color']")
        assertEquals(4, layers.size)
        for (layer in layers) {
            val fill = layer.need("PartDraw[@name='hour-minute-color-fill']")
            val switch = "[CONFIGURATION.hourMinuteColor] == \"TRUE\""
            val condition = if (layer.all("Condition/Expressions/Expression[@name='metallic_hand_fill']").isEmpty()) switch else "$switch && [CONFIGURATION.apexHands] != \"15\""
            assertEquals(
                "($condition) ? [REFERENCE.orbitPrimary2] : #FFFFFFFF",
                fill.need("Rectangle/Fill/Transform[@target='color']").attr("value"),
            )
            assertEquals("MODULATE", fill.attr("blendMode"))
            assertTrue(layer.all(".//SecondHand").isEmpty())
        }
    }

    @Test fun metallicBackgroundKeepsTheSelectedSwatchAndSoftensLightingOnColors() {
        val settings = face.need("UserConfigurations")
        val accent = settings.need("ColorConfiguration[@id='normalAccent']")
        val background = settings.need("ColorConfiguration[@id='metallicBackground']")
        val accents = accent.all("ColorOption").associate { it.attr("id") to it.attr("colors") }
        val backgrounds = background.all("ColorOption").associate { it.attr("id") to it.attr("colors") }
        assertEquals("gray", background.attr("defaultValue"))
        assertEquals(mapOf("gray" to "#FF808080", "sage" to "#FF729789") + accents.filterKeys { it != "999" && it != "sage" }, backgrounds)
        assertEquals("gray", backgrounds.keys.last())
        val layer = face.need("Scene/Group[@name='original-metal-background']/Condition/Compare/PartDraw[@name='metallic-background-color']")
        val base = layer.previousSibling as org.w3c.dom.Element
        val texture = layer.nextSibling as org.w3c.dom.Element
        assertEquals("metallic-background-base", base.attr("name"))
        assertEquals("#FF2A2A2A", base.need("Ellipse/Fill").attr("color"))
        assertEquals(BRUSHED_METAL, texture.need("Image").attr("resource"))
        assertTrue(layer.attr("blendMode").isEmpty())
        assertTrue(texture.attr("blendMode").isEmpty())
        assertEquals("[CONFIGURATION.metallicBackground.0]", layer.need("Ellipse/Fill").attr("color"))
        assertEquals("[CONFIGURATION.metallicBackground.0] == #FF808080 ? 0 : 144", layer.need("Transform[@target='alpha']").attr("value"))
        assertEquals("[CONFIGURATION.metallicBackground.0] == #FF808080 ? 255 : 147", texture.need("Transform[@target='alpha']").attr("value"))
    }

    @Test fun metallicLightMovesAcrossTheDialAndClippedSurfacesBelowTheirContent() {
        val scene = face.need("Scene")
        val background = scene.need("Group[@name='original-metal-background']/Condition/Compare")
        val graph = scene.need("Group[@name='dial']/Group[@name='upper-graph']")
        val graphLight = graph.need("Group[@name='metallic-graph-light']")
        val graphMask = graphLight.need("PartImage[@renderMode='MASK']")
        val panel = graph.need("PartImage[@name='graph-panel']")
        assertEquals(panel.need("Image").attrs(), graphMask.need("Image").attrs())
        for (attribute in listOf("x", "y", "width", "height")) {
            assertEquals(panel.attr(attribute), graphMask.attr(attribute))
        }
        assertEquals(panel, graphLight.previousSibling)
        val sceneLayers = scene.children()
        val dial = scene.need("Group[@name='dial']")
        assertTrue(sceneLayers.indexOf(dial) < sceneLayers.indexOf(scene.need("ComplicationSlot[@slotId='18']")))

        val slots = scene.all("ComplicationSlot[@slotId='3' or @slotId='4' or @slotId='5']")
        val complicationLights =
            slots.flatMap { slot ->
                assertTrue(slot.all("Complication[@type='EMPTY']/Group[@name='metallic-complication-light']").isEmpty())
                slot.all("Complication[@type!='EMPTY']").map { complication ->
                    val light = complication.need("Group[@name='metallic-complication-light']")
                    val backing = complication.need("*[1]")
                    val shape = if (backing.tagName == "Group") backing.need("PartDraw") else backing
                    val original = shape.need("Ellipse | Arc")
                    val mask = light.need("PartDraw[@renderMode='MASK']/" + original.tagName)
                    assertEquals(backing, light.previousSibling)
                    assertEquals(original.attrs(), mask.attrs())
                    light
                }
            }

        val dialLight = background.need("PartImage[@name='$ULTRA_METALLIC_LIGHT']")
        assertEquals(BRUSHED_METAL_TILT, dialLight.need("Gyro").attr("angle"))
        val graphAlpha = graphLight.need("PartImage[@name='$ULTRA_METALLIC_LIGHT']").attr("alpha").toInt()
        val complicationAlpha =
            complicationLights
                .first()
                .need("PartImage[@name='$ULTRA_METALLIC_LIGHT']")
                .attr("alpha")
                .toInt()
        assertTrue(graphAlpha < complicationAlpha)
        for (surface in complicationLights + graphLight) {
            assertEquals("$metallicMode ? 255 : 0", surface.need("Transform[@target='alpha']").attr("value"))
            assertEquals("0", surface.need("Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
            if (surface.one("PartDraw[@renderMode='MASK']/Arc") != null) {
                assertCurvedMetallicFinish(surface)
            } else {
                val tint = surface.need("PartDraw[@name='metallic-surface-tint']")
                val tintAlpha = if (surface == graphLight) 20 else 72
                assertEquals("[CONFIGURATION.metallicBackground.0]", tint.need("Rectangle/Fill").attr("color"))
                assertEquals(
                    "[CONFIGURATION.metallicBackground.0] == #FF808080 ? 0 : $tintAlpha",
                    tint.need("Transform[@target='alpha']").attr("value"),
                )
            }
            val reflection = surface.need("PartImage[@name='$ULTRA_METALLIC_LIGHT']")
            assertEquals(BRUSHED_METAL_TILT, reflection.need("Gyro").attr("angle"))
            assertEquals(dialLight.need("Image").attrs(), reflection.need("Image").attrs())
            for (attribute in listOf("x", "y", "width", "height", "pivotX", "pivotY")) {
                assertEquals(dialLight.attr(attribute), reflection.attr(attribute))
            }
        }
    }

    private fun assertCurvedMetallicFinish(surface: Element) {
        assertTrue(surface.all("PartDraw[@name='metallic-surface-tint']").isEmpty())
        val fill = surface.need("PartDraw/Rectangle/Fill")
        val color = fill.need("Transform[@target='color']").attr("value")
        val palette = face.need("UserConfigurations/ColorConfiguration[@id='metallicBackground']")
        assertEquals("#FF000000", fill.attr("color"))
        for ((id, base) in mapOf("72" to "#FF171D03", "sage" to "#FF25332D", "70" to "#FF792100")) {
            val swatch = palette.need("ColorOption[@id='$id']").attr("colors")
            assertContains(color, "[CONFIGURATION.metallicBackground.0] == $swatch ? $base")
        }
        assertEquals("44", surface.need("PartImage[@name='$BRUSHED_METAL']").attr("alpha"))
        assertEquals("75", surface.need("PartImage[@name='$ULTRA_METALLIC_LIGHT']").attr("alpha"))
    }

    @Test fun metallicTextureKeepsNeutralDepthAndSubtleContinuousColorReflections() {
        val image = ImageIO.read(resources.resolve("drawable-nodpi/$BRUSHED_METAL.png").toFile())
        val center = image.width / 2

        fun channelAt(x: Int, y: Int, swatch: Int, channel: Int): Double {
            val pixel = image.getRGB(x, y)
            val accent = swatch shr channel and 255
            val base = if (swatch == 0x808080) 42.0 else (42 * 111 + accent * 144) / 255.0
            val lighting = (pixel ushr 24) / 255.0 * if (swatch == 0x808080) 1.0 else 147.0 / 255
            val reflection = pixel shr channel and 255
            return base * (1 - lighting) + reflection * lighting
        }

        fun band(angle: Int, swatch: Int, channel: Int): Double {
            val radians = Math.toRadians(angle.toDouble())
            val colors =
                (160..216)
                    .map { radius ->
                        val x = center + (radius * cos(radians)).roundToInt()
                        val y = center + (radius * sin(radians)).roundToInt()
                        channelAt(x, y, swatch, channel)
                    }.sorted()
            return colors[colors.size / 2]
        }

        val neutral = 0x808080
        val peak = band(0, neutral, 0)
        val shade = band(90, neutral, 0)
        assertTrue(peak in 44.0..51.0 && shade in 16.0..21.0)
        assertTrue(shade / peak in 0.34..0.45)

        // The soft shoulder changes throughout the arc and does not jump from a plateau.
        val profile = (15..75 step 15).map { band(it, neutral, 0) }
        assertTrue(profile.zipWithNext().all { (light, dark) -> light - dark in 2.0..12.0 })
        val brushed = (160..200).map { channelAt(center + it, center, neutral, 0) }
        assertTrue(brushed.max() - brushed.min() in 4.0..16.0)

        for (swatch in listOf(0xFF5F0D, 0x729789, 0x8E5BFF)) {
            fun luma(angle: Int) = 0.2126 * band(angle, swatch, 16) + 0.7152 * band(angle, swatch, 8) + 0.0722 * band(angle, swatch, 0)
            assertTrue(luma(90) / luma(0) in 0.60..0.74, "Swatch ${swatch.toString(16)} should remain visible in shade")
            val channelOrder = listOf(0, 8, 16).sortedBy { swatch shr it and 255 }
            for (angle in listOf(0, 90)) assertEquals(channelOrder, listOf(0, 8, 16).sortedBy { band(angle, swatch, it) })
        }
    }

    @Test fun curvedShortTextIconsLeadTheArcAndUseTheComplicationImage() {
        for (slotId in listOf("4", "5")) {
            val complication = face.need("Scene/ComplicationSlot[@slotId='$slotId']/Complication[@type='SHORT_TEXT']")
            val content = complication.need("Condition/Compare/Group[@name='centered-curved-complication-content']")
            val withIcon = content.need("Condition[Expressions/Expression[@name='delta_signal_loss']]/Default/PartText/TextCircular")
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
            assertContains(backing.need("Transform[@target='tintColor']").attr("value"), "#FF000000")
        }
    }

    @Test fun metallicProgressUsesOpaqueBlackTracksAndOneSolidAccent() {
        val scene = face.need("Scene")
        val track = scene.need("Group[@name='outer-upper_left-available-track']/PartDraw[@name='progress-track']")
        assertContains(track.need("Transform[@target='alpha']").attr("value"), "? 255 : 77")
        assertContains(track.need("Arc/Stroke/Transform[@target='color']").attr("value"), "#FF000000")
        val gap = scene.need("ComplicationSlot[@slotId='7']/Complication[@type='RANGED_VALUE']//Group[@name='outer-upper_right-gap']")
        assertContains(gap.need("PartDraw[@name='filled-progress']/Arc/Stroke/Transform[@target='color']").attr("value"), accentColor)
        assertContains(gap.need("PartDraw[@name='filled-progress-local-gradient']/Transform[@target='alpha']").attr("value"), customGradient)
        val steps = gap.need("ancestor::Complication")
        assertEquals("#FF000000", scene.need("PartDraw[@name='metallic-outer-progress-frames']/Arc[@startAngle='19']/Stroke").attr("color"))
        val caption = steps.need("Condition[Expressions/Expression[@name='delta_signal_loss']]/Default/PartText//Font")
        assertEquals("[REFERENCE.orbitOuterTextInk]", caption.attr("color"))
        assertEquals("$metallicMode ? #FFFFFFFF : [REFERENCE.orbitSecondary0]", scene.need("PartDraw[@name='orbitOuterTextInk']/Transform[@target='tintColor']").attr("value"))
        assertEquals(
            "$metallicMode ? $accentColor : [REFERENCE.orbitSecondary0]",
            steps.need("Group[@name='step-icon-theme-ink']//Fill/Transform[@target='color']").attr("value"),
        )
    }

    @Test fun grayMetallicUsesBrightOrangeWhiteTextAndAGrayLowerLeftTrack() {
        val scene = face.need("Scene")

        fun assertGrayValue(path: String, value: String) {
            assertTrue(scene.need(path).attr("value").startsWith("$metallicMode ? $value :"), path)
        }

        assertEquals("$metallicMode ? $accentColor : [REFERENCE.orbitSecondary0]", scene.need("PartDraw[@name='orbitMetalInk']/Transform[@target='tintColor']").attr("value"))
        for (reference in listOf("orbitMinuteInk", "orbitOuterTextInk")) {
            assertTrue(scene.need("PartDraw[@name='$reference']/Transform[@target='tintColor']").attr("value").startsWith("$metallicMode ? #FFFFFFFF :"))
        }
        val battery = "Group[@name='dial']/Group[@name='battery']//Group[@name='battery-progress-fill']/PartDraw[1]"
        assertTrue(scene.need("$battery/Arc/Stroke/Transform[@target='color']").attr("value").startsWith("$metallicMode ? $accentColor : [REFERENCE.orbitSecondary2]"))
        val steps = "ComplicationSlot[@slotId='7']/Complication[@type='RANGED_VALUE']"
        assertGrayValue("$steps/Group[@name='step-icon-theme-ink']//Fill/Transform[@target='color']", accentColor)
        assertGrayValue("$steps//Group[@name='outer-upper_right-ticks']/PartDraw[@name='tick-0']//Stroke/Transform[@target='color']", accentColor)
        val dial = scene.need("Group[@name='dial']")
        assertTrue(dial.all("Group[@name='minute-markers']//Stroke").all { it.attr("color") == "[REFERENCE.orbitMinuteInk]" })
        for (index in dial.all("Group[@name='indices']//PartImage[@name='hour-indices']")) {
            assertTrue(index.need("Transform[@target='tintColor']").attr("value").startsWith("$metallicMode ? #FFFFFFFF :"))
        }
        for (font in scene.all(".//Font[not(ancestor::Group[@name='date-capsule'])]")) {
            if (font.attr("color") != "[REFERENCE.orbitOuterTextInk]") {
                assertTrue(font.need("Transform[@target='color']").attr("value").startsWith("$metallicMode ? #FFFFFFFF :"))
            }
        }
        for ((slotId, textCount) in mapOf("3" to 7, "4" to 4, "5" to 4)) {
            val slot = scene.need("ComplicationSlot[@slotId='$slotId']")
            val texts = slot.all("Complication//PartText[not(ancestor::Compare[@expression='delta_signal_loss'])]//Font")
            assertEquals(textCount, texts.size)
            for (text in texts) {
                assertTrue(text.need("Transform[@target='color']").attr("value").startsWith("$metallicMode ? #FFFFFFFF :"))
            }
        }
        for (track in listOf("round-track", "round-goal-track")) {
            val base = "ComplicationSlot[@slotId='3']/Complication/Group[@name='$track']"
            assertEquals("$metallicMode ? #FFFFFFFF : [REFERENCE.orbitPrimary1]", scene.need("$base/Transform[@target='tintColor']").attr("value"))
            assertEquals(
                "$metallicMode ? $metallicRemainder : #FF505050",
                scene.need("$base/PartDraw/Arc/Stroke/Transform[@target='color']").attr("value"),
            )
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

    @Test fun outerProgressStylesUseTheSameFrameAndContrastingNormalColors() {
        val scene = face.need("Scene")
        val tickRails =
            scene.all("Group[contains(@name,'-available-track')]/PartDraw[@name='progress-track']") +
                scene.all("ComplicationSlot[@slotId='7']//Group[contains(@name,'-ticks')]/PartDraw[@name='progress-track']")
        assertEquals(4, tickRails.size)
        for (rail in tickRails) {
            assertTrue(rail.need("Arc/Stroke/Transform[@target='color']").attr("value").startsWith("$metallicMode ? #FF000000 :"))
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
                    assertTrue(style.all("Transform[@target='alpha']").isEmpty())
                    val kind = style.attr("name").substringAfterLast('-')
                    val gate = style.need("ancestor::Condition[1]/Expressions/Expression").textContent
                    assertContains(gate, "[CONFIGURATION.outer_progress_$position] == \"$kind\"")
                }
                val indicator = art.need(".//Group[contains(@name,'-indicator')]/PartDraw[contains(@name,'value-indicator')]/Ellipse")
                val stroke = track.need("Stroke")
                assertEquals("#FF000000", stroke.attr("color"))
                assertEquals(indicator.attr("width").toDouble() + indicator.need("Stroke").attr("thickness").toDouble(), stroke.attr("thickness").toDouble(), 0.001)
                for (paint in art.all(".//Group[contains(@name,'-gap') or contains(@name,'-indicator')]/PartDraw[@name='filled-progress' or @name='full-progress-bar']/Arc")) {
                    assertEquals(track.attrs(), paint.attrs())
                    val barStroke = paint.need("Stroke")
                    assertEquals(stroke.attr("cap"), barStroke.attr("cap"))
                    assertEquals(3.482, (stroke.attr("thickness").toDouble() - barStroke.attr("thickness").toDouble()) / 2, 0.001)
                    val color = barStroke.need("Transform[@target='color']").attr("value")
                    assertContains(color, accentColor)
                    assertContains(color, "[REFERENCE.orbitSecondary2]")
                }
                val remainders = art.all(".//Group[contains(@name,'-gap')]/PartDraw[starts-with(@name,'remain') or @name='zero-track']/Arc/Stroke")
                assertTrue(remainders.isNotEmpty())
                for (paint in remainders) {
                    assertEquals("$metallicMode ? $metallicRemainder : [REFERENCE.orbitSecondary1]", paint.need("Transform[@target='color']").attr("value"))
                    assertContains(paint.need("ancestor::PartDraw/Transform[@target='alpha']").attr("value"), "$metallicMode ? 255 : 77")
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
                        "-tick-" in name || name.startsWith("tick-") -> {
                            assertContains(alpha, "[CONFIGURATION.progressGradient] == \"TRUE\"")
                            assertContains(overlay.need("Line/Stroke/Transform[@target='color']").attr("value"), metallicMode)
                        }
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
        assertEquals("$metallicMode ? 255 : 60", batteryTrack.need("Transform[@target='alpha']").attr("value"))
        assertEquals("$metallicMode ? $metallicRemainder : [REFERENCE.orbitSecondary0]", batteryTrack.need("Arc/Stroke/Transform[@target='color']").attr("value"))
        val batteryFill = dial.need("Group[@name='battery']//Group[@name='battery-progress-fill']")
        assertEquals("255", batteryFill.attr("alpha"))
        val date = dial.need("Group[@name='indices']/Group[@name='date-capsule']")
        assertEquals("$metallicMode ? 255 : 55", date.need("PartDraw/Transform[@target='alpha']").attr("value"))
        assertEquals("$metallicMode ? #FF000000 : [REFERENCE.orbitSecondary1]", date.need("PartDraw/RoundRectangle/Fill/Transform[@target='color']").attr("value"))
        assertEquals("$metallicMode ? #FFFFFFFF : [REFERENCE.orbitTertiary0]", date.need("PartText//Font/Transform[@target='color']").attr("value"))
        assertEquals("#FF000000", date.need("PartDraw/RoundRectangle/Fill").attr("color"))
        assertEquals("#FFFFFFFF", date.need("PartText//Font").attr("color"))
        assertTrue(date.all("PartDraw/RoundRectangle/Stroke").isEmpty())
    }

    @Test fun bothModesUseTheSameReadableInactiveTicksAndFullLengthActiveTicks() {
        val scene = face.need("Scene")
        val ticks = scene.all("ComplicationSlot/Complication//Group[contains(@name,'-ticks')]/PartDraw[Line and not(contains(@name,'-gradient'))]")
        assertEquals(70, ticks.size)
        for (tick in ticks) {
            val alpha = tick.need("Transform[@target='alpha']").attr("value")
            assertContains(alpha, "255 : 77")
            assertTrue("[CONFIGURATION.orbitDisplayMode]" !in alpha)
            val line = tick.need("Line")
            val paint = line.need("Stroke/Transform[@target='color']").attr("value")
            assertEquals("$metallicMode ? $accentColor : (($alpha) == 255 ? [REFERENCE.orbitSecondary2] : [REFERENCE.orbitSecondary0])", paint)

            fun startWhenInactive(axis: String): Double {
                val value = line.all("Transform[@target='start$axis']").single().attr("value")
                assertTrue(value.startsWith("($alpha) == 77 ?"))
                assertEquals(line.attr("start$axis"), value.substringAfterLast(" : ").trimEnd(')'))
                return value.substringAfter(") == 77 ? ").substringBefore(" : ").toDouble()
            }

            val dx = line.attr("endX").toDouble() - startWhenInactive("X")
            val dy = line.attr("endY").toDouble() - startWhenInactive("Y")
            val inactiveLength = kotlin.math.hypot(dx, dy)
            val activeDx = line.attr("endX").toDouble() - line.attr("startX").toDouble()
            val activeDy = line.attr("endY").toDouble() - line.attr("startY").toDouble()
            assertEquals(10.0, inactiveLength, 0.001)
            assertTrue(inactiveLength < kotlin.math.hypot(activeDx, activeDy))
        }
        assertTrue(scene.all("Group[@name='outer-upper_left-delta-scale' or @name='outer-lower_right-age-scale']").isEmpty())
    }
}
