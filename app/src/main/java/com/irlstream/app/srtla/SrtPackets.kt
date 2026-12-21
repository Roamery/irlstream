package com.irlstream.app.srtla

const val SRT_CONTROL_BIT = 0x8000
const val SRT_HEADER_SIZE = 16
const val MPEGTS_PACKET_SIZE = 188

object SrtType {
    const val HANDSHAKE = 0x0000
    const val KEEPALIVE = 0x0001
    const val ACK = 0x0002
    const val NAK = 0x0003
    const val SHUTDOWN = 0x0005
}

object SrtlaType {
    const val KEEPALIVE = 0x1000
    const val ACK = 0x1100
    const val REG1 = 0x1200
    const val REG2 = 0x1201
    const val REG3 = 0x1202
    const val REG_ERR = 0x1210
    const val REG_NGP = 0x1211
    const val REG_NAK = 0x1212

    fun isSrtla(type: Int) = type in 0x1000..0x1212 &&
        (type == KEEPALIVE || type == ACK || type in REG1..REG3 || type in REG_ERR..REG_NAK)
}

fun ByteArray.u16(offset: Int): Int =
    ((this[offset].toInt() and 0xFF) shl 8) or (this[offset + 1].toInt() and 0xFF)

fun ByteArray.u32(offset: Int): Long =
    ((this[offset].toLong() and 0xFF) shl 24) or
        ((this[offset + 1].toLong() and 0xFF) shl 16) or
        ((this[offset + 2].toLong() and 0xFF) shl 8) or
        (this[offset + 3].toLong() and 0xFF)

fun ByteArray.i64(offset: Int): Long {
    var value = 0L
    for (i in 0 until 8) {
        value = (value shl 8) or (this[offset + i].toLong() and 0xFF)
    }
    return value
}

fun ByteArray.putU16(offset: Int, value: Int) {
    this[offset] = (value ushr 8).toByte()
    this[offset + 1] = value.toByte()
}

fun ByteArray.putI64(offset: Int, value: Long) {
    for (i in 0 until 8) {
        this[offset + i] = (value ushr (56 - 8 * i)).toByte()
    }
}

fun isSrtDataPacket(packet: ByteArray) = (packet[0].toInt() and 0x80) == 0

fun srtControlType(packet: ByteArray) = packet.u16(0) and 0x7FFF

fun srtSequenceNumber(packet: ByteArray) = packet.u32(0)

/** True if [sn] is covered by an ACK up to (but not including) [ackSn], with 31-bit wrap-around. */
fun isSrtSnAcked(sn: Long, ackSn: Long): Boolean =
    if (sn < ackSn) ackSn - sn < 100_000_000 else sn - ackSn > 100_000_000

fun createSrtlaPacket(type: Int, length: Int): ByteArray {
    val packet = ByteArray(length)
    packet.putU16(0, type or SRT_CONTROL_BIT)
    return packet
}

/** Calls [onNak] for every sequence number listed in an SRT NAK (loss report) packet. */
fun processSrtNak(packet: ByteArray, onNak: (Long) -> Unit) {
    var offset = SRT_HEADER_SIZE
    while (offset <= packet.size - 4) {
        val value = packet.u32(offset)
        offset += 4
        if (value and 0x8000_0000L != 0L) {
            if (offset > packet.size - 4) return
            val to = packet.u32(offset)
            offset += 4
            val from = value and 0x7FFF_FFFFL
            if (to - from in 0 until 100_000) {
                for (sn in from..to) onNak(sn)
            }
        } else {
            onNak(value)
        }
    }
}
