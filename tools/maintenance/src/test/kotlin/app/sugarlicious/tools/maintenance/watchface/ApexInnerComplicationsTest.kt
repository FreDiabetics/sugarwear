package app.sugarlicious.tools.maintenance.watchface

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApexInnerComplicationsTest {
    private val face = parseXml(watchfaceRepositoryRoot().resolve("watchfaces/apex/src/main/res/raw/watchface.xml"))

    @Test
    fun shortTextCentersTheTrendSizedProviderIconAboveTheValue() {
        for (id in listOf("4", "5", "6")) {
            val slot = face.need("Scene/ComplicationSlot[@slotId='$id']")
            val short = slot.need("Complication[@type='SHORT_TEXT']")
            val icon = short.need("PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
            assertEquals("0", icon.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
            assertNull(short.one(".//InlineImage"))
            val branches = short.all("Condition[1]/Compare/Condition | Condition[1]/Default/Condition")
            assertEquals(2, branches.size)
            for (choice in branches) {
                assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE] != null", choice.need("Expressions/Expression[@name='hasIcon']").textContent)
                val withIcon = choice.need("Compare[@expression='hasIcon']/PartText[1]")
                val plain = choice.need("Default/PartText")
                val rangedIcon = face.need("Scene/ComplicationSlot[@slotId='6']/Complication[@type='RANGED_VALUE']/PartImage")
                for (dimension in listOf("width", "height")) {
                    val trendSize =
                        rangedIcon
                            .need("Transform[@target='$dimension']")
                            .attr("value")
                            .substringAfter("? ")
                            .substringBefore(" :")
                    assertEquals(trendSize, icon.attr(dimension))
                }
                val iconCenter = icon.attr("x").toInt() + icon.attr("width").toInt() / 2.0
                val textCenter = withIcon.attr("x").toInt() + withIcon.attr("width").toInt() / 2.0
                assertTrue(kotlin.math.abs(iconCenter - textCenter) <= 0.5)
                assertTrue(kotlin.math.abs(iconCenter - slot.attr("width").toInt() / 2.0) <= 0.5)
                val title = short.need("Condition[last()]//Condition/Default/PartText")
                val iconCenterY = icon.attr("y").toInt() + icon.attr("height").toInt() / 2.0
                val titleCenterY = title.attr("y").toInt() + title.attr("height").toInt() / 2.0
                assertTrue(kotlin.math.abs(iconCenterY - titleCenterY) <= 0.5)
                assertEquals(plain.attr("y"), withIcon.attr("y"))
                assertEquals(plain.attr("height"), withIcon.attr("height"))
                assertNull(withIcon.one("Transform[@target='y']"))
                assertEquals(plain.all(".//Parameter").map { it.attr("expression") }, withIcon.all(".//Parameter").map { it.attr("expression") })
                assertEquals(plain.need("Text/Font").attr("color"), icon.attr("tintColor"))
                assertEquals("TRUE", withIcon.need("Text").attr("isAutoSize"))
                assertEquals("1", withIcon.need("Text").attr("maxLines"))
                if (id == "6") {
                    assertEquals("0", withIcon.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
                    val ambient = choice.need("Compare[@expression='hasIcon']/PartText[2]")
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
                "4" to listOf("83", "195", "123", "123", "0", "DateComplication", "SHORT_TEXT"),
                "5" to listOf("306", "195", "123", "123", "0", "GlucoseDeltaComplication", "SHORT_TEXT"),
                "6" to listOf("181", "281", "150", "149", "160", "GlucoseTrendRangedValueComplication", "RANGED_VALUE"),
            )
        for ((id, policy) in expected) {
            val slot = face.need("Scene/ComplicationSlot[@slotId='$id']")
            assertEquals(listOf("RANGED_VALUE", "SHORT_TEXT", "EMPTY"), slot.attr("supportedTypes").split(' '))
            assertEquals(listOf("SHORT_TEXT", "RANGED_VALUE", "EMPTY"), slot.all("Complication").map { it.attr("type") })
            assertEquals(policy.take(4), listOf("x", "y", "width", "height").map(slot::attr))
            assertEquals(policy[4], slot.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
            assertTrue(slot.need("DefaultProviderPolicy").attr("primaryProvider").endsWith("." + policy[5]))
            assertEquals(policy[6], slot.need("DefaultProviderPolicy").attr("primaryProviderType"))
            val gauge = slot.need("Complication[@type='RANGED_VALUE']")
            val track = gauge.need("PartDraw/Arc")
            assertEquals("220", track.attr("startAngle"))
            assertEquals("500", track.attr("endAngle"))
            val image = gauge.need("PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
            assertEquals("[CONFIGURATION.materialSubTheme.1]", image.attr("tintColor"))
            assertEquals(listOf("x", "y", "width", "height"), image.all("Transform").map { it.attr("target") })
            assertTrue(image.all("Transform").all { "[COMPLICATION.RANGED_VALUE_MIN] == 40 && [COMPLICATION.RANGED_VALUE_MAX] == 260" in it.attr("value") })
            assertTrue(image.attr("y").toInt() + image.attr("height").toInt() <= slot.attr("height").toInt())
        }
    }
}
