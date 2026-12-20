package com.xodog.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.xodog.app.protocol.GodoxProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.xodogDataStore: DataStore<Preferences> by preferencesDataStore(name = "xodog_prefs")

@Serializable
data class LightPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val brightness: Int,
    val cctKelvin: Int,
)

@Serializable
data class PairedLight(
    val macAddress: String,
    val name: String,
    val unicastAddress: Int,
    val modelId: Int? = null,
)

object PresetCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val defaultPresets: List<LightPreset> = listOf(
        LightPreset(id = "warm-key", name = "Warm Key", brightness = 60, cctKelvin = 3200),
        LightPreset(id = "daylight", name = "Daylight", brightness = 80, cctKelvin = 5600),
        LightPreset(id = "soft-fill", name = "Soft Fill", brightness = 25, cctKelvin = 4500),
    )

    fun encodePresets(presets: List<LightPreset>): String = json.encodeToString(presets)

    fun decodePresets(raw: String?): List<LightPreset> {
        if (raw.isNullOrBlank()) return defaultPresets
        return runCatching { json.decodeFromString<List<LightPreset>>(raw) }
            .getOrElse { defaultPresets }
    }

    fun encodePairedLight(light: PairedLight?): String =
        if (light == null) "" else json.encodeToString(light)

    fun decodePairedLight(raw: String?): PairedLight? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<PairedLight>(raw) }.getOrNull()
    }
}

class PresetStore(private val context: Context) {
    private val keyPresets = stringPreferencesKey("presets_json")
    private val keyPairedLight = stringPreferencesKey("paired_light_json")
    private val keyLastBrightness = stringPreferencesKey("last_brightness")
    private val keyLastCct = stringPreferencesKey("last_cct")

    val presets: Flow<List<LightPreset>> = context.xodogDataStore.data.map { prefs ->
        PresetCodec.decodePresets(prefs[keyPresets])
    }

    val pairedLight: Flow<PairedLight?> = context.xodogDataStore.data.map { prefs ->
        PresetCodec.decodePairedLight(prefs[keyPairedLight])
    }

    val lastSettings: Flow<Pair<Int, Int>> = context.xodogDataStore.data.map { prefs ->
        val b = prefs[keyLastBrightness]?.toIntOrNull()?.coerceIn(0, 100) ?: 50
        val k = prefs[keyLastCct]?.toIntOrNull()
            ?.coerceIn(GodoxProtocol.FH50BI_MIN_CCT, GodoxProtocol.FH50BI_MAX_CCT) ?: 5600
        b to k
    }

    suspend fun savePreset(name: String, brightness: Int, cctKelvin: Int) {
        val cleanName = name.trim().ifEmpty { "${brightness}% · ${cctKelvin}K" }
        context.xodogDataStore.edit { prefs ->
            val current = PresetCodec.decodePresets(prefs[keyPresets]).toMutableList()
            val existingIdx = current.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }
            val updated = LightPreset(
                id = if (existingIdx >= 0) current[existingIdx].id else UUID.randomUUID().toString(),
                name = cleanName,
                brightness = brightness.coerceIn(GodoxProtocol.MIN_BRIGHTNESS, GodoxProtocol.MAX_BRIGHTNESS),
                cctKelvin = cctKelvin.coerceIn(GodoxProtocol.FH50BI_MIN_CCT, GodoxProtocol.FH50BI_MAX_CCT),
            )
            if (existingIdx >= 0) {
                current[existingIdx] = updated
            } else {
                current.add(updated)
            }
            prefs[keyPresets] = PresetCodec.encodePresets(current)
        }
    }

    suspend fun deletePreset(id: String) {
        context.xodogDataStore.edit { prefs ->
            val current = PresetCodec.decodePresets(prefs[keyPresets]).filterNot { it.id == id }
            prefs[keyPresets] = PresetCodec.encodePresets(current)
        }
    }

    suspend fun savePairedLight(light: PairedLight?) {
        context.xodogDataStore.edit { prefs ->
            if (light == null) {
                prefs.remove(keyPairedLight)
            } else {
                prefs[keyPairedLight] = PresetCodec.encodePairedLight(light)
            }
        }
    }

    suspend fun saveLastSettings(brightness: Int, cctKelvin: Int) {
        context.xodogDataStore.edit { prefs ->
            prefs[keyLastBrightness] = brightness.toString()
            prefs[keyLastCct] = cctKelvin.toString()
        }
    }
}
