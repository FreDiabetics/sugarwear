package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element
import kotlin.math.roundToInt

// Backing diameters come from the Samsung preview. Ring edges were measured on the 480 px Galaxy Watch Ultra.
private const val DIAL_SCALE = 512.0 / 480

internal class ApexMiddleRing(
    val box: Int,
    val backing: Int,
    outer: Double,
    thickness: Double,
) {
    val diameter = (outer - thickness) * DIAL_SCALE
    val stroke = thickness * DIAL_SCALE
}

// The provider pads each arrow to a common canvas for the widest double arrow.
internal const val APEX_TREND_BOX = 64
internal const val APEX_TREND_OFFSET = 50
private const val SIDE_TREND_BOX = 48
private const val SIDE_TREND_OFFSET = 39
private val sideRing = ApexMiddleRing(box = 120, backing = 103, outer = 97.7, thickness = 9.4)
internal val APEX_BOTTOM_RING = ApexMiddleRing(box = 148, backing = 132, outer = 124.4, thickness = 11.75)

internal fun layoutApexMiddleSlots(face: Element) {
    val scene = face.need("Scene")
    // Outer indices reserve space for the outer tracks, but the three inner slots
    // use the original dial coordinates in both layouts.
    scene.need("Group[@name='inset-erase-baked-circles']").all("Transform[@target='scaleX' or @target='scaleY']").forEach(Element::remove)
    val backings = scene.all(".//PartDraw[@name='erase-baked-circles']/Ellipse")
    val textures = scene.all(".//Group[@name='apex-reference-circle-textures']//Compare")
    for ((index, id) in listOf("4", "5", "6").withIndex()) {
        val bottom = id == "6"
        val ring = if (bottom) APEX_BOTTOM_RING else sideRing
        val centerX = (listOf(140, 340, 240)[index] * DIAL_SCALE).roundToInt()
        val centerY = ((if (bottom) 324 else 240) * DIAL_SCALE).roundToInt()
        val center = ring.box / 2
        val x = centerX - center
        val y = centerY - center
        val diameter = ring.backing * DIAL_SCALE
        val backing =
            backings[index].set(
                "x" to centerX - diameter / 2,
                "y" to centerY - diameter / 2,
                "width" to diameter,
                "height" to diameter,
            )
        for (texture in textures) {
            val image = texture.all("PartImage")[index]
            for (key in listOf("x", "y", "width", "height")) {
                image.set(key to backing.attr(key).toDouble().roundToInt())
            }
        }

        // Keep the touch area larger than the visible backing.
        val slot = scene.need("ComplicationSlot[@slotId='$id']")
        val margin = 12
        val clip = ring.box + 18
        slot.set("x" to x - margin, "y" to y - margin, "width" to ring.box + 2 * margin, "height" to ring.box + 2 * margin)
        slot.need("BoundingOval").set("x" to 3, "y" to 3, "width" to clip, "height" to clip)
        slot.one("Complication[@type='EMPTY']/PartText[@name='apex-missing-value']")?.let { missing ->
            missing.set("x" to margin + center - 60, "y" to margin + center - 27, "width" to 120, "height" to 54)
            missing.need("Text/Font").set("size" to 45)
        }
        for (inset in slot.all("Complication/Group[@name='inset-complication']")) {
            inset.all("Transform[@target='scaleX' or @target='scaleY']").forEach(Element::remove)
            inset.set("x" to margin - x, "y" to margin - y)
            val origin = inset.need("Group[@name='complication-origin']")
            val oldWidth = origin.attr("width")
            origin.set("x" to x, "y" to y, "width" to ring.box, "height" to ring.box)
            for (part in origin.all(".//Group | .//PartDraw")) {
                if (part.attr("width") == oldWidth || part.one("Arc") != null) {
                    part.set("width" to ring.box, "height" to ring.box)
                    if (part.one("Arc") != null && part.hasAttribute("pivotX")) {
                        part.set("pivotX" to 0.5, "pivotY" to 0.5)
                    }
                }
            }
            for (arc in origin.all(".//Arc[@startAngle!='0']")) {
                arc.set("centerX" to center, "centerY" to center, "width" to ring.diameter, "height" to ring.diameter)
                arc.all("Stroke | WeightedStroke").forEach { it.set("thickness" to ring.stroke) }
            }
            if (!bottom) {
                // The two cap centers are at 222 and 498 degrees on Ultra Analog.
                // Keep the fill, the remaining track and the rotated gradient in sync.
                for (arc in origin.all(".//Arc[@startAngle!='0']")) {
                    for (key in listOf("startAngle", "endAngle")) {
                        val angle = arc.attr(key)
                        if (angle == "220") arc.set(key to "222")
                        if (angle == "500") arc.set(key to "498")
                    }
                    for (transform in arc.all("Transform[@target='endAngle']")) {
                        val value = transform.attr("value")
                        transform.set(
                            "value" to
                                value
                                    .replace("220 + ", "222 + ")
                                    .replace("280 * ", "276 * ")
                                    .replace(" * 280)", " * 276)")
                                    .replace(", 220, 500)", ", 222, 498)")
                                    .replace("? 500 :", "? 498 :"),
                        )
                    }
                }
            }
            // A zero-length source arc can be discarded before the live end-angle transform runs.
            // Start with the entire sweep, including for the gradient's rotated drawing layer.
            for (arc in origin.all(".//Arc[@startAngle=@endAngle and Transform[@target='endAngle']]")) {
                val sweep = if (bottom) 280 else 276
                arc.set("endAngle" to arc.attr("startAngle").toInt() + sweep)
            }
            val ranged = (inset.parentNode as Element).attr("type") == "RANGED_VALUE"
            if (ranged) {
                // Extend only the containers holding the padded trend bitmap.
                val height = center + if (bottom) APEX_TREND_OFFSET + APEX_TREND_BOX / 2 else SIDE_TREND_OFFSET + SIDE_TREND_BOX / 2
                origin.set("height" to height)
                for (palette in origin.all(".//Group[PartImage/Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
                    palette.set("height" to height)
                }
            }
            layoutMiddleContent(origin, bottom, ranged)
        }
    }
    alignApexMiddleOutlines(face)
}

private fun layoutMiddleContent(origin: Element, bottom: Boolean, ranged: Boolean) {
    val center = origin.attr("width").toInt() / 2
    for (text in origin.all(".//PartText")) {
        val title = text.all(".//Parameter").any { "[COMPLICATION.TITLE]" in it.attr("expression") }
        val height = if (bottom) 54 else 44
        val width = if (bottom) 120 else 96
        val offset =
            when {
                title -> if (bottom) -27 else -22
                ranged -> if (bottom) 0 else 1
                else -> if (bottom) 23 else 18
            }
        val y = center + offset - height / 2
        text.set("x" to center - width / 2, "y" to y, "width" to width, "height" to height)
        text.need(".//Font").set(
            "size" to
                if (title) {
                    30
                } else if (bottom) {
                    45
                } else if (ranged) {
                    34
                } else {
                    36
                },
        )
        for (transform in text.all("Transform[@target='x' or @target='y']")) {
            if (transform.attr("target") == "x" || "WEATHER" in transform.attr("value") || "Wetter" in transform.attr("value")) {
                transform.remove()
            } else {
                val expression = transform.attr("value")
                transform.set("value" to expression.substringBeforeLast(" ? ") + " ? ${center - height / 2} : $y")
            }
        }
    }
    for (image in origin.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']")) {
        val size =
            when {
                ranged -> 30
                bottom -> 34
                else -> 30
            }
        val offset =
            when {
                ranged -> if (bottom) APEX_TREND_OFFSET else SIDE_TREND_OFFSET
                bottom -> 27
                else -> 23
            }
        val below = ranged || image.attr("y").toInt() >= center
        val iconY = center + (if (below) offset else -offset) - size / 2
        image.set("x" to center - size / 2, "y" to iconY, "width" to size, "height" to size)
        for (transform in image.all("Transform[@target='x' or @target='y' or @target='width' or @target='height']")) {
            if (!ranged) {
                transform.remove()
                continue
            }
            val key = transform.attr("target")
            val trend = if (bottom) APEX_TREND_BOX else SIDE_TREND_BOX
            val value =
                when (key) {
                    "x" -> center - trend / 2
                    "y" -> center + offset - trend / 2
                    else -> trend
                }
            transform.set("value" to transform.attr("value").substringBeforeLast(" ? ") + " ? $value : ${image.attr(key)}")
        }
    }
}
