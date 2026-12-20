package com.xodog.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GodoxProtocolTest {

    @Test
    fun crc8MaximMatchesGodoxTable() {
        // First 8 entries of Godox CRC8Util.CRC8Table: [0, 94, 188, 226, 97, 63, 221, 131]
        assertEquals(0x00.toByte(), Crc8Maxim.compute(byteArrayOf(0x00)))
        assertEquals(0x5E.toByte(), Crc8Maxim.compute(byteArrayOf(0x01)))
        assertEquals(0xBC.toByte(), Crc8Maxim.compute(byteArrayOf(0x02)))
        assertEquals(0xE2.toByte(), Crc8Maxim.compute(byteArrayOf(0x03)))
        assertEquals(0x61.toByte(), Crc8Maxim.compute(byteArrayOf(0x04)))
        assertEquals(0x3F.toByte(), Crc8Maxim.compute(byteArrayOf(0x05)))
        assertEquals(0xDD.toByte(), Crc8Maxim.compute(byteArrayOf(0x06)))
        assertEquals(0x83.toByte(), Crc8Maxim.compute(byteArrayOf(0x07)))
    }

    @Test
    fun powerOnPacketFormat() {
        val pkt = GodoxProtocol.buildPowerCommand(isOn = true)
        assertEquals(8, pkt.size)
        val expectedPrefix = byteArrayOf(
            0xFE.toByte(), 0x00, 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
        )
        assertArrayEquals(expectedPrefix, pkt.copyOf(7))
        assertEquals(Crc8Maxim.compute(expectedPrefix), pkt[7])
    }

    @Test
    fun powerOffPacketFormat() {
        val pkt = GodoxProtocol.buildPowerCommand(isOn = false)
        assertEquals(8, pkt.size)
        val expectedPrefix = byteArrayOf(
            0xFE.toByte(), 0x01, 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
        )
        assertArrayEquals(expectedPrefix, pkt.copyOf(7))
        assertEquals(Crc8Maxim.compute(expectedPrefix), pkt[7])
    }

    @Test
    fun cctPacketFormatAndClamping() {
        val pkt = GodoxProtocol.buildCctCommand(brightness = 50, cctKelvin = 5600)
        assertEquals(8, pkt.size)
        val expectedPrefix = byteArrayOf(
            0xF0.toByte(),
            50.toByte(),
            56.toByte(),
            50.toByte(),
            0xFF.toByte(),
            0x00,
            0x00
        )
        assertArrayEquals(expectedPrefix, pkt.copyOf(7))
        assertEquals(Crc8Maxim.compute(expectedPrefix), pkt[7])

        // Clamping out-of-range inputs for FH50Bi (0..100%, 2800K..6500K)
        val clampedLow = GodoxProtocol.buildCctCommand(brightness = -10, cctKelvin = 1000)
        assertEquals(0.toByte(), clampedLow[1])
        assertEquals(28.toByte(), clampedLow[2])

        val clampedHigh = GodoxProtocol.buildCctCommand(brightness = 150, cctKelvin = 9900)
        assertEquals(100.toByte(), clampedHigh[1])
        assertEquals(65.toByte(), clampedHigh[2])
    }

    @Test
    fun parseStatusPayloadRoundTrip() {
        val cct = GodoxProtocol.buildCctCommand(brightness = 73, cctKelvin = 3200)
        assertEquals(
            LightStatusReport.Cct(brightness = 73, cctKelvin = 3200),
            GodoxProtocol.parseStatusPayload(cct)
        )

        val powerOn = GodoxProtocol.buildPowerCommand(isOn = true)
        assertEquals(
            LightStatusReport.Power(isOn = true),
            GodoxProtocol.parseStatusPayload(powerOn)
        )

        val corrupted = cct.copyOf().also { it[7] = (it[7].toInt() xor 0xFF).toByte() }
        assertNull(GodoxProtocol.parseStatusPayload(corrupted))
    }
}
