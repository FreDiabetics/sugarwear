package app.sugarlicious.tools.maintenance.watchface

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApexInnerComplicationsTest {
    private val face = parseXml(watchfaceRepositoryRoot().resolve("watchfaces/apex/src/main/res/raw/watchface.xml"))

    @Test
    fun shortTextCentersTheCompactProviderIconAboveTheValue() {
        for (id in listOf("4", "5", "6")) {
            val slot = face.need("Scene/ComplicationSlot[@slotId='$id']")
            val short = slot.need("Complication[@type='SHORT_TEXT']//Group[@name='apex-user-palette']")
            val icon = short.need("PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
            assertEquals("0", icon.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
            assertNull(short.one(".//InlineImage"))
            val standard = short.need("Condition[Expressions/Expression[@name='glucose_trend']]/Default")
            val branches = standard.all("Condition[1]/Compare/Condition | Condition[1]/Default/Condition")
            assertEquals(2, branches.size)
            for (choice in branches) {
                assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE] != null", choice.need("Expressions/Expression[@name='hasIcon']").textContent)
                val withIcon = choice.need("Compare[@expression='hasIcon']/PartText[1] | Compare[@expression='hasIcon']/Condition[1]/Default/PartText")
                val plain = choice.need("Default/PartText | Default/Condition/Default/PartText")
                // The trend arrow uses a padded bitmap. This box matches the visible glyph, not the 57px host.
                val iconSize = if (id == "6") "43" else "35"
                assertEquals(iconSize, icon.attr("width"))
                assertEquals(iconSize, icon.attr("height"))
                val iconCenter = icon.attr("x").toInt() + icon.attr("width").toInt() / 2.0
                val textCenter = withIcon.attr("x").toInt() + withIcon.attr("width").toInt() / 2.0
                assertTrue(kotlin.math.abs(iconCenter - textCenter) <= 0.5)
                assertTrue(kotlin.math.abs(iconCenter - short.attr("width").toInt() / 2.0) <= 0.5)
                val title = short.need(".//PartText[.//Parameter[@expression='[COMPLICATION.TITLE]']]")
                val iconCenterY = icon.attr("y").toInt() + icon.attr("height").toInt() / 2.0
                val titleCenterY = title.attr("y").toInt() + title.attr("height").toInt() / 2.0
                val expectedY = if (id == "6") titleCenterY * short.attr("height").toInt() / 123.0 else titleCenterY
                assertTrue(kotlin.math.abs(iconCenterY - expectedY) <= 1.0)
                assertEquals(plain.attr("y"), withIcon.attr("y"))
                assertEquals(plain.attr("height"), withIcon.attr("height"))
                val vertical = withIcon.one("Transform[@target='y']")
                if (id == "5" && choice.parentNode.nodeName == "Default") {
                    assertTrue("[COMPLICATION.TITLE]" in checkNotNull(vertical).attr("value"))
                    assertTrue(vertical.attr("value").endsWith("? 58 : 60"))
                } else {
                    assertNull(vertical)
                }
                assertEquals(plain.all(".//Parameter").map { it.attr("expression") }, withIcon.all(".//Parameter").map { it.attr("expression") })
                assertEquals("[REFERENCE.apexAmoledDetailAccent]", icon.attr("tintColor"))
                assertEquals("TRUE", withIcon.need("Text").attr("isAutoSize"))
                assertEquals("1", withIcon.need("Text").attr("maxLines"))
                if (id == "6") {
                    assertEquals("0", withIcon.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
                    val ambient = choice.need("Compare[@expression='hasIcon']/PartText[2] | Compare[@expression='hasIcon']/Condition[2]/Default/PartText")
                    assertEquals("0", ambient.attr("alpha"))
                    assertEquals("255", ambient.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
                    assertEquals(plain.attr("x"), ambient.attr("x"))
                }
            }
        }
    }

    @Test
    fun innerGaugeSlotsRetainTheirOwnBoundsDefaultsAndAmbientPolicy() {
        val expected =
            mapOf(
                "4" to listOf("74", "186", "141", "141", "0", "DateComplication", "SHORT_TEXT"),
                "5" to listOf("297", "186", "141", "141", "0", "GlucoseDeltaComplication", "SHORT_TEXT"),
                "6" to listOf("172", "272", "168", "168", "160", "ApexGlucoseRangeComplication", "RANGED_VALUE"),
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
            assertEquals("220", track.attr("startAngle"))
            assertEquals("500", track.attr("endAngle"))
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
