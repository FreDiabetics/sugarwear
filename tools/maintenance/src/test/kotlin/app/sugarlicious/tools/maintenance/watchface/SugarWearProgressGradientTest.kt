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
            assertTrue(overlays.size > 80, face)
            for (overlay in overlays) {
                val original = assertNotNull(overlay.previousSibling as? Element)
                assertEquals(original.attr("name") + "-local-gradient", overlay.attr("name"))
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
                    assertTrue(sweep.attr("endAngle").toDouble() - sweep.attr("startAngle").toDouble() < 360.0)
                } else {
                    assertEquals(original.need("Line").attrs(), overlay.need("Line").attrs())
                }
            }
            val centers = xml.all("Scene//Group").filter {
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
}
