package app.sugarwear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import androidx.core.content.edit
import app.sugarlicious.sensor.protocol.CgmCollectorError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal data class CgmAcknowledgedError(
    val signature: String,
    val acknowledgedAtEpochMs: Long,
)

internal fun cgmErrorSignature(error: CgmCollectorError): String = "${error.code}|${error.safeMessage}"

internal const val CGM_BLUETOOTH_PERMISSION_ERROR = "G7-PERM-401"
internal const val CGM_BLUETOOTH_PERMISSION_HINT = "Bluetooth-Berechtigung fehlt. Bitte „Geräte in der Nähe“ für SugarWear erlauben."

internal fun isCgmBluetoothPermissionError(code: String?): Boolean =
    code == CGM_BLUETOOTH_PERMISSION_ERROR || code == "G7-BLE-101" || code == "G7-BLE-108"

internal val SugarWearAlarmInstance.isBluetoothPermissionAlarm: Boolean
    get() = type == SugarWearAlarmType.TECHNICAL_WARNING && isCgmBluetoothPermissionError(technicalErrorSignature?.substringBefore('|'))

internal val SugarWearAlarmInstance.technicalProblemDetail: String?
    get() = technicalErrorSignature?.substringAfter('|', "")?.takeIf(String::isNotBlank)

/** High-priority surface reserved for an actually actionable direct-Watch problem. */
internal object CgmErrorNotifier {
    private const val CHANNEL_ID = "direct_watch_collector_errors_v6"
    private const val CHANNEL_NAME = "SugarWear-Fehler"
    private const val NOTIFICATION_ID = 7002
    private const val PREFS = "g7_error_notifications"
    private const val KEY_ACTIVE_SIGNATURE = "active_signature"
    private const val KEY_ACTIVE_CODE = "active_code"
    private const val KEY_ACTIVE_MESSAGE = "active_message"
    private const val KEY_FIRST_OCCURRED_AT = "first_occurred_at"
    private const val KEY_LAST_POSTED_AT = "last_posted_at"
    private const val KEY_LAST_ACK_SIGNATURE = "last_ack_signature"
    private const val KEY_LAST_ACK_AT = "last_ack_at"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channelId = channelId(context)
        if (manager.getNotificationChannel(channelId) != null) return
        manager.createNotificationChannel(
            NotificationChannel(channelId, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Dringende Fehler von SugarWear"
                // The canonical technical alarm owns sound and vibration.
                // This legacy collector-error surface must not double-play them.
                enableVibration(false)
                setSound(
                    null,
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    fun show(
        context: Context,
        error: CgmCollectorError,
    ) {
        ensureChannel(context)
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val signature = cgmErrorSignature(error)
        val previousSignature = prefs.getString(KEY_ACTIVE_SIGNATURE, null)
        val sameActiveError = signature == previousSignature
        val firstOccurredAt =
            if (sameActiveError) {
                prefs.getLong(KEY_FIRST_OCCURRED_AT, error.occurredAtEpochMs)
            } else {
                error.occurredAtEpochMs
            }
        prefs.edit {
            putString(KEY_ACTIVE_SIGNATURE, signature)
            putString(KEY_ACTIVE_CODE, error.code)
            putString(KEY_ACTIVE_MESSAGE, error.safeMessage)
            putLong(KEY_FIRST_OCCURRED_AT, firstOccurredAt)
            putLong(KEY_LAST_POSTED_AT, System.currentTimeMillis())
        }

        // Pass event to central SugarWear alarm coordinator
        CgmAlarmCoordinator.onTechnicalError(app, error)

        app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun markRecovered(context: Context) {
        clearActive(context)
    }

    fun clearActive(context: Context) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            remove(KEY_ACTIVE_SIGNATURE)
            remove(KEY_ACTIVE_CODE)
            remove(KEY_ACTIVE_MESSAGE)
            remove(KEY_FIRST_OCCURRED_AT)
            remove(KEY_LAST_POSTED_AT)
        }
        app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun acknowledge(context: Context): CgmAcknowledgedError? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val signature = prefs.getString(KEY_ACTIVE_SIGNATURE, null) ?: return null
        val acknowledgedAt = System.currentTimeMillis()
        prefs.edit {
            putString(KEY_LAST_ACK_SIGNATURE, signature)
            putLong(KEY_LAST_ACK_AT, acknowledgedAt)
            remove(KEY_ACTIVE_SIGNATURE)
            remove(KEY_ACTIVE_CODE)
            remove(KEY_ACTIVE_MESSAGE)
            remove(KEY_FIRST_OCCURRED_AT)
            remove(KEY_LAST_POSTED_AT)
        }
        app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        return CgmAcknowledgedError(signature, acknowledgedAt)
    }

    internal fun channelId(context: Context): String = CHANNEL_ID
}

class CgmErrorAcknowledgeReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != ACTION_ACKNOWLEDGE) return
        val acknowledged = CgmErrorNotifier.acknowledge(context) ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                context.applicationContext.recordCgmDiagnostic(
                    code = "G7-ALERT-ACK",
                    message = "Collector error notification acknowledged",
                    metadata =
                        mapOf(
                            "signature" to acknowledged.signature,
                            "acknowledgedAtEpochMs" to acknowledged.acknowledgedAtEpochMs,
                        ),
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_ACKNOWLEDGE = "app.aapswear.g7watch.ACKNOWLEDGE_ERROR"
    }
}
