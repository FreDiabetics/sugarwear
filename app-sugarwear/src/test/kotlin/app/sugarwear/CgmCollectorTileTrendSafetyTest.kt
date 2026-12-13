package app.sugarwear

import app.sugarlicious.model.CgmThresholds
import app.sugarlicious.model.DataSourceId
import app.sugarlicious.model.Trend
import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmReadingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CgmCollectorTileTrendSafetyTest {
    private val now = 2_000_000L

    @Test
    fun `fresh valid reading exposes its resolved trend to the tile`() {
        val presentation = overviewGlucoseCircleData(reading(now, Trend.SINGLE_UP), CgmThresholds.DEFAULT, now)

        assertEquals(Trend.SINGLE_UP, presentation.trend)
    }

    @Test
    fun `signal loss retains last trend while sensor error exposes none`() {
        val stale = overviewGlucoseCircleData(reading(now - 13 * 60_000L, Trend.SINGLE_UP), CgmThresholds.DEFAULT, now)
        val sensorError =
            overviewGlucoseCircleData(
                reading(now, Trend.SINGLE_UP).copy(
                    glucoseMgDl = 0.0,
                    status = CgmReadingStatus.SENSOR_ERROR,
                ),
                CgmThresholds.DEFAULT,
                now,
            )

        assertEquals(Trend.SINGLE_UP, stale.trend)
        assertNull(sensorError.trend)
    }

    private fun reading(
        timestamp: Long,
        trend: Trend,
    ) = CgmReading(
        id = "reading-$timestamp-$trend",
        source = DataSourceId.DEXCOM_G7_WATCH,
        sensorId = "sensor",
        sessionId = "session",
        glucoseMgDl = 123.0,
        timestampEpochMs = timestamp,
        receivedAtEpochMs = timestamp,
        trend = trend,
        status = CgmReadingStatus.VALID,
    )
}
