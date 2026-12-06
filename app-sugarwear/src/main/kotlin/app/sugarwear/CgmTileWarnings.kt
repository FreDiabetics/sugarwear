package app.sugarwear

import android.graphics.Color
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.*
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.*
import androidx.wear.protolayout.ModifiersBuilders.*
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.ResourceBuilders.*

internal fun cgmWearTileWarning(
    context: android.content.Context,
    state: app.sugarlicious.sensor.protocol.CgmPersistedState,
    pill: CgmStatusPillState,
    hasValidReading: Boolean,
): String? {
    val bluetoothOff = state.collectorEnabled && state.sensor != null &&
        context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
        runCatching { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == false }.getOrDefault(false)
    val activeTypes = CgmAlarmCoordinator.read(context).alarms
        .filter { it.state == SugarWearAlarmState.ACTIVE }.map { it.type }.toSet()
    val pending = CgmAlarmCoordinator.pendingNotices(context).firstOrNull { it.type in activeTypes && (bluetoothOff || !it.isBluetoothOffAlarm) }
    return cgmWearTileWarning(state, pill, hasValidReading, bluetoothOff, pending)
}

internal fun cgmWearTileWarning(
    state: app.sugarlicious.sensor.protocol.CgmPersistedState,
    pill: CgmStatusPillState,
    hasValidReading: Boolean,
    bluetoothOff: Boolean,
    alarm: SugarWearAlarmInstance?,
): String? = when {
    pill == CgmStatusPillState.PAUSED -> "Datenempfang pausiert"
    pill == CgmStatusPillState.NO_ACTIVE_SENSOR -> cgmSensorWarning(pill, hasValidReading)
    bluetoothOff -> "Bluetooth deaktiviert"
    alarm?.type == SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> "Sensorfehler"
    alarm != null -> cgmAlarmTitle(alarm.type)
    pill == CgmStatusPillState.SENSOR_ERROR -> "Sensorfehler"
    state.lastError?.let { it.code != CGM_BLUETOOTH_OFF_CODE && shouldPostImmediateCollectorAlert(true, it, state.sessionState) } == true -> "Technisches Problem"
    else -> cgmSensorWarning(pill, hasValidReading)
}

private fun warningIcon(scope: ProtoLayoutScope, size: Float): Image =
    Image
        .Builder(scope)
        .setImageResource(ImageResource.Builder().setAndroidResourceByResId(AndroidImageResourceByResId.Builder().setResourceId(app.sugarlicious.uishared.R.drawable.ic_alert).build()).build(), "sugarwear_sensor_warning")
        .setWidth(dp(size))
        .setHeight(dp(size))
        .build()

internal fun glucoseTileWarning(scope: ProtoLayoutScope, message: String, widthDp: Float): LayoutElement =
    Column
        .Builder()
        .setWidth(dp(widthDp))
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        .setModifiers(Modifiers.Builder().setSemantics(Semantics.Builder().setContentDescription(message).build()).build())
        .addContent(warningIcon(scope, 36f))
        .addContent(Spacer.Builder().setHeight(dp(12f)).build())
        .addContent(
            Text
                .Builder()
                .setText(message)
                .setMaxLines(3)
                .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                .setFontStyle(
                    FontStyle
                        .Builder()
                        .setSize(sp(18f))
                        .setColor(argb(Color.WHITE))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                        .build(),
                ).build(),
        ).build()

/** The icon center lies on the upper-right 45 degree radius, with a circular-display safe margin. */
internal fun graphTileWarning(scope: ProtoLayoutScope, message: String, widthDp: Float, heightDp: Float): LayoutElement {
    val radius = (minOf(widthDp, heightDp) / 2f - 28f).coerceAtLeast(0f)
    val offset = radius * .70710677f
    return Box
        .Builder()
        .setWidth(expand())
        .setHeight(expand())
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_LEFT)
        .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_TOP)
        .setModifiers(
            Modifiers
                .Builder()
                .setPadding(
                    Padding
                        .Builder()
                        .setStart(dp(widthDp / 2f + offset - 18f))
                        .setTop(dp(heightDp / 2f - offset - 18f))
                        .build(),
                ).setSemantics(Semantics.Builder().setContentDescription(message).build())
                .build(),
        ).addContent(warningIcon(scope, 36f))
        .build()
}
