package com.xodog.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xodog.app.ble.ConnectionState
import com.xodog.app.ble.ScannedMeshDevice
import com.xodog.app.ble.XodogMeshController
import com.xodog.app.data.LightPreset
import com.xodog.app.data.PairedLight
import com.xodog.app.data.PresetStore
import com.xodog.app.protocol.GodoxProtocol
import com.xodog.app.protocol.LightStatusReport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class XodogUiState(
    val connectionState: ConnectionState = ConnectionState.Unpaired,
    val pairedLight: PairedLight? = null,
    val isPowerOn: Boolean = true,
    val brightness: Int = 50,
    val cctKelvin: Int = 5600,
    val presets: List<LightPreset> = emptyList(),
    val activePresetId: String? = null,
    val scannedDevices: List<ScannedMeshDevice> = emptyList(),
    val isScanning: Boolean = false,
    val hasBlePermissions: Boolean = false,
)

class XodogViewModel(application: Application) : AndroidViewModel(application) {

    private val store = PresetStore(application)

    private val isPowerOn = MutableStateFlow(true)
    private val brightness = MutableStateFlow(50)
    private val cctKelvin = MutableStateFlow(5600)
    private val activePresetId = MutableStateFlow<String?>(null)
    private val hasBlePermissions = MutableStateFlow(false)

    private val meshController = XodogMeshController(
        context = application,
        onLightPaired = { paired ->
            viewModelScope.launch {
                store.savePairedLight(paired)
            }
        },
        onStatusReport = { report ->
            when (report) {
                is LightStatusReport.Power -> isPowerOn.value = report.isOn
                is LightStatusReport.Cct -> {
                    brightness.value = report.brightness
                    cctKelvin.value = report.cctKelvin
                    activePresetId.value = null
                }
            }
        },
    )

    private val controlState = combine(
        isPowerOn,
        brightness,
        cctKelvin,
        activePresetId,
        hasBlePermissions,
    ) { power, dim, cct, presetId, perms ->
        ControlSnapshot(power, dim, cct, presetId, perms)
    }

    val uiState: StateFlow<XodogUiState> = combine(
        meshController.connectionState,
        store.pairedLight,
        store.presets,
        controlState,
        combine(meshController.scannedDevices, meshController.isScanning) { d, s -> d to s },
    ) { conn, paired, presets, ctrl, scan ->
        XodogUiState(
            connectionState = conn,
            pairedLight = paired,
            isPowerOn = ctrl.power,
            brightness = ctrl.brightness,
            cctKelvin = ctrl.cctKelvin,
            presets = presets,
            activePresetId = ctrl.activePresetId,
            scannedDevices = scan.first,
            isScanning = scan.second,
            hasBlePermissions = ctrl.hasPermissions,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = XodogUiState(),
    )

    init {
        viewModelScope.launch {
            val (lastB, lastK) = store.lastSettings.first()
            brightness.value = lastB
            cctKelvin.value = lastK
        }
        viewModelScope.launch {
            store.pairedLight.collect { paired ->
                meshController.setPairedLight(paired)
                if (paired != null && hasBlePermissions.value) {
                    meshController.onForeground()
                }
            }
        }
    }

    fun onPermissionsChanged(granted: Boolean) {
        hasBlePermissions.value = granted
        if (granted) {
            meshController.onForeground()
        }
    }

    fun onForeground() {
        if (hasBlePermissions.value) {
            meshController.onForeground()
        }
    }

    fun onBackground() {
        meshController.onBackground()
        viewModelScope.launch {
            store.saveLastSettings(brightness.value, cctKelvin.value)
        }
    }

    fun togglePower() {
        val next = !isPowerOn.value
        isPowerOn.value = next
        meshController.sendPower(next)
    }

    fun setPower(on: Boolean) {
        isPowerOn.value = on
        meshController.sendPower(on)
    }

    fun setBrightness(newBrightness: Int) {
        val clamped = newBrightness.coerceIn(GodoxProtocol.MIN_BRIGHTNESS, GodoxProtocol.MAX_BRIGHTNESS)
        if (clamped == brightness.value) return
        brightness.value = clamped
        activePresetId.value = null
        meshController.sendCct(clamped, cctKelvin.value)
    }

    fun setCct(newCctKelvin: Int) {
        val clamped = newCctKelvin.coerceIn(GodoxProtocol.FH50BI_MIN_CCT, GodoxProtocol.FH50BI_MAX_CCT)
        if (clamped == cctKelvin.value) return
        cctKelvin.value = clamped
        activePresetId.value = null
        meshController.sendCct(brightness.value, clamped)
    }

    fun applyPreset(preset: LightPreset) {
        brightness.value = preset.brightness
        cctKelvin.value = preset.cctKelvin
        activePresetId.value = preset.id
        val wasOff = !isPowerOn.value
        isPowerOn.value = true

        viewModelScope.launch {
            if (wasOff) {
                meshController.sendPower(true)
                delay(180L)
            }
            meshController.sendCct(preset.brightness, preset.cctKelvin)
            store.saveLastSettings(preset.brightness, preset.cctKelvin)
        }
    }

    fun saveCurrentAsPreset(name: String) {
        viewModelScope.launch {
            store.savePreset(
                name = name,
                brightness = brightness.value,
                cctKelvin = cctKelvin.value,
            )
        }
    }

    fun deletePreset(id: String) {
        viewModelScope.launch {
            store.deletePreset(id)
            if (activePresetId.value == id) activePresetId.value = null
        }
    }

    fun startPairingScan() {
        if (hasBlePermissions.value) {
            meshController.startPairingScan()
        }
    }

    fun stopScan() {
        meshController.stopScan()
    }

    fun pairDevice(device: ScannedMeshDevice) {
        meshController.pairDevice(device)
    }

    fun reconnect() {
        if (hasBlePermissions.value) {
            meshController.connectToPairedLight()
        }
    }

    fun unpair(resetHardware: Boolean) {
        meshController.unpairLight(resetHardware)
        viewModelScope.launch {
            store.savePairedLight(null)
        }
    }

    override fun onCleared() {
        meshController.onBackground()
        super.onCleared()
    }

    private data class ControlSnapshot(
        val power: Boolean,
        val brightness: Int,
        val cctKelvin: Int,
        val activePresetId: String?,
        val hasPermissions: Boolean,
    )
}
