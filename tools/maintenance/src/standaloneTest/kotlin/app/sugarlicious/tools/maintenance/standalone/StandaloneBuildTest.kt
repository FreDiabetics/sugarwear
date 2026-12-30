package app.sugarlicious.tools.maintenance.standalone

import app.sugarlicious.tools.maintenance.migration.verifyCodefreeVigil
import app.sugarlicious.tools.maintenance.watchface.APEX_OUTER_TRACK_ALPHA
import app.sugarlicious.tools.maintenance.watchface.all
import app.sugarlicious.tools.maintenance.watchface.attr
import app.sugarlicious.tools.maintenance.watchface.attrs
import app.sugarlicious.tools.maintenance.watchface.complicationArtwork
import app.sugarlicious.tools.maintenance.watchface.need
import app.sugarlicious.tools.maintenance.watchface.one
import app.sugarlicious.tools.maintenance.watchface.parseXml
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

class StandaloneBuildTest {
    private val root = Path.of(System.getProperty("maintenance.repositoryRoot"))
    private val shared = Path.of(System.getProperty("maintenance.sharedRoot"))

    @Test fun standaloneBuildUsesItsOwnLibraryModules() {
        val settings = root.resolve("settings.gradle.kts").readText()
        val modules = Regex("\"(:[^\" ]+)\"").findAll(settings).map { it.groupValues[1] }.toSet()
        assertEquals(
            setOf(
                ":core-model",
                ":cgm-protocol",
                ":wear-protocol",
                ":wear-storage",
                ":ui-shared",
                ":complications",
                ":app-sugarwear",
                ":watchfaces:vigil",
                ":watchfaces:apex",
                ":watchfaces:orbit",
                ":watchfaces:aapsv4",
                ":watchfaces:axis",
                ":watchfaces:pulse",
                ":watchfaces:atlas",
                ":watchfaces:aktiv",
                ":watchfaces:tinte",
                ":watchfaces:simpleultra",
                ":tools:maintenance",
            ),
            modules,
        )
        assertFalse("projectDir" in settings || "sharedSourceRoot" in settings)
        assertEquals(root, shared)
        modules.forEach { module ->
            val directory = module.removePrefix(":").replace(':', '/')
            assertTrue(root.resolve("$directory/build.gradle.kts").isRegularFile(), "Local module missing: $module")
        }
        listOf("app-mobile", "app-wear").forEach { assertFalse(root.resolve("$it/build.gradle.kts").exists()) }
    }

    @Test fun standaloneWatchfacesUseTheirOwnPackagesAndProviders() {
        for (name in listOf("vigil", "apex", "orbit")) {
            val module = root.resolve("watchfaces/$name")
            assertContains(module.resolve("build.gradle.kts").readText(), "applicationId = \"app.sugarwear.watchfacepush.$name\"")
            val face = parseXml(module.resolve("src/main/res/raw/watchface.xml"))
            for (policy in face.all(".//DefaultProviderPolicy")) {
                for (attribute in listOf("primaryProvider", "secondaryProvider")) {
                    assertFalse(policy.attr(attribute).startsWith("app.sugarlicious/"))
                }
            }
            assertTrue(face.all(".//Launch").none { it.attr("target").startsWith("app.sugarlicious/") })
        }
    }

    @Test fun independentDialsUseDeclaredComplicationProvidersWithoutBundlingWatchfaceCode() {
        val host = parseXml(root.resolve("app-sugarwear/src/main/AndroidManifest.xml"))
        val services = host.all("application/service").map { it.attr("android:name") }.toSet()
        for (face in listOf("axis", "pulse", "atlas")) {
            val module = root.resolve("watchfaces/$face")
            val manifest = parseXml(module.resolve("src/main/AndroidManifest.xml"))
            assertEquals("false", manifest.need("application").attr("android:hasCode"))
            assertTrue(manifest.all("application/service | uses-permission").isEmpty())
            val dial = parseXml(module.resolve("src/main/res/raw/watchface.xml"))
            val policies = dial.all("Scene/ComplicationSlot/DefaultProviderPolicy[@primaryProvider]")
            assertTrue(policies.isNotEmpty())
            for (policy in policies) {
                val component = policy.attr("primaryProvider")
                if (component.startsWith("app.sugarwear/")) {
                    assertContains(services, component.substringAfter('/'))
                } else {
                    assertTrue(
                        component.startsWith("com.samsung.android.watch.weather/") ||
                            component.startsWith("com.samsung.android.wear.shealth/"),
                    )
                }
            }
        }
    }

    @Test fun pulsePreservesProviderTextAndOffersBothInnerRingStyles() {
        val dial = parseXml(root.resolve("watchfaces/pulse/src/main/res/raw/watchface.xml"))
        for ((position, expected) in listOf("top" to 3, "bottom" to 2, "right" to 1)) {
            val setting = "inner_${position}_style"
            val options = dial.all("UserConfigurations/ListConfiguration[@id='$setting']/ListOption")
            assertEquals(listOf("indicator", "segment"), options.map { it.attr("id") })
            val expressions = dial.all("Scene//Expression[@name='indicator']").map { it.textContent }
            assertEquals(expected, expressions.count { setting in it })
        }
        val tracks = dial.all("Scene//PartDraw[Arc/Stroke[@color='#FF3C3C3C']]")
        assertEquals(4, tracks.size)
        for (track in tracks) {
            val position =
                when (track.need("Arc").attr("startAngle")) {
                    "189" -> "bottom"
                    "287" -> "top"
                    "58" -> "right"
                    else -> error("Unexpected inner progress track")
                }
            assertEquals(
                "[CONFIGURATION.inner_${position}_style] == \"indicator\" ? 0 : 255",
                track.need("Transform[@target='alpha']").attr("value"),
            )
        }
        for (slot in listOf(101, 104, 107, 110, 117, 119)) {
            val ranged = dial.need("Scene/ComplicationSlot[@slotId='$slot']/Complication[@type='RANGED_VALUE']")
            assertTrue(ranged.all(".//Template/Parameter").any { "[COMPLICATION.TEXT]" in it.attr("expression") })
        }
        val indicators = dial.all("Scene//Compare[@expression='indicator']/Group/PartDraw[@renderMode='MASK']")
        assertEquals(6, indicators.size)
        assertTrue(indicators.all { it.all("Arc").size == 2 && it.all("Ellipse").size == 1 })
        for ((slot, alignment) in listOf(119 to "END", 110 to "START")) {
            val values = dial.all("Scene/ComplicationSlot[@slotId='$slot']//PartText/*[@align]")
            assertTrue(values.isNotEmpty() && values.all { it.attr("align") == alignment })
        }
        assertEquals("END", dial.need("Scene/PartText[.//Parameter[contains(@expression,'[STEP_COUNT]')]]/Text").attr("align"))
        val date = dial.need("Scene/PartText/TextCircular/Font/Upper/Template")
        assertEquals(listOf("EEEE", "d", "MMM"), date.all("Parameter").map { it.attr("expression").split('"')[1] })
        assertTrue(date.textContent.startsWith("%s %s. %s"))
    }

    @Test fun pulseOuterValuesGrowAwayFromTheNearestTick() {
        val dial = parseXml(root.resolve("watchfaces/pulse/src/main/res/raw/watchface.xml"))
        for ((slot, alignment) in listOf(117 to "END", 107 to "START")) {
            val outer = dial.need("Scene/ComplicationSlot[@slotId='$slot']")
            val ticks = outer.all("Complication[@type='RANGED_VALUE']//PartDraw[Line]").map { it.attr("angle").toDouble() }
            val values = outer.all(".//PartText/TextCircular")
            assertEquals(if (slot == 117) 3 else 6, values.size)
            for (text in values) {
                assertEquals(alignment, text.attr("align"))
                val anchor = text.attr(if (alignment == "END") "endAngle" else "startAngle").toDouble()
                assertEquals(3.75, ticks.min() - anchor)
                val bounds = outer.need("BoundingArc")
                val radius = bounds.attr("width").toDouble() / 2
                val cap = Math.toDegrees(kotlin.math.asin(bounds.attr("thickness").toDouble() / (2 * radius)))
                assertTrue(bounds.attr("startAngle").toDouble() - cap <= text.attr("startAngle").toDouble())
            }
        }
    }

    @Test fun pulseKeepsFullLowerValueAndUprightUpperProviderIcons() {
        val dial = parseXml(root.resolve("watchfaces/pulse/src/main/res/raw/watchface.xml"))
        val activity = dial.need("Scene/ComplicationSlot[@slotId='119']")
        val lower = activity.all(".//PartText/TextCircular")
        val end = activity.need("BoundingArc").attr("endAngle").toInt()
        assertTrue(end >= 267)
        assertEquals(2, lower.size)
        for (text in lower) {
            assertEquals("END", text.attr("align"))
            assertEquals("COUNTER_CLOCKWISE", text.attr("direction"))
            assertEquals("248", text.attr("endAngle"))
            assertTrue(text.attr("startAngle").toInt() - text.attr("endAngle").toInt() >= 24)
        }
        val icons = dial.all("Scene/ComplicationSlot[@slotId='110']//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")
        assertEquals(4, icons.size)
        assertTrue(icons.all { !it.hasAttribute("angle") && !it.hasAttribute("scaleX") && !it.hasAttribute("scaleY") })
    }

    @Test fun pulseUsesAccentMasksForLowerIconsAndWhiteForOuterLowerLeft() {
        val dial = parseXml(root.resolve("watchfaces/pulse/src/main/res/raw/watchface.xml"))
        val icons = dial.all("Scene/ComplicationSlot[@slotId='104']//PartImage")
        assertEquals(9, icons.size)
        assertTrue(icons.all { it.attr("renderMode") == "MASK" && it.need("parent::Group").attr("tintColor") == "[CONFIGURATION.accent.0]" })
        val outer = dial.all("Scene/ComplicationSlot[@slotId='107']//PartImage")
        assertEquals(5, outer.size)
        assertTrue(outer.all { it.attr("tintColor") == "#FFFFFFFF" })
    }

    @Test fun atlasOnlyOffersGraphStylesForTheFixedGraph() {
        val dial = parseXml(root.resolve("watchfaces/atlas/src/main/res/raw/watchface.xml"))
        val slots = dial.all("Scene/ComplicationSlot[@x='85' and @y='144']")
        assertEquals(1, slots.size)
        val graph = slots.single()
        assertEquals("FALSE", graph.attr("isCustomizable"))
        assertTrue(graph.need("DefaultProviderPolicy").attr("primaryProvider").endsWith(".NativeAtlasGraphComplication"))
        val styles = dial.all("UserConfigurations/ListConfiguration[@id='graph_style']/ListOption")
        assertEquals(listOf("bars", "line", "dots"), styles.map { it.attr("id") })
        assertTrue(graph.all(".//Transform[contains(@value,'[REFERENCE.atlasGraph')]").isEmpty())
        val age = graph.need(".//Group[@name='atlas_plot']/PartText[@name='atlas_measurement_age']")
        assertEquals("[COMPLICATION.TEXT]", age.need("Text/Font/Template/Parameter").attr("expression"))
        assertEquals("END", age.need("Text").attr("align"))
        assertEquals(306, age.attr("x").toInt() + age.attr("width").toInt())
    }

    @Test fun atlasDisplaysComplicationTitlesAndKeepsUnitsOnTheRightArc() {
        val dial = parseXml(root.resolve("watchfaces/atlas/src/main/res/raw/watchface.xml"))
        for (slot in listOf(101, 103)) {
            for (type in listOf("SHORT_TEXT", "RANGED_VALUE")) {
                val complication = dial.need("Scene/ComplicationSlot[@slotId='$slot']/Complication[@type='$type']")
                val parameters = complication.all("PartText/Text/Font/Template/Parameter").map { it.attr("expression") }
                assertContains(parameters, "[COMPLICATION.TITLE]")
                assertTrue(parameters.any { "[COMPLICATION.TEXT]" in it })
            }
        }
        val right = dial.need("Scene/ComplicationSlot[@slotId='107']/Complication[@type='RANGED_VALUE']")
        val label = right.need("Group/PartText/TextCircular/Font/Template/Parameter").attr("expression")
        assertContains(label, "[COMPLICATION.TEXT]")
        assertContains(label, "[COMPLICATION.RANGED_VALUE_MIN] == 0")
        assertContains(label, "[COMPLICATION.RANGED_VALUE_MAX] == 100")
        assertContains(label, "+ \"%\"")
        val providerIcon = right.need("Group/PartImage[Image[@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']]")
        assertEquals("[COMPLICATION.MONOCHROMATIC_IMAGE] != \"\" ? 255 : 0", providerIcon.need("Transform[@target='alpha']").attr("value"))
        val uvIcon = right.need("Group/PartImage[Image[@resource='uv_mark']]")
        assertContains(uvIcon.need("Transform[@target='alpha']").attr("value"), "[COMPLICATION.MONOCHROMATIC_IMAGE] == \"\"")

        val ticks = right.all("Group/PartDraw/Line")
        assertEquals(10, ticks.size)
        ticks.forEachIndexed { index, tick ->
            val position = ticks.lastIndex - index
            val start = tick.need("Transform[@target='startX']").attr("value")
            assertContains(start, "== $position ? 438")
            if (position < ticks.lastIndex) assertContains(start, "== ${position + 1}")
            if (position > 0) {
                assertContains(start, "[COMPLICATION.RANGED_VALUE_MIN] < 0")
                assertContains(start, "== ${position - 1}")
            }
            assertContains(start, "? 453 : 459")
        }
    }

    @Test fun atlasCentersOuterLabelsAndTintsLeftIcons() {
        val dial = parseXml(root.resolve("watchfaces/atlas/src/main/res/raw/watchface.xml"))
        for ((slot, alignment) in listOf(105 to "START", 107 to "END")) {
            val outer = dial.need("Scene/ComplicationSlot[@slotId='$slot']")
            val labels = outer.all(".//PartText/TextCircular")
            assertEquals(3, labels.size)
            val arc = outer.one(".//Arc")
            val tick = outer.one(".//PartDraw[Line]/Line")
            val diameter = arc?.attr("width") ?: (tick!!.attr("startX").toInt() + tick.attr("endX").toInt() - 480).toString()
            for (label in labels) {
                assertEquals("240", label.attr("centerX"))
                assertEquals("240", label.attr("centerY"))
                assertEquals(diameter, label.attr("width"))
                assertEquals(diameter, label.attr("height"))
                assertEquals("COUNTER_CLOCKWISE", label.attr("direction"))
                assertEquals(alignment, label.attr("align"))
            }
        }
        val left = dial.need("Scene/ComplicationSlot[@slotId='101']")
        val icons = left.all(".//PartImage")
        assertEquals(5, icons.size)
        assertTrue(icons.all { it.attr("renderMode") == "MASK" && it.need("parent::Group").attr("tintColor") == "[CONFIGURATION.accent.0]" })
    }

    @Test fun installerOnlyBuildsOwnedWatchPackages() {
        val build = root.resolve("build.gradle.kts").readText()
        val installTasks = assertNotNull(Regex("dependsOn\\(([^\\n]+)\\)").find(build)).groupValues[1]
        assertEquals(
            setOf(":app-sugarwear:assembleDebug", ":watchfaces:vigil:assembleDebug", ":watchfaces:apex:assembleDebug", ":watchfaces:orbit:assembleDebug", ":watchfaces:axis:assembleDebug", ":watchfaces:pulse:assembleDebug", ":watchfaces:atlas:assembleDebug", ":watchfaces:aktiv:assembleDebug", ":watchfaces:tinte:assembleDebug", ":watchfaces:simpleultra:assembleDebug"),
            Regex("\"([^\"]+)\"").findAll(installTasks).map { it.groupValues[1] }.toSet(),
        )
        assertContains(build, "extra[\"productPhoneApks\"] = emptyList<String>()")
        assertEquals(
            setOf(
                "app-sugarwear/build/outputs/apk/debug/app-sugarwear-debug.apk",
                "watchfaces/vigil/build/outputs/apk/debug/vigil-debug.apk",
                "watchfaces/apex/build/outputs/apk/debug/apex-debug.apk",
                "watchfaces/orbit/build/outputs/apk/debug/orbit-debug.apk",
                "watchfaces/axis/build/outputs/apk/debug/axis-debug.apk",
                "watchfaces/pulse/build/outputs/apk/debug/pulse-debug.apk",
                "watchfaces/atlas/build/outputs/apk/debug/atlas-debug.apk",
                "watchfaces/aktiv/build/outputs/apk/debug/aktiv-debug.apk",
                "watchfaces/tinte/build/outputs/apk/debug/tinte-debug.apk",
                "watchfaces/simpleultra/build/outputs/apk/debug/simpleultra-debug.apk",
            ),
            Regex("\"([^\"\\n]+/build/outputs/apk/debug/[^\"\\n]+\\.apk)\"").findAll(build).map { it.groupValues[1] }.toSet(),
        )
        assertContains(build, "apply(from = \"gradle/product-installer.gradle.kts\")")
        val installer = shared.resolve("gradle/product-installer.gradle.kts").readText()
        listOf(
            "watches.size != 1",
            "devices.partition(::isWatch)",
            "distinctBy(::physicalId)",
            "adb(\"-s\", serial, \"install\", \"-r\", \"-t\"",
            "equals(\"Success\", ignoreCase = true)",
        ).forEach { assertContains(installer, it) }
        listOf("app-mobile", "app-wear", "uninstall").forEach { assertFalse(it in build) }
    }

    @Test fun ciBuildsAndValidatesOwnedWatchFaces() {
        val workflow = root.resolve(".github/workflows/build.yml").readText()
        val faces = listOf("vigil", "apex", "orbit", "aapsv4", "axis", "pulse", "atlas", "aktiv", "tinte", "simpleultra")
        faces.forEach { face ->
            assertContains(workflow, ":watchfaces:$face:assembleRelease")
        }
        assertContains(workflow, "-WatchfaceFiles @(${faces.joinToString { "'$it'" }} |")
        assertContains(workflow, "watchfaces/\$_/src/main/res/raw/watchface.xml")
        listOf("app-mobile", "app-wear", "verify-codefree-watchfaces.ps1", "submodules: recursive").forEach { assertFalse(it in workflow) }
        // The original Python checks are now executed by their canonical Kotlin module.
        assertContains(workflow, ":tools:maintenance:test")
        assertContains(workflow, "verify-codefree-vigil")
        assertFalse("python3 tools/verify_codefree_vigil.py" in workflow)
    }

    @Test fun cgmProgressDefaultsUseNewSlotIdsInEveryStyle() {
        val providers = mapOf("10" to "CgmDeltaRangedComplication", "11" to "CgmValueAgeRangedComplication")
        for (name in listOf("apex", "orbit")) {
            val face = parseXml(root.resolve("watchfaces/$name/src/main/res/raw/watchface.xml"))
            // Wear OS persists the selected provider and data type against the slot ID.
            for (legacyId in listOf("0", "2")) {
                assertNull(face.one(".//ComplicationSlot[@slotId='$legacyId']"))
            }
            for ((id, provider) in providers) {
                val slot = "ComplicationSlot[@slotId='$id']"
                val sceneSlot = face.need("Scene/$slot")
                val ranged = sceneSlot.need("Complication[@type='RANGED_VALUE']").complicationArtwork()
                val position = if (id == "10") "upper_left" else "lower_right"
                val config = face.need("UserConfigurations/ListConfiguration[@id='outer_progress_$position']")
                assertEquals(listOf("gap", "indicator", "ticks"), config.all("ListOption").map { it.attr("id") })
                val indicator = ranged.need(".//Group[@name='outer-$position-cgm-indicator']")
                val fullBar = indicator.need("PartDraw[@name='full-progress-bar']")
                assertEquals("255", fullBar.attr("alpha"))
                assertNull(fullBar.one(".//Transform[@target!='color' and @target!='tintColor']"))
                assertEquals(
                    if (name == "orbit") listOf("orbit-indicator-track", "full-progress-bar") else listOf("full-progress-bar"),
                    indicator.all("PartDraw[not(@renderMode='MASK') and not(contains(@name,'-gradient'))]").map { it.attr("name") },
                )
                assertNotNull(indicator.one(".//PartDraw[@name='full-progress-bar-local-gradient']/Arc/Stroke/SweepGradient"))
                val marker = indicator.need("PartDraw[@name='cgm-value-indicator']/Ellipse/Transform[@target='x']")
                val ticks = ranged.need(".//Group[@name='outer-$position-cgm-ticks']")
                val track = face.need("Scene//Group[@name='outer-$position-available-track']")
                val trackPart =
                    if (name == "apex") {
                        assertEquals("0", track.need("Transform[@target='alpha']").attr("value"))
                        track.need("Condition/Default/PartDraw[@name='progress-track']")
                    } else {
                        assertEquals("0", track.need("Variant[@mode='AMBIENT'][@target='alpha']").attr("value"))
                        track.need("PartDraw[@name='progress-track']")
                    }
                assertEquals("77", trackPart.attr("alpha"))
                val rail = trackPart.need("Arc")
                assertNull(ticks.one("PartDraw[@name='progress-track']"))
                assertTrue(ticks.all("PartDraw[not(contains(@name,'-local-gradient'))]/Line").isNotEmpty())
                val stepExpression = if (id == "10") "clamp(floor(([COMPLICATION.TITLE] == \"mmol/L\" ? [COMPLICATION.RANGED_VALUE_VALUE] * 18 : [COMPLICATION.RANGED_VALUE_VALUE]) + 0.5), -10, 10)" else "clamp(floor([COMPLICATION.RANGED_VALUE_VALUE] * 2), 0, 10)"
                assertContains(marker.attr("value"), stepExpression)
                val filledArc = ranged.need(".//Group[@name='outer-$position-cgm-gap']/PartDraw[@name='filled-progress']/Arc")
                assertContains(filledArc.need("Transform[@target='endAngle']").attr("value"), stepExpression)
                val activeMarks = ticks.all("PartDraw[not(contains(@name,'-local-gradient')) and not(@name='delta-zero-highlight')]")
                if (name == "apex") {
                    val scaleType = if (id == "10") "delta" else "age"
                    val scale = face.need("Scene//Group[@name='outer-$position-$scaleType-scale']")
                    val inactiveMarks = scale.all("Condition/Default/PartDraw[not(contains(@name,'-local-gradient'))]")
                    if (id == "10") assertTrue(scale.all(".//PartDraw[contains(@name,'-local-gradient')]").isEmpty())
                    assertEquals(activeMarks.map { it.attr("name") }, inactiveMarks.map { it.attr("name") })
                    inactiveMarks.forEach { inactive ->
                        assertEquals("77", inactive.attr("alpha"))
                        val short = inactive.need("Line")
                        val dx = short.attr("endX").toDouble() - short.attr("startX").toDouble()
                        val dy = short.attr("endY").toDouble() - short.attr("startY").toDouble()
                        val expectedLength = 2 * short.need("Stroke").attr("thickness").toDouble()
                        assertEquals(expectedLength, kotlin.math.hypot(dx, dy), 0.001)
                    }
                }
                if (name == "apex") {
                    val indexName = "apexTickIndex_${id}_outer_${position}_cgm_ticks_sage"
                    val index = sceneSlot.need("Complication[@type='RANGED_VALUE']/PartDraw[@name='$indexName']")
                    assertContains(index.need("Transform[@target='alpha']").attr("value"), stepExpression)
                    activeMarks.forEachIndexed { offset, mark ->
                        assertEquals("255", mark.need("Transform[@target='alpha']").attr("value"))
                        val positionIndex = if (id == "10") offset else offset + 1
                        for (axis in listOf("startX", "startY")) {
                            val coordinate = mark.need("Line/Transform[@target='$axis']").attr("value")
                            assertContains(coordinate, "[REFERENCE.$indexName] == $positionIndex")
                        }
                    }
                } else {
                    activeMarks.forEach { mark ->
                        assertEquals("255", mark.attr("alpha"))
                        assertNull(mark.one("Transform[@target='alpha']"))
                    }
                }
                if (id == "10") {
                    val marks = activeMarks
                    assertEquals(13, marks.size)
                    assertEquals((0..12).map { "delta-tick-$it" }, marks.map { it.attr("name") })
                    assertEquals(13, marks.count { it.one("Line") != null })
                    val centerX = rail.attr("centerX").toDouble()
                    val centerY = rail.attr("centerY").toDouble()
                    val angles =
                        marks.map {
                            val line = it.need("Line")
                            kotlin.math.atan2(line.attr("endY").toDouble() - centerY, line.attr("endX").toDouble() - centerX)
                        }
                    angles.zip(angles.asReversed()).forEach { (left, right) ->
                        assertEquals(angles[6], (left + right) / 2, 0.000001)
                    }
                    val angularStep = (angles.last() - angles.first()) / 12
                    angles.zipWithNext().forEach { (left, right) ->
                        assertEquals(angularStep, right - left, 0.000001)
                    }
                    val lengths =
                        marks.map {
                            val line = it.need("Line")
                            val dx = line.attr("endX").toDouble() - line.attr("startX").toDouble()
                            val dy = line.attr("endY").toDouble() - line.attr("startY").toDouble()
                            kotlin.math.hypot(dx, dy)
                        }
                    if (name == "orbit") {
                        lengths.forEach { assertEquals(10.0, it, 0.001) }
                    }
                } else {
                    val ageMarks = ticks.all("PartDraw[not(contains(@name,'-local-gradient'))]")
                    assertEquals((1..10).map { "age-tick-$it" }, ageMarks.map { it.attr("name") })
                    // Ten half-minute intervals occupy the same centered angular bins
                    // as the regular ranged-value scale; no offset or doubled marks.
                    val genericMarks = ranged.need(".//Group[@name='outer-$position-ticks']").all("PartDraw[not(contains(@name,'-local-gradient'))]")
                    assertEquals(ageMarks.size, genericMarks.size)
                    val cx = rail.attr("centerX").toDouble()
                    val cy = rail.attr("centerY").toDouble()
                    val start = rail.attr("startAngle").toDouble()
                    val end = rail.attr("endAngle").toDouble()
                    val step = (end - start) / ageMarks.size
                    val halfGap = 3.5
                    val halfGapText = "3.5"
                    val boundary = "(${rail.attr("startAngle")} + $step * $stepExpression)"
                    val gapGroup = ranged.need(".//Group[@name='outer-$position-cgm-gap']")
                    val remaining = gapGroup.need("PartDraw[@name='remaining-after']")
                    assertEquals(
                        "$stepExpression > 0 && $stepExpression < 10 ? ${remainingTrackAlpha(name)} : 0",
                        remaining.need("Transform[@target='alpha']").attr("value"),
                    )
                    assertEquals(
                        "$boundary + $halfGapText",
                        remaining.need("Arc/Transform[@target='startAngle']").attr("value"),
                    )
                    assertEquals(
                        "$boundary - ($stepExpression == 10 ? 0 : $halfGapText)",
                        filledArc.need("Transform[@target='endAngle']").attr("value"),
                    )
                    assertContains(marker.attr("value"), boundary)
                    val markerY = indicator.need("PartDraw[@name='cgm-value-indicator']/Ellipse/Transform[@target='y']")
                    assertContains(markerY.attr("value"), boundary)
                    for (count in 1..9) {
                        val filledLength = count * step - halfGap
                        val mirroredRemainingLength = (end - start) - (10 - count) * step - halfGap
                        assertTrue(filledLength > 0)
                        assertEquals(filledLength, mirroredRemainingLength, 0.000001)
                    }
                    ageMarks.zip(genericMarks).forEachIndexed { index, (ageMark, genericMark) ->
                        val ageLine = ageMark.need("Line")
                        val genericLine = genericMark.need("Line")
                        for (coordinate in listOf("endX", "endY")) {
                            assertEquals(genericLine.attr(coordinate), ageLine.attr(coordinate))
                        }
                        val angle =
                            Math.toDegrees(
                                kotlin.math.atan2(
                                    ageLine.attr("endX").toDouble() - cx,
                                    cy - ageLine.attr("endY").toDouble(),
                                ),
                            )
                        assertEquals(start + (index + 0.5) * step, angle, 0.0001)
                    }
                }
                val slots = listOf(sceneSlot) + face.all(".//Flavor").map { it.need(slot) }
                for (configuredSlot in slots) {
                    val defaults = configuredSlot.need("DefaultProviderPolicy")
                    assertEquals("RANGED_VALUE", defaults.attr("primaryProviderType"))
                    assertEquals("app.sugarwear/app.sugarlicious.complications.$provider", defaults.attr("primaryProvider"))
                }
            }
        }
    }

    @Test fun ageGapAndIndicatorRemainSymmetricWhenMovingTheProviderToOtherOuterSlots() {
        val age = "clamp(floor([COMPLICATION.RANGED_VALUE_VALUE] * 2), 0, 10)"
        val ageBranch = "[COMPLICATION.TITLE] == \"Alter\" ? "
        for (name in listOf("apex", "orbit")) {
            val face = parseXml(root.resolve("watchfaces/$name/src/main/res/raw/watchface.xml"))
            val slots =
                if (name == "apex") {
                    mapOf("10" to "upper_left", "1" to "upper_right", "3" to "lower_left")
                } else {
                    mapOf("10" to "upper_left", "7" to "upper_right")
                }
            val halfGap = "3.5"
            for ((id, position) in slots) {
                val ranged = face.need("Scene/ComplicationSlot[@slotId='$id']/Complication[@type='RANGED_VALUE']").complicationArtwork()
                val gap = ranged.need(".//Group[@name='outer-$position-gap']")
                val remaining = gap.need("PartDraw[@name='remainder-after-progress']")
                val filled = gap.need("PartDraw[@name='filled-progress']")
                val rail = remaining.need("Arc")
                val start = rail.attr("startAngle")
                val end = rail.attr("endAngle").toDouble()
                val step = (end - start.toDouble()) / 10
                val boundary = "($start + $step * $age)"
                assertTrue(remaining.need("Transform[@target='alpha']").attr("value").startsWith("$ageBranch($age < 10 ? ${remainingTrackAlpha(name)} : 0) : ("))
                assertTrue(filled.need("Transform[@target='alpha']").attr("value").startsWith("$ageBranch($age > 0 ? 255 : 0) : ("))
                assertTrue(rail.need("Transform[@target='startAngle']").attr("value").startsWith("$ageBranch($boundary + ($age == 0 ? 0 : $halfGap)) : ("))
                assertTrue(filled.need("Arc/Transform[@target='startAngle']").attr("value").startsWith("$ageBranch($start) : ("))
                assertTrue(filled.need("Arc/Transform[@target='endAngle']").attr("value").startsWith("$ageBranch($boundary - ($age == 10 ? 0 : $halfGap)) : ("))
                if (position == "upper_left") {
                    assertTrue(gap.need("PartDraw[@name='remainder-before-delta']/Transform[@target='alpha']").attr("value").startsWith("$ageBranch(0) : ("))
                }
                val marker = ranged.need(".//Group[@name='outer-$position-indicator']/PartDraw[@name='value-indicator']/Ellipse")
                for (axis in listOf("x", "y")) {
                    val expression = marker.need("Transform[@target='$axis']").attr("value")
                    assertTrue(expression.startsWith(ageBranch))
                    assertContains(expression.substringBefore(") : ("), boundary)
                }
                for (count in 1..9) {
                    val filledSweep = count * step - halfGap.toDouble()
                    val mirroredRemaining = end - start.toDouble() - (10 - count) * step - halfGap.toDouble()
                    assertTrue(filledSweep > 0)
                    assertEquals(filledSweep, mirroredRemaining, 0.000001)
                }
            }
        }
        // Vigil does not expose ranged-value progress bars, so no age-style override is needed.
        val vigil = parseXml(root.resolve("watchfaces/vigil/src/main/res/raw/watchface.xml"))
        assertTrue(vigil.all(".//Complication[@type='RANGED_VALUE']").isEmpty())
    }

    @Test fun outerProgressMarkersKeepTheirCenterWhenResized() {
        val offsets = Regex(""" - ([0-9.]+)(?=\)?$|\) : \()""")
        for (name in listOf("apex", "orbit")) {
            val face = parseXml(root.resolve("watchfaces/$name/src/main/res/raw/watchface.xml"))
            val stepsSlot = if (name == "apex") "1" else "7"
            val stepsVariants = face.all("Scene/ComplicationSlot[@slotId='$stepsSlot']/Complication[.//Group[@name='outer-upper_right-indicator']/PartDraw[@name='value-indicator']/Ellipse]")
            assertEquals(listOf("GOAL_PROGRESS", "RANGED_VALUE"), stepsVariants.map { it.attr("type") }.sorted())
            val goal = stepsVariants.single { it.attr("type") == "GOAL_PROGRESS" }
            val goalMarker = goal.complicationArtwork().need(".//Group[@name='outer-upper_right-indicator']/PartDraw[@name='value-indicator']/Ellipse")
            for (axis in listOf("x", "y")) {
                assertContains(goalMarker.need("Transform[@target='$axis']").attr("value"), "[COMPLICATION.GOAL_PROGRESS_TARGET_VALUE] > 0")
            }
            val groups = face.all("Scene//Group[starts-with(@name,'outer-')]")
            val markers = groups.flatMap { it.all("PartDraw[@name='value-indicator' or @name='cgm-value-indicator']/Ellipse") }
            assertEquals(if (name == "apex") 21 else 6, markers.size)
            for (marker in markers) {
                val group = marker.need("../..")
                val bar = group.need(".//PartDraw[@name='full-progress-bar']/Arc")
                val diameter = bar.need("Stroke | WeightedStroke").attr("thickness")
                assertEquals(diameter, marker.attr("width"))
                assertEquals(diameter, marker.attr("height"))
                assertNull(marker.one("Stroke"))
                assertNotNull(marker.one("Fill"))
                val mask = group.need("PartDraw[@renderMode='MASK']")
                assertTrue(mask.isSameNode(marker.parentNode), "The dot must reveal the same paint as the bar")
                assertEquals("#FFFFFFFF", marker.need("Fill").attr("color"))
                assertNull(marker.one("Fill/Transform"))
                assertEquals(1, group.all("PartDraw/Ellipse").size)
                val segments = mask.all("Arc")
                assertEquals(2, segments.size)
                for (segment in segments) {
                    assertEquals(bar.attrs(), segment.attrs())
                    assertEquals(diameter, segment.need("Stroke").attr("thickness"))
                    assertEquals("ROUND", segment.need("Stroke").attr("cap"))
                }
                val before = segments.first().need("Transform[@target='endAngle']").attr("value")
                val after = segments.last().need("Transform[@target='startAngle']").attr("value")
                assertEquals(before.count { it == '(' }, before.count { it == ')' }, before)
                assertContains(before, " - 6")
                assertEquals(before.replace(" - 6", " + 6"), after)
                val halfDiameter = diameter.toDouble() / 2
                for (axis in listOf("x", "y")) {
                    val expression = marker.need("Transform[@target='$axis']").attr("value")
                    val centerOffsets = offsets.findAll(expression).map { it.groupValues[1].toDouble() }.toList()
                    assertEquals(if (expression.startsWith("[COMPLICATION.TITLE]")) 2 else 1, centerOffsets.size)
                    assertTrue(centerOffsets.all { it == halfDiameter })
                }
            }
        }
    }

    @Test fun watchfaceEditorsKeepGraphAndOrderOuterProgressControls() {
        for (name in listOf("apex", "orbit")) {
            val face = parseXml(root.resolve("watchfaces/$name/src/main/res/raw/watchface.xml"))
            val configs = face.need("UserConfigurations")
            val order = configs.all("*[@id]").map { it.attr("id") }
            val apex = name == "apex"
            val first =
                if (apex) {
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
                        "hourMinuteColor",
                    )
                } else {
                    listOf("orbitDisplayMode", "apexHands", "secondSweep", "hourMinuteColor", "normalAccent", "metallicBackground", "orbitBlack", "primary", "secondary", "tertiary", "dialInk")
                }
            assertEquals(first, order.take(first.size))
            val gauges = if (apex) listOf("upper_left", "upper_right", "lower_left", "lower_right") else listOf("upper_left", "upper_right", "lower_right")
            assertEquals(gauges.map { "outer_progress_$it" }, order.drop(first.size).take(gauges.size))
            val afterGauges = if (apex) listOf("referenceProgress", "progressGradient") else listOf("progressGradient")
            assertEquals(afterGauges, order.drop(first.size + gauges.size).take(afterGauges.size))
            val progress = configs.need("ListConfiguration[@id='progressGradient']")
            assertEquals(if (apex) "TRUE" else "FALSE", progress.attr("defaultValue"))
            assertTrue(order.none { it in setOf("arcContent", "weatherLaunch", "progressBars", "glucoseColor", "batteryIndicator", "secondsMotion") })
            val provider = if (apex) "NativeApexGraphComplication" else "NativeOrbitLayeredGraphComplication"
            val graph = face.need("Scene/ComplicationSlot[DefaultProviderPolicy[contains(@primaryProvider,'.$provider')]]")
            assertEquals("FALSE", graph.attr("isCustomizable"))
            assertEquals("LONG_TEXT", graph.need("DefaultProviderPolicy").attr("primaryProviderType"))
            if (!apex) assertNull(face.one("Scene/ComplicationSlot[@slotId='9']"))
            val slots = if (apex) listOf(10, 1, 3, 11) else listOf(10, 7, 11)
            for (slot in slots) {
                for (part in face.need("Scene/ComplicationSlot[@slotId='$slot']").all("Complication/PartImage")) {
                    assertEquals(if (apex) "22" else "26", part.attr("width"))
                    assertEquals(part.attr("width"), part.attr("height"))
                    assertNull(part.one("Transform[@target='width']"))
                }
            }
        }
    }

    private fun remainingTrackAlpha(face: String): String =
        when (face) {
            "orbit" -> """([CONFIGURATION.orbitDisplayMode] == "custom" ? 80 : 255)"""
            "apex" -> APEX_OUTER_TRACK_ALPHA
            else -> "77"
        }

    @Test fun codefreeVerifierAcceptsResourcesAndRejectsDex() {
        val apk = Files.createTempDirectory("codefree-vigil").resolve("vigil.apk")

        fun archive(dex: Boolean) {
            ZipOutputStream(Files.newOutputStream(apk)).use { zip ->
                zip.putNextEntry(ZipEntry("res/raw/watchface.xml"))
                zip.write("<WatchFace />".toByteArray())
                zip.closeEntry()
                if (dex) {
                    zip.putNextEntry(ZipEntry("classes2.dex"))
                    zip.write("dex".toByteArray())
                    zip.closeEntry()
                }
            }
        }
        archive(false)
        assertEquals(64, verifyCodefreeVigil(apk).length)
        archive(true)
        val error = assertFailsWith<IllegalArgumentException> { verifyCodefreeVigil(apk) }
        assertContains(assertNotNull(error.message), "executable DEX")
    }
}
