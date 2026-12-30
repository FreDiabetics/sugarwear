package app.sugarlicious.tools.maintenance.watchface

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApexInnerComplicationsTest {
    private val face = parseXml(watchfaceRepositoryRoot().resolve("watchfaces/apex/src/main/res/raw/watchface.xml"))

    @Test
    fun allEightReadoutsStayVisibleInAmbientMode() {
        val scene = face.need("Scene")
        val slots = scene.all("ComplicationSlot")
        assertEquals(8, slots.size)
        for (slot in slots) {
            val dim = slot.all("Variant[@mode='AMBIENT' and @target='alpha']").single()
            assertEquals("204", dim.attr("value"), slot.attr("slotId"))
            assertEquals("0.5", dim.attr("startOffset"))
            assertEquals("0.5", dim.attr("duration"))
        }
        val hidden = "Variant[@mode='AMBIENT' and @target='alpha' and @value='0']"
        assertTrue(scene.all("ComplicationSlot//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']/$hidden").isEmpty())
        for (text in scene.all("ComplicationSlot//PartText[$hidden]")) {
            val ambient = text.need("following-sibling::*[1][self::PartText]")
            assertEquals("255", ambient.need("Variant[@mode='AMBIENT' and @target='alpha']").attr("value"))
            assertEquals(text.all(".//Parameter").map { it.attr("expression") }, ambient.all(".//Parameter").map { it.attr("expression") })
            assertEquals(listOf("x", "y", "width", "height").map(text::attr), listOf("x", "y", "width", "height").map(ambient::attr))
        }
        assertTrue(scene.all(".//Group[@name='white-weather-mask' or contains(@name,'-delta-scale') or contains(@name,'-age-scale')]/$hidden").isEmpty())
        assertNull(scene.one(".//Group[@name='inner-bottom-title-ambient']"))
        assertEquals("255", scene.need(".//Group[@name='dial-decoration']/Transform[@target='alpha']").attr("value"))
        assertEquals(
            "[CONFIGURATION.outerIndexRing] == \"colored\" ? 255 : 0",
            scene.need("Group[@name='fixed-outer-indices']/Transform[@target='alpha']").attr("value"),
        )
    }

    @Test
    fun shortTextCentersTheCompactProviderIconAboveTheValue() {
        face.need("Scene").restoreApexAmbientPaint()
        for (id in listOf("4", "5", "6")) {
            val slot = face.need("Scene/ComplicationSlot[@slotId='$id']")
            val short = slot.need("Complication[@type='SHORT_TEXT']//Group[@name='apex-user-palette']")
            val icon = short.need("PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
            assertNull(icon.one("Variant[@mode='AMBIENT'][@target='alpha']"))
            assertNull(short.one(".//InlineImage"))
            val standard = short.need("Condition[Expressions/Expression[@name='glucose_trend']]/Default")
            val branches = standard.all("Condition[1]/Compare/Condition | Condition[1]/Default/Condition")
            assertEquals(2, branches.size)
            for (choice in branches) {
                assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE] != null", choice.need("Expressions/Expression[@name='hasIcon']").textContent)
                val withIcon = choice.need("Compare[@expression='hasIcon']/PartText[1] | Compare[@expression='hasIcon']/Condition[1]/Default/PartText")
                val plain = choice.need("Default/PartText | Default/Condition/Default/PartText")
                val iconSize = if (id == "6") "34" else "30"
                assertEquals(iconSize, icon.attr("width"))
                assertEquals(iconSize, icon.attr("height"))
                val iconCenter = icon.attr("x").toInt() + icon.attr("width").toInt() / 2.0
                val textCenter = withIcon.attr("x").toInt() + withIcon.attr("width").toInt() / 2.0
                assertTrue(kotlin.math.abs(iconCenter - textCenter) <= 0.5)
                assertTrue(kotlin.math.abs(iconCenter - short.attr("width").toInt() / 2.0) <= 0.5)
                val iconCenterY = icon.attr("y").toInt() + icon.attr("height").toInt() / 2.0
                val expectedY = if (id == "6") 47.0 else 37.0
                assertEquals(expectedY, iconCenterY)
                assertTrue(icon.attr("y").toInt() + iconSize.toInt() <= withIcon.attr("y").toInt())
                assertEquals(plain.attr("y"), withIcon.attr("y"))
                assertEquals(plain.attr("height"), withIcon.attr("height"))
                val vertical = withIcon.one("Transform[@target='y']")
                assertNull(vertical)
                assertEquals(plain.all(".//Parameter").map { it.attr("expression") }, withIcon.all(".//Parameter").map { it.attr("expression") })
                assertEquals("[REFERENCE.apexAmoledDetailAccent]", icon.attr("tintColor"))
                assertEquals("TRUE", withIcon.need("Text").attr("isAutoSize"))
                assertEquals("1", withIcon.need("Text").attr("maxLines"))
                assertNull(choice.one("Compare[@expression='hasIcon']//PartText[@alpha='0' and not(@name='ambient-glucose-value' or @name='ambient-readout')]"))
            }
        }
    }

    @Test
    fun innerGaugeSlotsRetainTheirOwnBoundsDefaultsAndAmbientPolicy() {
        face.need("Scene").restoreApexAmbientPaint()
        val expected =
            mapOf(
                "4" to listOf("80", "187", "138", "138", "204", "DateComplication", "SHORT_TEXT"),
                "5" to listOf("294", "187", "138", "138", "204", "GlucoseDeltaComplication", "SHORT_TEXT"),
                "6" to listOf("173", "263", "166", "166", "204", "ApexGlucoseRangeComplication", "RANGED_VALUE"),
            )
        for ((id, policy) in expected) {
            val slot = face.need("Scene/ComplicationSlot[@slotId='$id']")
            assertEquals(listOf("RANGED_VALUE", "SHORT_TEXT", "EMPTY"), slot.attr("supportedTypes").split(' '))
            assertEquals(listOf("SHORT_TEXT", "RANGED_VALUE", "EMPTY"), slot.all("Complication").map { it.attr("type") })
            val bounds = slot.need("BoundingOval")
            for ((offset, axis) in listOf("x", "y").withIndex()) {
                assertEquals(policy[offset].toInt(), slot.attr(axis).toInt() + bounds.attr(axis).toInt())
                assertEquals(3, bounds.attr(axis).toInt())
            }
            assertEquals(policy.subList(2, 4), listOf("width", "height").map(bounds::attr))
            assertEquals(policy[4], slot.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
            assertTrue(slot.need("DefaultProviderPolicy").attr("primaryProvider").endsWith("." + policy[5]))
            assertEquals(policy[6], slot.need("DefaultProviderPolicy").attr("primaryProviderType"))
            val gauge = slot.need("Complication[@type='RANGED_VALUE']//Group[@name='apex-user-palette']")
            val track = gauge.need("PartDraw/Arc")
            assertEquals(if (id == "6") "220" else "222", track.attr("startAngle"))
            assertEquals(if (id == "6") "500" else "498", track.attr("endAngle"))
            val image = gauge.need("PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
            assertEquals("[REFERENCE.apexAmoledDetailInk1]", image.attr("tintColor"))
            val geometry = image.all("Transform[@target!='tintColor']")
            assertEquals(listOf("x", "y", "width", "height"), geometry.map { it.attr("target") })
            for (transform in geometry) {
                val rule = transform.attr("value")
                assertTrue("[COMPLICATION.RANGED_VALUE_MIN] == 40" in rule)
                if (id == "6") {
                    assertTrue("[COMPLICATION.RANGED_VALUE_MAX] >= 200" in rule)
                    assertTrue("[COMPLICATION.RANGED_VALUE_MIN] > 2" in rule)
                    assertTrue("[COMPLICATION.RANGED_VALUE_MIN] < 2.3" in rule)
                    assertTrue("[COMPLICATION.RANGED_VALUE_MAX] > 22" in rule)
                    assertTrue("[COMPLICATION.RANGED_VALUE_MAX] < 23" in rule)
                } else {
                    for (maximum in listOf(200, 250, 260, 300, 350, 400)) {
                        assertTrue("[COMPLICATION.RANGED_VALUE_MAX] == $maximum" in rule)
                    }
                }
            }
            assertTrue(image.attr("y").toInt() + image.attr("height").toInt() <= bounds.attr("height").toInt())
        }
    }
}
