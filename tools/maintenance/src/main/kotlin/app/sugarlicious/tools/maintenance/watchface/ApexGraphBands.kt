package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal fun configureApexGraphBands(face: Element) {
    val graph = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='graph-clipped-content']")
    val oldBase = graph.need(".//Group[@name='graph-cap-ink']")
    val oldRange = graph.need(".//Group[@name='graph-range-ink']")
    val art = oldBase.need("PartImage")
    val x = art.attr("x").toInt()
    val y = art.attr("y").toInt()
    val width = art.attr("width").toInt()
    val height = art.attr("height").toInt()
    val choice =
        graph.one("Condition[Expressions/Expression[@name='apex_graph_bands']]") ?: graph.add("Condition").also {
            graph.insertBefore(it, oldBase)
            it.add("Expressions").add("Expression", "name" to "apex_graph_bands").textContent = "[COMPLICATION.TITLE] == \"ApexGraphBands\""
            it.add("Compare", "expression" to "apex_graph_bands")
            val legacy = it.add("Default").add("Group", "name" to "legacy-graph-image", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            legacy.appendChild(oldBase)
            legacy.appendChild(oldRange)
        }
    val bands = choice.need("Compare")
    bands.children().forEach { it.remove() }
    bands.appendChild(oldBase.need("PartDraw").copy())
    val colors = listOf(RED, "#FFFFFFFF", YELLOW)
    for ((index, color) in colors.withIndex()) {
        val layer = bands.add("Group", "name" to "graph-band-$index", "x" to x, "y" to y, "width" to width, "height" to height)
        val mask = layer.add("PartDraw", "x" to 0, "y" to 0, "width" to width, "height" to height, "renderMode" to "MASK")
        mask.add("Rectangle", "x" to 0, "y" to 0, "width" to width, "height" to height).add("Fill", "color" to "#FFFFFFFF")
        val image = layer.add("PartImage", "x" to 0, "y" to -index * height, "width" to width, "height" to colors.size * height, "tintColor" to color)
        image.add("Image", "resource" to "[COMPLICATION.MONOCHROMATIC_IMAGE]")
    }
    for (legacy in listOf(oldBase, oldRange)) {
        legacy.one("Transform[@target='tintColor']")?.remove()
        legacy.set("tintColor" to "#FFFFFFFF")
    }
    val tap = graph.need("Group[@name='native-graph-popup-tap']")
    val launch = tap.need(".//PartDraw[Launch]")
    tap.appendChild(launch)
    tap.one("Condition")?.remove()
    val url = "app://sugarwear.watchface-graph/apex?color=FFFFFFFF&low=${RED.drop(1)}&high=${YELLOW.drop(1)}"
    launch.need("Launch").set("target" to url)
    val insetScale = face.need("Scene/ComplicationSlot[@slotId='7']//Group[@name='inset-complication']/Transform[@target='scaleX']").attr("value")
    val popupLayout = tap.add("Condition")
    popupLayout.add("Expressions").add("Expression", "name" to "apex_graph_popup_inset").textContent = "($insetScale) != 1"
    val insetLaunch = launch.copy()
    insetLaunch.need("Launch").set("target" to "$url&inset=1")
    popupLayout.add("Compare", "expression" to "apex_graph_popup_inset").appendChild(insetLaunch)
    popupLayout.add("Default").appendChild(launch)
}
