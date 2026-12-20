package com.xodog.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.xodog.app.data.PairedLight
import com.xodog.app.protocol.GodoxProtocol
import com.xodog.app.protocol.LightStatusReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import no.nordicsemi.android.ble.observer.ConnectionObserver
import no.nordicsemi.android.mesh.ApplicationKey
import no.nordicsemi.android.mesh.MeshManagerApi
import no.nordicsemi.android.mesh.MeshManagerCallbacks
import no.nordicsemi.android.mesh.MeshNetwork
import no.nordicsemi.android.mesh.MeshProvisioningStatusCallbacks
import no.nordicsemi.android.mesh.MeshStatusCallbacks
import no.nordicsemi.android.mesh.models.VendorModel
import no.nordicsemi.android.mesh.provisionerstates.ProvisioningState
import no.nordicsemi.android.mesh.provisionerstates.UnprovisionedMeshNode
import no.nordicsemi.android.mesh.transport.ConfigAppKeyAdd
import no.nordicsemi.android.mesh.transport.ConfigAppKeyStatus
import no.nordicsemi.android.mesh.transport.ConfigCompositionDataGet
import no.nordicsemi.android.mesh.transport.ConfigCompositionDataStatus
import no.nordicsemi.android.mesh.transport.ConfigModelAppBind
import no.nordicsemi.android.mesh.transport.ConfigModelAppStatus
import no.nordicsemi.android.mesh.transport.ConfigNodeReset
import no.nordicsemi.android.mesh.transport.ControlMessage
import no.nordicsemi.android.mesh.transport.MeshMessage
import no.nordicsemi.android.mesh.transport.ProvisionedMeshNode
import no.nordicsemi.android.mesh.transport.VendorModelMessageStatus
import no.nordicsemi.android.mesh.transport.VendorModelMessageUnacked
import java.nio.ByteBuffer
import java.util.UUID

data class ScannedMeshDevice(
    val device: BluetoothDevice,
    val name: String,
    val macAddress: String,
    val rssi: Int,
    val deviceUuid: UUID,
)

sealed interface ConnectionState {
    data object Unpaired : ConnectionState
    data object BluetoothOff : ConnectionState
    data object Disconnected : ConnectionState
    data class Scanning(val detail: String = "Searching for light...") : ConnectionState
    data class Connecting(val detail: String = "Connecting...") : ConnectionState
    data class Pairing(val step: String) : ConnectionState
    data class Connected(val lightName: String) : ConnectionState
    data class Error(val message: String) : ConnectionState
}

/**
 * Manages Bluetooth SIG Mesh provisioning, key binding, and foreground-only Proxy control
 * for a single Godox FH50Bi light.
 */
@SuppressLint("MissingPermission")
class XodogMeshController(
    private val context: Context,
    private val onLightPaired: (PairedLight) -> Unit,
    private val onStatusReport: (LightStatusReport) -> Unit,
) : MeshManagerCallbacks, MeshProvisioningStatusCallbacks, MeshStatusCallbacks, ConnectionObserver {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    }

    private val meshManagerApi = MeshManagerApi(context).apply {
        setMeshManagerCallbacks(this@XodogMeshController)
        setProvisioningStatusCallbacks(this@XodogMeshController)
        setMeshStatusCallbacks(this@XodogMeshController)
    }

    private val gattManager = MeshGattManager(
        context = context,
        onPduReceived = { mtu, data -> meshManagerApi.handleNotifications(mtu, data) },
        onPduSent = { mtu, data -> meshManagerApi.handleWriteCallbacks(mtu, data) },
    ).apply {
        setConnectionObserver(this@XodogMeshController)
    }

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<ScannedMeshDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedMeshDevice>> = _scannedDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var meshNetwork: MeshNetwork? = null
    private var pairedLight: PairedLight? = null

    // Pairing state machine
    private var pairingTarget: ScannedMeshDevice? = null
    private var pendingBindNode: ProvisionedMeshNode? = null
    private var pendingBindModels: ArrayDeque<Pair<Int, Int>> = ArrayDeque()
    private var primaryVendorModelId: Int? = null
    private var isAwaitingProxyAfterProvision = false

    // Active scan state
    private var activeScanCallback: ScanCallback? = null
    private var scanTimeoutJob: Job? = null

    // 100ms coalescing throttler for smooth knob dragging
    private var throttleJob: Job? = null
    private var lastSendTimeMs: Long = 0L
    private var pendingCctPayload: ByteArray? = null

    init {
        meshManagerApi.loadMeshNetwork()
    }

    fun setPairedLight(light: PairedLight?) {
        pairedLight = light
        if (light == null && _connectionState.value !is ConnectionState.Pairing) {
            _connectionState.value = ConnectionState.Unpaired
        }
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    // --- Foreground-only lifecycle ---

    fun onForeground() {
        val light = pairedLight
        if (light == null) {
            _connectionState.value = ConnectionState.Unpaired
            return
        }
        if (!isBluetoothEnabled()) {
            _connectionState.value = ConnectionState.BluetoothOff
            return
        }
        if (!gattManager.isConnected && _connectionState.value !is ConnectionState.Pairing) {
            connectToPairedLight()
        }
    }

    /**
     * Immediately halts any BLE scan and tears down GATT when the app leaves the foreground.
     * Guarantees 0% background battery drain.
     */
    fun onBackground() {
        stopScan()
        throttleJob?.cancel()
        throttleJob = null
        pendingCctPayload = null
        if (gattManager.isConnected || gattManager.isReady) {
            gattManager.disconnect().enqueue()
        }
        if (pairedLight != null && _connectionState.value !is ConnectionState.Pairing) {
            _connectionState.value = ConnectionState.Disconnected
        }
    }

    // --- Scanning & Pairing ---

    fun startPairingScan() {
        if (!isBluetoothEnabled()) {
            _connectionState.value = ConnectionState.BluetoothOff
            return
        }
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        if (scanner == null) {
            _connectionState.value = ConnectionState.Error("BLE scanner unavailable")
            return
        }

        stopScan()
        if (gattManager.isConnected) {
            gattManager.disconnect().enqueue()
        }

        _scannedDevices.value = emptyList()
        _isScanning.value = true

        val discovered = linkedMapOf<String, ScannedMeshDevice>()
        val loggedOnce = hashSetOf<String>()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        Log.i(TAG, "Starting unfiltered BLE scan for Godox/Mesh beacons...")

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val dev = result.device
                val rawName = (record.deviceName ?: dev.name ?: "").trim()
                val provData = record.getServiceData(ParcelUuid(MeshGattManager.MESH_PROVISIONING_SERVICE_UUID))
                val proxyData = record.getServiceData(ParcelUuid(MeshGattManager.MESH_PROXY_SERVICE_UUID))
                val uuids = record.serviceUuids.orEmpty().map { it.uuid }
                val looksGodox = rawName.contains("GD", ignoreCase = true) ||
                    rawName.contains("Godox", ignoreCase = true) ||
                    rawName.contains("FH50", ignoreCase = true) ||
                    dev.address.replace(":", "").endsWith("3EC1", ignoreCase = true) ||
                    provData != null ||
                    proxyData != null ||
                    uuids.contains(MeshGattManager.MESH_PROVISIONING_SERVICE_UUID) ||
                    uuids.contains(MeshGattManager.MESH_PROXY_SERVICE_UUID)

                if (looksGodox && loggedOnce.add(dev.address)) {
                    Log.i(
                        TAG,
                        "BLE candidate: mac=${dev.address} name='$rawName' rssi=${result.rssi} " +
                            "uuids=${uuids.map { it.toString().substring(4, 8) }} " +
                            "provData=${provData?.toHex() ?: "null"} " +
                            "proxyData=${proxyData?.toHex() ?: "null"} " +
                            "raw=${record.bytes?.toHex()?.take(124)}",
                    )
                }

                // Extract 16-byte Device UUID from 0x1827 service data (accept >= 16 bytes, not just >= 18)
                val uuid: UUID? = when {
                    provData != null && provData.size >= 16 -> {
                        val bb = ByteBuffer.wrap(provData)
                        UUID(bb.long, bb.long)
                    }
                    // Also inspect raw AD records in case Android's ScanRecord parser missed 0x1827 service data
                    else -> extractServiceData16(record.bytes, 0x1827)?.takeIf { it.size >= 16 }?.let {
                        val bb = ByteBuffer.wrap(it)
                        UUID(bb.long, bb.long)
                    }
                }

                // Only list unprovisioned Mesh devices (0x1827) or explicit GD_LED devices with a UUID
                if (uuid == null) return

                val displayName = formatGodoxName(rawName, uuid, dev.address)
                discovered[dev.address] = ScannedMeshDevice(
                    device = dev,
                    name = displayName,
                    macAddress = dev.address,
                    rssi = result.rssi,
                    deviceUuid = uuid,
                )
                _scannedDevices.value = discovered.values.sortedByDescending { it.rssi }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.e(TAG, "Pairing scan failed: $errorCode")
                _isScanning.value = false
                _connectionState.value = ConnectionState.Error("Bluetooth scan failed (code $errorCode)")
            }
        }

        activeScanCallback = callback
        scanner.startScan(null, settings, callback)

        scanTimeoutJob = scope.launch {
            delay(15_000L)
            stopScan()
        }
    }

    fun stopScan() {
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        activeScanCallback?.let { cb ->
            runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(cb) }
        }
        activeScanCallback = null
        _isScanning.value = false
    }

    fun pairDevice(target: ScannedMeshDevice) {
        stopScan()
        ensureMeshReady()
        pairingTarget = target
        pendingBindNode = null
        pendingBindModels.clear()
        primaryVendorModelId = null
        isAwaitingProxyAfterProvision = false

        _connectionState.value = ConnectionState.Pairing("Connecting to ${target.name}...")
        gattManager.setMode(MeshGattManager.Mode.PROVISIONING)
        gattManager.connect(target.device)
            .useAutoConnect(false)
            .retry(2, 300)
            .timeout(15_000)
            .enqueue()
    }

    fun connectToPairedLight() {
        val light = pairedLight ?: run {
            _connectionState.value = ConnectionState.Unpaired
            return
        }
        if (!isBluetoothEnabled()) {
            _connectionState.value = ConnectionState.BluetoothOff
            return
        }

        stopScan()
        _connectionState.value = ConnectionState.Scanning("Looking for ${light.name}...")

        val scanner = bluetoothAdapter?.bluetoothLeScanner
        if (scanner == null) {
            _connectionState.value = ConnectionState.Error("BLE scanner unavailable")
            return
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        var found = false
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (found) return
                val dev = result.device
                val record = result.scanRecord
                val serviceData = record?.getServiceData(
                    ParcelUuid(MeshGattManager.MESH_PROXY_SERVICE_UUID)
                ) ?: extractServiceData16(record?.bytes, 0x1828)
                val hasProxyUuid = record?.serviceUuids.orEmpty()
                    .any { it.uuid == MeshGattManager.MESH_PROXY_SERVICE_UUID }
                val matchesMac = dev.address.equals(light.macAddress, ignoreCase = true)
                val matchesMesh = serviceData != null && (
                    meshManagerApi.networkIdMatches(serviceData) ||
                        (meshNetwork?.getNode(light.unicastAddress)?.let { node ->
                            meshManagerApi.nodeIdentityMatches(node, serviceData)
                        } == true)
                    )

                if ((matchesMac && (hasProxyUuid || serviceData != null)) || matchesMesh) {
                    found = true
                    stopScan()
                    connectProxyDevice(dev, light.name)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                _connectionState.value = ConnectionState.Error("Proxy scan failed (code $errorCode)")
            }
        }

        activeScanCallback = callback
        _isScanning.value = true
        scanner.startScan(null, settings, callback)

        scanTimeoutJob = scope.launch {
            delay(10_000L)
            if (!found) {
                stopScan()
                // Fallback: try direct connection by cached MAC address
                val remote = runCatching { bluetoothAdapter?.getRemoteDevice(light.macAddress) }.getOrNull()
                if (remote != null) {
                    connectProxyDevice(remote, light.name)
                } else {
                    _connectionState.value = ConnectionState.Disconnected
                }
            }
        }
    }

    private fun connectProxyDevice(device: BluetoothDevice, label: String) {
        _connectionState.value = if (pendingBindNode != null) {
            ConnectionState.Pairing("Connecting Mesh Proxy...")
        } else {
            ConnectionState.Connecting("Connecting to $label...")
        }
        gattManager.setMode(MeshGattManager.Mode.PROXY)
        gattManager.connect(device)
            .useAutoConnect(false)
            .retry(2, 300)
            .timeout(15_000)
            .enqueue()
    }

    fun unpairLight(resetHardware: Boolean) {
        val light = pairedLight
        if (resetHardware && light != null && gattManager.isReady) {
            runCatching {
                meshManagerApi.createMeshPdu(light.unicastAddress, ConfigNodeReset())
            }
        }
        scope.launch {
            if (resetHardware) delay(350L)
            stopScan()
            if (gattManager.isConnected) {
                gattManager.disconnect().enqueue()
            }
            val net = meshNetwork
            if (net != null && light != null) {
                net.getNode(light.unicastAddress)?.let { node ->
                    runCatching { net.deleteNode(node) }
                }
            }
            pairedLight = null
            pendingBindNode = null
            _connectionState.value = ConnectionState.Unpaired
        }
    }

    // --- Light Control Commands ---

    fun sendPower(isOn: Boolean) {
        val payload = GodoxProtocol.buildPowerCommand(isOn)
        // Official Godox app sends switch commands twice for unacked reliability
        sendVendorPayloadNow(payload)
        scope.launch {
            delay(120L)
            sendVendorPayloadNow(payload)
        }
    }

    fun sendCct(brightness: Int, cctKelvin: Int) {
        val payload = GodoxProtocol.buildCctCommand(brightness = brightness, cctKelvin = cctKelvin)
        val now = System.currentTimeMillis()
        val elapsed = now - lastSendTimeMs
        if (elapsed >= GodoxProtocol.PACKET_INTERVAL_MS && throttleJob == null) {
            lastSendTimeMs = now
            sendVendorPayloadNow(payload)
        } else {
            pendingCctPayload = payload
            if (throttleJob == null) {
                val waitMs = (GodoxProtocol.PACKET_INTERVAL_MS - elapsed).coerceAtLeast(25L)
                throttleJob = scope.launch {
                    delay(waitMs)
                    val latest = pendingCctPayload
                    pendingCctPayload = null
                    throttleJob = null
                    if (latest != null) {
                        lastSendTimeMs = System.currentTimeMillis()
                        sendVendorPayloadNow(latest)
                    }
                }
            }
        }
    }

    private fun sendVendorPayloadNow(payload: ByteArray) {
        val light = pairedLight ?: return
        val net = meshNetwork ?: return
        if (!gattManager.isReady) return
        val appKey = getOrCreatePrimaryAppKey(net) ?: return
        val modelId = light.modelId ?: DEFAULT_TELINK_VENDOR_MODEL_ID

        val message = VendorModelMessageUnacked(
            appKey,
            modelId,
            GodoxProtocol.COMPANY_ID_TELINK,
            GodoxProtocol.OPCODE_SEND,
            payload,
        )
        runCatching {
            meshManagerApi.createMeshPdu(light.unicastAddress, message)
        }.onFailure { e ->
            Log.e(TAG, "Failed to send vendor PDU", e)
        }
    }

    // --- ConnectionObserver ---

    override fun onDeviceConnecting(device: BluetoothDevice) {
        Log.d(TAG, "BLE connecting: ${device.address} (${gattManager.mode})")
    }

    override fun onDeviceConnected(device: BluetoothDevice) {
        Log.d(TAG, "BLE connected: ${device.address} (${gattManager.mode})")
    }

    override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) {
        Log.w(TAG, "BLE failed to connect: ${device.address}, reason=$reason")
        if (pairingTarget != null || pendingBindNode != null) {
            pairingTarget = null
            pendingBindNode = null
            _connectionState.value = ConnectionState.Error("Failed to connect (reason $reason). Make sure the light is on.")
        } else {
            _connectionState.value = ConnectionState.Disconnected
        }
    }

    override fun onDeviceReady(device: BluetoothDevice) {
        Log.d(TAG, "BLE ready: ${device.address} (${gattManager.mode})")
        when (gattManager.mode) {
            MeshGattManager.Mode.PROVISIONING -> {
                val target = pairingTarget ?: return
                _connectionState.value = ConnectionState.Pairing("Identifying ${target.name}...")
                scope.launch {
                    delay(300L)
                    runCatching {
                        meshManagerApi.identifyNode(target.deviceUuid)
                    }.onFailure { e ->
                        Log.e(TAG, "identifyNode failed", e)
                        _connectionState.value = ConnectionState.Error("Identify failed: ${e.message}")
                    }
                }
            }
            MeshGattManager.Mode.PROXY -> {
                val bindNode = pendingBindNode
                if (bindNode != null) {
                    _connectionState.value = ConnectionState.Pairing("Reading light capabilities...")
                    scope.launch {
                        delay(500L)
                        runCatching {
                            meshManagerApi.createMeshPdu(bindNode.unicastAddress, ConfigCompositionDataGet())
                        }.onFailure { e ->
                            Log.e(TAG, "ConfigCompositionDataGet failed", e)
                            _connectionState.value = ConnectionState.Error("Config failed: ${e.message}")
                        }
                    }
                } else {
                    val name = pairedLight?.name ?: "Godox FH50Bi"
                    _connectionState.value = ConnectionState.Connected(name)
                }
            }
        }
    }

    override fun onDeviceDisconnecting(device: BluetoothDevice) {}

    override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) {
        Log.d(TAG, "BLE disconnected: ${device.address}, reason=$reason")
        if (isAwaitingProxyAfterProvision) {
            isAwaitingProxyAfterProvision = false
            scanForProxyAfterProvisioning()
            return
        }
        if (pendingBindNode != null) {
            // Transient disconnect while configuring -> retry proxy reconnect
            scanForProxyAfterProvisioning()
            return
        }
        if (pairedLight != null && _connectionState.value !is ConnectionState.Error) {
            _connectionState.value = ConnectionState.Disconnected
        }
    }

    // --- MeshManagerCallbacks ---

    override fun onNetworkLoaded(meshNetwork: MeshNetwork) {
        this.meshNetwork = meshNetwork
        ensurePrimaryAppKey(meshNetwork)
        Log.d(TAG, "Mesh network loaded: nodes=${meshNetwork.nodes.size}, appKeys=${meshNetwork.appKeys.size}")
    }

    override fun onNetworkUpdated(meshNetwork: MeshNetwork) {
        this.meshNetwork = meshNetwork
    }

    override fun onNetworkLoadFailed(error: String) {
        Log.e(TAG, "Mesh network load failed: $error")
        meshManagerApi.resetMeshNetwork()
    }

    override fun onNetworkImported(meshNetwork: MeshNetwork) {
        this.meshNetwork = meshNetwork
    }

    override fun onNetworkImportFailed(error: String) {}

    override fun sendProvisioningPdu(meshNode: UnprovisionedMeshNode, pdu: ByteArray) {
        gattManager.sendPdu(pdu)
    }

    override fun onMeshPduCreated(pdu: ByteArray) {
        gattManager.sendPdu(pdu)
    }

    override fun getMtu(): Int = gattManager.currentMtu.coerceAtLeast(23)

    // --- MeshProvisioningStatusCallbacks ---

    override fun onProvisioningStateChanged(
        meshNode: UnprovisionedMeshNode,
        state: ProvisioningState.States,
        data: ByteArray?,
    ) {
        Log.d(TAG, "Provisioning state: $state")
        when (state) {
            ProvisioningState.States.PROVISIONING_CAPABILITIES -> {
                val net = meshNetwork ?: return
                val provisioner = net.selectedProvisioner ?: net.provisioners.firstOrNull() ?: return
                runCatching {
                    val nextAddr = net.nextAvailableUnicastAddress(
                        meshNode.numberOfElements.coerceAtLeast(1),
                        provisioner,
                    )
                    net.assignUnicastAddress(nextAddr)
                    _connectionState.value = ConnectionState.Pairing("Provisioning light...")
                    meshManagerApi.startProvisioning(meshNode)
                }.onFailure { e ->
                    Log.e(TAG, "startProvisioning failed", e)
                    _connectionState.value = ConnectionState.Error("Provisioning error: ${e.message}")
                }
            }
            ProvisioningState.States.PROVISIONING_AUTHENTICATION_STATIC_OOB_WAITING -> {
                // Fallback if a device ever asks for static OOB (16 zero bytes)
                meshManagerApi.setProvisioningAuthentication("00000000000000000000000000000000")
            }
            else -> Unit
        }
    }

    override fun onProvisioningFailed(
        meshNode: UnprovisionedMeshNode,
        state: ProvisioningState.States,
        data: ByteArray?,
    ) {
        Log.e(TAG, "Provisioning failed at $state")
        pairingTarget = null
        pendingBindNode = null
        isAwaitingProxyAfterProvision = false
        gattManager.disconnect().enqueue()
        _connectionState.value = ConnectionState.Error("Pairing failed ($state). Reset Bluetooth on the light and retry.")
    }

    override fun onProvisioningCompleted(
        meshNode: ProvisionedMeshNode,
        state: ProvisioningState.States,
        data: ByteArray?,
    ) {
        Log.d(TAG, "Provisioning completed! unicast=0x${meshNode.unicastAddress.toString(16)}")
        pendingBindNode = meshNode
        isAwaitingProxyAfterProvision = true
        _connectionState.value = ConnectionState.Pairing("Provisioned! Switching to Proxy...")

        // Give Telink firmware 600ms (matching Godox's 500ms delay) before disconnecting PB-GATT
        // and refresh Android's GATT cache so the newly exposed 0x1828 Mesh Proxy service is discovered.
        scope.launch {
            delay(600L)
            if (gattManager.isConnected) {
                gattManager.disconnectAndRefreshCache()
            } else {
                isAwaitingProxyAfterProvision = false
                scanForProxyAfterProvisioning()
            }
        }
    }

    private fun scanForProxyAfterProvisioning() {
        val node = pendingBindNode ?: return
        val targetMac = pairingTarget?.macAddress
        val scanner = bluetoothAdapter?.bluetoothLeScanner ?: return

        stopScan()
        _connectionState.value = ConnectionState.Pairing("Waiting for light Proxy...")

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        var connected = false
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (connected) return
                val dev = result.device
                val record = result.scanRecord
                val serviceData = record?.getServiceData(
                    ParcelUuid(MeshGattManager.MESH_PROXY_SERVICE_UUID)
                ) ?: extractServiceData16(record?.bytes, 0x1828)
                val hasProxyUuid = record?.serviceUuids.orEmpty()
                    .any { it.uuid == MeshGattManager.MESH_PROXY_SERVICE_UUID }
                val matches = (targetMac != null && dev.address.equals(targetMac, ignoreCase = true) && (hasProxyUuid || serviceData != null)) ||
                    (serviceData != null && (
                        meshManagerApi.nodeIdentityMatches(node, serviceData) ||
                            meshManagerApi.networkIdMatches(serviceData)
                        ))
                if (matches) {
                    connected = true
                    stopScan()
                    connectProxyDevice(dev, pairingTarget?.name ?: "Godox FH50Bi")
                }
            }
        }

        activeScanCallback = callback
        _isScanning.value = true
        scanner.startScan(null, settings, callback)

        scanTimeoutJob = scope.launch {
            delay(15_000L)
            if (!connected) {
                stopScan()
                val fallback = targetMac?.let { runCatching { bluetoothAdapter?.getRemoteDevice(it) }.getOrNull() }
                if (fallback != null) {
                    connectProxyDevice(fallback, pairingTarget?.name ?: "Godox FH50Bi")
                } else {
                    pendingBindNode = null
                    _connectionState.value = ConnectionState.Error("Timed out waiting for light Proxy after pairing.")
                }
            }
        }
    }

    // --- MeshStatusCallbacks ---

    override fun onMeshMessageProcessed(dst: Int, meshMessage: MeshMessage) {}

    override fun onMeshMessageReceived(src: Int, meshMessage: MeshMessage) {
        when (meshMessage) {
            is ConfigCompositionDataStatus -> handleCompositionData(src, meshMessage)
            is ConfigAppKeyStatus -> handleAppKeyStatus(src, meshMessage)
            is ConfigModelAppStatus -> handleModelAppBindStatus(src, meshMessage)
            is VendorModelMessageStatus -> {
                val payload = meshMessage.accessPayload
                if (payload != null) {
                    GodoxProtocol.parseStatusPayload(payload)?.let(onStatusReport)
                }
            }
        }
    }

    private fun handleCompositionData(src: Int, status: ConfigCompositionDataStatus) {
        val node = pendingBindNode ?: return
        val net = meshNetwork ?: return
        val netKey = net.primaryNetworkKey ?: return
        val appKey = getOrCreatePrimaryAppKey(net) ?: return

        pendingBindModels.clear()
        for ((elementAddr, element) in status.elements) {
            for ((modelId, model) in element.meshModels) {
                if (model is VendorModel) {
                    pendingBindModels.addLast(elementAddr to modelId)
                    if (primaryVendorModelId == null &&
                        ((modelId ushr 16) == GodoxProtocol.COMPANY_ID_TELINK || (modelId and 0xFFFF) == GodoxProtocol.COMPANY_ID_TELINK)
                    ) {
                        primaryVendorModelId = modelId
                    }
                }
            }
        }
        if (pendingBindModels.isEmpty()) {
            pendingBindModels.addLast(node.unicastAddress to DEFAULT_TELINK_VENDOR_MODEL_ID)
        }
        if (primaryVendorModelId == null) {
            primaryVendorModelId = pendingBindModels.first().second
        }

        _connectionState.value = ConnectionState.Pairing("Adding Mesh AppKey...")
        meshManagerApi.createMeshPdu(src, ConfigAppKeyAdd(netKey, appKey))
    }

    private fun handleAppKeyStatus(src: Int, status: ConfigAppKeyStatus) {
        if (!status.isSuccessful) {
            Log.e(TAG, "ConfigAppKeyAdd failed: status=${status.statusCodeName}")
            _connectionState.value = ConnectionState.Error("AppKey rejected: ${status.statusCodeName}")
            pendingBindNode = null
            return
        }
        bindNextVendorModel(src)
    }

    private fun handleModelAppBindStatus(src: Int, status: ConfigModelAppStatus) {
        Log.d(TAG, "ModelAppBind status: model=0x${status.modelIdentifier.toString(16)} ok=${status.isSuccessful}")
        bindNextVendorModel(src)
    }

    private fun bindNextVendorModel(nodeUnicast: Int) {
        val net = meshNetwork ?: return
        val appKey = getOrCreatePrimaryAppKey(net) ?: return

        val next = pendingBindModels.removeFirstOrNull()
        if (next != null) {
            val (elementAddr, modelId) = next
            _connectionState.value = ConnectionState.Pairing("Binding Godox control model...")
            meshManagerApi.createMeshPdu(
                nodeUnicast,
                ConfigModelAppBind(elementAddr, modelId, appKey.keyIndex),
            )
            return
        }

        // All vendor models bound -> finalize pairing!
        val node = pendingBindNode ?: return
        val target = pairingTarget
        val finalLight = PairedLight(
            macAddress = target?.macAddress ?: gattManager.bluetoothDevice?.address ?: "",
            name = target?.name ?: "Godox FH50Bi",
            unicastAddress = node.unicastAddress,
            modelId = primaryVendorModelId ?: DEFAULT_TELINK_VENDOR_MODEL_ID,
        )
        pairedLight = finalLight
        pendingBindNode = null
        pairingTarget = null
        onLightPaired(finalLight)
        _connectionState.value = ConnectionState.Connected(finalLight.name)
    }

    override fun onTransactionFailed(dst: Int, hasIncompleteTimerExpired: Boolean) {
        Log.w(TAG, "Mesh transaction failed dst=0x${dst.toString(16)} timeout=$hasIncompleteTimerExpired")
    }

    override fun onUnknownPduReceived(src: Int, accessPayload: ByteArray?) {
        if (accessPayload != null && accessPayload.size >= 11) {
            // Some Telink firmwares respond with unmapped vendor status opcodes: strip 3-byte opcode
            val inner = accessPayload.copyOfRange(3, accessPayload.size)
            GodoxProtocol.parseStatusPayload(inner)?.let(onStatusReport)
        }
    }

    override fun onBlockAcknowledgementProcessed(dst: Int, message: ControlMessage) {}
    override fun onBlockAcknowledgementReceived(src: Int, message: ControlMessage) {}
    override fun onHeartbeatMessageReceived(src: Int, message: ControlMessage) {}
    override fun onMessageDecryptionFailed(meshLayer: String?, errorMessage: String?) {
        Log.w(TAG, "Mesh decryption failed ($meshLayer): $errorMessage")
    }

    // --- Helpers ---

    private fun ensureMeshReady() {
        val net = meshNetwork
        if (net == null) {
            meshManagerApi.createMeshNetwork()
        } else {
            ensurePrimaryAppKey(net)
        }
    }

    private fun ensurePrimaryAppKey(net: MeshNetwork) {
        if (net.appKeys.isEmpty()) {
            runCatching { net.addAppKey(net.createAppKey()) }
        }
    }

    private fun getOrCreatePrimaryAppKey(net: MeshNetwork): ApplicationKey? {
        ensurePrimaryAppKey(net)
        return net.appKeys.firstOrNull()
    }

    private fun formatGodoxName(rawName: String, uuid: UUID, macAddress: String): String {
        val trimmed = rawName.trim()
        val macTail = macAddress.replace(":", "").takeLast(4).uppercase()
        val hex = uuid.toString().replace("-", "").uppercase()
        return when {
            trimmed.startsWith("GD_LED", ignoreCase = true) -> "Godox FH50Bi ($macTail)"
            trimmed.isNotEmpty() -> "$trimmed ($macTail)"
            hex.contains("0048") -> "Godox FH50Bi ($macTail)"
            else -> "Godox Light ($macTail)"
        }
    }

    /** Manually parses AD Type 0x16 (Service Data - 16-bit UUID) from raw BLE advertising bytes. */
    private fun extractServiceData16(scanRecord: ByteArray?, uuid16: Int): ByteArray? {
        if (scanRecord == null) return null
        val lo = (uuid16 and 0xFF).toByte()
        val hi = ((uuid16 ushr 8) and 0xFF).toByte()
        var i = 0
        while (i < scanRecord.size) {
            val len = scanRecord[i].toInt() and 0xFF
            if (len == 0 || i + len >= scanRecord.size) break
            val type = scanRecord[i + 1].toInt() and 0xFF
            if (type == 0x16 && len >= 3 && scanRecord[i + 2] == lo && scanRecord[i + 3] == hi) {
                return scanRecord.copyOfRange(i + 4, i + 1 + len)
            }
            i += len + 1
        }
        return null
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

    companion object {
        private const val TAG = "XodogMesh"
        // Standard Telink SIG Mesh Vendor Server Model ID (Company 0x0211, Model 0x0000)
        private const val DEFAULT_TELINK_VENDOR_MODEL_ID = 0x02110000
    }
}
