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
    includeGlucoseAlarms: Boolean = true,
    warmingUp: Boolean = false,
): String? {
    val bluetoothOff =
        state.collectorEnabled &&
            state.sensor != null &&
            context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
            runCatching { context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == false }.getOrDefault(false)
    val activeTypes =
        CgmAlarmCoordinator
            .read(context)
            .alarms
            .filter { it.state == SugarWearAlarmState.ACTIVE }
            .map { it.type }
            .toSet()
    val pending =
        CgmAlarmCoordinator.pendingNotices(context).firstOrNull {
            (includeGlucoseAlarms || !it.type.usesGlucoseReading) && it.type in activeTypes && (bluetoothOff || !it.isBluetoothOffAlarm)
        }
    return cgmWearTileWarning(state, pill, hasValidReading, bluetoothOff, pending, warmingUp)
}

internal fun cgmWearTileWarning(
    state: app.sugarlicious.sensor.protocol.CgmPersistedState,
    pill: CgmStatusPillState,
    hasValidReading: Boolean,
    bluetoothOff: Boolean,
    alarm: SugarWearAlarmInstance?,
    warmingUp: Boolean = false,
): String? =
    when {
        pill == CgmStatusPillState.PAUSED -> "Datenempfang pausiert"
        pill == CgmStatusPillState.NO_ACTIVE_SENSOR -> cgmSensorWarning(pill, hasValidReading)
        bluetoothOff -> "Bluetooth deaktiviert"
        alarm?.type == SugarWearAlarmType.TEMPORARY_SENSOR_PROBLEM -> "Sensorfehler"
        alarm?.isCalibrationRejectedAlarm == true -> "Kalibrierung fehlgeschlagen\nBitte warten Sie 1 h, bis Sie erneut kalibrieren."
        alarm != null -> cgmAlarmTitle(alarm.type)
        pill == CgmStatusPillState.SENSOR_ERROR -> "Sensorfehler"
        state.lastError?.let { it.code != CGM_BLUETOOTH_OFF_CODE && shouldPostImmediateCollectorAlert(true, it, state.sessionState) } == true -> "Technisches Problem"
        warmingUp -> null
        else -> cgmSensorWarning(pill, hasValidReading)
    }

private fun warningIcon(scope: ProtoLayoutScope, size: Float, calibrationFailure: Boolean, tint: Int?): Image =
    Image
        .Builder(scope)
        .setImageResource(
            ImageResource
                .Builder()
                .setAndroidResourceByResId(
                    AndroidImageResourceByResId
                        .Builder()
                        .setResourceId(if (calibrationFailure) R.drawable.ic_calibrationdenied else app.sugarlicious.uishared.R.drawable.ic_alert)
                        .build(),
                ).build(),
            if (calibrationFailure) "sugarwear_calibration_warning" else "sugarwear_sensor_warning",
        ).setWidth(dp(size))
        .setHeight(dp(size))
        .apply { if (tint != null) setColorFilter(ColorFilter.Builder().setTint(argb(tint)).build()) }
        .build()

internal fun glucoseTileWarning(
    scope: ProtoLayoutScope,
    message: String,
    widthDp: Float,
    calibrationFailure: Boolean = false,
    foregroundColor: Int? = null,
): LayoutElement =
    Column
        .Builder()
        .setWidth(dp(widthDp))
        .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
        .setModifiers(Modifiers.Builder().setSemantics(Semantics.Builder().setContentDescription(message).build()).build())
        .addContent(warningIcon(scope, 36f, calibrationFailure, foregroundColor))
        .addContent(Spacer.Builder().setHeight(dp(12f)).build())
        .addContent(
            Text
                .Builder()
                .setText(if (calibrationFailure) message.substringBefore('\n') else message)
                .setMaxLines(3)
                .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                .setFontStyle(
                    FontStyle
                        .Builder()
                        .setSize(sp(18f))
                        .setColor(argb(foregroundColor ?: Color.WHITE))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                        .build(),
                ).build(),
        ).apply {
            if (calibrationFailure) {
                addContent(Spacer.Builder().setHeight(dp(4f)).build())
                addContent(
                    Text
                        .Builder()
                        .setText(message.substringAfter('\n'))
                        .setMaxLines(3)
                        .setMultilineAlignment(LayoutElementBuilders.TEXT_ALIGN_CENTER)
                        .setFontStyle(
                            FontStyle
                                .Builder()
                                .setSize(sp(12f))
                                .setColor(argb(Color.WHITE))
                                .build(),
                        ).build(),
                )
            }
        }.build()
