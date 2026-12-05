package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal fun configureSugarWearHandSelection(face: Element, module: String) {
    when (module) {
        "apex" -> {
            val styles = face.need("Scene//Group[@name='hand-variants']")
            styles.all(".//Group[@name='seconds-variants']").forEach { it.selectHands("seconds-color-") }
            styles.all(".//Group[@name='hand-style-3']").single().selectHands("orbit-custom-seconds-")
            styles.selectHands("hand-style-")
            styles.addNativeHandShadows()
            for (shadow in styles.all(".//Group[@name='native-hand-shadow']")) {
                if (shadow.one("Transform[@target='alpha']") != null) continue
                val visibility = shadow.add("Transform", "target" to "alpha", "value" to "$APEX_NORMAL_STYLE ? 0 : 255")
                shadow.insertBefore(visibility, shadow.firstChild)
            }
        }
        "orbit" -> {
            face.need("Scene/Group[@name='original-metal-background']").selectParts("PartImage", "orbit_metal_")
            val hands = face.need("Scene/Group[@name='hands']")
            val colors = hands.all(".//Group[starts-with(@name,'seconds-') and not(starts-with(@name,'seconds-motion-'))]")
            colors.forEach { it.selectHands("seconds-motion-") }
            for (style in 0..3) hands.need(".//Group[@name='hands-$style']").selectHands("seconds-$style-")
            hands.selectHands("hands-")
            hands.addNativeHandShadows()
        }
        "vigil" -> {
            val hands = face.need("Scene//Group[@name='vigil-native-hands']")
            hands.need(".//Group[@name='vigil-orbit-hands']").selectHands("orbit-custom-seconds-")
            hands.selectHands("vigil-transparent-hands", "vigil-orbit-hands")
        }
        else -> error("Unknown SugarWear face: $module")
    }
}

private const val HAND_SHADOW_TINT = "#44000000"
private const val HAND_SHADOW_OFFSET_X = 1
private const val HAND_SHADOW_OFFSET_Y = 2

/** Keep one small, screen-offset shadow behind the selected hour and minute handset. */
private fun Element.addNativeHandShadows() {
    val styles = all(".//Group[AnalogClock[HourHand and MinuteHand] and not(Group[@name='native-hand-shadow']) and not(@name='native-hand-shadow')]")
    for (style in styles) {
        val primary = style.need("AnalogClock[HourHand and MinuteHand]")
        val shadow = style.add("Group", "name" to "native-hand-shadow", "x" to 0, "y" to 0, "width" to primary.attr("width"), "height" to primary.attr("height"))
        shadow.add("Variant", "mode" to "AMBIENT", "target" to "alpha", "value" to 0)
        val clock =
            primary.copy().set(
                "x" to (primary.attr("x").toInt() + HAND_SHADOW_OFFSET_X),
                "y" to (primary.attr("y").toInt() + HAND_SHADOW_OFFSET_Y),
            )
        clock.all("HourHand | MinuteHand").forEach { it.set("tintColor" to HAND_SHADOW_TINT) }
        shadow.appendChild(clock)
        style.insertBefore(shadow, primary)
    }
}

/** Each caller supplies contiguous siblings with mutually exclusive configuration expressions. */
private fun Element.selectHands(vararg prefixes: String) = selectParts("Group", *prefixes)

private fun Element.selectParts(tag: String, vararg prefixes: String) {
    val siblings = children()
    val parts = siblings.filter { part -> part.tagName == tag && prefixes.any { part.attr("name").startsWith(it) } }
    if (parts.isEmpty()) return // Already generated.
    val first = siblings.indexOf(parts.first())
    require(siblings.subList(first, first + parts.size) == parts)
    val condition = ownerDocument.createElement("Condition")
    insertBefore(condition, parts.first())
    val expressions = condition.add("Expressions")
    for (part in parts) {
        val gate = part.need("Transform[@target='alpha']")
        val value = gate.attr("value")
        require(value.startsWith('(') || value.startsWith('!') || value.startsWith("[CONFIGURATION.")) { value }
        require(value.endsWith(" ? 255 : 0") && "[CONFIGURATION." in value && part.one("Variant[@target='alpha']") == null) { value }
        val name = part.attr("name").replace('-', '_')
        expressions.add("Expression", "name" to name).textContent = value.removeSuffix(" ? 255 : 0")
        gate.remove()
        condition.add("Compare", "expression" to name).appendChild(part)
    }
}
