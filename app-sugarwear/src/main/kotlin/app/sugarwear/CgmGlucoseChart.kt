package app.sugarwear

import app.sugarlicious.sensor.protocol.CgmReading
import app.sugarlicious.sensor.protocol.CgmSensor

internal fun currentCgmSessionReadings(
    readings: List<CgmReading>,
    sensor: CgmSensor?,
): List<CgmReading> =
    if (sensor == null) {
        emptyList()
    } else {
        readings.filter { reading ->
            reading.sensorId == sensor.sensorId &&
                (sensor.sessionId == null || reading.sessionId == sensor.sessionId)
        }
    }
