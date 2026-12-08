package app.sugarlicious.sensor.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

object G7CalibrationProtocol {
    private const val REQUEST_OPCODE: Byte = 0x34
    private const val REPLY_OPCODE: Byte = 0x35
    private const val REQUEST_BYTES = 9
    private const val REPLY_BYTES = 5
    private const val SHORT_G7_RESPONSE_BYTES = 4
    private const val CRC_BYTES = 2
    private const val CRC_POLYNOMIAL = 0x1021
    private const val MAX_SENSOR_SECONDS = 0xffff_fffeL
    private const val MILLIS_PER_SECOND = 1_000L

    data class Reply(
        val infoCode: Int,
        val resultCode: Int,
    )

    fun sensorSeconds(measuredAtMs: Long, receivedAtMs: Long, packetClockSeconds: Long): Long? {
        if (packetClockSeconds !in 1..MAX_SENSOR_SECONDS || measuredAtMs < 0 || measuredAtMs > receivedAtMs) return null
        val elapsedMs = receivedAtMs - measuredAtMs
        val sensorMs = packetClockSeconds * MILLIS_PER_SECOND - elapsedMs
        return (sensorMs / MILLIS_PER_SECOND).takeIf { sensorMs >= 0 }
    }

    fun encode(glucoseMgDl: Int, sensorSeconds: Long): ByteArray {
        require(glucoseMgDl in 40..400)
        require(sensorSeconds in 0..MAX_SENSOR_SECONDS)
        val buffer = ByteBuffer.allocate(REQUEST_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(REQUEST_OPCODE)
        buffer.putShort(glucoseMgDl.toShort())
        buffer.putInt(sensorSeconds.toInt())
        buffer.putShort(checksum(buffer.array()).toShort())
        return buffer.array()
    }

    fun decode(packet: ByteArray): Reply? {
        if (packet.size != REPLY_BYTES || packet[0] != REPLY_OPCODE) return null
        val buffer = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
        val actualCrc = buffer.getShort(REPLY_BYTES - CRC_BYTES).toInt() and 0xffff
        if (actualCrc != checksum(packet)) return null
        return Reply(packet[1].toInt() and 0xff, packet[2].toInt() and 0xff)
    }

    fun isShortG7Response(packet: ByteArray): Boolean = packet.size == SHORT_G7_RESPONSE_BYTES && packet[0] == REQUEST_OPCODE

    fun hasLegacyReplyOpcode(packet: ByteArray): Boolean = packet.firstOrNull() == REPLY_OPCODE

    private fun checksum(packet: ByteArray): Int {
        var crc = 0
        for (index in 0 until packet.size - CRC_BYTES) {
            crc = crc xor ((packet[index].toInt() and 0xff) shl 8)
            repeat(Byte.SIZE_BITS) {
                val polynomial = if (crc and 0x8000 != 0) CRC_POLYNOMIAL else 0
                crc = ((crc shl 1) xor polynomial) and 0xffff
            }
        }
        return crc
    }
}
