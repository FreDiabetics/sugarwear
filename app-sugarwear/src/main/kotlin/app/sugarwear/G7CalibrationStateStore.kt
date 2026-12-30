package app.sugarwear

import android.content.Context
import androidx.core.content.edit
import app.sugarlicious.sensor.protocol.CgmCollectorError
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.SensorProtocolReading

internal const val G7_CALIBRATION_REJECTED_CODE = "G7-CALIBRATION-REJECTED"
internal const val G7_CALIBRATION_STATE_PREFERENCES = "g7_calibration"

internal class G7CalibrationStateStore(
    context: Context,
) {
    private val prefs = context.getSharedPreferences(G7_CALIBRATION_STATE_PREFERENCES, Context.MODE_PRIVATE)

    fun lockRemaining(target: G7CalibrationCollector.Target, now: Long = System.currentTimeMillis()): Long {
        if (prefs.getString("denied_sensor", null) != target.sensorId || prefs.getString("denied_session", null) != target.sessionId) return 0
        return (prefs.getLong("blocked_until", 0) - now).coerceIn(0, LOCK_DURATION_MS)
    }

    fun reject(target: G7CalibrationCollector.Target, now: Long) {
        prefs.edit {
            putString("denied_sensor", target.sensorId)
            putString("denied_session", target.sessionId)
            putLong("denied_at", now)
            putLong("blocked_until", now + LOCK_DURATION_MS)
        }
    }

    fun unlock(target: G7CalibrationCollector.Target) {
        if (lockRemaining(target) > 0) prefs.edit { remove("blocked_until") }
    }

    fun rejectionError(target: G7CalibrationCollector.Target, now: Long, message: String): CgmCollectorError? {
        if (prefs.getString("denied_sensor", null) != target.sensorId || prefs.getString("denied_session", null) != target.sessionId) return null
        val deniedAt = prefs.getLong("denied_at", 0)
        if (deniedAt <= 0 || now - deniedAt !in 0..<LOCK_DURATION_MS) return null
        return CgmCollectorError(G7_CALIBRATION_REJECTED_CODE, false, deniedAt, message)
    }

    fun recordSent(reading: SensorProtocolReading, clock: Long) {
        prefs.edit {
            putString("sent_sensor", reading.sensorId)
            putString("sent_session", reading.sessionId)
            putLong("sent_clock", clock)
        }
    }

    fun hideOutline(reading: CgmReading?): Boolean =
        reading != null &&
            reading.origin == CgmReadingOrigin.LIVE &&
            reading.sensorId == prefs.getString("sent_sensor", null) &&
            reading.sessionId == prefs.getString("sent_session", null) &&
            reading.rawSourceTimestamp == prefs.getLong("sent_clock", -1)

    private companion object {
        const val LOCK_DURATION_MS = 30 * 60_000L
    }
}
