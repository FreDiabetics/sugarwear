package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SugarWearProgressGradientTest {
    private val root = watchfaceRepositoryRoot()

    @Test
    fun independentToggleAndLocalArcBounds() {
        for (face in listOf("apex", "orbit")) {
            val xml = parseXml(root.resolve("watchfaces/$face/src/main/res/raw/watchface.xml"))
            val setting = xml.need("UserConfigurations/BooleanConfiguration[@id='progressGradient']")
            assertEquals("FALSE", setting.attr("defaultValue"))
            val groups = xml.all("Scene//Group").filter { it.attr("name").startsWith("outer-") }
            val overlays = groups.flatMap { it.all("PartDraw") }.filter { it.attr("name").endsWith("-local-gradient") }
            val minimumOverlayCount = if (face == "apex") 70 else 80
            assertTrue(overlays.size > minimumOverlayCount, face)
            if (face == "apex") {
                val referenceGroups =
                    xml.all("Scene/Group").filter {
                        it.attr("name").matches(Regex("outer-(upper_left|lower_right)-(available-track|delta-scale|age-scale)"))
                    }
                assertEquals(4, referenceGroups.size)
                for (group in referenceGroups) {
                    assertTrue(group.all("PartDraw").none { it.attr("name").endsWith("-local-gradient") })
                }
            }
            for (overlay in overlays) {
                val original = assertNotNull(overlay.previousSibling as? Element)
                assertEquals(original.attr("name") + "-local-gradient", overlay.attr("name"))
                if (face == "apex") {
                    assertEquals("[CONFIGURATION.materialAccent.1]", overlay.attr("tintColor"))
                    val stroke = original.need("Arc/Stroke | Line/Stroke")
                    assertTrue(stroke.attr("color").endsWith(".0]") || stroke.attr("color").endsWith(".2]"))
                }
                assertTrue(overlay.need("Transform[@target='alpha']").attr("value").contains("[CONFIGURATION.progressGradient]"))
                val arc = overlay.one("Arc")
                if (arc != null) {
                    val originalArc = original.need("Arc")
                    assertEquals(originalArc.attrs(), arc.attrs())
                    assertEquals(originalArc.all("Transform").map { it.attrs() }, arc.all("Transform").map { it.attrs() })
                    val sweep = arc.need("Stroke/SweepGradient")
                    for (key in listOf("centerX", "centerY", "startAngle", "endAngle")) {
                        assertEquals(originalArc.attr(key), sweep.attr(key))
                    }
                    assertEquals("0 1", sweep.attr("positions"))
                    assertEquals(if (face == "apex") "#00FFFFFF #A0FFFFFF" else "#00FFFFFF #66FFFFFF", sweep.attr("colors"))
                    assertEquals("#FFFFFFFF", arc.need("Stroke").attr("color"))
                    assertTrue(sweep.attr("endAngle").toDouble() - sweep.attr("startAngle").toDouble() < 360.0)
                } else {
                    assertEquals(original.need("Line").attrs(), overlay.need("Line").attrs())
                    assertEquals("#FFFFFFFF", overlay.need("Line/Stroke").attr("color"))
                }
            }
            val centers =
                xml.all("Scene//Group").filter {
                    it.attr("name").matches(Regex("progress-(gradient|solid)-[456]|(inner-[45]|round(-goal)?)-(gradient|solid)"))
                }
            assertEquals(if (face == "apex") 6 else 8, centers.size)
            for (group in centers) {
                val alpha = group.need("Transform[@target='alpha']").attr("value")
                val expected = if (group.attr("name").contains("gradient")) "255 : 0" else "0 : 255"
                assertTrue(alpha.contains("[CONFIGURATION.progressGradient]") && alpha.endsWith(expected))
            }
        }
    }

    @Test
    fun gradientsRespectTheSelectedPaletteAndMatchTheRoundedCaps() {
        for (face in listOf("apex", "orbit")) {
            val xml = parseXml(root.resolve("watchfaces/$face/src/main/res/raw/watchface.xml"))
            val tickPattern = Regex("(?:delta-tick|age-tick|tick)-[0-9]+")
            val alphaPattern = Regex("[*] ([0-9.]+)[)] : 0$")
            var tickGroups = 0
            for (group in xml.all("Scene//Group")) {
                val ticks = group.all("PartDraw").filter { tickPattern.matches(it.attr("name")) }
                if (ticks.isEmpty()) continue
                val overlays = group.all("PartDraw").filter { it.attr("name").endsWith("-local-gradient") && it.one("Line") != null }
                if (overlays.isEmpty()) continue
                tickGroups++
                assertEquals(ticks.map { it.attr("name") + "-local-gradient" }, overlays.map { it.attr("name") }, face)
                val strengths =
                    overlays.map { overlay ->
                        assertEquals("#FFFFFFFF", overlay.need("Line/Stroke").attr("color"))
                        val value = overlay.need("Transform[@target='alpha']").attr("value")
                        assertNotNull(alphaPattern.find(value)).groupValues[1].toDouble()
                    }
                assertEquals(0.0, strengths.first(), 0.000001)
                assertEquals(if (face == "apex") 0.55 else 0.4, strengths.last(), 0.000001)
                assertTrue(strengths.zipWithNext().all { (a, b) -> a <= b }, face)
            }
            assertTrue(tickGroups > 0, face)
            for (gradient in xml.all("Scene//SweepGradient")) {
                val colors = if (face == "apex") setOf("#00FFFFFF #A0FFFFFF", "#00FFFFFF #99FFFFFF") else setOf("#00FFFFFF #66FFFFFF", "#66FFFFFF #00FFFFFF")
                assertTrue(gradient.attr("colors") in colors, face)
            }
            val fixed = xml.all("Scene//Group[@name='fixed-gradient-content']")
            assertEquals(if (face == "apex") 3 else 4, fixed.size)
            for (group in fixed) {
                val base = group.need("PartDraw/Arc/Stroke").attr("color")
                assertTrue(base.endsWith(if (face == "apex") ".1]" else ".2]"))
                val gradient = group.need("PartDraw/Arc/Stroke/SweepGradient")
                val overlay = gradient.parentNode.parentNode.parentNode as Element
                val tint = if (face == "apex") base.replace(".1]", ".0]") else ""
                assertEquals(tint, overlay.attr("tintColor"))
                for (end in listOf("start", "end")) {
                    assertEquals(base, group.need("PartDraw[@name='$end-rounded-cap-base']/Ellipse/Fill").attr("color"))
                    val light = group.need("PartDraw[@name='$end-rounded-cap-light']")
                    assertEquals("#FFFFFFFF", light.need("Ellipse/Fill").attr("color"))
                    assertEquals(tint, light.attr("tintColor"))
                    val alpha = if (face == "apex") "153" else "102"
                    assertTrue(light.need("Transform[@target='alpha']").attr("value").startsWith("$alpha * "))
                }
            }
        }
    }
}
