package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val ORBIT_BLACK = "[CONFIGURATION.orbitDisplayMode] == \"black\""
internal const val ORBIT_METALLIC = "[CONFIGURATION.orbitDisplayMode] == \"normal\""
internal const val ORBIT_AMOLED = "[CONFIGURATION.orbitDisplayMode] == \"custom\""
private const val SPECTRUM = "#FFB6C620 #FFFF4747 #FFFFBA36 #FF27ADFF #FFB64EFF"
private const val STOCK_ACCENT = "#FFFF5F00"
private const val STOCK_COLOR = "[CONFIGURATION.normalAccent.0] == $STOCK_ACCENT"
internal const val ORBIT_BUNT = "(($ORBIT_BLACK && [CONFIGURATION.orbitBlack.0] == #FFB6C620) || ($ORBIT_METALLIC && [CONFIGURATION.metallicBackground.0] == #FFB6C620))"
internal const val ORBIT_SURFACE = "[REFERENCE.orbitInsetSurface]"
internal const val ORBIT_RAIL = "[REFERENCE.orbitRailInk]"
internal const val ORBIT_ACCENT = "[REFERENCE.orbitActiveInk]"
internal const val ORBIT_CIRCLE = "[REFERENCE.orbitCircleTrack]"

private data class OrbitFaceColors(
    val foreground: String,
    val track: String,
    val surface: String,
    val circleTrack: String,
)

// Measured on the two Ultra Performance styles. The rail and inset have independent colors.
private val blackColors =
    linkedMapOf(
        "pink" to OrbitFaceColors("#FFFF8DF7", "#FF4C2A4A", "#FF231423", "#FF653963"),
        "red" to OrbitFaceColors("#FFFF3B3B", "#FF4C1212", "#FF280505", "#FF691515"),
        "orange" to OrbitFaceColors("#FFFF610D", "#FF4C1D04", "#FF280D05", "#FF692607"),
        "yellow" to OrbitFaceColors("#FFFFEF22", "#FF4C470A", "#FF1E1906", "#FF62590E"),
        "brown" to OrbitFaceColors("#FFCDBA96", "#FF3D372D", "#FF22201D", "#FF564E41"),
        "olive" to OrbitFaceColors("#FF9BB38C", "#FF2E352A", "#FF1B2217", "#FF424E3A"),
        "blue" to OrbitFaceColors("#FF93BEF0", "#FF2C3948", "#FF19212D", "#FF3D5067"),
        "violet" to OrbitFaceColors("#FFB988FF", "#FF37294C", "#FF1F1830", "#FF4E3A6F"),
        "white" to OrbitFaceColors("#FFFFFFFF", "#FF4C4C4C", "#FF191919", "#FF5E5E5E"),
        "bunt" to OrbitFaceColors("#FFFAFAFA", "#FF191919", "#FF191919", "#FF3B3B3C"),
    )

private val metallicColors =
    linkedMapOf(
        "01" to OrbitFaceColors("#FFE8C1EA", "#FF41023E", "#FF40003D", "#FF612760"),
        "02" to OrbitFaceColors("#FFCCAEAE", "#FF340606", "#FF310403", "#FF502625"),
        "03" to OrbitFaceColors("#FFF4BD98", "#FF802602", "#FF792100", "#FF92401E"),
        "04" to OrbitFaceColors("#FFDFC4A7", "#FF3E1601", "#FF3D1500", "#FF5E3821"),
        "05" to OrbitFaceColors("#FFDDD1C0", "#FF524535", "#FF4D4031", "#FF6A5D4D"),
        "06" to OrbitFaceColors("#FFCAD6B4", "#FF192006", "#FF171D03", "#FF3A4226"),
        "07" to OrbitFaceColors("#FFCEDCF2", "#FF3A4D77", "#FF3A4D75", "#FF576A8E"),
        "08" to OrbitFaceColors("#FFC2CEE5", "#FF0C1C42", "#FF0C1C43", "#FF313F64"),
        "09" to OrbitFaceColors("#FFD2C2E3", "#FF1B0E3F", "#FF1C0E40", "#FF403260"),
        "10" to OrbitFaceColors(STOCK_ACCENT, "#FF000000", "#FF000000", "#FF2F2F2F"),
    )

internal fun configureOrbitStyleOptions(face: Element) {
    val settings = face.need("UserConfigurations")
    val mode = settings.need("ListConfiguration[@id='orbitDisplayMode']")
    if (mode.one("ListOption[@id='black']") == null) {
        val black = mode.add("ListOption", "id" to "black", "displayName" to "orbit_style_black")
        mode.insertBefore(black, mode.need("ListOption[@id='custom']"))
    }
    val dark =
        settings.one("ColorConfiguration[@id='orbitBlack']") ?: settings.add(
            "ColorConfiguration",
            "id" to "orbitBlack",
            "displayName" to "orbit_black_color",
            "defaultValue" to "pink",
        )
    dark.all("ColorOption").forEach(Element::remove)
    for ((key, ink) in blackColors) {
        val label = if (key == "bunt") "orbit_colorful" else "orbit_black_$key"
        val swatches = if (key == "bunt") SPECTRUM else ink.foreground
        dark.add("ColorOption", "id" to key, "displayName" to label, "colors" to swatches)
    }
    settings.insertBefore(dark, settings.need("ColorConfiguration[@id='primary']"))
    val metal = settings.need("ColorConfiguration[@id='metallicBackground']")
    val extra = mapOf("brown" to ("orbit_metallic_brown" to "#FF8D5505"), "taupe" to ("orbit_metallic_taupe" to "#FF806D58"), "bunt" to ("orbit_colorful" to SPECTRUM))
    for ((id, option) in extra) {
        if (metal.one("ColorOption[@id='$id']") == null) {
            metal.add("ColorOption", "id" to id, "displayName" to option.first, "colors" to option.second)
        }
    }
    val accent = settings.need("ColorConfiguration[@id='normalAccent']")
    if (accent.one("ColorOption[@id='stock']") == null) {
        val option = accent.add("ColorOption", "id" to "stock", "displayName" to "orbit_stock_accent", "colors" to STOCK_ACCENT)
        accent.insertBefore(option, accent.firstChild)
    }
    accent.set("defaultValue" to "stock")
    val normal = face.need("Scene/Group[@name='native-graph-popup-tap']/Condition/Compare/Condition")
    if (normal.one("Compare[@expression='normal_accent_stock']") == null) {
        val selector = normal.need("Expressions").add("Expression", "name" to "normal_accent_stock")
        selector.textContent = "[CONFIGURATION.normalAccent.0] == colorRgb(255,95,0)"
        val link = normal.need("Default/PartDraw").copy()
        link.need("Launch").set("target" to "app://sugarwear.watchface-graph/orbit?style=normal&accent=FFFF5F00")
        val action = normal.add("Compare", "expression" to "normal_accent_stock")
        action.appendChild(link)
        normal.insertBefore(action, normal.need("Default"))
    }
}

internal fun orbitBlackSurface(id: String): String = blackColors.getValue(id).surface

internal fun orbitInsetShade(swatch: String): String = blendApexColor(swatch, "#FF000000", 201.0 / 255.0)

internal fun configureOrbitStyleInks(face: Element) {
    val settings = face.need("UserConfigurations")
    val scene = face.need("Scene")

    fun palette(config: String, roles: Map<String, OrbitFaceColors>, role: (OrbitFaceColors) -> String, default: String): String {
        val items = settings.all("ColorConfiguration[@id='$config']/ColorOption").filter { it.attr("id") in roles }
        return items.foldRight(default) { option, other ->
            val swatch = option.attr("colors").substringBefore(" ")
            val ink = role(roles.getValue(option.attr("id")))
            "[CONFIGURATION.$config.0] == $swatch ? $ink : ($other)"
        }
    }
    val metal =
        originalMetallicDials.filterKeys { it !in customMetallicSwatches }.mapValues { metallicColors.getValue(it.value) } +
            ("gray" to metallicColors.getValue("10")) + ("bunt" to blackColors.getValue("bunt"))

    fun role(ink: (OrbitFaceColors) -> String, fallback: String): String {
        val black = palette("orbitBlack", blackColors, ink, ink(blackColors.getValue("white")))
        val stock = palette("metallicBackground", metal, ink, ink(metallicColors.getValue("10")))
        return "$ORBIT_BLACK ? ($black) : ($ORBIT_METALLIC ? ($stock) : $fallback)"
    }
    // The curved text backgrounds multiply the light primary swatch by #363636.
    // Resolve the resulting color once for the graph, battery disc and both arcs.
    val primary =
        settings.all("ColorConfiguration[@id='primary']/ColorOption")
            .map { it.attr("colors").substringBefore(" ") }
            .distinct()
    val inset = primary.foldRight("#FF363636") { swatch, other ->
        val shade = orbitInsetShade(swatch)
        "[CONFIGURATION.primary.0] == $swatch ? $shade : ($other)"
    }
    scene.setApexColorReference("orbitInsetSurface", role(OrbitFaceColors::surface, "($inset)"))
    scene.setApexColorReference("orbitRailInk", role(OrbitFaceColors::track, "[REFERENCE.orbitSecondary1]"))
    scene.setApexColorReference("orbitCircleTrack", role(OrbitFaceColors::circleTrack, "#FF505050"))
    val foreground = role(OrbitFaceColors::foreground, "[REFERENCE.orbitSecondary2]")
    scene.setApexColorReference("orbitActiveInk", "$ORBIT_METALLIC && !($STOCK_COLOR) && !($ORBIT_BUNT) ? [CONFIGURATION.normalAccent.0] : ($foreground)")
    scene.setApexColorReference("orbitOuterTextInk", "$ORBIT_BLACK ? $ORBIT_ACCENT : ($ORBIT_METALLIC ? #FFFFFFFF : [REFERENCE.orbitSecondary0])")
    scene.setApexColorReference("orbitMinuteInk", "$ORBIT_BLACK ? $ORBIT_ACCENT : ($ORBIT_METALLIC ? #FFFFFFFF : [REFERENCE.orbitPrimary1])")
    scene.setApexColorReference("orbitMetalInk", "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary1] : $ORBIT_ACCENT")
    for (name in listOf("orbitPrimary0", "orbitPrimary1", "orbitPrimary2", "orbitSecondary0", "orbitSecondary1", "orbitSecondary2", "orbitTertiary0", "orbitTertiary1", "orbitTertiary2")) {
        val config = name.removePrefix("orbit").dropLast(1).lowercase()
        val role = name.last()
        val dark =
            when (name) {
                "orbitPrimary0", "orbitTertiary0", "orbitTertiary2" -> "#FFFFFFFF"
                "orbitSecondary1" -> ORBIT_RAIL
                "orbitTertiary1" -> "#FFFF5F00"
                else -> ORBIT_ACCENT
            }
        val bunt =
            when (name) {
                "orbitPrimary1", "orbitPrimary2" -> "#FF26DF66"
                "orbitTertiary1" -> "#FFFF1111"
                "orbitSecondary1" -> ORBIT_RAIL
                else -> "#FFFFFFFF"
            }
        val value = "$ORBIT_BUNT ? $bunt : ($ORBIT_BLACK ? $dark : ($ORBIT_METALLIC ? [CONFIGURATION.normalAccent.0] : [CONFIGURATION.$config.$role]))"
        scene.setApexColorReference(name, value)
    }
}

// Apply the Samsung surface behind the existing Orbit geometry. Keep every slot's
// original mask and the positions of the text, icons and indicator centers.
internal fun configureOrbitStyleArt(scene: Element) {
    val dial = scene.need("Group[@name='dial']")
    dial
        .need("Group[@name='upper-graph']/PartImage[@name='graph-panel']/Transform[@target='tintColor']")
        .set("value" to ORBIT_SURFACE)
    val center = dial.need("Group[@name='center-disc']")
    center.need("Transform[@target='tintColor']").set("value" to ORBIT_SURFACE)
    center.need("PartDraw[@name='center-backing']/Ellipse/Fill").set("color" to "#FFFFFFFF")
    val backdrop = scene.need("PartDraw[@name='custom-color-background']")
    backdrop.need("Transform[@target='alpha']").set("value" to "$ORBIT_AMOLED ? 24 : 0")
    for (frame in scene.all("PartDraw[@name='metallic-outer-progress-frames']/Arc/Stroke")) {
        val color = frame.need("Transform[@target='color']")
        color.set("value" to color.attr("value").replace("#FF000000", ORBIT_RAIL))
    }
    for (slot in scene.all("ComplicationSlot[@slotId='3' or @slotId='4' or @slotId='5']")) {
        for (art in slot.all("Complication[@type!='EMPTY']")) {
            val shape = art.need("*[1]").need(".//Ellipse/Fill | .//Arc/Stroke")
            val original = shape.attr("color")
            val transform = shape.one("Transform[@target='color']") ?: shape.add("Transform", "target" to "color")
            val tint = art.need("*[1]").one("Transform[@target='tintColor']")
            if (tint != null && slot.attr("slotId") in setOf("4", "5") && art.attr("type") != "MONOCHROMATIC_IMAGE") {
                tint.set("value" to ORBIT_SURFACE)
                transform.set("value" to "#FFFFFFFF")
            } else if (tint != null) {
                tint.set("value" to "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary0] : $ORBIT_SURFACE")
                transform.set("value" to "$ORBIT_AMOLED ? $original : #FFFFFFFF")
            } else {
                transform.set("value" to "$ORBIT_AMOLED ? $original : $ORBIT_SURFACE")
            }
        }
    }
    for (hand in scene.all("Group[@name='hands']//Group[starts-with(@name,'seconds-motion-')]/Transform[@target='tintColor']")) {
        if (hand.need("..").attr("name").split("-")[4] != "1") continue
        hand.set("value" to "$ORBIT_BUNT ? #FFFF1111 : ($ORBIT_BLACK || ($ORBIT_METALLIC && $STOCK_COLOR) ? #FFFF5F00 : ($ORBIT_METALLIC ? [CONFIGURATION.normalAccent.0] : [REFERENCE.orbitTertiary1]))")
    }
    for (slot in scene.all("ComplicationSlot[@slotId='10' or @slotId='7' or @slotId='11' or @slotId='3' or @slotId='4' or @slotId='5']")) {
        val id = slot.attr("slotId")
        for (art in slot.all("Complication[@type!='EMPTY']")) {
            val type = art.attr("type")
            val title = "[COMPLICATION.TITLE]"
            val fallback =
                when (id) {
                    "10" -> "#FF26DF66"
                    "7" -> "#FF3DBCE4"
                    "11" -> "#FFFFB600"
                    "3" -> "#FF26DF66"
                    "4" -> "#FFFF5D99"
                    else -> "#FFFAFAFA"
                }
            val provider =
                when {
                    type == "GOAL_PROGRESS" -> "#FF26DF66"
                    type == "RANGED_VALUE" && id == "7" -> "[COMPLICATION.RANGED_VALUE_MAX] > 100 ? #FF26DF66 : #FF3DBCE4"
                    // This is the lower-left progress color in Ultra Performance's Bunt palette.
                    // Keep the color independent of the unit and range of the assigned complication.
                    type == "RANGED_VALUE" && id == "3" -> fallback
                    else -> normalColor(id, type, fallback, nativeGlucose = true)
                }
            val outer = id in setOf("10", "7", "11")
            val foreground = if (outer) "$ORBIT_AMOLED ? [REFERENCE.orbitSecondary0] : ($ORBIT_METALLIC ? #FFFFFFFF : $ORBIT_ACCENT)" else "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary0] : ($ORBIT_BLACK ? $ORBIT_ACCENT : #FFFFFFFF)"
            for (font in art.all(".//Font[.//Parameter]")) {
                if (!outer && id == "3" && font.one(".//Parameter[contains(@expression,'[COMPLICATION.TITLE]')]") == null) continue
                val color = font.one("Transform[@target='color']") ?: font.add("Transform", "target" to "color").also { font.insertBefore(it, font.firstChild) }
                val ink = if (id == "3") "$ORBIT_AMOLED ? [REFERENCE.orbitPrimary2] : #FFFFFFFF" else foreground
                if (outer && font.one("ancestor::TextCircular") != null) {
                    // The live renderer can keep the static Font color on circular captions.
                    // Apply the component color to the text layer in both Bunt styles.
                    val caption = font.need("ancestor::PartText")
                    caption.one("Transform[@target='tintColor']")?.remove()
                    caption.add("Transform", "target" to "tintColor", "value" to "$ORBIT_BUNT ? ($provider) : #FFFFFFFF")
                    color.set("value" to ink)
                } else {
                    color.set("value" to "$ORBIT_BUNT ? ($provider) : ($ink)")
                }
            }
            for (icon in art.all(".//PartImage[Image/@resource='[COMPLICATION.MONOCHROMATIC_IMAGE]' and not(ancestor::Group[@name='step-icon-theme-ink'])]")) {
                val tint = icon.one("Transform[@target='tintColor']") ?: icon.add("Transform", "target" to "tintColor").also { icon.insertBefore(it, icon.firstChild) }
                val amoled =
                    when {
                        outer -> "[REFERENCE.orbitSecondary0]"
                        id == "3" -> "[REFERENCE.orbitPrimary1]"
                        else -> "[REFERENCE.orbitPrimary0]"
                    }
                if (id == "3") icon.set("tintColor" to "[REFERENCE.orbitPrimary1]")
                tint.set("value" to "$ORBIT_BUNT ? ($provider) : ($ORBIT_AMOLED ? $amoled : $ORBIT_ACCENT)")
            }
            for (fill in art.all(".//Group[@name='step-icon-theme-ink']//Fill/Transform[@target='color']")) {
                fill.set("value" to "$ORBIT_BUNT ? ($provider) : ($ORBIT_AMOLED ? [REFERENCE.orbitSecondary0] : $ORBIT_ACCENT)")
            }
            for (stroke in art.all(".//PartDraw[@name='filled-progress' or @name='full-progress-bar']/Arc/Stroke")) {
                stroke.need("Transform[@target='color']").set("value" to "$ORBIT_BUNT ? ($provider) : $ORBIT_ACCENT")
            }
            for (bar in art.all(".//Group[contains(@name,'-solid') or contains(@name,'-gradient')]/PartDraw[Arc/Stroke[not(SweepGradient)]]")) {
                val paint = bar.one("Transform[@target='tintColor']") ?: bar.need("Arc/Stroke/Transform[@target='color']")
                val custom = if (id == "3") "[REFERENCE.orbitPrimary2]" else "[REFERENCE.orbitPrimary0]"
                paint.set("value" to "$ORBIT_BUNT ? ($provider) : ($ORBIT_AMOLED ? $custom : $ORBIT_ACCENT)")
            }
            for (tick in art.all(".//Group[contains(@name,'-ticks')]/PartDraw[Line and @name and not(contains(@name,'-gradient'))]")) {
                val color = tick.need("Line/Stroke/Transform[@target='color']")
                val mark = tick.attr("name").substringAfterLast("-").toInt()
                val ink =
                    if (id == "11" && type == "RANGED_VALUE") {
                        val tone = apexUvTones[(mark - 1).coerceIn(0, apexUvTones.lastIndex)]
                        "$title == \"Alter\" ? #FFFF5D99 : $tone"
                    } else {
                        provider
                    }
                val alpha = tick.need("Transform[@target='alpha']")
                val active = alpha.attr("value").replace("($ORBIT_BLACK ? 255 : ($ORBIT_METALLIC ? 102 : 0))", "77")
                val inactive = "($ORBIT_BLACK && ($active) != 255)"
                color.set("value" to "$ORBIT_BUNT ? ($ink) : ($inactive ? $ORBIT_RAIL : $ORBIT_ACCENT)")
                // In Bunt the dimmed ticks still show the provider's color along the entire scale.
                alpha.set("value" to "$ORBIT_BUNT ? (($active) == 255 ? 255 : 102) : (${alpha.attr("value")})")
            }
            if (outer) {
                val muted =
                    when (id) {
                        "7" -> if (type == "GOAL_PROGRESS") "#FF0F5929" else "([COMPLICATION.RANGED_VALUE_MAX] > 100 ? #FF0F5929 : #FF103E4C)"
                        "10" -> "#FF0F5929"
                        else -> "($title == \"Alter\" ? #FF4D1D30 : #FF4D3710)"
                    }
                for (track in art.all(".//PartDraw[@name='orbit-indicator-track' or @name='progress-track' or starts-with(@name,'remainder-') or starts-with(@name,'remaining-') or @name='zero-track']/Arc/Stroke/Transform[@target='color']")) {
                    track.set("value" to "$ORBIT_BUNT ? $muted : $ORBIT_RAIL")
                }
            }
        }
    }
}
