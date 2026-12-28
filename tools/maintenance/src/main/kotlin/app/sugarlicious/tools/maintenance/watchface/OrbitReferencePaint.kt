package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

private const val METALLIC = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
private const val OUTER_TRACK = "($ORBIT_AMOLED ? 80 : 255)"
private const val INACTIVE_MARK = "($ORBIT_BLACK ? 255 : ($METALLIC ? 102 : 0))"
private const val OUTER_INK = ORBIT_RAIL

// Samsung's Ultra Performance draws a black rail behind the metallic scales.
// Ultra 2 tints #505050 with the middle secondary swatch, including behind the ticks.
internal fun configureOrbitReferencePaint(face: Element) {
    val scene = face.need("Scene")
    val settings = face.need("UserConfigurations")
    val palette = loadPalettes().associateBy { it.getValue("id") }
    for (id in listOf("primary", "secondary", "tertiary")) {
        for (option in settings.all("ColorConfiguration[@id='$id']/ColorOption")) {
            val row = palette.getValue(option.attr("id"))
            val colors = listOf("light", "medium", "vivid").joinToString(" ") { "#FF" + row.getValue(it) }
            option.set("colors" to colors)
        }
    }
    configureOrbitStyleInks(face)
    val popup = scene.need("Group[@name='native-graph-popup-tap']/Condition/Default/Condition")
    val primary = settings.all("ColorConfiguration[@id='primary']/ColorOption")
    for ((choice, option) in popup.all("Compare").zip(primary)) {
        val (light, medium) = option.attr("colors").split(" ")
        val name = choice.attr("expression")
        val match = popup.need("Expressions/Expression[@name='$name']")

        fun rgb(color: String) = color.takeLast(6).chunked(2).joinToString(",", "colorRgb(", ")") { it.toInt(16).toString() }
        match.textContent = "[REFERENCE.orbitPrimary0] == ${rgb(light)} && [REFERENCE.orbitPrimary1] == ${rgb(medium)}"
        val color = light.removePrefix("#")
        val outline = medium.removePrefix("#")
        val target = "app://sugarwear.watchface-graph/orbit?color=$color&inRange=$color&outline=$outline"
        choice.need("PartDraw/Launch").set("target" to target)
    }
    val dial = scene.need("Group[@name='dial']")
    for (guide in scene.all("ComplicationSlot[@slotId='18']//Group[@name='normal-graph-guide-ink']/Transform[@target='tintColor']")) {
        guide.set("value" to "$ORBIT_BUNT ? #FFFFFFFF : [CONFIGURATION.normalAccent.0]")
    }
    val date = dial.need("Group[@name='indices']/Group[@name='date-capsule']")
    date.need("PartDraw/Transform[@target='alpha']").set("value" to "$ORBIT_AMOLED ? 56 : 255")
    date.need("PartDraw/RoundRectangle/Fill/Transform[@target='color']").set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary1] : $ORBIT_SURFACE")
    for (digit in date.all("Condition/Compare/PartImage/Transform[@target='tintColor']")) {
        digit.set("value" to "$METALLIC ? #FFFFFFFF : [REFERENCE.orbitSecondary0]")
    }
    for (index in dial.all("Group[@name='indices']//PartImage[@name='hour-indices']/Transform[@target='tintColor']")) {
        index.set("value" to if ("#FFE4E4E4" in index.attr("value")) "$ORBIT_AMOLED ? #FFE4E4E4 : #FFFFFFFF" else "$ORBIT_AMOLED ? [REFERENCE.orbitTertiary0] : #FFFFFFFF")
    }
    val battery = dial.need("Group[@name='battery']/Group[@name='battery-graph']")
    val batteryTrack = battery.need("PartDraw[1]")
    batteryTrack.need("Transform[@target='alpha']").set("value" to "$ORBIT_AMOLED ? 54 : 255")
    batteryTrack.need("Arc/Stroke/Transform[@target='color']").set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary0] : $ORBIT_CIRCLE")
    battery.need("Group[@name='battery-progress-fill']/PartDraw[1]/Arc/Stroke/Transform[@target='color']").set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary1] : $ORBIT_ACCENT")
    val hands = scene.need("Group[@name='hands']")
    for (fill in hands.all(".//HourHand[@tintColor='[REFERENCE.orbitPrimary2]'] | .//MinuteHand[@tintColor='[REFERENCE.orbitPrimary2]']")) {
        fill.set("tintColor" to "[REFERENCE.orbitTertiary2]")
    }
    for (color in hands.all(".//Transform[contains(@value,'[REFERENCE.orbitPrimary2]')]")) {
        color.set("value" to color.attr("value").replace("[REFERENCE.orbitPrimary2]", "[REFERENCE.orbitTertiary2]"))
    }
    val lower = scene.need("ComplicationSlot[@slotId='3']")
    for (font in lower.all(".//Font[.//Parameter]")) {
        val color = font.one("Transform[@target='color']") ?: continue
        val title = font.one(".//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]") != null
        val ink = if (title) "[REFERENCE.orbitPrimary2]" else "[REFERENCE.orbitPrimary0]"
        val current = color.attr("value")
        color.set("value" to current.replace(Regex("""\[REFERENCE\.orbit(?:Primary|Secondary|Tertiary)[0-2]]"""), ink))
    }
    for (icon in lower.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]']/Transform[@target='tintColor']")) {
        icon.set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary1] : $ORBIT_ACCENT")
    }
    for (track in lower.all(".//Group[@name='round-track' or @name='round-goal-track']")) {
        // The Samsung track already contains the final color. Only Ultra 2 tints the gray track.
        track.need("Transform[@target='tintColor']").set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary1] : #FFFFFFFF")
        track.need("PartDraw/Arc/Stroke/Transform[@target='color']").set("value" to "$ORBIT_CIRCLE")
    }
    for (id in listOf("4", "5")) {
        val slot = scene.need("ComplicationSlot[@slotId='$id']")
        val track = slot.need("Complication[@type='RANGED_VALUE']//Group[@name='inner-$id-track']/PartDraw")
        track.need("Transform[@target='alpha']").set("value" to "$ORBIT_AMOLED ? 80 : 255")
        track.need("Arc/Stroke/Transform[@target='color']").set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary0] : $ORBIT_SURFACE")
        for (stroke in slot.all(".//Group[@name='inner-$id-solid' or @name='inner-$id-gradient']/PartDraw/Arc/Stroke[not(SweepGradient)]")) {
            stroke.need("Transform[@target='color']").set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary0] : $ORBIT_ACCENT")
        }
    }
    for (gradient in scene.all(".//PartDraw[contains(@name,'-local-gradient') and .//SweepGradient]")) {
        val slot = gradient.one("ancestor::ComplicationSlot")
        val ink = if (slot?.attr("slotId") in listOf("10", "7", "11")) "[REFERENCE.orbitSecondary0]" else "[REFERENCE.orbitPrimary0]"
        val tint = gradient.one("Transform[@target='tintColor']") ?: gradient.add("Transform", "target" to "tintColor").also { gradient.insertBefore(it, gradient.firstChild) }
        tint.set("value" to ink)
        val sweep = gradient.need(".//SweepGradient")
        sweep.set("colors" to sweep.attr("colors").replace("#B2FFFFFF", "#FFFFFFFF"))
    }
    configureOrbitOuterPaint(scene)
    configureOrbitStyleArt(scene)
}

private fun configureOrbitOuterPaint(scene: Element) {
    val slots = scene.all("ComplicationSlot[@slotId='10' or @slotId='7' or @slotId='11']")
    val rails =
        scene.all("Group[contains(@name,'-available-track')]/PartDraw[@name='progress-track']") +
            slots.flatMap { it.all(".//PartDraw[@name='progress-track']") }
    for (track in rails) {
        track.need("Arc/Stroke/Transform[@target='color']").set("value" to OUTER_INK)
        track.need("Transform[@target='alpha']").set("value" to OUTER_TRACK)
    }
    for (slot in slots) {
        for (part in slot.all(".//PartDraw[starts-with(@name,'remainder-') or starts-with(@name,'remaining-') or @name='zero-track']")) {
            part.need("Arc/Stroke/Transform[@target='color']").set("value" to OUTER_INK)
            val alpha = part.need("Transform[@target='alpha']")
            alpha.set("value" to alpha.attr("value").replace("($METALLIC ? 255 : 77)", OUTER_TRACK).replace("($METALLIC ? 255 : 80)", OUTER_TRACK))
        }
        for (group in slot.all(".//Group[starts-with(@name,'outer-') and contains(@name,'-ticks')]")) {
            for (part in group.all("PartDraw[Line and not(contains(@name,'-gradient'))]")) {
                val alpha = part.need("Transform[@target='alpha']")
                val original = alpha.attr("value")
                val prior =
                    if (original.startsWith("$ORBIT_BUNT ? ")) {
                        original.substringAfter(") == 255 ? 255 : 102) : (").dropLast(1)
                    } else {
                        original
                    }
                val active = prior.replace(INACTIVE_MARK, "77").replace("($METALLIC ? 102 : 0)", "77")
                val color = part.need("Line/Stroke/Transform[@target='color']")
                color.set("value" to "($ORBIT_BLACK && ($active) != 255) ? $ORBIT_RAIL : $ORBIT_ACCENT")
                alpha.set("value" to active.replace(Regex("""(?<![\d.])77(?![\d.])"""), INACTIVE_MARK))
                val overlay = group.one("PartDraw[@name='${part.attr("name")}-local-gradient']/Transform[@target='alpha']")
                if (overlay != null) {
                    val value = overlay.attr("value")
                    overlay.set("value" to value.replace(original, active).replace(prior, active))
                }
            }
        }
        for (group in slot.all(".//Group[starts-with(@name,'outer-') and contains(@name,'-indicator')]")) {
            group.one("PartDraw[@name='orbit-indicator-track']")?.remove()
            val bar = group.need("PartDraw[@name='full-progress-bar']")
            val track = bar.copy().set("name" to "orbit-indicator-track")
            track.all(".//Transform").forEach(Element::remove)
            track.need("Arc/Stroke").set("color" to "#FF000000")
            track.need("Arc/Stroke").add("Transform", "target" to "color", "value" to OUTER_INK)
            track.add("Transform", "target" to "alpha", "value" to OUTER_TRACK)
            group.insertBefore(track, bar)
        }
    }
}
