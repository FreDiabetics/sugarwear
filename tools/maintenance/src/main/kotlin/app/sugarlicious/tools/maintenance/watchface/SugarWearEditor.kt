package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Arc2D
import java.awt.geom.Area
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun generateSugarWearEditor(root: Path) {
    for (module in listOf("vigil", "apex", "orbit")) {
        val source = root.resolve("watchfaces/$module/src/main/res/raw/watchface.xml")
        val face = parseXml(source, preserveLayout = true)
        face.need("Scene").restoreGlucoseText()
        if (module == "orbit") face.need("Scene").restoreOrbitGlucoseInk()
        if (module == "apex") {
            restoreApexComplicationPaint(face)
            val scene = face.need("Scene")
            clearApexReferenceModePaint(scene)
            clearApexModeOverrides(scene)
        }
        configureSugarWearHandSelection(face, module, source.parent.parent.resolve("drawable-nodpi"))
        if (module != "vigil") {
            configureBalanceHands(face, module, source.parent.parent.resolve("drawable-nodpi"))
            configureOriginalHandOptions(face, module)
        }
        if (module == "apex") {
            completeApexMinuteDots(face)
            configureApexIndexGeometry(face)
            configureApexOuterProgressPlacement(face)
            configureApexTickProfiles(face)
            configureApexUvTicks(face)

            configureApexNormalStyle(face)
            configureApexIndexColors(face)
            configureApexGradientModes(face)
            configureApexGraphBands(face, source.parent.parent.resolve("drawable-nodpi"))
            shareApexTherapyPredicates(face)
        }
        if (module == "vigil") writeXml(face, source)
        if (module == "apex" || module == "orbit") {
            if (module == "apex") {
                alignOuterProgressTicks(face, APEX_SHORT_TICK)
            } else {
                configureOrbitGeometry(face)
                alignOrbitProgressTicks(face)
                configureSugarWearProgressGradients(face)
            }
            if (module == "orbit") {
                configureOrbitStyleOptions(face)
                configureOrbitMetallicBackground(face)
                for (paint in face.all("Scene/ComplicationSlot[@slotId='3']//Font/Transform[@target='color']")) {
                    val value = paint.attr("value")
                    if ("[COMPLICATION.RANGED_VALUE_COLORS]" in value) {
                        paint.set("value" to value.replace("[COMPLICATION.RANGED_VALUE_COLORS]", "[REFERENCE.orbitPrimary1]"))
                    }
                }
            }
            orderDialSettings(face, module)
            configureWearProviderBindings(face, module)
            configureEditorPresets(face, module)
            if (module == "apex") {
                configureApexReferenceModePaint(face.need("Scene"))
                configureIndicatorGradient(face, "apex")
                configureApexSecondsMotion(face)
                configureAmbientTransition(face)
            } else {
                configureOuterProgressIndicators(face)
                configureOrbitProgress(face)
                configureOrbitReferencePaint(face)
                configureOrbitAmbient(face.need("Scene"))
            }
        }
        val resources = if (module == "vigil") root.resolve("watchfaces/vigil/src/wff4/res") else source.parent.parent
        val configs = face.all("UserConfigurations/*[@id]")
        val drawable = Files.createDirectories(resources.resolve("drawable-nodpi"))
        if (module == "apex") writeApexBrushedMetal(drawable)
        if (module == "orbit") {
            configureOrbitGraphPanel(face, drawable)
            generateOrbitEditorPreview(face, drawable)
        }
        val masks = editorMasks(face, module)
        require(configs.map { it.attr("id") }.toSet() == masks.keys) { "Missing editor geometry for $module" }
        val width = face.attr("width").toInt()
        val height = face.attr("height").toInt()
        for (config in configs) {
            val area = masks.getValue(config.attr("id"))
            val name = "editor_${area.name}"
            val highlight =
                if (module == "orbit" && config.attr("id") == "normalAccent") {
                    // This setting previews the live palette without an overlay on the dial.
                    val preview = "editor_metallic_accent_highlight"
                    writeMask(drawable.resolve("$preview.png"), emptyList(), width, height, 4.5f)
                    preview
                } else {
                    "${name}_highlight"
                }
            config.set("highlight" to highlight, "screenReaderText" to config.attr("displayName"))
            val refreshedApexIcon = module == "apex" && (config.tagName == "ColorConfiguration" || config.attr("id") == APEX_COLOR_STYLE)
            if (!config.hasAttribute("icon") || refreshedApexIcon) {
                config.set("icon" to "${name}_icon")
            }
            config.children().filter { it.hasAttribute("displayName") && !it.hasAttribute("screenReaderText") }.forEach {
                it.set("screenReaderText" to it.attr("displayName"))
            }
        }
        val icons = configs.map { it.attr("icon") }.toSet()
        for (area in masks.values.distinctBy(EditorArea::name)) {
            writeMask(drawable.resolve("editor_${area.name}_highlight.png"), area.shapes, width, height, 4.5f)
            val icon = "editor_${area.name}_icon"
            if (icon in icons) writeMask(drawable.resolve("$icon.png"), area.shapes, 96, 96, 12f)
        }
        if (module == "apex") generateApexOptionPreviews(face, drawable)
        configureSlotOutlines(face, module, resources)
        face.all(".//SecondHand/Sweep").forEach { it.set("frequency" to "SYNC_TO_DEVICE") }
        writeXml(face, resources.resolve("raw/watchface.xml"))
    }
}

internal fun configureAmbientTransition(face: Element) {
    val scene = face.need("Scene")
    scene.one("Group[@name='apex-ambient-filter']")?.remove()
    val graph = scene.need("ComplicationSlot[@slotId='7']")
    val glucose = scene.need("ComplicationSlot[@slotId='6']")
    scene.restoreGlucoseText()
    scene.configureApexAmbientPaint()
    for (slot in scene.all("ComplicationSlot[not(@slotId='7')]")) slot.configureAmbientInk()
    for (scale in scene.all("Group[contains(@name,'-delta-scale') or contains(@name,'-age-scale') or contains(@name,'-available-track')]")) {
        scale.configureAmbientInk()
    }
    keepApexReadoutsVisible(scene)
    scene.applyApexMetallicInk()
    scene.need("Group[@name='fixed-outer-indices']").ambientDim()
    scene.configureAmbientLayers(graph, glucose)
    scene.compactApexAmbientPalettes()
}

internal fun Element.restoreGlucoseText() {
    restoreApexAmbientPaint()
    all(".//PartText[@name='ambient-glucose-value' or @name='ambient-readout']").forEach(Element::remove)
    all(".//PartText[@name='interactive-readout' or @name='interactive-glucose-value']").forEach {
        it.removeAttribute("name")
        it.one("Variant[@target='alpha']")?.remove()
    }
    for (paint in all(".//Font/Transform[@target='color' and contains(@value,'AmbientProgress] > 0 ? (#FFFFFFFF) : (')]")) {
        val value = paint.attr("value")
        if (value.startsWith("[REFERENCE.apexAmbientProgress]") || value.startsWith("[REFERENCE.orbitAmbientProgress]")) {
            paint.set("value" to value.substringAfter(" ? (#FFFFFFFF) : (").removeSuffix(")"))
        }
    }
}

private fun Element.configureAmbientText(glucose: Boolean, apex: Boolean) {
    // The offload renderer can retain the live Font color. Keep the template and its
    // geometry in a second layer with a static white font for the ambient state.
    for (text in all(".//PartText[.//Font]")) {
        if (text.one("Transform[@target='alpha']") != null) continue
        if (apex) text.selectMetallicText()
        val value = glucose && text.one(".//Parameter[contains(@expression,'[COMPLICATION.TEXT]')]") != null
        val white = text.copy().set("name" to if (value) "ambient-glucose-value" else "ambient-readout", "alpha" to 0)
        val font = white.need(".//Font").set("color" to "#FFFFFFFF")
        font.one("Transform[@target='color']")?.remove()
        white.one("Transform[@target='tintColor']")?.remove()
        white.removeAttribute("tintColor")
        white.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 255)
        text.set("name" to if (value) "interactive-glucose-value" else "interactive-readout")
        text.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        text.parentNode.insertBefore(white, text.nextSibling)
    }
}

internal fun Element.configureAmbientInk() {
    for (image in all(".//PartImage[not(@renderMode='MASK') and Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
        image.ambientWhite()
    }
    for (draw in all(".//PartDraw[not(@renderMode='MASK') and (Arc/Stroke or Line/Stroke)]")) {
        draw.ambientStroke()
    }
}

internal fun Element.configureAmbientLayers(graph: Element, glucose: Element) {
    all("PartDraw[@name='ambient-desaturate' or @name='ambient-dim']").forEach(Element::remove)
    val apex = one("PartDraw[@name='apexAmbientProgress']") != null
    if (!apex) restoreGlucoseText()
    for (slot in all("ComplicationSlot[Variant[@target='alpha' and @value='204']]")) {
        slot.configureAmbientText(slot === glucose, apex)
    }
    val clock = need("Group[@name='ambient-native-clock']")
    appendChild(clock)
    clock.all("Condition/Compare/Group[@name='apex-hand-backing' or @name='orbit-hand-backing']").forEach(Element::remove)
    if (apex) configureApexAmbientHandInks(clock)
    for (hand in clock.all(".//HourHand[not(ancestor::Group[@name='apex-solid-contour'])] | .//MinuteHand[not(ancestor::Group[@name='apex-solid-contour'])]")) {
        val inset = hand.attr("resource").endsWith("_inset")
        if (apex) {
            hand.one("Transform[@target='tintColor']")?.remove()
            hand.set("tintColor" to if (inset) "[REFERENCE.apexAmbientInsetInk]" else "[REFERENCE.apexAmbientHandInk]")
        } else if (!inset) {
            hand.set("tintColor" to "#FFFFFFFF")
        }
    }

    if (apex) configureApexSolidSetTwoAmbient()
    for (second in all(".//SecondHand")) {
        val fade = second.one("Variant[@target='alpha']") ?: second.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        second.insertBefore(fade, second.firstChild)
    }
    configureAmbientTiming(apex)
    val clocks = clock.all("Condition/Compare/AnalogClock")
    for (layer in listOf(graph, glucose) + clocks) {
        layer.ambientDim()
    }
    // Dimming the hands must not reveal the readouts beneath them.
    val backingName = if (apex) "apex-hand-backing" else "orbit-hand-backing"
    for (face in clocks) {
        val backing = face.copy()
        backing.all("Variant").forEach(Element::remove)
        backing.all("HourHand | MinuteHand").forEach {
            if (it.attr("resource").endsWith("_metallic_fill")) it.remove() else it.set("tintColor" to "#FF000000")
        }
        val parent = face.parentNode as Element
        val underlay = parent.add("Group", "name" to backingName, "x" to 0, "y" to 0, "width" to 512, "height" to 512)
        parent.insertBefore(underlay, face)
        underlay.appendChild(backing)
    }
    if (apex) configureApexSolidSetFourAmbient()
}

internal fun Element.configureAmbientTiming(apex: Boolean) {
    val transition = if (apex) "0.5" else "1"
    val variants = all(".//Variant[@mode='AMBIENT' and not(@value='204') and (@target='alpha' or @target='tintColor')]")
    for (variant in variants) {
        val layer = variant.parentNode as Element
        if (layer.attr("name") == "apex-solid-contour") continue
        val duration =
            when {
                layer.tagName == "SecondHand" || layer.attr("name") == "second-trail" -> "0.5"
                layer.attr("name") in setOf("inset-hands-and-indicators", "hands", "ambient-native-clock") -> "1"
                layer.attr("name") in setOf("apex-metallic-background", "original-metal-background", "dial-background", "native-hand-shadow", "native-second-hand-shadow") -> "0.85"
                else -> transition
            }
        variant.set("startOffset" to 0, "duration" to duration, "interpolation" to "CUBIC_BEZIER", "controls" to "0.33 0 0.67 1")
    }
}

internal fun Element.ambientDim() {
    val dim = one("Variant[@target='alpha']") ?: add("Variant", "mode" to "AMBIENT", "target" to "alpha")
    dim.set("startOffset" to 0.5, "duration" to 0.5, "value" to 204, "interpolation" to "CUBIC_BEZIER", "controls" to "0.33 0 0.67 1")
}

internal fun Element.ambientWhite(color: String = "#FFFFFFFF") {
    val existing = children().firstOrNull { it.tagName == "Variant" && it.attr("target") == "tintColor" }
    val variant = existing ?: add("Variant", "mode" to "AMBIENT", "target" to "tintColor")
    variant.set("value" to color)
    appendChild(variant)
}

private fun Element.ambientStroke() {
    val children = children()
    val shape = children.first { it.tagName == "Arc" || it.tagName == "Line" }
    val stroke = shape.children().first { it.tagName == "Stroke" }
    val color = stroke.children().firstOrNull { it.tagName == "Transform" && it.attr("target") == "color" }
    if (color != null && children.none { it.tagName == "Transform" && it.attr("target") == "tintColor" }) {
        set("tintColor" to stroke.attr("color"))
        stroke.set("color" to "#FFFFFFFF")
        insertBefore(color.set("target" to "tintColor"), firstChild)
    }
    ambientWhite()
}

private fun shareApexTherapyPredicates(face: Element) {
    for (slot in face.all("Scene/ComplicationSlot")) {
        for (complication in slot.all("Complication")) {
            val expressions = complication.all(".//Expression[@name='therapyValue']")
            if (slot.attr("slotId") == "5") {
                // Samsung renders the right-middle provider text reliably with inline conditions.
                val carriers = complication.all("PartDraw[starts-with(@name,'apexTherapy_')]")
                for (carrier in carriers) {
                    val name = carrier.need("Reference").attr("name")
                    val predicate =
                        carrier
                            .need("Transform[@target='alpha']")
                            .attr("value")
                            .removePrefix("(")
                            .removeSuffix(") ? 255 : 0")
                    for (expression in expressions.filter { it.textContent == "[REFERENCE.$name] == 255" }) {
                        expression.textContent = predicate
                    }
                    carrier.remove()
                }
                continue
            }
            val predicates =
                expressions
                    .filterNot { it.textContent.startsWith("[REFERENCE.") }
                    .groupBy { it.textContent }
            for ((index, entry) in predicates.entries.withIndex()) {
                val (predicate, consumers) = entry
                if (consumers.size < 2) continue
                val name = "apexTherapy_${slot.attr("slotId")}_${complication.attr("type")}_$index"
                val carrier = complication.add("PartDraw", "name" to name, "x" to 0, "y" to 0, "width" to 1, "height" to 1, "alpha" to 0)
                complication.insertBefore(carrier, complication.firstChild)
                carrier.add("Transform", "target" to "alpha", "value" to "($predicate) ? 255 : 0")
                carrier.add("Reference", "name" to name, "source" to "alpha", "defaultValue" to 0)
                carrier.add("Rectangle", "x" to 0, "y" to 0, "width" to 1, "height" to 1).add("Fill", "color" to "#00000000")
                for (consumer in consumers) consumer.textContent = "[REFERENCE.$name] == 255"
            }
        }
    }
}

private fun orderDialSettings(
    face: Element,
    module: String,
) {
    val settings = face.need("UserConfigurations")
    if (module == "apex") {
        val afterHands = settings.need("*[@id='hourMinuteColor']")
        val appearance =
            listOf(
                APEX_COLOR_STYLE,
                APEX_SOLID_ACCENT,
                APEX_BLACK_ACCENT,
                APEX_METALLIC_ACCENT,
                APEX_AMOLED_ACCENT,
                APEX_AMOLED_DETAIL,
                APEX_AMOLED_INDEX,
                "indexStyle",
                "outerIndexRing",
                "backgroundPattern",
            )
        for (id in appearance) settings.insertBefore(settings.need("*[@id='$id']"), afterHands)
        return
    }
    val beforeProgress = settings.need("*[@id='outer_progress_upper_left']")
    settings.insertBefore(settings.need("*[@id='dialInk']"), beforeProgress)
}

private fun completeApexMinuteDots(face: Element) {
    val dots = face.need("Scene//Group[@name='minute-dots']")
    if (dots.one("PartDraw[@name='minute-dots-between-hour-lines']") != null) return

    val shared = dots.need("PartDraw[not(@name)]")
    val size = dots.attr("width").toInt()
    val center = size / 2.0
    val diameter = shared.need("Ellipse").attr("width").toDouble()
    val radius = 236.0
    val anglePerMinute = PI / 30
    val occupied =
        shared
            .all("Ellipse")
            .map { dot ->
                val x = dot.attr("x").toDouble() + diameter / 2 - center
                val y = center - dot.attr("y").toDouble() - diameter / 2
                (atan2(x, y) / anglePerMinute).roundToInt().mod(60)
            }.toSet()

    shared.all("Ellipse/Fill").forEach { it.set("color" to "#FFFFFFFF") }

    // The numerals still use the existing positions. The line style has room for all minute marks.
    val additional = dots.add("PartDraw", "name" to "minute-dots-between-hour-lines", "x" to 0, "y" to 0, "width" to size, "height" to size)
    additional.add("Transform", "target" to "alpha", "value" to "$APEX_HOUR_LINES ? 255 : 0")
    for (minute in (1 until 60).filter { it % 5 != 0 && it !in occupied }) {
        val angle = minute * anglePerMinute
        additional
            .add(
                "Ellipse",
                "x" to (center + radius * sin(angle) - diameter / 2),
                "y" to (center - radius * cos(angle) - diameter / 2),
                "width" to diameter,
                "height" to diameter,
            ).add("Fill", "color" to "#FFFFFFFF")
    }
}

private data class EditorArea(
    val name: String,
    val shapes: List<Shape>,
)

private fun editorMasks(face: Element, module: String): Map<String, EditorArea> {
    val handSweep = circle(224.0)
    val secondSweep = circle(252.0)
    val background = circle(247.0)
    return when (module) {
        "vigil" -> {
            val digital = box(102.0, 395.0, 308.0, 88.0)
            val minutes = band(168.0, 195.0)
            val hours = band(171.0, 214.0)
            mapOf(
                "showHands" to EditorArea("display", listOf(handSweep, secondSweep, digital, box(102.0, 32.0, 367.0, 122.0))),
                "showDigitalTime" to EditorArea("digital", listOf(digital)),
                "handStyle" to EditorArea("hands", listOf(handSweep, secondSweep)),
                "showSecondHand" to EditorArea("seconds", listOf(secondSweep)),
                "secondColor" to EditorArea("seconds", listOf(secondSweep)),
                "showMinuteMarkers" to EditorArea("minute_markers", listOf(minutes)),
                "showHourMarkers" to EditorArea("hour_markers", listOf(hours)),
                "markerSet" to EditorArea("markers", listOf(band(168.0, 214.0))),
                "minuteMarkerColor" to EditorArea("minute_markers", listOf(minutes)),
                "hourMarkerColor" to EditorArea("hour_markers", listOf(hours)),
            )
        }
        "apex" -> {
            val slots = listOf("10", "1", "3", "11", "4", "5", "6").map { id -> slotShape(face, id, highlightSideArtwork = id == "4" || id == "5") }
            val graph = box(GRAPH_PANEL_X.toDouble(), GRAPH_PANEL_Y.toDouble(), GRAPH_PANEL_WIDTH.toDouble(), GRAPH_PANEL_HEIGHT.toDouble())
            val indices = band(224.0, 247.0)
            mapOf(
                "handStyle" to EditorArea("hands", listOf(handSweep, secondSweep)),
                "secondStyle" to EditorArea("seconds", listOf(secondSweep)),
                "hourMinuteColor" to EditorArea("hands", listOf(handSweep, secondSweep)),
                APEX_SOLID_ACCENT to EditorArea("solid_accent", slots + listOf(graph, secondSweep, indices)),
                APEX_BLACK_ACCENT to EditorArea("solid_accent", slots + listOf(graph, secondSweep, indices)),
                APEX_METALLIC_ACCENT to EditorArea("metallic_theme", listOf(background, graph, secondSweep)),
                APEX_AMOLED_ACCENT to EditorArea("accent", slots.take(6) + listOf(graph, secondSweep, indices)),
                APEX_AMOLED_DETAIL to EditorArea("detail_color", slots.drop(4) + graph),
                APEX_AMOLED_INDEX to EditorArea("indices", listOf(indices)),
                "outer_progress_upper_left" to EditorArea("upper_left", listOf(slots[0])),
                "outer_progress_upper_right" to EditorArea("upper_right", listOf(slots[1])),
                "outer_progress_lower_left" to EditorArea("lower_left", listOf(slots[2])),
                "outer_progress_lower_right" to EditorArea("lower_right", listOf(slots[3])),
                "referenceProgress" to EditorArea("glucose_progress", listOf(slots.last())),
                "progressGradient" to EditorArea("progress", slots),
                "indexStyle" to EditorArea("indices", listOf(indices)),
                "backgroundPattern" to EditorArea("background", listOf(circle(APEX_PATTERN_RADIUS))),
                "outerIndexRing" to EditorArea("outer_indices", listOf(band(213.0, 250.0), handSweep, graph) + slots),
                APEX_COLOR_STYLE to EditorArea("color_mode", slots + graph),
            )
        }
        "orbit" -> {
            val slots = listOf("10", "7", "11", "3", "4", "5").map { slotShape(face, it) }
            val graphBounds = face.need("Scene/Group[@name='dial']/Group[@name='upper-graph']/PartImage[@name='graph-panel']")
            val graph =
                box(
                    graphBounds.attr("x").toDouble(),
                    graphBounds.attr("y").toDouble(),
                    graphBounds.attr("width").toDouble(),
                    graphBounds.attr("height").toDouble(),
                )
            val indices = arcBand(242.0, 32.0, 169.0, 374.0)
            val minuteMarks = band(221.0, 252.0)
            val battery = arcBand(61.0, 10.0, 94.0, 266.0)
            val accent = EditorArea("accent", slots.drop(3) + listOf(graph, minuteMarks, background))
            mapOf(
                "apexHands" to EditorArea("hands", listOf(handSweep, secondSweep)),
                "hourMinuteColor" to EditorArea("hands", listOf(handSweep, secondSweep)),
                "secondSweep" to EditorArea("seconds", listOf(secondSweep)),
                "primary" to accent,
                "orbitDisplayMode" to accent,
                "normalAccent" to accent,
                "metallicBackground" to accent,
                "orbitBlack" to accent,
                "secondary" to EditorArea("progress_color", slots.take(4) + listOf(graph, battery)),
                "tertiary" to EditorArea("indices_seconds", listOf(indices, secondSweep, slots[3], box(424.0, 230.0, 62.0, 42.0))),
                "outer_progress_upper_left" to EditorArea("upper_left", listOf(slots[0])),
                "outer_progress_upper_right" to EditorArea("upper_right", listOf(slots[1])),
                "outer_progress_lower_right" to EditorArea("lower_right", listOf(slots[2])),
                "progressGradient" to EditorArea("progress", slots + battery),
                "dialInk" to EditorArea("indices", listOf(indices)),
            )
        }
        else -> error("Unknown SugarWear face: $module")
    }
}

private fun circle(radius: Double) = Ellipse2D.Double(256 - radius, 256 - radius, radius * 2, radius * 2)

private fun band(inner: Double, outer: Double) = Area(circle(outer)).apply { subtract(Area(circle(inner))) }

private fun box(x: Double, y: Double, width: Double, height: Double) = RoundRectangle2D.Double(x, y, width, height, 14.0, 14.0)

private fun arcBand(outer: Double, thickness: Double, start: Double, end: Double): Area {
    fun sector(radius: Double) = Area(Arc2D.Double(256 - radius, 256 - radius, radius * 2, radius * 2, 90 - start, start - end, Arc2D.PIE))
    return sector(outer).apply { subtract(sector(outer - thickness)) }
}

private fun slotShape(face: Element, id: String, highlightSideArtwork: Boolean = false): Shape {
    val slot = face.need("Scene/ComplicationSlot[@slotId='$id']")
    val bounds = slot.need("*[starts-with(name(),'Bounding')]")

    fun Element.number(name: String) = attr(name).toDouble()
    if (highlightSideArtwork) {
        val artwork = slot.need("Complication[@type='SHORT_TEXT']//Group[@name='complication-origin']")
        return Ellipse2D.Double(artwork.number("x"), artwork.number("y"), artwork.number("width"), artwork.number("height"))
    }
    return when (bounds.tagName) {
        "BoundingOval" -> Ellipse2D.Double(slot.number("x") + bounds.number("x"), slot.number("y") + bounds.number("y"), bounds.number("width"), bounds.number("height"))
        "BoundingArc" -> arcBand(bounds.number("width") / 2, bounds.number("thickness"), bounds.number("startAngle"), bounds.number("endAngle"))
        else -> error("Unexpected outline ${bounds.tagName} for slot $id")
    }
}

private fun configureSlotOutlines(face: Element, module: String, resources: Path) {
    val slots = face.all("Scene/ComplicationSlot[@isCustomizable='TRUE']")
    slots.forEach { it.need("*[starts-with(name(),'Bounding')]").set("outlinePadding" to 3) }
    if (module != "apex") return
    val names = mapOf("10" to "Oben links", "1" to "Oben rechts", "11" to "Unten rechts", "3" to "Unten links", "4" to "Mitte links", "5" to "Mitte rechts", "6" to "Unten Mitte")
    val labels =
        buildString {
            appendLine("<resources>")
            for (slot in slots) {
                val id = slot.attr("slotId")
                val key = "editor_slot_$id"
                slot.set("displayName" to key)
                appendLine("    <string name=\"$key\">${names.getValue(id)}</string>")
            }
            appendLine("</resources>")
        }
    Files.writeString(resources.resolve("values/editor_slots.xml"), labels)
}

private fun writeMask(path: Path, shapes: List<Shape>, width: Int, height: Int, stroke: Float) {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.scale(width / 512.0, height / 512.0)
        graphics.color = Color.WHITE
        graphics.stroke = BasicStroke(stroke, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        shapes.forEach(graphics::draw)
    } finally {
        graphics.dispose()
    }
    check(ImageIO.write(image, "png", path.toFile())) { "PNG writer missing" }
}
