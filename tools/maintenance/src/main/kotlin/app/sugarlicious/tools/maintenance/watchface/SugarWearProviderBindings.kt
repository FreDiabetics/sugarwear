package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

/** Bind SugarWear's public fields after converting the legacy dial artwork. */
internal fun configureWearProviderBindings(face: Element, module: String) {
    for (branch in face.all("Scene//ComplicationSlot//Condition[Expressions/Expression[@name='delta_signal_loss']]")) {
        val parent = branch.parentNode
        for (child in branch.need("Default").children()) parent.insertBefore(child, branch)
        branch.remove()
    }
    if (module == "orbit") {
        face.all(".//ComplicationSlot[@slotId='3']/DefaultProviderPolicy").forEach { policy ->
            val provider = policy.attr("primaryProvider")
            if (provider.endsWith(".GlucoseTrendRangedValueComplication")) {
                policy.set("primaryProvider" to provider.replace("GlucoseTrendRangedValueComplication", "GlucoseTrendUnitComplication"))
            }
        }
    }

    val glucose = if (module == "orbit") "3" else "6"
    for (slot in face.all("Scene/ComplicationSlot")) {
        val id = slot.attr("slotId")
        val ranged = slot.one("Complication[@type='RANGED_VALUE']")
        if (id == "10" && ranged != null) {
            fun bind(expression: String): String {
                if (unit in expression) return expression
                return expression.replace(delta, unit).replace("floor($value + 0.5)", "floor($normalized + 0.5)")
            }
            ranged.rewriteAttributes(::bind)
            ranged.rewriteText(::bind)
        }
        if (id == glucose && ranged != null) {

            fun bind(expression: String): String {
                if (mmol in expression) return expression
                return expression.replace("$scale && $max >= 200", "(($scale && $max >= 200) || $mmol)")
                    .replace("$scale && ($max == 200 || $max == 250 || $max == 260 || $max == 300 || $max == 350 || $max == 400)", "(($scale && $max >= 200) || $mmol)")
            }
            ranged.rewriteAttributes(::bind)
            ranged.rewriteText(::bind)
            val lost = lostCondition(module)
            for (part in ranged.all(".//PartText[.//Parameter[@expression='$text']]")) {
                val font = part.need(".//Font")
                val paint = font.need("Transform[@target='color']")
                val prior = paint.attr("value")
                if (lost !in prior) paint.set("value" to "$lost ? #FF9E9E9E : ($prior)")
                val parent = part.parentNode as Element
                if (parent.one("PartDraw[@name='glucose-strike']") != null) continue
                val line = parent.add("PartDraw", "name" to "glucose-strike", "x" to part.attr("x"), "y" to part.attr("y"), "width" to part.attr("width"), "height" to part.attr("height"))
                line.add("Transform", "target" to "alpha", "value" to "$lost ? 255 : 0")
                val middle = part.attr("height").toInt() / 2
                val width = part.attr("width").toInt()
                line.add("Line", "startX" to width / 2 - 31, "endX" to width / 2 + 31, "startY" to middle, "endY" to middle)
                    .add("Stroke", "color" to "#FF9E9E9E", "thickness" to "3")
            }
            if (module == "orbit") {
                val empty = "$title == \"\""
                val hide = "($empty || $lost)"
                ranged.rewriteAttributes { if (hide in it) it else it.replace(empty, hide) }
                for (part in ranged.all(".//PartText[.//Parameter[@expression='$title']]")) {
                    if (part.one("Transform[@target='alpha']") == null) part.add("Transform", "target" to "alpha", "value" to "$lost ? 0 : 255")
                }
            }
        }
        if (id == "4" && module == "apex") {
            for (font in slot.all("Complication[@type='SHORT_TEXT']//Font[.//Parameter[@expression='$title']]")) {
                val paint = font.need("Transform[@target='color']")
                val prior = paint.attr("value")

                if (weekday !in prior) paint.set("value" to "($weekday) ? #FFFF3B30 : ($prior)")
            }
        }
        if (ranged != null && id in setOf("10", "11", glucose)) {
            for (group in ranged.all(".//Group[contains(@name,'-cgm-indicator') or contains(@name,'-cgm-gap') or contains(@name,'-cgm-ticks') or @name='progress-fill-6']")) {
                val alpha = group.one("Transform[@target='alpha']")
                val prior = alpha?.attr("value") ?: "255"
                if ("$text == \"-\"" !in prior) {
                    (alpha ?: group.add("Transform", "target" to "alpha")).set("value" to "$text == \"-\" ? 0 : ($prior)")
                }
            }
            ranged.all(".//Expression[@name='glucose_indicator']").forEach {
                if ("$text != \"-\"" !in it.textContent) it.textContent = "$text != \"-\" && (${it.textContent})"
            }
        }
    }
}


private const val title = "[COMPLICATION.TITLE]"
private const val text = "[COMPLICATION.TEXT]"
private const val min = "[COMPLICATION.RANGED_VALUE_MIN]"
private const val max = "[COMPLICATION.RANGED_VALUE_MAX]"
private const val value = "[COMPLICATION.RANGED_VALUE_VALUE]"
private const val delta = "$title == \"Delta\""
private const val unit = "($delta || ($min < 0 && $max > 0 && ($title == \"mg/dL\" || $title == \"mmol/L\")))"
private const val normalized = "($title == \"mmol/L\" ? $value * 18 : $value)"
private const val scale = "$min == 40"
private const val mmol = "($min > 2 && $min < 2.3 && $max > 22 && $max < 23)"
private val weekday = listOf("MON", "DIE", "MIT", "DON", "FRE", "SAM", "SON").joinToString(" || ") { "$title == \"$it\"" }
private fun lostCondition(module: String) = if (module == "orbit") "$title == \"Signalverlust\"" else "$title == \"ApexGlucoseUnavailable\" && $text != \"-\""

internal fun restoreWearProviderBindings(face: Element, module: String) {
    val lost = lostCondition(module)
    val scene = face.need("Scene")
    scene.all(".//PartDraw[@name='glucose-strike']").forEach { it.remove() }
    fun restore(expression: String): String {
        var result = expression.replace(unit, delta).replace("floor($normalized + 0.5)", "floor($value + 0.5)")
        for (prefix in listOf("$lost ? #FF9E9E9E : (", "($weekday) ? #FFFF3B30 : (", "$text == \"-\" ? 0 : (", "$text != \"-\" && (")) {
            if (result.startsWith(prefix)) result = result.removePrefix(prefix).removeSuffix(")")
        }
        return result
    }
    scene.all(".//Group/Transform[@target='alpha' and @value='$text == \"-\" ? 0 : (255)']").forEach { it.remove() }
    scene.rewriteAttributes(::restore)
    scene.rewriteText(::restore)
}
