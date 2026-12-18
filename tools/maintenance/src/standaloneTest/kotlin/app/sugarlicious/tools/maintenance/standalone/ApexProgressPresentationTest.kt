package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.ACCENT_ENABLED
import app.sugarlicious.tools.maintenance.watchface.APEX_AMOLED_SAGE
import app.sugarlicious.tools.maintenance.watchface.APEX_INDIVIDUAL_COLORS
import app.sugarlicious.tools.maintenance.watchface.APEX_LIGHT_MIDDLE_PROGRESS
import app.sugarlicious.tools.maintenance.watchface.APEX_MIDDLE_WHITE_TEXT
import app.sugarlicious.tools.maintenance.watchface.APEX_NORMAL_STYLE
import app.sugarlicious.tools.maintenance.watchface.GRAPH_OUTLINE
import app.sugarlicious.tools.maintenance.watchface.GRAPH_USES_PALETTE
import app.sugarlicious.tools.maintenance.watchface.APEX_BUILT_IN_PALETTE
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTLINE_ALPHA
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTLINE_THICKNESS
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTLINE_TINT
import app.sugarlicious.tools.maintenance.watchface.EDITOR_ACCENT
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.complicationArtwork
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.parseXml
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApexProgressPresentationTest {
    private val resources = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces/apex/src/main/res")
    private val face get() = parseXml(resources.resolve("raw/watchface.xml"))

    @Test fun `normal weather icons use the provider pixels in every short text slot`() {
        val face = face
        val palettes = face.all("Scene/ComplicationSlot/Complication[@type='SHORT_TEXT']//Group[@name='apex-normal-palette']")
        assertEquals(7, palettes.size)
        for (palette in palettes) {
            val weather = palette.need("Condition[Expressions/Expression[@name='apex_weather_provider_icon']]")
            val gate = weather.need("Expressions/Expression").textContent
            for (label in listOf("Wetter", "Weather", "°", "°C", "°F")) {
                assertContains(gate, "\"$label\"")
            }
            val weatherAccent = weather.need("Compare/Condition")
            val weatherIcon = weatherAccent.need("Default/PartImage")
            val tintedIcon = weatherAccent.need("Compare/PartImage")
            val regularIcon = weather.need("Default/PartImage")
            assertEquals(ACCENT_ENABLED, weatherAccent.need("Expressions/Expression").textContent)
            assertEquals(EDITOR_ACCENT, tintedIcon.attr("tintColor"))
            for (icon in listOf(weatherIcon, tintedIcon, regularIcon)) {
                assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE]", icon.need("Image").attr("resource"))
            }
            assertEquals(
                regularIcon.all("Variant[@mode='AMBIENT']").map { it.attr("value") },
                weatherIcon.all("Variant[@mode='AMBIENT']").map { it.attr("value") },
            )
            assertTrue(weatherIcon.attr("tintColor").isEmpty())
            assertTrue(weatherIcon.all("Transform[@target='tintColor']").isEmpty())
            assertTrue("WEATHER.CONDITION" !in regularIcon.need("Transform[@target='tintColor']").attr("value"))
        }
        val custom = face.all("Scene/ComplicationSlot/Complication[@type='SHORT_TEXT']//Group[@name='apex-user-palette']")
        assertEquals(7, custom.size)
        for (palette in custom) {
            assertTrue(palette.all(".//Expression[@name='apex_weather_provider_icon']").isEmpty())
        }
    }

    @Test fun `both side outlines fit their clipping oval in every dial layout`() {
        val face = face
        val pivot = face.attr("width").toDouble() / 2
        val slots = face.all("Scene/ComplicationSlot[@slotId='4' or @slotId='5']")
        assertEquals(2, slots.size)
        for (slot in slots) {
            val oval = slot.need("BoundingOval")
            val clipRadius = oval.attr("width").toDouble() / 2
            assertEquals(oval.attr("width"), oval.attr("height"))
            val clipX = slot.attr("x").toDouble() + oval.attr("x").toDouble() + clipRadius
            val clipY = slot.attr("y").toDouble() + oval.attr("y").toDouble() + clipRadius
            val outlines = slot.all(".//PartDraw[@name='apex-inner-outline']/Arc")
            assertEquals(4, outlines.size)
            for (outline in outlines) {
                val origin = outline.need("ancestor::Group[@name='complication-origin']")
                val inset = outline.need("ancestor::Group[@name='inset-complication']/Transform[@target='scaleX']").attr("value")
                val scales = inset.substringAfter("? ").split(" : ").map(String::toDouble)
                val x = origin.attr("x").toDouble() + outline.attr("centerX").toDouble()
                val y = origin.attr("y").toDouble() + outline.attr("centerY").toDouble()
                val outlineRadius = (outline.attr("width").toDouble() + outline.need("Stroke").attr("thickness").toDouble()) / 2
                for (scale in scales) {
                    val dx = pivot + (x - pivot) * scale - clipX
                    val dy = pivot + (y - pivot) * scale - clipY
                    assertTrue(hypot(dx, dy) + outlineRadius * scale < clipRadius, "slot ${slot.attr("slotId")}, scale $scale")
                }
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
        val pattern = face.need("Scene//Group[@name='background-web']/PartDraw/Ellipse[last()]")
        val patternRadius = pattern.attr("width").toDouble() / 2
        val center = pattern.attr("x").toDouble() + patternRadius
        val firstCenterPixel = (0 until image.height).first { image.getRGB(image.width / 2, it) ushr 24 >= 128 }
        val visibleTop = mask.attr("y").toDouble() + firstCenterPixel / 2.0
        val outset = pattern.attr("y").toDouble() - visibleTop
        val radius = patternRadius + outset
        assertEquals(7.0, outset)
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
            assertEquals(4, arcs.size)
            for (arc in arcs) {
                val origin = arc.need("ancestor::Group[@name='complication-origin']")
                val diameter = backing.attr("width").toDouble()
                assertEquals(backing.attr("x").toDouble() + diameter / 2, origin.attr("x").toDouble() + arc.attr("centerX").toDouble(), .001)
                assertEquals(backing.attr("y").toDouble() + diameter / 2, origin.attr("y").toDouble() + arc.attr("centerY").toDouble(), .001)
                val stroke = arc.need("Stroke")
                val thickness = stroke.attr("thickness").toDouble()
                assertEquals(diameter, arc.attr("width").toDouble() + thickness, .001)
                assertEquals(diameter, arc.attr("height").toDouble() + thickness, .001)
                assertEquals(APEX_OUTLINE_THICKNESS, stroke.attr("thickness").toInt())
                assertEquals(APEX_OUTLINE_TINT, stroke.need("Transform").attr("value"))
            }
        }
    }

    @Test fun `the graph contour stays above the graph and its dark backing`() {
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
        assertTrue(scene.indexOf(backingGroup) < scene.indexOf(graphSlot))
        assertTrue(scene.indexOf(graphSlot) < scene.indexOf(outlineGroup))
        assertTrue(scene.indexOf(outlineGroup) < scene.indexOf(face.need("Scene/Group[@name='inset-dial-decoration']")))
        assertEquals("#FF000000", backing.attr("tintColor"))
        assertEquals(APEX_OUTLINE_ALPHA, outline.attr("alpha").toInt())
        val image = ImageIO.read(resources.resolve("drawable-nodpi/apex_graph_panel_outline.png").toFile())
        val mask = ImageIO.read(resources.resolve("drawable-nodpi/apex_graph_panel.png").toFile())
        val x = image.width / 2
        val firstMask = (0..15).first { mask.getRGB(x, it) ushr 24 >= 128 }
        val firstStroke = (0..15).first { image.getRGB(x, it) ushr 24 >= 128 }
        assertEquals(firstMask, firstStroke)
        val upperStroke = (0..15).sumOf { image.getRGB(x, it) ushr 24 } / 255.0
        assertEquals(6.0, upperStroke, 0.02)
        val lowerStroke = (image.height - 16 until image.height).sumOf { image.getRGB(x, it) ushr 24 } / 255.0
        assertEquals(6.0, lowerStroke, 0.02)
    }

    @Test fun `the graph tints both out-of-range bands and keeps in-range dots white`() {
        val graph = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']")
        val colors = face.need("Scene/PartDraw[@name='apexGraphRangeInk']/Transform[@target='tintColor']").attr("value")
        assertTrue("complicationColorStyle" in colors)
        assertTrue(Regex("#FF[0-9A-F]{6}").findAll(colors).map { it.value }.toSet().size > 15)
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

    @Test fun `the graph and the bottom complication have the same clearance to the sides`() {
        val face = face
        val backings = face.all("Scene//PartDraw[@name='erase-baked-circles']/Ellipse")
        val lower = backings.last()
        val lowerRadius = lower.attr("width").toDouble() / 2
        val lowerX = lower.attr("x").toDouble() + lowerRadius
        val lowerY = lower.attr("y").toDouble() + lowerRadius
        val graph = face.need("Scene/ComplicationSlot[@slotId='7']/BoundingBox")
        val graphBottom = graph.attr("y").toDouble() + graph.attr("height").toDouble()
        for (side in backings.dropLast(1)) {
            val radius = side.attr("width").toDouble() / 2
            val centerX = side.attr("x").toDouble() + radius
            val top = side.attr("y").toDouble()
            val toLower = hypot(lowerX - centerX, lowerY - (top + radius)) - lowerRadius - radius
            assertEquals(toLower, top - graphBottom, .5)
        }
    }

    @Test fun `delta ticks extend evenly from a short center and highlight signed zero`() {
        val inactive = face.need("Scene//Group[@name='outer-upper_left-delta-scale']")
        val inactiveMarkers = inactive.all("PartDraw[Line]")
        assertEquals(13, inactiveMarkers.size)
        inactiveMarkers.forEach { assertEquals(10.24, length(it), 0.001) }
        val groups = face.all("Scene/ComplicationSlot[@slotId='10']//Group[starts-with(@name,'outer-upper_left') and PartDraw/Line]")
        assertEquals(4, groups.size)
        for (group in groups) {
            val markers = (0..12).map { group.need("PartDraw[@name='delta-tick-$it']") }
            val lengths = markers.map(::length)
            assertEquals(11.74, lengths[6], 0.001)
            assertEquals(lengths[6], lengths[7], 0.001)
            assertEquals(18.396, lengths.last(), 0.001)
            val increment = (lengths.last() - lengths[7]) / 5
            for (step in 1..6) {
                assertEquals(lengths[6 - step], lengths[6 + step], 0.001)
                assertEquals(lengths[7] + (step - 1) * increment, lengths[6 + step], 0.001)
            }
            val zero = group.need("PartDraw[@name='delta-zero-highlight']")
            assertEquals(10.24, length(zero), 0.001)
            assertTrue(zero.need("Transform[@target='alpha']").attr("value").endsWith("== 0 ? 255 : 0"))
            assertTrue(markers[6].need("Transform[@target='alpha']").attr("value").endsWith("!= 0 ? 255 : 0"))
            (markers + zero).forEach { marker ->
                group.all("PartDraw[@name='${marker.attr("name")}-local-gradient']").forEach { overlay ->
                    assertEquals(length(marker), length(overlay), 0.001)
                }
            }
        }
    }

    @Test fun `battery and steps use a short run followed by medium and long ticks`() {
        val groups = face.all("Scene/ComplicationSlot[@slotId='1']/Complication//Group[@name='outer-upper_right-ticks']")
        assertEquals(4, groups.size)
        for (group in groups) {
            val lengths = (0..9).map { length(group.need("PartDraw[@name='tick-$it']")) }
            for (length in lengths.take(8)) assertEquals(10.24, length, 0.001)
            assertEquals(17.696, lengths.last(), 0.001)
            assertEquals((lengths.first() + lengths.last()) / 2, lengths[8], 0.001)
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
        val curve = ranged.need(".//Group[@name='progress-solid-6']//Stroke/Transform[@target='color']").attr("value")
        assertTrue("ApexGlucoseLow\") ? #FFFF4137" in curve)
        assertTrue("ApexGlucoseTarget\") ? #FF14DC6F" in curve)
        assertTrue("ApexGlucoseHigh\") ? #FFFEBA18" in curve)
        assertTrue("ApexGlucoseUnavailable\") ? #FF9E9E9E" in curve)
        val normal = ranged.need(".//Compare/Group[@name='apex-normal-palette']")
        val normalOutline = normal.need("PartDraw[@name='apex-inner-outline']/Arc/Stroke/Transform")
        assertEquals(APEX_OUTLINE_TINT, normalOutline.attr("value"))
        val customOutline = ranged.need(".//Group[@name='apex-user-palette']/PartDraw[@name='apex-inner-outline']/Arc/Stroke/Transform")
        assertEquals(APEX_OUTLINE_TINT, customOutline.attr("value"))
        val valueFonts = ".//PartText//Font[.//Parameter[contains(@expression,'[COMPLICATION.TEXT]')]]"
        val normalValueFonts = normal.all(valueFonts)
        assertTrue(normalValueFonts.isNotEmpty())
        val accentPrefix = "$ACCENT_ENABLED ? $EDITOR_ACCENT : "
        val palettePrefix = "$GRAPH_USES_PALETTE && !($APEX_INDIVIDUAL_COLORS) ? $GRAPH_OUTLINE : "
        val silverPrefix = "$APEX_LIGHT_MIDDLE_PROGRESS ? #FFFAFAFA : "
        val multicolorPrefix = "[CONFIGURATION.complicationColorStyle] == \"metallic\" && [CONFIGURATION.metallicAccent.0] == #FFB6C620 ? #FF14DC6F : "
        assertTrue(curve.startsWith(multicolorPrefix))
        val solidCurve = curve.removePrefix(multicolorPrefix).removeSurrounding("(", ")")
        assertTrue(solidCurve.startsWith(silverPrefix))
        val themedCurve = solidCurve.removePrefix(silverPrefix).removeSurrounding("(", ")")
        assertTrue(themedCurve.startsWith(palettePrefix))
        val legacyCurve = themedCurve.removePrefix(palettePrefix).removeSurrounding("(", ")")
        assertTrue(legacyCurve.startsWith(accentPrefix))
        val withoutAccent = Regex("\\(${Regex.escape(accentPrefix)}(#[0-9A-F]{8})\\)")
        val normalValueFallback =
            legacyCurve
                .removePrefix(accentPrefix)
                .removeSurrounding("(", ")")
                .replace("ApexGlucoseTarget\") ? #FF14DC6F", "ApexGlucoseTarget\") ? #FFFFFFFF")
        for (font in normalValueFonts) {
            val displayColor = font.need("Transform[@target='color']").attr("value")
            val contrastPrefix = "$APEX_MIDDLE_WHITE_TEXT ? #FFFAFAFA : "
            assertTrue(displayColor.startsWith(contrastPrefix))
            val color = displayColor.removePrefix(contrastPrefix).removeSurrounding("(", ")")
            assertTrue(withoutAccent.containsMatchIn(color))
            assertEquals(normalValueFallback, withoutAccent.replace(color, "$1"))
        }
        val customValueFonts = ranged.need(".//Group[@name='apex-user-palette']").all(valueFonts)
        assertEquals(
            listOf("[CONFIGURATION.materialSubTheme.0]", "[COMPLICATION.RANGED_VALUE_COLORS]", "[CONFIGURATION.materialSubTheme.0]"),
            customValueFonts.map { it.attr("color") },
        )
        for (font in customValueFonts) {
            assertEquals("$APEX_MIDDLE_WHITE_TEXT ? #FFFAFAFA : (($accentPrefix${font.attr("color")}))", font.need("Transform[@target='color']").attr("value"))
        }
    }

    @Test fun `the German weekday is red only in the normal date title`() {
        val date = face.need("Scene/ComplicationSlot[@slotId='4']/Complication[@type='SHORT_TEXT']")
        val mode = date.need(".//Condition[Expressions/Expression[@name='apex_normal_palette']]")
        val titleFonts = ".//PartText//Font[.//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]]"
        val normal = mode.need("Compare/Group")
        assertTrue("metallicAccent.0] == #FFB6C620" in mode.need("Expressions/Expression[@name='apex_normal_palette']").textContent)
        val normalTitles = normal.all(titleFonts)
        assertTrue(normalTitles.isNotEmpty())
        for (font in normalTitles) {
            assertEquals("32", font.attr("size"))
            assertEquals("BOLD", font.attr("weight"))
            val color = font.need("Transform[@target='color']").attr("value")
            for (day in listOf("MON", "DIE", "MIT", "DON", "FRE", "SAM", "SON")) {
                assertTrue("[COMPLICATION.TITLE] == \"$day\"" in color)
            }
            assertTrue("? ($ACCENT_ENABLED ? $EDITOR_ACCENT : #FFFF4137)" in color)
        }
        val weekdayTransforms = normal.all(".//Transform[@target='color' and contains(@value, 'FRE')]")
        assertEquals(normalTitles.size, weekdayTransforms.size)
        for (font in mode.need("Default/Group").all(titleFonts)) {
            assertEquals("[CONFIGURATION.materialSubTheme.1]", font.attr("color"))
            assertEquals(
                "$APEX_MIDDLE_WHITE_TEXT ? #FFFAFAFA : (($ACCENT_ENABLED ? $EDITOR_ACCENT : [CONFIGURATION.materialSubTheme.1]))",
                font.need("Transform[@target='color']").attr("value"),
            )
        }
    }

    @Test fun `bottom ranged value shows only its value and trend in both palettes`() {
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
            assertEquals(APEX_BUILT_IN_PALETTE, mode.need("Expressions/Expression").textContent)
            val normal = mode.need("Compare/Group[@name='apex-normal-palette']")
            val custom = mode.need("Default/Group[@name='apex-user-palette']")
            assertTrue(
                normal.all(".//*[@color or @tintColor or @value]").none { node ->
                    listOf("materialAccent", "materialSubTheme", "indexInk").any { id ->
                        listOf("color", "tintColor", "value").any { node.attr(it).replace(APEX_AMOLED_SAGE, "").contains("[CONFIGURATION.$id") }
                    }
                },
            )
            for (outline in normal.all(".//PartDraw[@name='apex-inner-outline']//Stroke/Transform[@target='color']")) {
                assertEquals(APEX_OUTLINE_TINT, outline.attr("value"))
            }
            assertTrue(custom.all(".//Transform[contains(@value, 'ApexGlucoseHigh') and @target='color']").isEmpty())
        }
    }

    @Test fun `Apex patterns are selectable in every mode and use dark lines on a solid dial`() {
        val scene = face.need("Scene")
        val dial = scene.need("Group[@name='inset-dial-background']")
        val layers = scene.all("*")
        assertTrue(layers.indexOf(scene.need("Group[@name='apex-metallic-background']")) < layers.indexOf(dial))
        assertTrue(layers.indexOf(dial) < layers.indexOf(scene.need("Group[@name='inset-graph-panel-backing']")))
        for ((name, option) in listOf("background-web" to "1", "background-target" to "2")) {
            val pattern = dial.need("Group/Group[@name='$name']")
            val extent = pattern.need("PartDraw/Ellipse[@width='340' and @height='340']")
            assertEquals("86", extent.attr("x"))
            assertEquals("86", extent.attr("y"))
            assertTrue(pattern.all(".//Stroke").all { it.attr("color") == "#FFFFFFFF" })
            assertEquals("[CONFIGURATION.backgroundPattern] == \"$option\" ? 55 : 0", pattern.need("Transform[@target='alpha']").attr("value"))
            assertEquals("$APEX_NORMAL_STYLE ? #FF000000 : #FFFFFFFF", pattern.need("Transform[@target='tintColor']").attr("value"))
        }
    }

    @Test fun `Metallic Sage colors empty tracks and Bunt keeps separate fill colors`() {
        val scene = face.need("Scene")
        val outer = scene.need("ComplicationSlot[@slotId='10']")
        val track = outer.need(".//PartDraw[@name='remainder-after-progress']/Arc/Stroke/Transform[@target='color']").attr("value")
        assertTrue("#FF729789 ? #FF9FC7B5" in track)
        val fill = outer.need(".//PartDraw[@name='filled-progress']/Arc/Stroke/Transform[@target='color']").attr("value")
        assertTrue("#FFB6C620 ? #FFFEBA18" in fill)
        val middle = scene.need("ComplicationSlot[@slotId='6']")
        assertTrue(middle.all(".//Group[@name='progress-solid-6']/PartDraw/Arc/Stroke/Transform[@target='color']").any { "#FFB6C620 ? #FF14DC6F" in it.attr("value") })
        val glucoseIcons = middle.all("Complication[@type='RANGED_VALUE']//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
        assertTrue(glucoseIcons.isNotEmpty())
        assertTrue(glucoseIcons.all { ") ? #FF14DC6F" in it.need("Transform[@target='tintColor']").attr("value") })
        assertTrue(outer.all(".//PartDraw[contains(@name,'-local-gradient')]//Transform").none { "#FFB6C620 ? #FFFEBA18" in it.attr("value") })
        val uv = scene.all("ComplicationSlot[@slotId='1']//Group[@name='apex-uv-ticks']/PartDraw/Line/Stroke")
        assertTrue(uv.isNotEmpty())
        assertTrue(uv.all { "#FFB6C620 ? #FFFD861D" in it.need("Transform[@target='color']").attr("value") })
        val age = scene.all("Group/Group[@name='outer-lower_right-age-scale']//Stroke")
        assertTrue(age.isNotEmpty())
        assertTrue(age.all { "#FFB6C620 ? #FFFF4137" in it.need("Transform[@target='color']").attr("value") })
    }

    @Test fun `UV marks use their own scale and leave the stepped battery profile available`() {
        val face = face
        val content = face.need("Scene/ComplicationSlot[@slotId='1']/Complication[@type='RANGED_VALUE']").complicationArtwork()
        val uv = content.need(".//Group[@name='apex-uv-ticks']")
        val markers = uv.all("PartDraw[Line]")
        assertEquals(10, markers.size)
        assertEquals(2, markers.map { Math.round(length(it) * 100) }.toSet().size)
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
            assertEquals("$url&low=FFFF4137&high=FFFEBA18&outline=FFFFFFFF&background=FF252525$suffix", palette.need("Default/PartDraw/Launch").attr("target"))
            val targets = palette.all("Compare").associate { it.attr("expression") to it.need("PartDraw/Launch").attr("target") }
            val themed = targets.filterKeys { !it.endsWith("_individual") }
            assertEquals(67, themed.size)
            for ((name, target) in themed) {
                val expression = palette.need("Expressions/Expression[@name='$name']").textContent
                assertTrue("complicationColorStyle" in expression, name)
                val values = java.net.URI(target).rawQuery.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
                assertTrue(listOf("color", "low", "high", "outline", "background").all { values[it]?.matches(Regex("FF[0-9A-F]{6}")) == true }, name)
                assertEquals("FFFFFFFF", values["color"], name)
                if (name == "graph_metallic_ultra_analog_metallic_15") {
                    assertEquals("FFFF4137", values["low"])
                    assertEquals("FFFEBA18", values["high"])
                } else {
                    assertEquals(values["low"], values["high"], name)
                }
                assertEquals("FF252525", values["background"], name)
                assertTrue("texture" !in values, name)
                assertEquals(suffix.isNotEmpty(), "inset" in values, name)
            }
        }
    }

    private fun length(tick: Element): Double {
        val line = tick.need("Line")
        return hypot(
            line.attr("endX").toDouble() - line.attr("startX").toDouble(),
            line.attr("endY").toDouble() - line.attr("startY").toDouble(),
        )
    }
}
