package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val SURFACES = "$APEX_NORMAL_STYLE || $APEX_METALLIC_STYLE"
private const val METALLIC = "apex_metallic_ambient"
private const val SURFACE = "apex_black_surface"

// The offload renderer evaluates Variant on the drawing itself. It can defer
// dependent reference expressions until the display wakes up.
internal fun Element.selectMetallicText() {
    selectApexStyle(METALLIC, APEX_METALLIC_STYLE)
}

private fun Element.selectApexStyle(name: String, expression: String) {
    val host = parentNode as Element
    val choice = host.add("Condition")
    host.insertBefore(choice, this)
    choice.add("Expressions").add("Expression", "name" to name).textContent = expression
    val selected = choice.add("Compare", "expression" to name)
    choice.add("Default").appendChild(copy())
    selected.appendChild(this)
}

internal fun Element.restoreApexAmbientPaint() {
    val layers = ".//Group[@name='apex-ambient-white' or @name='apex-ambient-live']"
    for (layer in all(layers)) {
        if (layer.attr("name") == "apex-ambient-white") {
            layer.remove()
        } else {
            layer.parentNode.replaceChild(layer.children().single { it.tagName == "PartDraw" }, layer)
        }
    }
    val generated = ".//Condition[Expressions/Expression[@name='$METALLIC' or @name='$SURFACE' or @name='apex_white_gradient']]"
    for (choice in all(generated)) {
        val original =
            choice
                .children()
                .firstOrNull { it.tagName == "Default" }
                ?.children()
                ?.firstOrNull()
        if (original == null) {
            choice.remove()
        } else {
            choice.parentNode.replaceChild(original, choice)
        }
    }
    // Remove the previous reference-based paint when updating older faces.
    val prefix = "$APEX_METALLIC_STYLE && [REFERENCE.apexAmbientProgress] > 0 ? #FFFFFFFF : ("
    for (paint in all(".//Transform[starts-with(@value,'$prefix')]")) {
        val node = paint.parentNode as Element
        val original = paint.attr("value").removePrefix(prefix).removeSuffix(")")
        if (original == node.attr(paint.attr("target")).ifBlank { "#FFFFFFFF" }) {
            paint.remove()
        } else {
            paint.set("value" to original)
        }
    }
}

// The provider and user branches already imply Metallic. The normal branch
// excludes it. Keep only the reachable artwork in each branch.
internal fun Element.compactApexAmbientPalettes() {
    val choices = ".//Condition[Expressions/Expression[@name='$METALLIC']]"
    for (palette in all(".//Group[@name='apex-provider-palette' or @name='apex-user-palette' or @name='apex-normal-palette']")) {
        val branch = if (palette.attr("name") == "apex-normal-palette") "Default" else "Compare"
        for (choice in palette.all(choices)) {
            val selected = choice.children().single { it.tagName == branch }
            val parent = choice.parentNode
            for (part in selected.children()) parent.insertBefore(part, choice)
            choice.remove()
        }
    }
}

private fun Element.fadeSurface() {
    one("Variant[@target='alpha']")?.remove()
    one("Transform[@target='alpha']")?.remove()
    selectApexStyle(SURFACE, SURFACES)
    add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0).also { insertBefore(it, firstChild) }
}

internal fun Element.configureApexAmbientPaint() {
    need("Group[@name='apex-metallic-background']").fadeSurface()
    need("Group[@name='inset-dial-background']/Group[@name='dial-background']").fadeSurface()
    need("Group[@name='inset-graph-panel-backing']/PartImage[@name='graph-panel-backing']").fadeSurface()
    val backing = need(".//PartDraw[@name='erase-baked-circles']")
    backing.all("Ellipse/Fill/Transform[@target='color']").forEach {
        it.set("value" to "$APEX_SOLID_STYLE ? [REFERENCE.apexCircleBase] : #FF000000")
    }
    backing.fadeSurface()
    all(".//PartDraw[@name='apex-inner-outline']/Variant[@target='alpha'] | .//PartImage[@name='graph-panel-outline']/Variant[@target='alpha']")
        .forEach(Element::remove)
    for (name in listOf("apexAnalogInset", "apexDialWeb", "apexDialBase")) {
        need("PartDraw[@name='$name']").one("Variant[@target='tintColor']")?.remove()
    }
    for (name in listOf("inset-dial-decoration", "inset-graph-panel-outline", "inset-graph-panel-backing")) {
        need("Group[@name='$name']").ambientDim()
    }
    for (image in all("ComplicationSlot[@slotId='7']//PartImage[not(@renderMode='MASK') and Transform[@target='tintColor']]")) {
        image.ambientWhite()
    }
    val indices =
        all(
            "Group[@name='fixed-outer-indices']/PartImage | Group[@name='inset-dial-decoration']//PartImage[Transform[@target='tintColor']] | " +
                "Group[@name='inset-dial-decoration']//Group[@name='minute-dots' or @name='hour-lines']",
        )
    for (index in indices) index.ambientWhite()
}

internal fun Element.applyApexMetallicInk() {
    for (ramp in all("ComplicationSlot//PartDraw[Arc/WeightedStroke or Line/WeightedStroke]")) {
        ramp.selectMetallicText()
        ramp.crossfadeWhite()
    }
    for (variant in all(".//Variant[@target='tintColor' and @value='#FFFFFFFF']")) {
        val part = variant.parentNode as Element
        if (part.attr("name") == "apexAmbientDial") continue
        variant.remove()
        val children = part.children()
        val strokes =
            children
                .filter { it.tagName == "Arc" || it.tagName == "Line" }
                .flatMap { it.children() }
                .filter { it.tagName == "Stroke" }
        if (strokes.isNotEmpty() &&
            children.none { it.attr("target") == "tintColor" } &&
            strokes.all { it.attr("color").endsWith("FFFFFF") && it.children().none { child -> child.tagName == "SweepGradient" } }
        ) {
            continue
        }
        part.selectMetallicText()
        if (strokes.isNotEmpty() && children.none { it.attr("target") == "tintColor" }) {
            part.crossfadeWhite()
        } else {
            part.ambientWhite()
        }
    }
}

private fun Element.crossfadeWhite() {
    val white = copy()
    for (ramp in white.all(".//WeightedStroke")) {
        val shape = ramp.parentNode as Element
        val stroke = shape.add("Stroke", "thickness" to ramp.attr("thickness"), "cap" to ramp.attr("cap"), "color" to "#FFFFFFFF")
        ramp.remove()
        // Tick geometry follows the stroke. Keep the same child order for the ambient copy.
        val first = shape.firstChild as? Element
        if (first != null && APEX_COLORED_RING in first.attr("value")) shape.insertBefore(stroke, first)
    }
    white.all(".//SweepGradient | .//Stroke/Transform[@target='color']").forEach(Element::remove)
    white.all(".//Stroke").forEach { it.set("color" to "#FFFFFFFF") }
    // A Variant on alpha overrides a dynamic visibility rule, including the
    // strike through a stale glucose reading. Fade the wrapper instead.
    val host = parentNode as Element

    fun layer(part: Element, initial: Int, ambient: Int) {
        val name = if (ambient == 255) "apex-ambient-white" else "apex-ambient-live"
        val group = host.add("Group", "name" to name, "x" to 0, "y" to 0, "width" to 512, "height" to 512, "alpha" to initial)
        host.insertBefore(group, this)
        group.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to ambient)
        group.appendChild(part)
    }
    layer(white, 0, 255)
    layer(this, 255, 0)
}
