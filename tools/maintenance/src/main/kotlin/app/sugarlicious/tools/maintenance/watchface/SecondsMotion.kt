package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val APEX_TICK_SECONDS = "([CONFIGURATION.secondStyle] == \"0_tick\" || [CONFIGURATION.secondStyle] == \"1_tick\")"

internal fun configureApexSecondsMotion(face: Element) {
    val config = face.need("UserConfigurations/ListConfiguration[@id='secondStyle']")
    config.all("ListOption").forEach(Element::remove)
    val options =
        listOf(
            "1" to "seconds_sweep_colored",
            "0" to "seconds_sweep_white",
            "1_tick" to "seconds_tick_colored",
            "0_tick" to "seconds_tick_white",
            "2" to "option_off",
        )
    for ((id, label) in options) {
        config.add("ListOption", "id" to id, "displayName" to label, "screenReaderText" to label)
    }
    if (config.attr("defaultValue") == "3") config.set("defaultValue" to "1")
    face.all("UserConfigurations/Flavors/Flavor/Configuration[@id='secondStyle' and @optionId='3']").forEach {
        it.set("optionId" to "1")
    }
    val hands = face.need("Scene//Group[@name='hand-variants']")
    val balance = hands.need(".//Group[@name='balance-seconds']")
    val clock = balance.one("AnalogClock")
    if (clock != null) {
        val choice = balance.add("Condition")
        val expressions = choice.add("Expressions")
        for (id in listOf("0", "1")) {
            val name = "balance_seconds_$id"
            expressions.add("Expression", "name" to name)
            val branch = choice.add("Compare", "expression" to name)
            val layer = branch.add("Group", "name" to "balance-seconds-$id", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            layer.appendChild(clock.copy())
            val ink = if (id == "0") "#FFFFFFFF" else APEX_REFERENCE_SECONDS
            layer.need("AnalogClock/SecondHand[not(contains(@resource,'_shadow'))]").set("tintColor" to ink)
        }
        clock.remove()
    }
    for (selector in hands.all(".//Condition[Expressions/Expression[@name='seconds_color_0' or @name='orbit_custom_seconds_0' or @name='balance_seconds_0']]")) {
        val expressions = selector.need("Expressions")
        val prefix = expressions.need("Expression").attr("name").substringBeforeLast('_')
        for (expr in expressions.all("Expression")) {
            val name = expr.attr("name")
            if (name != "${prefix}_0" && name != "${prefix}_1") {
                selector.need("Compare[@expression='$name']").remove()
                expr.remove()
            }
        }
        for (id in listOf("0", "1")) {
            val name = "${prefix}_$id"
            expressions.need("Expression[@name='$name']").textContent = "[CONFIGURATION.secondStyle] == \"$id\""
            val tickName = "${name}_tick"
            expressions.add("Expression", "name" to tickName).textContent = "[CONFIGURATION.secondStyle] == \"${id}_tick\""
            val tick = selector.need("Compare[@expression='$name']").copy().set("expression" to tickName)
            val layer = tick.need("Group")
            layer.set("name" to "${layer.attr("name")}-tick")
            for (hand in layer.all(".//SecondHand")) {
                hand.need("Sweep").remove()
                hand.add("Tick", "duration" to "0.1", "strength" to "0.2")
            }
            selector.appendChild(tick)
        }
    }
}

/** Native WFF motion; no app timer or background process is involved. */
internal fun configureOrbitSecondsMotion(face: Element, strings: Element) {
    val configs = face.need("UserConfigurations")
    if (configs.one("ListConfiguration[@id='secondsMotion']") == null) {
        val config = configs.add("ListConfiguration", "id" to "secondsMotion", "displayName" to "secondsMotion", "defaultValue" to "0")
        config.add("ListOption", "id" to "0", "displayName" to "secondsMotion_0")
        config.add("ListOption", "id" to "1", "displayName" to "secondsMotion_1")
    }
    listOf("secondsMotion" to "Zeigerlauf", "secondsMotion_0" to "Gleitend", "secondsMotion_1" to "Tickend").forEach { (name, text) ->
        if (strings.one("string[@name='$name']") == null) strings.add("string", "name" to name).textContent = text
    }
    face.need("Scene/Group[@name='hands']").all(".//SecondHand[Sweep]").forEach { hand ->
        val clock = hand.parentNode as Element
        val parent = clock.parentNode as Element
        if (parent.attr("name").startsWith("seconds-motion-")) return@forEach
        listOf(false, true).forEach { ticking ->
            val wrapper = parent.add("Group", "name" to "seconds-motion-${parent.attr("name")}-${if (ticking) "tick" else "smooth"}", "x" to 0, "y" to 0, "width" to 512, "height" to 512)
            wrapper.add("Transform", "target" to "alpha", "value" to "[CONFIGURATION.secondsMotion] == \"${if (ticking) 1 else 0}\" ? 255 : 0")
            val copy = clock.cloneNode(true) as Element
            if (ticking) {
                val second = copy.need("SecondHand")
                second.need("Sweep").remove()
                second.add("Tick", "duration" to "0.1", "strength" to "0.2")
            }
            wrapper.appendChild(copy)
            parent.insertBefore(wrapper, clock)
        }
        clock.remove()
    }
}
