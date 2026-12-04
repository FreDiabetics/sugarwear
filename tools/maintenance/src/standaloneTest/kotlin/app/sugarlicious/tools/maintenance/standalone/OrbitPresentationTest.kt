package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.parseXml
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrbitPresentationTest {
    private val resources = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces/orbit/src/main/res")
    private val face = parseXml(resources.resolve("raw/watchface.xml"))

    @Test fun graphAndItsTapAreaEndAboveTheCurvedSlots() {
        val scene = face.need("Scene")
        val graph = scene.need("ComplicationSlot[@slotId='8']")
        val bounds = graph.need("BoundingBox")
        val bottom = bounds.attr("y").toInt() + bounds.attr("height").toInt()
        for (arc in scene.all("ComplicationSlot[@slotId='4' or @slotId='5']/BoundingArc")) {
            assertTrue(
                arc.attr("centerY").toInt() - bottom >= 8,
                "The graph must leave a visible gap above each lower complication",
            )
        }
        val panel = scene.need("Group[@name='dial']/Group[@name='upper-graph']/PartImage[@name='graph-panel']")
        val mask = graph.need(".//PartImage[@renderMode='MASK']")
        val asset = panel.need("Image").attr("resource")
        assertEquals(asset, mask.need("Image").attr("resource"))
        val image = ImageIO.read(resources.resolve("drawable-nodpi/$asset.png").toFile())
        val bottomRow = image.height - 1
        val shoulder = image.width / 40

        fun alpha(x: Int, y: Int) = image.getRGB(x, y) ushr 24

        assertEquals(255, alpha(image.width / 2, bottomRow))
        for (x in listOf(shoulder, image.width - 1 - shoulder)) {
            assertEquals(0, alpha(x, bottomRow), "The bottom corners round inwards")
            assertEquals(255, alpha(x, bottomRow - shoulder), "The graph keeps its width above the rounded corners")
        }
        val tapTargets = scene.all("Group[@name='native-graph-popup-tap']//PartDraw[Launch]")
        assertTrue(tapTargets.isNotEmpty())
        for (part in tapTargets + listOf(panel, mask) + graph.all(".//PartImage[Image[starts-with(@resource,'[COMPLICATION.')]]")) {
            for (dimension in listOf("x", "y", "width", "height")) {
                assertEquals(bounds.attr(dimension), part.attr(dimension))
            }
        }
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

    @Test fun modeAndMetalBackgroundAreSeparateEditorSettings() {
        val settings = face.need("UserConfigurations")
        val mode = settings.need("ListConfiguration[@id='orbitDisplayMode']")
        assertEquals("normal", mode.attr("defaultValue"))
        assertEquals(listOf("normal", "custom"), mode.all("ListOption").map { it.attr("id") })
        val style = settings.need("ListConfiguration[@id='originalMetalBackground']")
        assertEquals("off", style.attr("defaultValue"))
        assertEquals("orbit_metal_off", style.need("ListOption[@id='off']").attr("displayName"))
        assertEquals(emptyList(), style.all("ListOption[@id='custom']"))
        val finishes = style.all("ListOption[starts-with(@id,'metal_')]")
        assertTrue(finishes.isNotEmpty())
        val background = face.need("Scene/Group[@name='original-metal-background']/Condition")
        val metalArtwork = background.all("Compare/PartImage")
        assertEquals(finishes.size, metalArtwork.size)
        finishes.zip(metalArtwork).forEach { (finish, artwork) ->
            val select = artwork.need("Image").attr("resource")
            val gate = background.need("Expressions/Expression[@name='$select']").textContent
            assertTrue("\"${finish.attr("id")}\"" in gate)
        }
        val custom = face.need("Scene/PartDraw[@name='custom-color-background']")
        val visibility = custom.need("Transform[@target='alpha']").attr("value")
        assertContains(visibility, "[CONFIGURATION.orbitDisplayMode] == \"custom\"")
        assertContains(visibility, "[CONFIGURATION.originalMetalBackground] == \"off\"")
        for (id in listOf("primary", "secondary", "tertiary")) {
            val color = settings.need("ColorConfiguration[@id='$id']")
            assertEquals("70", color.attr("defaultValue"))
            assertTrue("#FFFF5F0D" in color.need("ColorOption[@id='70']").attr("colors"))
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
        val gap = scene.need("ComplicationSlot[@slotId='7']/Complication[@type='RANGED_VALUE']/Group[@name='outer-upper_right-gap']")
        assertContains(gap.need("PartDraw[@name='remainder-after-progress']/Arc/Stroke/Transform[@target='color']").attr("value"), "#FF000000")
        assertContains(gap.need("PartDraw[@name='filled-progress']/Arc/Stroke/Transform[@target='color']").attr("value"), "[REFERENCE.orbitMetalInk]")
        assertContains(gap.need("PartDraw[@name='filled-progress-local-gradient']/Transform[@target='alpha']").attr("value"), "[CONFIGURATION.originalMetalBackground] == \"off\"")
        val steps = gap.parentNode as org.w3c.dom.Element
        assertContains(steps.need("PartText//Font/Transform[@target='color']").attr("value"), "[REFERENCE.orbitMetalInk]")
        assertContains(steps.need("Group[@name='step-icon-theme-ink']//Fill/Transform[@target='color']").attr("value"), "[REFERENCE.orbitMetalInk]")
    }
}
