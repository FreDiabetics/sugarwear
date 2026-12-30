package app.sugarlicious.tools.maintenance.orbit

import app.sugarlicious.tools.maintenance.watchface.*
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.math.BigDecimal
import java.math.MathContext
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class OrbitParityTest {
    @Test fun `native generator preserves complete independent Python output semantics`() {
        val directory = Files.createTempDirectory("orbit-native-parity")
        try {
            generateOrbit(directory)
            for ((relative, reference) in listOf("raw/watchface.xml" to "watchface.xml", "values/strings.xml" to "strings.xml")) {
                val expected = directory.resolve("expected-$reference")
                javaClass.getResourceAsStream("/orbit-reference/$reference").use { Files.copy(requireNotNull(it), expected) }
                val actual = parseXml(directory.resolve(relative))
                val old = parseXml(expected)
                if (relative.startsWith("values")) {
                    assertEquals(old.children().associate { it.attr("name") to it.textContent }, actual.children().associate { it.attr("name") to it.textContent })
                } else {
                    assertAndRemoveAmbientClockOverlay(actual, "orbit")
                    applyRevisedPalette(old)
                    applyRevisedRangedText(old)
                    compare(old, actual, "WatchFace")
                }
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    // The historical snapshot predates the shared ApeX and Orbit palette revision.
    // Keep the new swatches independent of the CSV used by the generator.
    private fun applyRevisedPalette(reference: Element) {
        for (role in listOf("primary", "secondary", "tertiary")) {
            val palette = reference.need("UserConfigurations/ColorConfiguration[@id='$role']")
            for ((id, colors) in revisedPalette) {
                palette.need("ColorOption[@id='$id']").set("colors" to colors)
            }
            val khaki = palette.need("ColorOption[@id='59']")
            val olive = palette.need("ColorOption[@id='61']")
            palette.insertBefore(khaki, olive)
        }
    }

    // Slot 3 uses the measured text bounds in both the glucose and generic branches.
    private fun applyRevisedRangedText(reference: Element) {
        val ranged = reference.need("Scene/ComplicationSlot[@slotId='3']/Complication[@type='RANGED_VALUE']")
        val values = ranged.all("Condition[Expressions/Expression[@name='glucose']]/*/PartText")
        assertEquals(2, values.size)
        for (value in values) {
            value.set("x" to 102, "y" to 324, "width" to 92)
            value.need("Text/Font").set("size" to 38)
            value.need("Transform[@target='x']").set("value" to "[COMPLICATION.TITLE] == \"\" ? 97 : 102")
            value.need("Transform[@target='y']").set("value" to "[COMPLICATION.TITLE] == \"\" ? 343 : 324")
            value.need("Transform[@target='width']").set("value" to "[COMPLICATION.TITLE] == \"\" ? 102 : 92")
        }
        val title = ranged.need("PartText[Text/Font/Template/Parameter[@expression='[COMPLICATION.TITLE]']]")
        title.set("x" to 102, "y" to 371, "width" to 92, "height" to 32)
        title.need("Text/Font").set("size" to 22)
    }

    private fun compare(expected: Element, actual: Element, path: String) {
        assertEquals(expected.tagName, actual.tagName, path)
        assertEquals(expected.attrs().mapValues { normalize(it.value) }, actual.attrs().mapValues { normalize(it.value) }, "$path attributes")
        assertEquals(text(expected), text(actual), "$path text")
        val left = expected.children()
        val right = actual.children()
        assertEquals(left.size, right.size, "$path children")
        for (index in left.indices) compare(left[index], right[index], "$path/${left[index].tagName}[$index]")
    }

    private fun text(element: Element): String =
        (0 until element.childNodes.length)
            .map { element.childNodes.item(it) }
            .filter { it.nodeType == Node.TEXT_NODE && it.nodeValue.isNotBlank() }
            .joinToString("") { it.nodeValue.trimEnd('\n', '\r', ' ', '\t') }

    // CPython/libm and JVM trigonometry can differ by one ULP. Compare numeric
    // literals to 12 significant digits; preserve operators, fields and ordering.
    private fun normalize(value: String): String =
        Regex("(?<![A-Za-z_])[-+]?[0-9]+(?:\\.[0-9]+)?(?:[eE][-+]?[0-9]+)?").replace(value) {
            BigDecimal(it.value).round(MathContext(12)).stripTrailingZeros().toPlainString()
        }
}
