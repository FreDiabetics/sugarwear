package app.sugarwear.debug.playground.demo

import app.sugarlicious.model.Trend
import app.sugarwear.CgmAlarmScreenState
import app.sugarwear.SugarWearAlarmInstance
import app.sugarwear.SugarWearAlarmState
import app.sugarwear.SugarWearAlarmType

/**
 * Creates isolated test alarm instances for visualization in the Alarm Playground.
 * Does not trigger any audio, vibration, or notification side effects.
 */
object DemoAlarmFactory {
    internal fun createTestAlarmState(
        type: SugarWearAlarmType,
        glucoseMgDl: Double = 60.0,
        trend: Trend = Trend.SINGLE_DOWN,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): CgmAlarmScreenState =
        CgmAlarmScreenState(
            type = type,
            visible = true,
            alarm =
                SugarWearAlarmInstance(
                    type = type,
                    state = SugarWearAlarmState.ACTIVE,
                    sensorId = "DEMO-SENSOR",
                    sessionId = "DEMO-SESSION",
                    triggeredAtEpochMs = nowEpochMs - 2 * 60_000L,
                    triggerGlucoseMgDl = glucoseMgDl.takeIf { type.usesGlucoseReading },
                    triggerTrend = trend.name.takeIf { type.usesGlucoseReading },
                ),
        )
}
