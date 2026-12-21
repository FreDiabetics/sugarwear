package app.sugarlicious.tools.maintenance.watchface

import org.w3c.dom.Element

internal const val HAND_SET_FOUR_SECOND_HAND = "second_hand_tblack"
private const val HAND_SET_FOUR_OPEN_CENTER = "second_hand_tblack_open_center"

internal fun Element.restoreSharedSecondsArtwork() {
    for (selection in all(".//Condition[Expressions/Expression[@name='seconds_open_center']]")) {
        val original = selection.need("Default/Group/AnalogClock")
        selection.parentNode.replaceChild(original, selection)
    }
}

internal fun Element.restoreSetFourSecondsArtwork() {
    all(".//AnalogClock/SecondHand[@resource='$HAND_SET_FOUR_OPEN_CENTER']")
        .forEach { it.set("resource" to HAND_SET_FOUR_SECOND_HAND) }
}
