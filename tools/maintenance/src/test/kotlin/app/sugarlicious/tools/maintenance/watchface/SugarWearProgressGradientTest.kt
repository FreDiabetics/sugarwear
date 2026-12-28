package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SugarWearProgressGradientTest {
    private val root = watchfaceRepositoryRoot()
    private val customOnly = "not(ancestor::Compare[@expression='$APEX_PALETTE_EXPRESSION' or @expression='apex_provider_palette'])"

    @Test
    fun apexProgressGradientIsGatedByTheAmoledMode() {
        val apex = parseXml(root.resolve("watchfaces/apex/src/main/res/raw/watchface.xml"))
        val gated = apex.all("Scene//Transform[contains(@value, '[CONFIGURATION.progressGradient]') and contains(@value, 'TRUE')]")
        assertTrue(gated.isNotEmpty())
        assertTrue(gated.all { "$APEX_AMOLED_STYLE &&" in it.attr("value") })
        assertTrue(gated.none { "$APEX_BLACK_STYLE || $APEX_AMOLED_STYLE" in it.attr("value") })
    }

    @Test
    fun normalAndCustomPalettesUseTheSameProgressGradientToggle() {
        val apex = parseXml(root.resolve("watchfaces/apex/src/main/res/raw/watchface.xml"))
        val apexNormal = apex.all("Scene//Compare[@expression='$APEX_PALETTE_EXPRESSION']")
        val normalProgress = apexNormal.flatMap { it.all(".//Group[PartDraw[contains(@name,'-local-gradient')]]") }
        for (style in listOf("gap", "indicator", "ticks")) {
            assertTrue(normalProgress.any { it.attr("name").endsWith("-$style") }, style)
        }
        assertTrue(apexNormal.any { it.one(".//Group[starts-with(@name,'progress-gradient-')]") != null })
        val orbit = parseXml(root.resolve("watchfaces/orbit/src/main/res/raw/watchface.xml"))
        val orbitGradients = orbit.all("Scene//PartDraw[contains(@name,'-local-gradient')]/Transform[@target='alpha']")
        assertTrue(orbitGradients.isNotEmpty())
        for (alpha in orbitGradients) {
            val parentControlsGradient = alpha.one("../../Transform[@target='alpha' and contains(@value,'[CONFIGURATION.progressGradient]')]") != null
            assertTrue("[CONFIGURATION.progressGradient]" in alpha.attr("value") || parentControlsGradient)
        }
    }

    @Test
    fun orbitMetallicUsesTheOppositeHighlightWithoutChangingProgressGeometry() {
        val orbit = parseXml(root.resolve("watchfaces/orbit/src/main/res/raw/watchface.xml"))
        val metallic = orbit.all("Scene//PartDraw[contains(@name,'-metallic-gradient')]")
        assertTrue(metallic.isNotEmpty())
        for (overlay in metallic) {
            val name = overlay.attr("name").replace("-metallic-gradient", "-local-gradient")
            val standard = overlay.need("../PartDraw[@name='$name']")
            assertEquals(standard.need("Arc").attrs(), overlay.need("Arc").attrs(), name)
            val standardSweep = standard.need("Arc/Stroke/SweepGradient")
            val metallicSweep = overlay.need("Arc/Stroke/SweepGradient")
            assertEquals(standardSweep.attr("positions"), metallicSweep.attr("positions"), name)
            val shades = standardSweep.attr("colors").split(' ').map(::shade)
            assertEquals(shades.map { if (it == 0) 178 else 0 }, metallicSweep.attr("colors").split(' ').map(::shade), name)
            assertTrue("!([CONFIGURATION.orbitDisplayMode]" in standard.need("Transform[@target='alpha']").attr("value"), name)
            assertFalse("!([CONFIGURATION.orbitDisplayMode]" in overlay.need("Transform[@target='alpha']").attr("value"), name)
        }
        assertTrue(orbit.all("Scene//PartDraw[contains(@name,'-local-gradient')]/Line/Stroke/Transform[@target='color']").isNotEmpty())
    }

    @Test
    fun apexNormalLightensTheStartAndUsesTheSelectedAccent() {
        val apex = parseXml(root.resolve("watchfaces/apex/src/main/res/raw/watchface.xml"))
        val normal = apex.need("Scene//Compare[@expression='$APEX_PALETTE_EXPRESSION']//Group[@name='outer-upper_right-gap']")
        val sweep = normal.need("PartDraw[@name='filled-progress-local-gradient']/Arc/Stroke/SweepGradient")
        assertTrue(shade(sweep.attr("colors").substringBefore(' ')) > shade(sweep.attr("colors").substringAfterLast(' ')))
        val background = apex.need("Scene//Compare[@expression='apex_solid_dial_active']")
        assertEquals("[CONFIGURATION.solidAccent.0]", background.need("Condition/Default/PartDraw/Ellipse/Fill").attr("color"))
        assertTrue("[REFERENCE.apexOuterMinor]" in apex.need("Scene//Group[@name='fixed-outer-indices']/PartImage/Transform[@target='tintColor']").attr("value"))
        val dots = apex.need("Scene//Group[@name='minute-dots']")
        assertEquals("#FFFFFFFF", dots.attr("tintColor"))
        val dotInk = dots.need("Transform[@target='tintColor']").attr("value")
        assertEquals("[REFERENCE.apexMinuteDot]", dotInk)
        assertTrue("#FF61646A" in apex.need("Scene/PartDraw[@name='apexMinuteDot']/Transform").attr("value"))
        val seconds = apex.all("Scene//Group[@name='seconds-color-1' or @name='orbit-custom-seconds-1']/Transform[@target='tintColor']")
        assertTrue(seconds.isNotEmpty() && seconds.all { "[REFERENCE.apexReferenceSeconds]" in it.attr("value") })
    }

    @Test
    fun sweepStaysAnchoredToTheFullTrack() {
        for (face in listOf("apex", "orbit")) {
            val xml = parseXml(root.resolve("watchfaces/$face/src/main/res/raw/watchface.xml"))
            val group = xml.need("Scene//Group[@name='outer-upper_right-gap' and $customOnly]")
            val overlay = group.need("PartDraw[@name='filled-progress-local-gradient']/Arc")
            val sweep = overlay.need("Stroke/SweepGradient")
            val fillEnd = overlay.need("Transform[@target='endAngle']").attr("value")
            assertTrue(fillEnd.contains("[COMPLICATION.RANGED_VALUE_VALUE]"), face)
            assertTrue(sweep.all("Transform").isEmpty(), face)
            assertTrue(sweep.attr("startAngle").toDouble() < overlay.attr("startAngle").toDouble(), face)
            assertTrue(sweep.attr("endAngle").toDouble() > overlay.attr("endAngle").toDouble(), face)
        }
    }

    @Test
    fun gradientExportReproducesTheShippedFace() {
        for (face in listOf("apex", "orbit")) {
            val path = root.resolve("watchfaces/$face/src/main/res/raw/watchface.xml")
            val shipped = parseXml(path)
            val generated = parseXml(path)
            configureIndicatorGradient(generated, face)
            val export = Files.createTempFile("sugarwear-$face-progress", ".xml")
            try {
                writeXml(generated, export)
                assertTrue(shipped.isEqualNode(parseXml(export)), "$face: gradient regeneration changed the shipped scene")
            } finally {
                Files.deleteIfExists(export)
            }
        }
    }

    @Test
    fun roundProgressUsesOneRoundedStrokeShapeWithoutSeparateCaps() {
        for (face in listOf("apex", "orbit")) {
            val xml = parseXml(root.resolve("watchfaces/$face/src/main/res/raw/watchface.xml"))
            val groups =
                xml.all("Scene//Group[not(ancestor::Group[@name='apex-provider-palette'])]").filter {
                    it.attr("name").matches(Regex("progress-gradient-[456]|(inner-[45]|round(-goal)?)-gradient"))
                }
            assertEquals(if (face == "apex") 6 else 4, groups.size, face)
            for (group in groups) {
                assertFalse(group.all(".//Ellipse").isNotEmpty(), group.attr("name"))
                val base = group.need("PartDraw[not(@name)]")
                val shaded = group.need("PartDraw[Arc/Stroke/SweepGradient]")
                val baseArc = base.need("Arc")
                val gradientArc = shaded.need("Arc")
                assertEquals("ROUND", gradientArc.need("Stroke").attr("cap"))
                for (key in listOf("centerX", "centerY", "width", "height", "direction")) {
                    assertEquals(baseArc.attr(key), gradientArc.attr(key), key)
                }
                assertEquals(baseArc.attr("centerX").toDouble(), shaded.attr("pivotX").toDouble() * shaded.attr("width").toDouble(), 0.00001)
                assertEquals(baseArc.attr("centerY").toDouble(), shaded.attr("pivotY").toDouble() * shaded.attr("height").toDouble(), 0.00001)
                val rotation = shaded.attr("angle").toDouble()
                for (key in listOf("startAngle", "endAngle")) {
                    assertEquals(baseArc.attr(key).toDouble(), gradientArc.attr(key).toDouble() + rotation, 0.00001)
                }
                val sweep = gradientArc.need("Stroke/SweepGradient")
                val clockwise = gradientArc.attr("direction") == "CLOCKWISE"
                assertTrue(sweep.all("Transform").isEmpty())
                val stops = sweep.attr("colors").split(" ").map(::shade)
                val reverse = group.one("ancestor::Compare[@expression='$APEX_PALETTE_EXPRESSION']") != null
                assertTrue(if (clockwise != reverse) stops.first() < stops.last() else stops.first() > stops.last())
            }
        }
    }

    @Test
    fun independentToggleAndLocalArcBounds() {
        for (face in listOf("apex", "orbit")) {
            val xml = parseXml(root.resolve("watchfaces/$face/src/main/res/raw/watchface.xml"))
            val setting = xml.need("UserConfigurations/ListConfiguration[@id='progressGradient']")
            assertEquals(if (face == "apex") "TRUE" else "FALSE", setting.attr("defaultValue"))
            val groups = xml.all("Scene//Group[not(ancestor::Group[@name='apex-provider-palette'])]").filter { it.attr("name").startsWith("outer-") }
            val overlays = groups.flatMap { it.all("PartDraw") }.filter { it.attr("name").endsWith("-local-gradient") }
            assertTrue(overlays.size >= if (face == "apex") 81 else 71, face)
            val referenceGroups =
                xml.all("Scene//Group[not(ancestor::Group[@name='apex-provider-palette'])]").filter {
                    it.attr("name").matches(Regex("outer-(upper_left|lower_right)-(available-track|delta-scale|age-scale)"))
                }
            assertEquals(if (face == "apex") 4 else 2, referenceGroups.size)
            for (group in referenceGroups) {
                assertTrue(group.all("PartDraw").none { it.attr("name").endsWith("-local-gradient") })
            }
            for (overlay in overlays) {
                val group = overlay.parentNode as Element
                val originalName = overlay.attr("name").removeSuffix("-local-gradient").removeSuffix("-signed")
                val original = group.need("PartDraw[@name='$originalName']")
                val stroke = original.need("Arc/Stroke | Line/Stroke")
                val apexNormal = face == "apex" && overlay.one("ancestor::Compare[@expression='$APEX_PALETTE_EXPRESSION']") != null
                if (apexNormal && overlay.one("Arc") != null) {
                    val tint = overlay.need("Transform[@target='tintColor']").attr("value")
                    assertEquals("$APEX_AMOLED_STYLE ? [REFERENCE.apexComplicationInk0] : #B2FFFFFF", tint)
                } else {
                    assertEquals("", overlay.attr("tintColor"))
                }
                if (face == "apex" && !apexNormal) {
                    assertTrue(stroke.attr("color") in setOf("[REFERENCE.apexComplicationInk0]", "[REFERENCE.apexComplicationInk2]"))
                }
                assertTrue(overlay.need("Transform[@target='alpha']").attr("value").contains("[CONFIGURATION.progressGradient]"))
                val arc = overlay.one("Arc")
                if (arc != null) {
                    val originalArc = original.need("Arc")
                    assertEquals(originalArc.attrs(), arc.attrs())
                    assertEquals(originalArc.all("Transform").map { it.attrs() }, arc.all("Transform").map { it.attrs() })
                    val sweep = arc.need("Stroke/SweepGradient")
                    for (key in listOf("centerX", "centerY")) {
                        assertEquals(originalArc.attr(key), sweep.attr(key))
                    }
                    val positions = sweep.attr("positions").split(" ").map(String::toDouble)
                    assertEquals(sweep.attr("colors").split(" ").size, positions.size)
                    assertEquals(0.0, positions.first())
                    assertEquals(1.0, positions.last())
                    assertTrue(positions.zipWithNext().all { (left, right) -> left < right })
                    assertEquals("#FFFFFFFF", arc.need("Stroke").attr("color"))
                    assertTrue(sweep.attr("startAngle").toDouble() >= 0.0)
                    assertTrue(sweep.attr("endAngle").toDouble() <= 360.0)
                } else {
                    assertEquals(original.need("Line").attrs(), overlay.need("Line").attrs())
                    val baseColor = original.need("Line/Stroke/Transform[@target='color']").attr("value")
                    val darkShade = if (face == "apex") "[REFERENCE.apexComplicationInk2]" else "[REFERENCE.orbitSecondary2]"
                    if (!apexNormal && face == "apex") assertTrue(darkShade in baseColor)
                    if (face == "orbit") {
                        assertTrue("[REFERENCE.orbitActiveInk]" in baseColor)
                        assertTrue("102 : 0" in original.need("Transform[@target='alpha']").attr("value"))
                        assertEquals(original.all("Line/Transform").map { it.attrs() }, overlay.all("Line/Transform").map { it.attrs() })
                    }
                    val tickAlpha = original.need("Transform[@target='alpha']").attr("value")
                    val activeAlpha =
                        if (face == "orbit") {
                            tickAlpha
                                .substringAfter(") == 255 ? 255 : 102) : (")
                                .dropLast(1)
                                .replace("""([CONFIGURATION.orbitDisplayMode] == "black" ? 255 : ([CONFIGURATION.orbitDisplayMode] == "normal" ? 102 : 0))""", "77")
                        } else {
                            tickAlpha
                        }
                    assertTrue("($activeAlpha) == 255" in overlay.need("Transform[@target='alpha']").attr("value"))
                }
            }
            val centers =
                xml.all("Scene//Group[not(ancestor::Compare[@expression='$APEX_PALETTE_EXPRESSION'])]").filter {
                    it.attr("name").matches(Regex("progress-(gradient|solid)-[456]|(inner-[45]|round(-goal)?)-(gradient|solid)"))
                }
            assertEquals(if (face == "apex") 12 else 8, centers.size)
            for (group in centers) {
                val alpha = group.need("Transform[@target='alpha']").attr("value")
                val expected = if (group.attr("name").contains("gradient")) "255 : 0" else "0 : 255"
                val gradientSetting = if (face == "apex") alpha.removeSuffix(")") else alpha
                assertTrue(gradientSetting.contains("[CONFIGURATION.progressGradient]") && gradientSetting.endsWith(expected))
            }
        }
    }

    @Test
    fun signedProgressMirrorsAboutZeroWhileOtherProgressLightensTowardTheEnd() {
        for (face in listOf("apex", "orbit")) {
            val xml = parseXml(root.resolve("watchfaces/$face/src/main/res/raw/watchface.xml"))
            val tickPattern = Regex("(?:delta-tick|age-tick|tick)-[0-9]+")
            var tickGroups = 0
            for (group in xml.all("Scene//Group[$customOnly]")) {
                val ticks = group.all("PartDraw").filter { tickPattern.matches(it.attr("name")) }
                if (ticks.isEmpty()) continue
                val overlays =
                    group.all("PartDraw").filter {
                        it.attr("name").endsWith("-local-gradient") &&
                            it.attr("name") != "delta-zero-highlight-local-gradient" &&
                            it.one("Line") != null
                    }
                if (overlays.isEmpty()) continue
                tickGroups++
                assertEquals(ticks.map { it.attr("name") + "-local-gradient" }, overlays.map { it.attr("name") }, face)
                val strengths = overlays.map { shade(it.need("Line/Stroke").attr("color")) }
                assertTrue(strengths.last() > 0)
                if (group.attr("name") == "outer-upper_left-cgm-ticks") {
                    assertEquals(strengths.reversed(), strengths)
                    val midpoint = strengths.size / 2
                    assertEquals(0, strengths[midpoint])
                    assertTrue(strengths.drop(midpoint).zipWithNext().all { (a, b) -> a <= b })
                } else {
                    assertTrue(strengths.first() < strengths.last())
                    assertTrue(strengths.zipWithNext().all { (a, b) -> a <= b })
                }
            }
            assertTrue(tickGroups > 0, face)
            val delta = xml.need("Scene//Group[@name='outer-upper_left-cgm-gap' and $customOnly]")
            val deltaSweep = delta.need("PartDraw[@name='filled-progress-local-gradient']/Arc/Stroke/SweepGradient")
            val deltaStops = deltaSweep.attr("colors").split(" ").map(::shade)
            assertEquals(deltaStops.reversed(), deltaStops)
            assertEquals(0, deltaStops[deltaStops.size / 2])
            assertTrue(deltaStops.first() > 0)

            val indicator = xml.need("Scene//Group[@name='outer-upper_left-cgm-indicator' and $customOnly]")
            val indicatorSweep = indicator.need("PartDraw[@name='full-progress-bar-local-gradient']/Arc/Stroke/SweepGradient")
            val marks = indicatorSweep.attr("colors").split(" ").map(::shade)
            assertEquals(marks.reversed(), marks)
            assertTrue(marks.first() > 0)
            assertEquals(0, marks[marks.size / 2])
        }
    }

    @Test
    fun batteryTrackStaysNeutralAndVigilHasNoNativeRangedProgress() {
        val orbit = parseXml(root.resolve("watchfaces/orbit/src/main/res/raw/watchface.xml"))
        val battery = orbit.need("Scene//Group[@name='battery-graph']")
        assertEquals(1, battery.all("PartDraw/Arc/Stroke").size)
        assertTrue(battery.all("PartDraw/Arc/Stroke/SweepGradient").isEmpty())
        val fill = battery.need("Group[@name='battery-progress-fill']")
        val sweep = fill.need("PartDraw/Arc/Stroke/SweepGradient")
        assertTrue(sweep.attr("endAngle").toDouble() > 266)
        assertTrue(sweep.all("Transform").isEmpty())

        val vigil = parseXml(root.resolve("watchfaces/vigil/src/main/res/raw/watchface.xml"))
        assertTrue(vigil.all("Scene//Complication[@type='RANGED_VALUE' or @type='GOAL_PROGRESS']").isEmpty())
    }

    private fun shade(argb: String): Int {
        val hex = argb.removePrefix("#")
        val opacity = hex.take(2).toInt(16)
        return when (hex.drop(2)) {
            "FFFFFF" -> opacity
            else -> error("Progress shade must preserve the base hue: $argb")
        }
    }
}
