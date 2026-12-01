package app.sugarlicious.tools.maintenance.watchface

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApexInnerComplicationsTest {
    private val face = parseXml(watchfaceRepositoryRoot().resolve("watchfaces/apex/src/main/res/raw/watchface.xml"))

    @Test
    fun shortTextUsesOptionalInlineIconInAllThreeInnerSlots() {
        for (id in listOf("4", "5", "6")) {
            val short = face.need("Scene/ComplicationSlot[@slotId='$id']/Complication[@type='SHORT_TEXT']")
            assertEquals(2, short.all("Condition/Compare/Condition | Condition/Default/Condition").size)
            for (choice in short.all("Condition/Compare/Condition | Condition/Default/Condition")) {
                assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE] != null", choice.need("Expressions/Expression[@name='hasIcon']").textContent)
                val withIcon = choice.need("Compare[@expression='hasIcon']/PartText[1]")
                val plain = choice.need("Default/PartText")
                val icon = withIcon.need("Text/Font/InlineImage")
                assertEquals("COMPLICATION.MONOCHROMATIC_IMAGE", icon.attr("source"))
                assertEquals("inline_image_empty", icon.attr("resource"))
                assertEquals("TRUE", withIcon.need("Text").attr("isAutoSize"))
                assertEquals("1", withIcon.need("Text").attr("maxLines"))
                assertEquals(plain.all(".//Parameter").map { it.attr("expression") }, withIcon.all(".//Parameter").map { it.attr("expression") })
                assertEquals(plain.need("Text/Font").attr("color"), icon.attr("color"))
                assertNull(plain.one(".//InlineImage"))
                if (id == "6") {
                    assertEquals("0", withIcon.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
                    val ambient = choice.need("Compare[@expression='hasIcon']/PartText[2]")
                    assertEquals("0", ambient.attr("alpha"))
                    assertEquals("255", ambient.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
                    assertNull(ambient.one(".//InlineImage"))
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
