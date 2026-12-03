package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.parseXml
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApexProgressPresentationTest {
    private val resources = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces/apex/src/main/res")
    private val face get() = parseXml(resources.resolve("raw/watchface.xml"))

    @Test fun `delta ticks extend evenly from a short center and highlight signed zero`() {
        val groups = face.all("Scene/ComplicationSlot[@slotId='10']//Group[starts-with(@name,'outer-upper_left') and PartDraw/Line]")
        assertEquals(2, groups.size)
        for (group in groups) {
            val markers = (0..12).map { group.need("PartDraw[@name='delta-tick-$it']") }
            val lengths = markers.map(::length)
            assertEquals(10.24, lengths[6], 0.001)
            assertEquals(lengths[6], lengths[7], 0.001)
            assertEquals(17.696, lengths.last(), 0.001)
            val increment = (lengths.last() - lengths[7]) / 5
            for (step in 1..6) {
                assertEquals(lengths[6 - step], lengths[6 + step], 0.001)
                assertEquals(lengths[7] + (step - 1) * increment, lengths[6 + step], 0.001)
            }
            val centerAlpha = markers[6].need("Transform[@target='alpha']").attr("value")
            val inactiveAlpha = if (group.attr("name").endsWith("-cgm-ticks")) 0 else 77
            assertTrue(centerAlpha.endsWith("== 0 ? 255 : $inactiveAlpha"))
            markers.forEach { marker ->
                val overlay = group.need("PartDraw[@name='${marker.attr("name")}-local-gradient']")
                assertEquals(length(marker), length(overlay), 0.001)
            }
        }
    }

    @Test fun `battery and steps use a short run followed by medium and long ticks`() {
        val groups = face.all("Scene/ComplicationSlot[@slotId='1']/Complication//Group[@name='outer-upper_right-ticks']")
        assertEquals(2, groups.size)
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
        assertEquals(listOf("custom", "normal"), style.all("ListOption").map { it.attr("id") })
        val slot = face.need("Scene/ComplicationSlot[@slotId='6']")
        assertTrue(slot.need("DefaultProviderPolicy").attr("primaryProvider").endsWith(".ApexGlucoseRangeComplication"))
        val curve = slot.need("Complication[@type='RANGED_VALUE']//Group[@name='progress-solid-6']//Stroke/Transform[@target='color']").attr("value")
        assertTrue("ApexGlucoseLow\") ? #FFFF4137" in curve)
        assertTrue("ApexGlucoseTarget\") ? #FF14DC6F" in curve)
        assertTrue("ApexGlucoseHigh\") ? #FFFEBA18" in curve)
        assertTrue("ApexGlucoseUnavailable\") ? #FF9E9E9E" in curve)
        assertTrue(curve.startsWith("[CONFIGURATION.complicationColorStyle] == \"normal\""))
    }

    @Test fun `UV marks use their own scale and leave the stepped battery profile available`() {
        val face = face
        val content = face.need("Scene/ComplicationSlot[@slotId='1']/Complication[@type='RANGED_VALUE']")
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

    private fun length(tick: Element): Double {
        val line = tick.need("Line")
        return hypot(
            line.attr("endX").toDouble() - line.attr("startX").toDouble(),
            line.attr("endY").toDouble() - line.attr("startY").toDouble(),
        )
    }
}
