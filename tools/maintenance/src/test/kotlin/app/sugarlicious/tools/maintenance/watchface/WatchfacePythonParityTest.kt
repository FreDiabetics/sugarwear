package app.sugarlicious.tools.maintenance.watchface

import kotlinx.serialization.json.*
import org.w3c.dom.Element
import java.math.MathContext
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.*

internal val revisedPalette =
    mapOf(
        "10" to "#FFEDFFD9 #FFD3FF9B #FFB0FF4D",
        "12" to "#FFF1FFDD #FFD6FF9E #FFAEFF4A",
        "16" to "#FFD8FFEA #FF65DF9D #FF41FF99",
        "22" to "#FFBDD3CA #FF8BB6A5 #FFF5FFFB",
        "35" to "#FFD6DAFF #FF959DFD #FF636FFF",
        "36" to "#FFE1D4FF #FFB99AFF #FF8E58FF",
        "38" to "#FFF5E0FF #FFE2A5FF #FFCC62FF",
        "44" to "#FFFFDBD1 #FFFF997A #FFFF693B",
        "59" to "#FFDCDCD5 #FFC6CCA3 #FFBDC874",
        "70" to "#FFFFD5C0 #FFFF935C #FFFF5F0D",
        "71" to "#FFD8E6D8 #FFBFD9BF #FFACC89E",
        "72" to "#FFD4E2D4 #FFC3E9C3 #FFB7F297",
    )

/** Golden hashes were independently produced by the retained Python tools on temporary DOMs.
 * Only numeric representation is normalized (12 significant digits); XML structure, order,
 * attributes, expressions and text are covered. No Python installation is needed by this test.
 */
class WatchfacePythonParityTest {
    private val golden =
        linkedMapOf(
            "apex:configure_indicator_gradient" to "e7d32631dd621103be7ae747dfc88c0f188c8621fc68bc1552f14f9fcfbf5a6c",
            "apex:segmented_progress" to "090c83c877f7e889e4af25a85ea6f1faa20fb882ac5e15cb6e61952c86691fce",
            "apex:restore_native_hands" to "090c83c877f7e889e4af25a85ea6f1faa20fb882ac5e15cb6e61952c86691fce",
            "apex:user_flavors" to "090c83c877f7e889e4af25a85ea6f1faa20fb882ac5e15cb6e61952c86691fce",
            "apex:unify_apex_progress_settings" to "889d307e7c612e490bcd827bf3c21913a0fce89d5a5bb420361b188908bec7fb",
            "apex:curated_palettes" to "0330d007d76f6ed99972b34ff1c6ccd1c58061032dad961fb9e0e5c4a61b4ae4",
            "apex:configure_apex_progress" to "090c83c877f7e889e4af25a85ea6f1faa20fb882ac5e15cb6e61952c86691fce",
            "orbit:configure_indicator_gradient" to "04358df91c4f74e3b46e7fb77470151f58adccde74f7c087e0f2f684295b6387",
            "orbit:segmented_progress" to "04358df91c4f74e3b46e7fb77470151f58adccde74f7c087e0f2f684295b6387",
            "orbit:restore_native_hands" to "04358df91c4f74e3b46e7fb77470151f58adccde74f7c087e0f2f684295b6387",
            "orbit:user_flavors" to "04358df91c4f74e3b46e7fb77470151f58adccde74f7c087e0f2f684295b6387",
            "apex:legacy_configure" to "e32f39b5e5245dd383b29ceebe92f476111bccff2fdbba108a4d08391e9a9d96",
            "apex:simplify_editor" to "1ad23b3d589e20505952f4716cba0227c00476ee60b3db8c806e942bcf65195f",
        )

    // Rebranding changes only component namespaces; historical geometry/expression hashes remain fixed.
    private fun normalize(value: String) =
        Regex("(?<![A-Za-z_])[-+]?\\d+(?:\\.\\d+)?(?:e[-+]?\\d+)?").replace(value.replace("app.sugarlicious.complications.", "app.aapswear.complications.")) { match ->
            match.value
                .toBigDecimal(MathContext(12))
                .stripTrailingZeros()
                .toPlainString()
        }

    private fun tree(element: Element): JsonObject =
        buildJsonObject {
            put("tag", element.tagName)
            put("attrs", buildJsonObject { element.attrs().toSortedMap().forEach { (k, v) -> put(k, normalize(v)) } })
            put(
                "text",
                normalize(
                    (0 until element.childNodes.length)
                        .asSequence()
                        .map { element.childNodes.item(it) }
                        .takeWhile { it.nodeType != org.w3c.dom.Node.ELEMENT_NODE }
                        .filter { it.nodeType == org.w3c.dom.Node.TEXT_NODE }
                        .joinToString("") { it.nodeValue }
                        .trim(),
                ),
            )
            put("children", JsonArray(element.children().map(::tree)))
        }

    @Test fun everyMigratedDomTransformationMatchesPythonSemanticOutput() {
        val repo = watchfaceRepositoryRoot()
        val failures = mutableListOf<String>()
        golden.forEach { (key, expected) ->
            val (family, command) = key.split(':')
            // Historical parity hashes require historical input, independent of new product features.
            val source = if (family == "orbit") repo.resolve("tools/maintenance/src/test/resources/dom-parity-input/orbit") else repo.resolve("tools/maintenance/src/test/resources/dom-parity-input/apex")
            val face = parseXml(source.resolve(if (family == "orbit") "watchface.xml" else "raw/watchface.xml"))
            val strings = parseXml(source.resolve(if (family == "orbit") "strings.xml" else "values/strings.xml"))
            when (command) {
                "configure_indicator_gradient" -> configureIndicatorGradient(face, family)
                "segmented_progress" -> configureSegmentedProgress(face, family)
                "restore_native_hands" -> restoreNativeHands(face, family)
                "user_flavors" -> replaceUserFlavors(face, strings, family)
                "unify_apex_progress_settings" -> unifyApexProgressSettings(face, strings)
                "curated_palettes" -> {
                    val original = parseXml(source.resolve("raw/watchface.xml"))
                    applyApexPalettes(face, strings)
                    for (role in listOf("materialAccent", "materialSubTheme")) {
                        for ((id, colors) in revisedPalette) {
                            val path = "UserConfigurations/ColorConfiguration[@id='$role']/ColorOption[@displayName='curated_palette_$id']"
                            val option = face.need(path)
                            val historical = original.need(path).attr("colors")
                            val extra = historical.substringAfter(' ').substringAfter(' ').substringAfter(' ', "")
                            assertEquals(listOfNotNull(colors, extra.takeIf { it.isNotEmpty() }).joinToString(" "), option.attr("colors"), path)
                            option.set("colors" to historical)
                        }
                        val palette = face.need("UserConfigurations/ColorConfiguration[@id='$role']")
                        val khaki = palette.need("ColorOption[@displayName='curated_palette_59']")
                        val olive = palette.need("ColorOption[@displayName='curated_palette_61']")
                        assertEquals(olive, khaki.nextSibling)
                        palette.insertBefore(olive, khaki)
                    }
                }
                "configure_apex_progress" -> fitOuterValueText(face)
                "legacy_configure" -> {
                    val configs = face.need("UserConfigurations")
                    configs.need("ListConfiguration[@id='progressBars']").remove()
                    configs.add("BooleanConfiguration", "id" to "progressGradient", "defaultValue" to "TRUE")
                    configureApexProgress(face, strings)
                }
                "simplify_editor" -> {
                    face.need("Scene/ComplicationSlot[@slotId='7']/Complication[@type='LONG_TEXT']").set("type" to "SMALL_IMAGE")
                    simplifyApexEditor(face, strings)
                    for (slot in face.all("Scene/ComplicationSlot")) {
                        val dim = slot.need("Variant[@mode='AMBIENT' and @target='alpha']")
                        assertEquals("204", dim.attr("value"))
                        assertEquals("0.5", dim.attr("duration"))
                        assertEquals("0.5", dim.attr("startOffset"))
                        assertEquals("CUBIC_BEZIER", dim.attr("interpolation"))
                        assertEquals("0.33 0 0.67 1", dim.attr("controls"))
                        for (attribute in listOf("duration", "startOffset", "interpolation", "controls")) dim.removeAttribute(attribute)
                        val prior = if (slot.attr("slotId") in listOf("6", "7")) "160" else "0"
                        dim.set("value" to prior)
                    }
                }
            }
            if (command == "restore_native_hands" || command == "curated_palettes") {
                assertAndRemoveAmbientClockOverlay(face, family)
            }
            val data = JsonArray(listOf(tree(face), tree(strings))).toString()
            val actual = MessageDigest.getInstance("SHA-256").digest(data.toByteArray()).joinToString("") { "%02x".format(it) }
            if (expected != actual) {
                Files.writeString(repo.resolve("tools/maintenance/build/$family-$command-kotlin.json"), data)
                failures += "$key expected=$expected actual=$actual"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}

/** Check the ambient layer added after the Python migration, then compare the original DOM. */
internal fun assertAndRemoveAmbientClockOverlay(root: Element, family: String) {
    val scene = root.need("Scene")
    val interactive =
        if (family == "orbit") {
            scene.need("Group[@name='hands']")
        } else {
            scene.one("Group[@name='inset-hands-and-indicators']") ?: scene.need("Group[@name='hands-and-indicators']")
        }
    val ambient = scene.need("Group[@name='ambient-native-clock']")
    assertEquals(scene.children().indexOf(interactive) + 1, scene.children().indexOf(ambient))
    assertEquals("0", ambient.attr("alpha"))
    assertEquals("255", ambient.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
    val selection = ambient.one("Condition")
    if (selection == null) {
        val clock = ambient.need("AnalogClock")
        assertEquals(listOf("HourHand", "MinuteHand"), clock.children().map { it.tagName })
        assertEquals(listOf("hour_hand", "minute_hand"), clock.children().map { it.attr("resource") })
        assertTrue(clock.children().all { it.attr("tintColor") == "#FFFFFFFF" })
        assertEquals(2, ambient.all("PartDraw[@name='ambient-center-hub']/Ellipse").size)
    } else {
        val options = selection.all("Compare")
        assertEquals(4, options.size)
        val interactiveSelection =
            interactive.all(".//Condition").first { candidate ->
                candidate.all("Compare").map { it.attr("expression") } == options.map { it.attr("expression") }
            }
        assertEquals(
            interactiveSelection.all("Expressions/Expression").map { it.textContent },
            selection.all("Expressions/Expression").map { it.textContent },
        )
        for ((ambientOption, interactiveOption) in options.zip(interactiveSelection.all("Compare"))) {
            val clock = ambientOption.need("AnalogClock")
            val foreground = interactiveOption.need(".//AnalogClock[@x='0'][@y='0'][HourHand and MinuteHand]")
            assertEquals(listOf("HourHand", "MinuteHand"), clock.children().map { it.tagName })
            assertEquals(listOf("HourHand", "MinuteHand").map { foreground.need(it).attr("resource") }, clock.children().map { it.attr("resource") })
            assertTrue(clock.children().all { it.attr("tintColor") == "#FFFFFFFF" })
            assertTrue(
                ambientOption.one("PartDraw[@name='ambient-center-hub']") != null ||
                    ambientOption.all("PartImage/Image").any { it.attr("resource") in setOf("grey_dot", "orbit_custom_hub_4") },
            )
        }
    }
    val interactiveVisibility = interactive.need("Variant[@mode='AMBIENT'][@target='alpha']")
    assertEquals("0", interactiveVisibility.attr("value"))
    interactiveVisibility.remove()
    ambient.remove()
}
