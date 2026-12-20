package com.xodog.app.protocol

/**
 * Clean-room implementation of the Godox FH50Bi (and compatible SIG Mesh bi-color lights)
 * vendor lighting protocol.
 *
 * Transport: Bluetooth SIG Mesh Vendor Model (Telink Company ID 0x0211, Opcode 0xF0).
 * Payload framing: 8 bytes = [header, d1, d2, d3, d4, d5, tail, CRC8_MAXIM(bytes 0..6)].
 */
object GodoxProtocol {
    /** Telink Semiconductor Company ID used by Godox SIG Mesh vendor messages (opcode 0x0211F0). */
    const val COMPANY_ID_TELINK: Int = 0x0211

    /** 6-bit vendor command opcode byte (combined with company ID -> 0x0211F0). */
    const val OPCODE_SEND: Int = 0xF0

    /** Vendor response opcode byte (combined with company ID -> 0x0211F1). */
    const val OPCODE_RESPONSE: Int = 0xF1

    /** Godox FH50Bi hardware specifications (from product catalog radioId 0048). */
    const val FH50BI_MIN_CCT: Int = 2800
    const val FH50BI_MAX_CCT: Int = 6500
    const val FH50BI_CCT_STEP: Int = 100
    const val MIN_BRIGHTNESS: Int = 0
    const val MAX_BRIGHTNESS: Int = 100

    /** Minimum interval between outgoing Mesh packets (matches official netPktSendInterval = 100ms). */
    const val PACKET_INTERVAL_MS: Long = 100L

    private const val HEADER_CCT: Byte = 0xF0.toByte()
    private const val HEADER_SWITCH: Byte = 0xFE.toByte()
    private const val PAD: Byte = 0xFF.toByte()

    /**
     * Builds the 8-byte Power On/Off vendor payload (`GodoxCommandApi.changeLightSwitch`).
     *
     * Byte 0: 0xFE
     * Byte 1: 0x00 = ON, 0x01 = OFF (isOn xor 1)
     * Byte 2..6: 0xFF
     * Byte 7: CRC-8/MAXIM over bytes 0..6
     */
    fun buildPowerCommand(isOn: Boolean): ByteArray {
        val stateByte: Byte = if (isOn) 0x00 else 0x01
        val payload = byteArrayOf(
            HEADER_SWITCH,
            stateByte,
            PAD,
            PAD,
            PAD,
            PAD,
            PAD,
            0x00,
        )
        payload[7] = Crc8Maxim.compute(payload, 7)
        return payload
    }

    /**
     * Builds the 8-byte CCT + Brightness vendor payload (`GodoxCommandApi.changeLightCCT`).
     *
     * Byte 0: 0xF0
     * Byte 1: Brightness integer percentage (0..100)
     * Byte 2: Color temperature in hundreds of Kelvin (e.g. 28 = 2800K, 56 = 5600K, 65 = 6500K)
     * Byte 3: Green/Magenta offset (gm + 50, so neutral 0 -> 50 / 0x32)
     * Byte 4: Dimming/circle mode (0..3 if supported, else 0xFF)
     * Byte 5: Extended G/M byte (0 for FH50Bi where gmVersion == 0)
     * Byte 6: Brightness decimal tenth (0 for FH50Bi where luminance == 100)
     * Byte 7: CRC-8/MAXIM over bytes 0..6
     */
    fun buildCctCommand(
        brightness: Int,
        cctKelvin: Int,
        gm: Int = 0,
        circleMode: Int = -1,
        brightnessPoint: Int = 0,
    ): ByteArray {
        val clampedBrightness = brightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        val clampedCct = cctKelvin.coerceIn(FH50BI_MIN_CCT, FH50BI_MAX_CCT)
        val cctByte = ((clampedCct + 50) / 100).coerceIn(25, 100)
        val gmEncoded = (gm.coerceIn(-50, 50) + 50)
        val modeByte: Byte = if (circleMode in 0..3) circleMode.toByte() else PAD
        val pointByte = brightnessPoint.coerceIn(0, 9).toByte()

        val payload = byteArrayOf(
            HEADER_CCT,
            clampedBrightness.toByte(),
            cctByte.toByte(),
            gmEncoded.toByte(),
            modeByte,
            0x00,
            pointByte,
            0x00,
        )
        payload[7] = Crc8Maxim.compute(payload, 7)
        return payload
    }

    /**
     * Parses an incoming 8-byte Godox status payload if the light reports state changes.
     */
    fun parseStatusPayload(payload: ByteArray): LightStatusReport? {
        if (payload.size < 8) return null
        val expectedCrc = Crc8Maxim.compute(payload, 7)
        if (payload[7] != expectedCrc) return null

        return when (payload[0]) {
            HEADER_SWITCH -> {
                val state = payload[1].toInt() and 0xFF
                if (state == 0 || state == 1) {
                    LightStatusReport.Power(isOn = state == 0)
                } else {
                    null
                }
            }
            HEADER_CCT -> {
                val brightness = (payload[1].toInt() and 0xFF).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
                val cctHundreds = payload[2].toInt() and 0xFF
                val cctKelvin = (cctHundreds * 100).coerceIn(FH50BI_MIN_CCT, FH50BI_MAX_CCT)
                LightStatusReport.Cct(brightness = brightness, cctKelvin = cctKelvin)
            }
            else -> null
        }
    }
}

sealed interface LightStatusReport {
    data class Power(val isOn: Boolean) : LightStatusReport
    data class Cct(val brightness: Int, val cctKelvin: Int) : LightStatusReport
}
