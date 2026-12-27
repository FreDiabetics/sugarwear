package app.sugarlicious.complications

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.format.DateFormat
import java.time.LocalTime
import kotlin.math.roundToInt

/** Atlas plays twelve frames at 24 fps when the face becomes visible. */
internal class AtlasLandingHaptics(
    private val context: Context,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val touchAttributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
    private val effect by lazy { samsungTick() ?: VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK) }

    fun start() {
        stop()
        if (power?.isInteractive != true || vibrator?.hasVibrator() != true) return
        val now = LocalTime.now()
        val period = if (DateFormat.is24HourFormat(context)) 24 else 12
        val hour = (now.hour - 10 + period + period / 2).mod(period) - period / 2
        val minute = (now.minute - 8 + 90).mod(60) - 30
        var lastHour = 0
        var lastMinute = 0
        for (frame in 1..12) {
            val nextHour = (hour * frame / 12.0).roundToInt()
            val nextMinute = (minute * frame / 12.0).roundToInt()
            if (nextHour != lastHour || nextMinute != lastMinute) {
                handler.postDelayed(
                    {
                        if (power.isInteractive) vibrator.vibrate(effect, touchAttributes)
                    },
                    frame * 1_000L / 24,
                )
            }
            lastHour = nextHour
            lastMinute = nextMinute
        }
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
    }

    // Samsung's landing effect is the touch pattern with vibration index 50145.
    // Other Wear OS devices expose only the standard Android tick.
    private fun samsungTick(): VibrationEffect? =
        try {
            val magnitude = Class.forName("android.os.VibrationEffect\$SemMagnitudeType")
            val touch = magnitude.getField("TYPE_TOUCH").get(null)
            val factory =
                VibrationEffect::class.java.getMethod(
                    "semCreateWaveform",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    magnitude,
                )
            factory.invoke(null, 50145, -1, touch) as? VibrationEffect
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: SecurityException) {
            null
        }
}
