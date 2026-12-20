package com.xodog.app.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import no.nordicsemi.android.ble.BleManager
import no.nordicsemi.android.ble.data.Data
import no.nordicsemi.android.mesh.MeshManagerApi
import java.util.UUID

/**
 * Minimal, foreground-only GATT manager for Bluetooth SIG Mesh PB-GATT (0x1827)
 * and Mesh Proxy (0x1828). Holds zero wake locks and disconnects cleanly when closed.
 */
class MeshGattManager(
    context: Context,
    private val onPduReceived: (mtu: Int, data: ByteArray) -> Unit,
    private val onPduSent: (mtu: Int, data: ByteArray) -> Unit,
) : BleManager(context) {

    enum class Mode {
        PROVISIONING,
        PROXY,
    }

    var mode: Mode = Mode.PROXY
        private set

    private var dataInCharacteristic: BluetoothGattCharacteristic? = null
    private var dataOutCharacteristic: BluetoothGattCharacteristic? = null

    fun setMode(newMode: Mode) {
        mode = newMode
    }

    val currentMtu: Int
        get() = mtu

    override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
        android.util.Log.i(
            "XodogMesh",
            "GATT services (${gatt.device.address}, mode=$mode): " +
                gatt.services.joinToString { s ->
                    "${s.uuid.toString().substring(4, 8)}[${s.characteristics.joinToString { c -> c.uuid.toString().substring(4, 8) }}]"
                },
        )
        val (serviceUuid, dataInUuid, dataOutUuid) = when (mode) {
            Mode.PROVISIONING -> Triple(
                MESH_PROVISIONING_SERVICE_UUID,
                MESH_PROVISIONING_DATA_IN_UUID,
                MESH_PROVISIONING_DATA_OUT_UUID,
            )
            Mode.PROXY -> Triple(
                MESH_PROXY_SERVICE_UUID,
                MESH_PROXY_DATA_IN_UUID,
                MESH_PROXY_DATA_OUT_UUID,
            )
        }

        val service = gatt.getService(serviceUuid) ?: return false
        dataInCharacteristic = service.getCharacteristic(dataInUuid)
        dataOutCharacteristic = service.getCharacteristic(dataOutUuid)

        val hasWrite = dataInCharacteristic != null &&
            ((dataInCharacteristic!!.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 ||
                (dataInCharacteristic!!.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0)
        val hasNotify = dataOutCharacteristic != null &&
            (dataOutCharacteristic!!.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0

        return hasWrite && hasNotify
    }

    override fun initialize() {
        requestMtu(MAX_MTU).enqueue()
        setNotificationCallback(dataOutCharacteristic).with { _, data: Data ->
            val bytes = data.value
            if (bytes != null && bytes.isNotEmpty()) {
                onPduReceived(mtu, bytes)
            }
        }
        enableNotifications(dataOutCharacteristic).enqueue()
    }

    override fun onServicesInvalidated() {
        dataInCharacteristic = null
        dataOutCharacteristic = null
    }

    fun sendPdu(pdu: ByteArray) {
        val target = dataInCharacteristic ?: return
        val writeType =
            if ((target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }
        writeCharacteristic(target, pdu, writeType)
            .with { _, data ->
                onPduSent(mtu, data.value ?: pdu)
            }
            .enqueue()
    }

    /** Clears Android's cached GATT table (needed when Telink swaps 0x1827 -> 0x1828 after provisioning). */
    fun disconnectAndRefreshCache() {
        refreshDeviceCache().enqueue()
        disconnect().enqueue()
    }

    companion object {
        private const val MAX_MTU = 517

        val MESH_PROVISIONING_SERVICE_UUID: UUID = MeshManagerApi.MESH_PROVISIONING_UUID
        val MESH_PROVISIONING_DATA_IN_UUID: UUID = UUID.fromString("00002adb-0000-1000-8000-00805f9b34fb")
        val MESH_PROVISIONING_DATA_OUT_UUID: UUID = UUID.fromString("00002adc-0000-1000-8000-00805f9b34fb")

        val MESH_PROXY_SERVICE_UUID: UUID = MeshManagerApi.MESH_PROXY_UUID
        val MESH_PROXY_DATA_IN_UUID: UUID = UUID.fromString("00002add-0000-1000-8000-00805f9b34fb")
        val MESH_PROXY_DATA_OUT_UUID: UUID = UUID.fromString("00002ade-0000-1000-8000-00805f9b34fb")
    }
}
