package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.watchface.APEX_DEFAULT_METALLIC
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.apexModePalettes
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.generateSugarWearEditor
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.one
import app.sugarlicious.tools.maintenance.watchface.parseXml
import app.sugarlicious.tools.maintenance.watchface.readableApexInk
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SugarWearEditorIntegrationTest {
    private val watchfaces = Path.of(System.getProperty("maintenance.repositoryRoot"), "watchfaces")

    @Test fun `ApeX Metallic Sage reflections keep the selected hue`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val fill = face.need("Scene//PartDraw[@name='apex_dial_apex_salbei']/Ellipse/Fill/SweepGradient")
        val colors = fill.attr("colors").split(' ').map { it.takeLast(6).toInt(16) }
        val positions = fill.attr("positions").split(' ')
        assertEquals(positions.size, colors.size)
        assertEquals(colors.first(), colors.last())
        val green = colors.map { (it shr 8) and 255 }
        assertTrue(green.min() >= 38 && green.max() >= 62)
        for ((color, g) in colors.zip(green)) {
            assertTrue(kotlin.math.abs((color shr 16) / g.toDouble() - 114.0 / 151) < .02)
            assertTrue(kotlin.math.abs((color and 255) / g.toDouble() - 137.0 / 151) < .02)
        }
    }

    @Test fun `ApeX keeps sage in the solid and metallic modes and uses the Ultra AMOLED palettes`() {
        val source = Files.readAllLines(watchfaces.parent.resolve("tools/watchface-assets/ultra_analog_palette.csv")).drop(1)
        val originals = source.associate { it.substringBefore(',') to it.substringAfter(',') }
        assertEquals(63, originals.size)
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val settings = face.need("UserConfigurations")
        val (metallic, solid) = originals.entries.partition { "_metallic_" in it.key }
        val (black, normal) = solid.partition { "_solid_black_" in it.key }
        assertEquals(15, metallic.size)
        assertEquals(24, black.size)
        assertEquals(24, normal.size)
        val combinations = source.filter { ' ' in it.substringAfter(',') }.map { it.substringBefore(',') }.toSet()
        val spectrum = "#FFFF4747 #FFFFBA36 #FF27ADFF #FFB64EFF"
        val metallicColors =
            metallic.associate { it.toPair() } +
                ("apex_salbei" to "#FF729789") +
                (APEX_DEFAULT_METALLIC to "#FFB6C620 $spectrum")
        val rendered =
            Files
                .readAllLines(watchfaces.parent.resolve("tools/watchface-assets/ultra_analog_rendered_colors.csv"))
                .drop(1)
                .associate { it.substringBefore(',') to it.substringAfter(',').split(',') }
        assertEquals(originals.keys, rendered.keys)
        val expected =
            mapOf(
                "solidAccent" to normal.associate { it.toPair() } + ("apex_salbei" to "#FFE1ECE9"),
                "blackAccent" to black.associate { it.toPair() } + ("apex_salbei" to "#FFE1ECE9"),
                "metallicAccent" to metallicColors,
            )
        val renderingPalettes = apexModePalettes()
        for ((id, choices) in expected) {
            val config = settings.need("ColorConfiguration[@id='$id']")
            val rendering = renderingPalettes.getValue(id).associateBy { it.id }
            val options =
                config.all("ColorOption").associate {
                    val colors = it.attr("colors").split(' ')
                    val option = it.attr("id")
                    val expectedSwatches = choices.getValue(option).split(' ')
                    assertEquals(expectedSwatches.size, colors.size, option)
                    assertTrue(kotlin.math.abs(expectedSwatches.first().drop(1).toLong(16) - colors.first().drop(1).toLong(16)) <= 1, option)
                    assertEquals(expectedSwatches.drop(1), colors.drop(1), option)
                    rendered[option]?.let { reference ->
                        val inks =
                            if (option.startsWith("ultra_analog_solid_color_")) {
                                listOf(
                                    readableApexInk(reference[1], reference[0], 4.5),
                                    readableApexInk(reference[2], "#FFFAFAFA", 4.5),
                                    reference[4],
                                    readableApexInk(reference[5], reference[0], 3.0),
                                )
                            } else {
                                listOf(reference[1], reference[2], reference[4], reference[5])
                            }
                        assertEquals(inks, rendering.getValue(option).inks.drop(1), option)
                    }
                    it.attr("id") to colors.first()
                }
            assertEquals(options.size, options.values.toSet().size, id)
            val order = choices.keys.sortedBy { it in combinations }
            val expectedOrder = if (id == "metallicAccent") order else order.minus("apex_salbei").toMutableList().apply { add(12, "apex_salbei") }
            assertEquals(expectedOrder, options.keys.toList(), id)
            assertTrue(config.attr("defaultValue") in options)
        }
        assertTrue(settings.all("*[@id='amoledSage']").isEmpty())
        assertEquals(APEX_DEFAULT_METALLIC, settings.need("ColorConfiguration[@id='metallicAccent']").attr("defaultValue"))
        val labels = parseXml(watchfaces.resolve("apex/src/main/res/values/ultra_analog_colors.xml"))
        assertEquals("Bunt", labels.need("string[@name='$APEX_DEFAULT_METALLIC']").textContent)
        assertEquals(19, settings.all("*[@id]").size)
        assertTrue(settings.all("ColorConfiguration[@id='normalAccent']").isEmpty())
        val amoled = settings.all("ColorConfiguration[@id='materialAccent']/ColorOption")
        assertEquals(72, amoled.size)
        assertEquals(APEX_DEFAULT_METALLIC, settings.all("ColorConfiguration[@id='metallicAccent']/ColorOption").last().attr("id"))
        assertEquals(listOf("48", "49", "50"), amoled.take(3).map { it.attr("id") })
        val ids = amoled.map { it.attr("id") }
        val choices = amoled.map { it.attr("colors").split(' ') }
        for ((id, expectedDefault) in listOf("materialAccent" to "37", "materialSubTheme" to "83", "indexInk" to "48")) {
            val color = settings.need("ColorConfiguration[@id='$id']")
            assertEquals(expectedDefault, color.attr("defaultValue"))
            val options = color.all("ColorOption")
            assertEquals(ids, options.map { it.attr("id") })
            val tones = if (id == "indexInk") choices.map { listOf(it[0], it[2]) } else choices
            assertEquals(tones, options.map { it.attr("colors").split(' ') })
            assertTrue(settings.all("Flavors/Flavor/Configuration[@id='$id']").all { it.attr("optionId") in ids })
        }
        assertTrue(settings.all("*[@id='individualComplicationColors' or @id='indexColorAreas']").isEmpty())
        val scene = face.need("Scene")
        val background = scene.need("Condition/Compare/Group[@name='apex-metallic-background']")
        assertEquals("512", background.attr("width"))
        assertEquals("512", background.attr("height"))
        assertTrue(background.all("Transform[@target='scaleX' or @target='scaleY']").isEmpty())
        val layers = scene.all("*")
        val surface = background.need("ancestor::Condition[1]")
        assertTrue(layers.indexOf(surface) < layers.indexOf(scene.need("Group[@name='fixed-outer-indices']")))
        assertEquals("[CONFIGURATION.complicationColorStyle] == \"metallic\"", background.need("Condition/Expressions/Expression").textContent)
        assertEquals("0", background.need("Variant[@mode='AMBIENT']").attr("value"))
        assertTrue(background.all(".//PartDraw[@blendMode]").isEmpty())
        val gradients = background.all(".//SweepGradient")
        assertEquals(1, gradients.size)
        background.need(".//PartDraw[@name='apex_dial_apex_salbei']/Ellipse/Fill/SweepGradient")
        assertEquals(15, background.all(".//PartImage/Image[starts-with(@resource,'ultra_analog_metal_bg_')]").size)
        assertEquals(48, scene.all(".//Group[@name='apex-reference-circle-textures']//PartImage").size)
        for (gradient in gradients) {
            assertEquals("360", gradient.attr("endAngle"))
            assertTrue(gradient.attr("colors").split(' ').all { it.startsWith("#FF") })
        }
        val accent = face.need("Scene/PartDraw[@name='apexEditorAccent']/Transform").attr("value")
        for (binding in listOf("metallicAccent.0", "solidAccent.0", "blackAccent.0", "[CONFIGURATION.materialAccent.0]")) {
            assertTrue(binding in accent, binding)
        }
        val hand = face.need("Scene/PartDraw[@name='apexEditorHandAccent']/Transform").attr("value")
        assertTrue("[CONFIGURATION.indexInk.0]" in hand)
        val solidWhite = "[CONFIGURATION.complicationColorStyle] == \"normal\" ? (#FFFFFFFF)"
        assertTrue(solidWhite in hand)
        assertTrue(solidWhite in scene.need("PartDraw[@name='apexHandSetTwoFill']/Transform").attr("value"))
        assertTrue(solidWhite.replace("#FFFFFFFF", "#FF000000") in scene.need("PartDraw[@name='apexHandSetTwoInk']/Transform").attr("value"))
        val ambient = scene.need("Group[@name='ambient-native-clock']/Condition")
        val solidHands = ambient.need("Compare[@expression='ambient_solid_hand_set_two']/AnalogClock")
        for (tag in listOf("HourHand", "MinuteHand")) {
            assertEquals(listOf("#FFFFFFFF", "#FF000000"), solidHands.all(tag).map { it.attr("tintColor") })
        }
        val analogFace = scene.need("PartDraw[@name='apexUltraAnalogInk']/Transform").attr("value")
        val analogInset = scene.need("PartDraw[@name='apexAnalogInset']/Transform").attr("value")
        assertTrue("[CONFIGURATION.solidAccent.0] == #FFE1ECE9) ? #FF000000" in analogFace)
        assertTrue("[CONFIGURATION.solidAccent.0] == #FFE1ECE9) ? #FFFFFFFF" in analogInset)
        val normalStyle = "[CONFIGURATION.complicationColorStyle] == \"normal\""
        val activeInk = scene.need("PartDraw[@name='apexHandInk']/Transform").attr("value")
        assertTrue(activeInk.startsWith("$normalStyle && !([CONFIGURATION.handStyle] == \"ultra_analog\" || [CONFIGURATION.handStyle] == \"1\") ? #FF000000"))
        for (tag in listOf("HourHand", "MinuteHand")) {
            val transparent = scene.need(".//Group[@name='hand-style-1']/Condition/Default/AnalogClock/$tag")
            assertTrue(!transparent.hasAttribute("tintColor"))
        }
        assertTrue("$normalStyle ? [REFERENCE.apexAnalogInset]" in scene.need("PartDraw[@name='apexAmbientHandInk']/Transform").attr("value"))
        assertTrue("$normalStyle ? [REFERENCE.apexUltraAnalogInk]" in scene.need("PartDraw[@name='apexAmbientInsetInk']/Transform").attr("value"))
        assertTrue("#FF3A3A3A" in scene.need("PartDraw[@name='apexCircleBase']/Transform").attr("value"))
    }

    @Test fun `ApeX and Orbit group dial and index settings between colors and progress`() {
        val apex = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml")).all("UserConfigurations/*[@id]").map { it.attr("id") }
        val orbit = parseXml(watchfaces.resolve("orbit/src/main/res/raw/watchface.xml")).all("UserConfigurations/*[@id]").map { it.attr("id") }
        assertEquals(
            listOf(
                "handStyle",
                "secondStyle",
                "complicationColorStyle",
                "solidAccent",
                "blackAccent",
                "metallicAccent",
                "materialAccent",
                "materialSubTheme",
                "indexInk",
                "indexStyle",
                "outerIndexRing",
                "backgroundPattern",
            ),
            apex.takeWhile { it != "hourMinuteColor" },
        )
        assertEquals(
            listOf("tertiary", "dialInk", "outer_progress_upper_left"),
            orbit.subList(orbit.indexOf("tertiary"), orbit.indexOf("outer_progress_upper_left") + 1),
        )
        val sharedProgress = listOf("outer_progress_upper_left", "outer_progress_upper_right", "outer_progress_lower_right", "progressGradient")
        assertEquals(sharedProgress, apex.filter { it in sharedProgress })
        assertEquals(sharedProgress, orbit.filter { it in sharedProgress })
    }

    @Test fun `ApeX exposes both background patterns as a global editor setting`() {
        val res = watchfaces.resolve("apex/src/main/res")
        val settings = parseXml(res.resolve("raw/watchface.xml")).need("UserConfigurations")
        val label = parseXml(res.resolve("values/strings.xml")).need("string[@name='background_pattern']")
        val pattern = settings.need("ListConfiguration[@id='backgroundPattern']")
        assertEquals("Hintergrundmuster", label.textContent)
        assertEquals("background_pattern", pattern.attr("displayName"))
        assertEquals(listOf("0", "1", "2"), pattern.all("ListOption").map { it.attr("id") })
        assertTrue(settings.all("ListConfiguration[@id='complicationColorStyle']/ListOption[@childSettingIds]").isEmpty())
    }

    @Test fun `each editable setting has a tintable full dial mask and an accessibility label`() {
        for (face in listOf("apex", "orbit", "vigil")) {
            val source = if (face == "vigil") "wff4" else "main"
            val res = watchfaces.resolve("$face/src/$source/res")
            val document = parseXml(res.resolve("raw/watchface.xml"))
            val masks = mutableSetOf<String>()
            for (config in document.all("UserConfigurations/*[@id]")) {
                val id = config.attr("id")
                assertEquals(config.attr("displayName"), config.attr("screenReaderText"), "$face/$id")
                val highlight = config.attr("highlight")
                assertTrue(highlight.isNotEmpty(), "$face/$id")
                if (!masks.add(highlight)) continue
                val image = ImageIO.read(res.resolve("drawable-nodpi/$highlight.png").toFile())
                assertEquals(document.attr("width").toInt(), image.width, "$face/$id")
                assertEquals(document.attr("height").toInt(), image.height, "$face/$id")
                val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
                if (face == "orbit" && id == "normalAccent") {
                    assertTrue(pixels.all { it ushr 24 == 0 }, "$face/$id must show the live palette without an overlay")
                    continue
                }
                assertTrue(pixels.any { it ushr 24 == 255 }, "$face/$id needs opaque contour pixels")
                assertTrue(pixels.any { it ushr 24 == 0 }, "$face/$id needs a transparent background")
                assertTrue(pixels.all { it ushr 24 == 0 || it and 0xffffff == 0xffffff }, "$face/$id must be tintable")
            }
        }
    }

    @Test fun `glucose and delta stay visible without a signal loss ticker`() {
        for (face in listOf("apex", "orbit")) {
            val document = parseXml(watchfaces.resolve("$face/src/main/res/raw/watchface.xml"))
            assertTrue(document.all("Scene//ComplicationSlot//Expression[@name='delta_signal_loss']").isEmpty())
            assertTrue(document.all("Scene//ComplicationSlot//Parameter[contains(@expression,'[SECOND]')]").isEmpty())
            assertTrue(document.all("Scene//ComplicationSlot//PartDraw[@name='glucose-strike']").isNotEmpty())
        }
    }

    @Test fun `modern faces synchronize only the sweep and keep Orbit tick and off option IDs`() {
        for (face in listOf("apex", "orbit", "vigil")) {
            val source = if (face == "vigil") "wff4" else "main"
            val document = parseXml(watchfaces.resolve("$face/src/$source/res/raw/watchface.xml"))
            val sweeps = document.all(".//SecondHand/Sweep")
            assertTrue(sweeps.isNotEmpty(), face)
            assertEquals(setOf("SYNC_TO_DEVICE"), sweeps.map { it.attr("frequency") }.toSet(), face)
            if (face == "apex") {
                val options = document.need("UserConfigurations/ListConfiguration[@id='secondStyle']")
                assertEquals(listOf("1", "0", "1_tick", "0_tick", "2"), options.all("ListOption").map { it.attr("id") })
                val ticks = document.all("Scene//SecondHand/Tick")
                assertEquals(sweeps.size, ticks.size)
                assertTrue(ticks.all { it.attr("duration") == "0.1" && it.attr("strength") == "0.2" })
                val trail = document.need("Scene//PartImage[@name='second-trail']")
                assertTrue("floor([SECOND_MILLISECOND])" in trail.need("Transform[@target='angle']").attr("value"))
            }
            if (face == "orbit") {
                val config = document.need("UserConfigurations/ListConfiguration[@id='secondSweep']")
                assertEquals(setOf("0", "1", "2", "3", "0_tick", "1_tick", "2_tick"), config.all("ListOption").map { it.attr("id") }.toSet())
                val ticks = document.all(".//Group[starts-with(@name,'seconds-motion-')]//AnalogClock[not(parent::Group[@name='native-second-hand-shadow'])]/SecondHand/Tick")
                val shadowTicks = document.all(".//Group[@name='native-second-hand-shadow']/AnalogClock/SecondHand/Tick")
                assertEquals(15, ticks.size)
                assertEquals(ticks.size, shadowTicks.size)
                assertTrue((ticks + shadowTicks).all { it.attr("duration") == "0.1" && it.attr("strength") == "0.2" })
            }
        }
        val legacy = parseXml(watchfaces.resolve("vigil/src/main/res/raw/watchface.xml"))
        assertEquals(setOf("15"), legacy.all(".//SecondHand/Sweep").map { it.attr("frequency") }.toSet())
    }

    @Test fun `Vigil variants keep option IDs defaults and provider geometry`() {
        fun read(source: String) = parseXml(watchfaces.resolve("vigil/src/$source/res/raw/watchface.xml"))
        val legacy = read("main")
        val modern = read("wff4")
        for (original in legacy.all("UserConfigurations/*[@id]")) {
            val next = modern.need("UserConfigurations/*[@id='${original.attr("id")}']")
            assertEquals(original.tagName, next.tagName)
            assertEquals(original.attr("defaultValue"), next.attr("defaultValue"))
            assertEquals(original.all("*[@id]").map { it.attr("id") }, next.all("*[@id]").map { it.attr("id") })
        }
        val slots = legacy.all("Scene/ComplicationSlot")
        assertEquals(slots.size, modern.all("Scene/ComplicationSlot").size)
        for (slot in slots) {
            val next = modern.need("Scene/ComplicationSlot[@slotId='${slot.attr("slotId")}']")
            assertTrue(slot.isEqualNode(next) || slot.need("*[starts-with(name(),'Bounding')]").isEqualNode(next.need("*[starts-with(name(),'Bounding')]")))
            assertTrue(slot.need("DefaultProviderPolicy").isEqualNode(next.need("DefaultProviderPolicy")))
        }
    }

    @Test fun `Orbit graph tap binds every configured color pair to its existing deep link`() {
        val rgb = Regex("colorRgb\\((\\d+),(\\d+),(\\d+)\\)")

        fun String.colors() =
            rgb
                .findAll(this)
                .map { match ->
                    "FF" +
                        match.groupValues.drop(1).joinToString("") {
                            it
                                .toInt()
                                .toString(16)
                                .padStart(2, '0')
                                .uppercase()
                        }
                }.toList()
        for (module in listOf("orbit")) {
            val face = parseXml(watchfaces.resolve("$module/src/main/res/raw/watchface.xml"))
            val mode = face.need("Scene//Group[@name='native-graph-popup-tap']/Condition")
            assertEquals("[CONFIGURATION.orbitDisplayMode] == \"normal\"", mode.need("Expressions/Expression").textContent)
            val normal = mode.need("Compare/Condition")
            val normalLink = "app://sugarwear.watchface-graph/orbit?style=normal"
            assertEquals(normalLink, normal.need("Default/PartDraw/Launch").attr("target"))
            val accents = face.all("UserConfigurations/ColorConfiguration[@id='normalAccent']/ColorOption")
            assertEquals(accents.size, normal.all("Compare").size)
            for (accent in accents) {
                val key = "normal_accent_${accent.attr("id")}"
                val expression = normal.need("Expressions/Expression[@name='$key']").textContent
                assertTrue(expression.startsWith("[CONFIGURATION.normalAccent.0] == "))
                val hex = accent.attr("colors").removePrefix("#")
                assertEquals(hex, expression.colors().single())
                assertEquals("$normalLink&accent=$hex", normal.need("Compare[@expression='$key']/PartDraw/Launch").attr("target"))
            }
            val popup = mode.need("Default/Condition")
            val primary = popup.all("Compare")
            val primaryPalette = face.all("UserConfigurations/ColorConfiguration[@id='primary']/ColorOption")
            val secondaryPalette = face.all("UserConfigurations/ColorConfiguration[@id='secondary']/ColorOption")
            val inRangeById = secondaryPalette.associate { it.attr("id") to it.attr("colors").substringBefore(' ').removePrefix("#") }
            assertEquals(78, primary.size)
            for ((choice, option) in primary.zip(primaryPalette)) {
                val expression = popup.need("Expressions/Expression[@name='${choice.attr("expression")}']").textContent
                val (graphColor, outlineColor) = expression.colors()
                val inRange = inRangeById[option.attr("id")] ?: graphColor
                val uri = URI(choice.need("PartDraw/Launch").attr("target"))
                assertEquals("app://sugarwear.watchface-graph/$module?color=$graphColor&inRange=$inRange&outline=$outlineColor", uri.toString())
            }
            assertEquals(1 + accents.size + primary.size, mode.all(".//Launch").size)
        }
    }

    @Test fun `checked-in editor assets regenerate byte for byte`() {
        val temporary = Files.createTempDirectory("sugarwear-editor")
        try {
            for (module in listOf("vigil", "apex", "orbit")) {
                val relative = Path.of("watchfaces/$module/src/main/res/raw/watchface.xml")
                val destination = temporary.resolve(relative)
                Files.createDirectories(destination.parent)
                Files.createDirectories(destination.parent.parent.resolve("values"))
                Files.copy(watchfaces.parent.resolve(relative), destination)
                val drawable = Files.createDirectories(destination.parent.parent.resolve("drawable-nodpi"))
                val face = parseXml(destination)
                if (module == "vigil") {
                    val hands = face.all("Scene//AnalogClock/*[@resource]").map { it.attr("resource") }.distinct()
                    for (asset in hands.filterNot { it.endsWith("_shadow") }) {
                        val file = "$asset.png"
                        Files.copy(watchfaces.resolve("$module/src/main/res/drawable-nodpi").resolve(file), drawable.resolve(file))
                    }
                } else {
                    val handsGroup = if (module == "apex") "hand-variants" else "hands"
                    val previewInputs =
                        if (module == "apex") {
                            listOf(
                                "ultra_analog_index_duo_num_01",
                                "ultra_analog_index_duo_num_02",
                                "ultra_analog_index_num_dot",
                                "ultra_analog_sec_vi",
                                "ultra_analog_editor_hand_01",
                                "ultra_analog_editor_hand_02",
                                "ultra_analog_editor_style_01",
                                "ultra_analog_editor_style_02",
                                "ultra_analog_editor_style_03",
                                "original_outer_indices",
                                "original_outer_hour_markers",
                                "ultra_analog_metal_comp_13",
                                "ultra_analog_index_bg_01",
                                "ultra_analog_index_bg_02",
                                "orbit_custom_hub_4",
                            ) + (1..14).map { "ultra_analog_metal_comp_%02d_small".format(it) }
                        } else {
                            listOf(
                                "hour_indices",
                                "orbit_date_2",
                                "orbit_date_8",
                                "orbit_minute_indices",
                                "orbit_option_secondsweep_2",
                                "orbit_option_secondsweep_2_tick",
                                "orbit_custom_hour_4",
                                "orbit_custom_hub_4",
                                "ultra_metal_bg_10",
                                "sugarwear_ultra_metallic_light",
                                "orbit_custom_minute_4",
                                "minimal_analog_seconds",
                            )
                        }
                    // Ultra previews also consume the supplied shadow layers, unlike the generated shadows.
                    val handResources =
                        face.all(
                            "Scene//Group[@name='$handsGroup']//AnalogClock/*[@resource and " +
                                "(starts-with(@resource,'ultra_') or not(contains(@resource,'_shadow')))]",
                        )
                    val defaultMetallic = face.one("UserConfigurations/ColorConfiguration[@id='metallicAccent']")?.attr("defaultValue")
                    val metallicTexture = face.one("Scene//PartImage[@name='apex_dial_$defaultMetallic']/Image")?.attr("resource")
                    val names =
                        previewInputs + handResources.map { it.attr("resource") } +
                            listOfNotNull(metallicTexture, "second_hand_tblack", "base_hands_hr", "base_hands_min", "base_hands_sec")
                    for (asset in names.distinct()) {
                        val file = "$asset.png"
                        Files.copy(watchfaces.resolve("$module/src/main/res/drawable-nodpi").resolve(file), drawable.resolve(file))
                    }
                }
            }
            generateSugarWearEditor(temporary)
            Files.walk(temporary).use { paths ->
                paths.filter(Files::isRegularFile).forEach { generated ->
                    val name = temporary.relativize(generated)
                    assertEquals(-1L, Files.mismatch(watchfaces.parent.resolve(name), generated), name.toString())
                }
            }
        } finally {
            temporary.toFile().deleteRecursively()
        }
    }

    @Test fun `catalogue renders a full dial and editor previews focus on the selected element`() {
        for (module in listOf("apex", "orbit")) {
            val resources = watchfaces.resolve("$module/src/main/res")
            val metadata = parseXml(resources.resolve("xml/watch_face_info.xml"))
            val catalogue = metadata.need("Preview").attr("value")
            val manifest = parseXml(resources.parent.resolve("AndroidManifest.xml"))
            assertEquals(catalogue, manifest.need("application").attr("android:icon"))
            val face = parseXml(resources.resolve("raw/watchface.xml"))
            val previews = face.all("UserConfigurations/ListConfiguration/ListOption").map { it.attr("icon") }.distinct()
            val master = ImageIO.read(resources.resolve("drawable-nodpi/${catalogue.removePrefix("@drawable/")}.png").toFile())
            assertEquals(480, master.width)
            assertEquals(480, master.height)
            for (resource in previews) {
                val image = ImageIO.read(resources.resolve("drawable-nodpi/$resource.png").toFile())
                if (resource.startsWith("apex_option_secondstyle_") ||
                    resource.startsWith("apex_option_indexstyle_") ||
                    resource.startsWith("apex_option_backgroundpattern_") ||
                    resource.startsWith("apex_option_outerindex")
                ) {
                    assertEquals(128, image.width, resource)
                    assertEquals(128, image.height, resource)
                    continue
                }
                if (resource.startsWith("orbit_option_secondsweep_")) {
                    assertEquals(128, image.width, resource)
                    assertEquals(128, image.height, resource)
                    if (!resource.endsWith("_3")) {
                        assertTrue(image.getRGB(64, 32) ushr 24 > 0, resource)
                        val trailing = image.getRGB(35, 36) and 0xFFFFFF
                        assertEquals(!resource.endsWith("_tick"), trailing > 0, resource)
                    }
                    continue
                }
                assertEquals(160, image.width, resource)
                assertEquals(160, image.height, resource)
                assertEquals(0, image.getRGB(0, 0) ushr 24, resource)
                if (resource.startsWith("apex_option_complicationcolorstyle_")) {
                    assertEquals(255, image.getRGB(80, 80) ushr 24, resource)
                    continue
                }
                if (resource.startsWith("apex_option_handstyle_") || resource.startsWith("orbit_option_apexhands_") || resource.startsWith("orbit_option_dialink_")) {
                    assertTrue((20..140).any { x -> (40..145).any { y -> image.getRGB(x, y) ushr 24 > 0 } }, resource)
                    continue
                }
                assertTrue((20..60).any { x -> (39..63).any { y -> image.getRGB(x, y) and 0xFFFFFF > 0xB0B0B0 } }, resource)
            }
        }
    }

    @Test fun `ApeX weather fallback keeps provider text and requires available weather data`() {
        val face = parseXml(watchfaces.resolve("apex/src/main/res/raw/watchface.xml"))
        val right = face.need("Scene/ComplicationSlot[@slotId='5']/Complication[@type='SHORT_TEXT']")
        val fallbacks = right.all(".//Condition[Expressions/Expression[@name='apex_weather_value_in_title']]")
        assertEquals(3, fallbacks.size)
        for (fallback in fallbacks) {
            val titleGate = fallback.need("Expressions/Expression[@name='apex_weather_value_in_title']").textContent
            assertTrue(titleGate.startsWith("textLength([COMPLICATION.TEXT]) == 0"))
            assertEquals("[COMPLICATION.TITLE]", fallback.need("Compare[@expression='apex_weather_value_in_title']//Parameter").attr("expression"))
            val systemGate = fallback.need("Expressions/Expression[@name='apex_weather_value_from_system']").textContent
            assertTrue("[WEATHER.IS_AVAILABLE] && ![WEATHER.IS_ERROR]" in systemGate)
        }
    }
}
