package app.sugarlicious.sensor.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class G7CalibrationProtocolTest {
    @Test
    fun encodesGlucoseAndSensorSecondsWithLittleEndianChecksum() {
        assertContentEquals("34730078563412cdc3".hexToByteArray(), G7CalibrationProtocol.encode(115, 0x12345678))
    }

    @Test
    fun distinguishesResponsesAndIgnoresInvalidPackets() {
        assertEquals(0, G7CalibrationProtocol.decode("350000552e".hexToByteArray())?.resultCode)
        assertEquals(6, G7CalibrationProtocol.decode("350006934e".hexToByteArray())?.resultCode)
        assertEquals(8, G7CalibrationProtocol.decode("3500085daf".hexToByteArray())?.resultCode)
        assertEquals(13, G7CalibrationProtocol.decode("35000df8ff".hexToByteArray())?.resultCode)
        assertNull(G7CalibrationProtocol.decode("350000552f".hexToByteArray()))
        assertNull(G7CalibrationProtocol.decode("350000".hexToByteArray()))
        assertNull(G7CalibrationProtocol.decode("34730078563412cdc3".hexToByteArray()))
    }

    @Test
    fun convertsMeasurementTimeUsingPacketClockWithoutSubtractingGlucoseAge() {
        assertEquals(984L, G7CalibrationProtocol.sensorSeconds(84_999L, 100_000L, 1_000L))
        assertNull(G7CalibrationProtocol.sensorSeconds(100_001L, 100_000L, 1_000L))
        assertNull(G7CalibrationProtocol.sensorSeconds(84_999L, 100_000L, 15L))
    }
}
