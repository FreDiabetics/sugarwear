package app.sugarwear

import app.sugarlicious.model.DataSourceId
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import org.junit.Assert.*
import org.junit.Test

class CgmWarmupPresentationTest {
    @Test
    fun `returns NotWarmingUp when sensor is null or collector disabled`() {
        val warmup = CgmWarmupPolicy.evaluate(sensor = null, reading = null, collectorEnabled = false, nowEpochMs = 1_000_000L)
        assertEquals(CgmWarmupPresentation.NotWarmingUp, warmup)
    }

    @Test
    fun `returns NotWarmingUp when sensor is in normal active state`() {
        val sensor = CgmSensor("s1", "ss1", state = CgmSensorState.ACTIVE)
        val warmup = CgmWarmupPolicy.evaluate(sensor = sensor, reading = null, collectorEnabled = true, nowEpochMs = 1_000_000L)
        assertEquals(CgmWarmupPresentation.NotWarmingUp, warmup)
    }

    @Test
    fun `uses sensor start to count down in five minute steps and holds the last step`() {
        val start = 1_800_000_000_000L
        val sensor = CgmSensor("s1", "ss1", sensorStartEpochMs = start, state = CgmSensorState.WARMUP)

        val steps = mapOf(0L to 30L, 4L to 30L, 5L to 25L, 10L to 20L, 15L to 15L, 20L to 10L, 25L to 5L, 30L to 5L, 34L to 5L)
        for ((elapsed, remaining) in steps) {
            val now = start + elapsed * 60_000L
            val nextUpdate = start + (if (remaining == 5L) 35L else (elapsed / 5 + 1) * 5) * 60_000L
            val warmup = CgmWarmupPolicy.evaluate(sensor, reading = null, collectorEnabled = true, nowEpochMs = now)
            assertEquals(CgmWarmupPresentation.CountingDown(remaining, nextUpdate), warmup)
        }
    }

    @Test
    fun `returns AwaitingFirstReading when warmup timer has elapsed but no reading received`() {
        val now = 1_800_000_000_000L
        val start = now - 35 * 60_000L
        val sensor = CgmSensor("s1", "ss1", sensorStartEpochMs = start, state = CgmSensorState.WARMUP)

        val warmup = CgmWarmupPolicy.evaluate(sensor = sensor, reading = null, collectorEnabled = true, nowEpochMs = now)
        assertEquals(CgmWarmupPresentation.AwaitingFirstReading, warmup)
    }

    @Test
    fun `returns NotWarmingUp as soon as a valid reading arrives`() {
        val now = 1_800_000_000_000L
        val start = now - 10 * 60_000L
        val sensor = CgmSensor("s1", "ss1", sensorStartEpochMs = start, state = CgmSensorState.WARMUP)
        val reading = CgmReading("r1", DataSourceId.DEXCOM_G7_WATCH, "s1", "ss1", 110.0, now, now, status = CgmReadingStatus.VALID)

        val warmup = CgmWarmupPolicy.evaluate(sensor = sensor, reading = reading, collectorEnabled = true, nowEpochMs = now)
        assertEquals(CgmWarmupPresentation.NotWarmingUp, warmup)
        assertTrue(CgmWarmupPolicy.evaluate(sensor, reading.copy(sessionId = "previous"), true, now) is CgmWarmupPresentation.CountingDown)
        assertTrue(CgmWarmupPolicy.evaluate(sensor, reading.copy(displayOnly = true), true, now) is CgmWarmupPresentation.CountingDown)
    }

    @Test
    fun `unknown sensor start shows status without a time estimate`() {
        val sensor = CgmSensor("s1", "ss1", state = CgmSensorState.WARMUP)
        assertEquals(CgmWarmupPresentation.UnknownRemainingTime, CgmWarmupPolicy.evaluate(sensor, null, true, 1_800_000_000_000L))
    }
}
