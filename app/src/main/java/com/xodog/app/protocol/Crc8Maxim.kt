package com.xodog.app.protocol

/**
 * Standard Dallas/Maxim 1-Wire CRC-8 (polynomial 0x31, reflected 0x8C, init 0x00).
 * Verified byte-for-byte against Godox's CRC8Util.CRC8Table in godox-light-4.2.3.apk.
 */
object Crc8Maxim {
    private val table = IntArray(256) { index ->
        var crc = index
        repeat(8) {
            crc = if ((crc and 1) != 0) (crc ushr 1) xor 0x8C else crc ushr 1
        }
        crc and 0xFF
    }

    fun compute(data: ByteArray, length: Int = data.size): Byte {
        var crc = 0
        for (i in 0 until length) {
            crc = table[(crc xor (data[i].toInt() and 0xFF)) and 0xFF]
        }
        return crc.toByte()
    }
}
