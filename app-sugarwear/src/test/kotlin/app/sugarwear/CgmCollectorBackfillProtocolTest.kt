package app.sugarwear

import app.sugarlicious.sensor.protocol.CgmGattProfile
import app.sugarlicious.sensor.protocol.CgmReadingOrigin
import app.sugarlicious.sensor.protocol.CgmSensor
import app.sugarlicious.sensor.protocol.CgmSensorState
import app.sugarlicious.sensor.protocol.SensorProtocolReading
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CgmCollectorBackfillProtocolTest {
    @Test
    fun `request uses verified G7 opcode and little endian clocks`() {
        assertArrayEquals(
            byteArrayOf(0x59, 0x04, 0x03, 0x02, 0x01, 0x04, 0x04, 0x02, 0x01),
            CgmCollectorBackfillProtocol.request(0x01020304, 0x01020404),
        )
    }

    @Test
    fun `request cannot exceed verified 24 hour G7 window`() {
        runCatching { CgmCollectorBackfillProtocol.request(1, 1 + CgmCollectorBackfillProtocol.MAX_WINDOW_SECONDS + 1) }
            .exceptionOrNull()
            .let { assertEquals(IllegalArgumentException::class.java, it?.javaClass) }
    }

    @Test
    fun `up to date stream does not request history`() {
        assertNull(CgmCollectorBackfillProtocol.requestedStart(9_700, 10_000))
    }

    @Test
    fun `first connection requests all sensor history from first cadence slot`() {
        assertEquals(300L, CgmCollectorBackfillProtocol.requestedStart(null, 4L * 60L * 60L))
        assertEquals(3_600L, CgmCollectorBackfillProtocol.requestedStart(null, 25L * 60L * 60L))
    }

    @Test
    fun `history request excludes live without truncating a drifting preceding slot`() {
        assertEquals(9_999L, CgmCollectorBackfillProtocol.requestedEnd(10_000))
        assertArrayEquals(
            byteArrayOf(0x59, 0xE4.toByte(), 0x25, 0, 0, 0xE4.toByte(), 0x25, 0, 0),
            CgmCollectorBackfillProtocol.request(9_700, 9_700),
        )
    }

    @Test
    fun `record is historical and timestamps use sensor clock`() {
        val packet = historyPacket()
        val live = livePacket()
        val parsed =
            CgmCollectorBackfillProtocol.parseRecord(
                packet,
                CgmSensor("sensor", "session"),
                live,
                12_000_000,
            )
        assertEquals(CgmReadingOrigin.BACKFILL, parsed.origin)
        assertEquals(8_200_000L, parsed.sensorTimestampEpochMs)
        assertEquals(12_000_000L, parsed.receivedAtEpochMs)
        assertEquals(145.0, parsed.glucoseMgDl, 0.0)
    }

    @Test
    fun `disconnect preserves decoded history without claiming protocol completion`() =
        runTest {
            val disconnect = CgmGattDisconnectSignal()
            val events = Channel<Pair<java.util.UUID, ByteArray>>(Channel.UNLIMITED)
            events.send(CgmGattProfile.backfillUuid to historyPacket())
            var deliveredHistory = false
            val transfer =
                receiveCgmBackfillTransfer(
                    CgmSensor("sensor", "session"),
                    livePacket(),
                    totalTimeoutMs = 10_000L,
                    maxRecords = 10,
                    receiveEvent = {
                        if (deliveredHistory) disconnect.disconnect(8, android.bluetooth.BluetoothProfile.STATE_DISCONNECTED)
                        deliveredHistory = true
                        disconnect.receive(events)
                    },
                    sendRequest = {},
                )

            assertFalse(transfer.complete)
            assertNotNull(transfer.responseAt)
            assertEquals(8_200_000L, transfer.readings.single().sensorTimestampEpochMs)
            assertEquals(CGM_GATT_DISCONNECTED_ERROR_CODE, transfer.transportErrorCode)
        }

    @Test
    fun `failed history write retains the published live result and leaves backfill incomplete`() =
        runTest {
            val live = livePacket()
            val published = mutableListOf<SensorProtocolReading>()
            val (reading, transfer) =
                publishCgmLiveBeforeBackfill(live, { published.add(it) }) {
                    receiveCgmBackfillTransfer(
                        CgmSensor("sensor", "session"),
                        live,
                        totalTimeoutMs = 10_000L,
                        maxRecords = 10,
                        receiveEvent = { error("No history notifications expected after a failed write") },
                        sendRequest = { throw CgmBleException("G7-GATT-213", "History write rejected", true) },
                    )
                }

            assertEquals(listOf(live), published)
            assertEquals(live, reading)
            assertFalse(transfer.complete)
            assertNull(transfer.responseAt)
            assertTrue(transfer.readings.isEmpty())
            assertEquals("G7-GATT-213", transfer.transportErrorCode)
        }

    @Test
    fun `control completion is a complete response even without history records`() =
        runTest {
            val transfer =
                receiveCgmBackfillTransfer(
                    CgmSensor("sensor", "session"),
                    livePacket(),
                    totalTimeoutMs = 10_000L,
                    maxRecords = 10,
                    receiveEvent = { CgmGattProfile.controlUuid to byteArrayOf(CgmCollectorBackfillProtocol.REQUEST_OPCODE) },
                    sendRequest = {},
                )

            assertTrue(transfer.complete)
            assertNotNull(transfer.responseAt)
            assertTrue(transfer.readings.isEmpty())
        }

    @Test
    fun `completion after a truncated record does not claim a complete response`() =
        runTest {
            val events =
                ArrayDeque(
                    listOf(
                        CgmGattProfile.backfillUuid to historyPacket().copyOf(8),
                        CgmGattProfile.controlUuid to byteArrayOf(CgmCollectorBackfillProtocol.REQUEST_OPCODE),
                    ),
                )
            val transfer =
                receiveCgmBackfillTransfer(
                    CgmSensor("sensor", "session"),
                    livePacket(),
                    totalTimeoutMs = 10_000L,
                    maxRecords = 10,
                    receiveEvent = { events.removeFirstOrNull() },
                    sendRequest = {},
                )

            assertFalse(transfer.complete)
            assertNotNull(transfer.responseAt)
            assertTrue(transfer.readings.isEmpty())
        }

    private fun historyPacket() =
        ByteBuffer
            .allocate(9)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(7_200)
            .putShort(145)
            .put(0x06)
            .put(0)
            .put(10)
            .array()

    private fun livePacket() =
        SensorProtocolReading(
            sensorId = "sensor",
            sessionId = "session",
            sequenceNumber = 99,
            glucoseMgDl = 150.0,
            sensorTimestampEpochMs = 11_000_000,
            receivedAtEpochMs = 11_000_000,
            sensorClockSeconds = 10_000,
            sensorStartEpochMs = 1_000_000,
            sensorState = CgmSensorState.ACTIVE,
        )
}
