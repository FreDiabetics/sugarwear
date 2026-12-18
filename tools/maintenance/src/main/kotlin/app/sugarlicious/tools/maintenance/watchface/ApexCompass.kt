package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val COMPASS_SELECTED = "[CONFIGURATION.outerIndexRing] == \"compass\""
private const val SAMSUNG_COMPASS = "com.samsung.android.watch.compass/com.samsung.android.watch.samsungcompass.ui.main.MainActivity"

internal fun configureApexCompass(face: Element) {
    val config = face.need("UserConfigurations/ListConfiguration[@id='outerIndexRing']")
    if (config.one("ListOption[@id='compass']") != null) return
    config.add("ListOption", "id" to "compass", "displayName" to "outer_index_ring_compass")
    val scene = face.need("Scene")
    val fixed = scene.need("Group[@name='fixed-outer-indices']")
    val visible = fixed.need("Transform[@target='alpha']")
    visible.set("value" to "$COMPASS_SELECTED || [CONFIGURATION.outerIndexRing] == \"fixed\" ? 255 : 0")
    scene.all(".//Transform[@target='scaleX' or @target='scaleY']").forEach { transform ->
        val value = transform.attr("value")
        val fixedOption = "[CONFIGURATION.outerIndexRing] == \"fixed\""
        if (fixedOption in value) transform.set("value" to value.replace(fixedOption, "($fixedOption || $COMPASS_SELECTED)"))
    }

    val size = 24
    val middle = (512 - size) / 2
    val edge = 512 - size
    val points = listOf(Triple("N", middle, 0), Triple("O", edge, middle), Triple("S", middle, edge), Triple("W", 0, middle))
    val layer = scene.add("Group", "name" to "compass-indices", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
    layer.add("Transform", "target" to "alpha", "value" to "$COMPASS_SELECTED ? 255 : 0")
    layer.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
    for ((label, x, y) in points) {
        val plate = layer.add("PartDraw", "x" to x, "y" to y, "width" to size, "height" to size)
        plate.add("Launch", "target" to SAMSUNG_COMPASS)
        plate.add("Ellipse", "x" to 0, "y" to 0, "width" to size, "height" to size).add("Fill", "color" to "#FF000000")
        val text = layer.add("PartText", "x" to x, "y" to y, "width" to size, "height" to size)
        text
            .add("Text", "align" to "CENTER", "ellipsis" to "FALSE")
            .add("Font", "family" to "SYNC_TO_DEVICE", "size" to 16, "weight" to "BOLD", "color" to "[CONFIGURATION.indexInk.0]")
            .textContent = label
    }
}
