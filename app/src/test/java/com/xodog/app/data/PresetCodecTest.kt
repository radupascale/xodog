package com.xodog.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PresetCodecTest {

    @Test
    fun presetsRoundTrip() {
        val list = listOf(
            LightPreset(id = "1", name = "Interview", brightness = 75, cctKelvin = 4800),
            LightPreset(id = "2", name = "Tungsten", brightness = 40, cctKelvin = 3200),
        )
        val encoded = PresetCodec.encodePresets(list)
        assertEquals(list, PresetCodec.decodePresets(encoded))
    }

    @Test
    fun pairedLightRoundTrip() {
        val light = PairedLight(
            macAddress = "AA:BB:CC:DD:EE:FF",
            name = "Godox FH50Bi",
            unicastAddress = 0x0002,
            modelId = 0x02110000,
        )
        val encoded = PresetCodec.encodePairedLight(light)
        assertEquals(light, PresetCodec.decodePairedLight(encoded))
        assertNull(PresetCodec.decodePairedLight(""))
    }
}
