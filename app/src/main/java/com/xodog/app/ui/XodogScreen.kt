package com.xodog.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SettingsBluetooth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xodog.app.ble.ConnectionState
import com.xodog.app.ble.ScannedMeshDevice
import com.xodog.app.data.LightPreset
import com.xodog.app.protocol.GodoxProtocol

private val BgDark = Color(0xFF0F1115)
private val CardDark = Color(0xFF171C24)
private val BorderSubtle = Color(0xFF262E3B)
private val TextPrimary = Color(0xFFF3F6FA)
private val TextSecondary = Color(0xFF9AA4B2)

/** Maps 2800K (warm tungsten amber) -> 6500K (cool daylight white-blue). */
fun kelvinToColor(kelvin: Int): Color {
    val t = ((kelvin - GodoxProtocol.FH50BI_MIN_CCT).toFloat() /
        (GodoxProtocol.FH50BI_MAX_CCT - GodoxProtocol.FH50BI_MIN_CCT).toFloat()).coerceIn(0f, 1f)
    return if (t < 0.5f) {
        lerp(Color(0xFFFFA54F), Color(0xFFFFF1D6), t * 2f)
    } else {
        lerp(Color(0xFFFFF1D6), Color(0xFFD6EAFF), (t - 0.5f) * 2f)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XodogScreen(
    state: XodogUiState,
    onRequestPermissions: () -> Unit,
    onTogglePower: () -> Unit,
    onBrightnessChange: (Int) -> Unit,
    onCctChange: (Int) -> Unit,
    onApplyPreset: (LightPreset) -> Unit,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (String) -> Unit,
    onStartPairingScan: () -> Unit,
    onStopScan: () -> Unit,
    onPairDevice: (ScannedMeshDevice) -> Unit,
    onReconnect: () -> Unit,
    onUnpair: (Boolean) -> Unit,
) {
    var showPairSheet by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }

    val cctColor by animateColorAsState(
        targetValue = kelvinToColor(state.cctKelvin),
        label = "cctColor",
    )
    val isConnected = state.connectionState is ConnectionState.Connected
    val controlsEnabled = isConnected

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = BgDark,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            // Top bar: brand + live connection status chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "XODOG",
                        color = TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                    )
                    Text(
                        text = state.pairedLight?.name ?: "Godox FH50Bi Controller",
                        color = TextSecondary,
                        fontSize = 12.sp,
                    )
                }

                ConnectionPill(
                    connectionState = state.connectionState,
                    hasPermissions = state.hasBlePermissions,
                    onClick = {
                        if (!state.hasBlePermissions) {
                            onRequestPermissions()
                        } else if (state.connectionState is ConnectionState.Disconnected) {
                            onReconnect()
                        } else {
                            showPairSheet = true
                        }
                    },
                    onLongAction = { showPairSheet = true },
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Permission / Pairing callout banner if not ready
            if (!state.hasBlePermissions) {
                ActionBanner(
                    title = "Bluetooth permission needed",
                    subtitle = "Xodog uses Bluetooth only (zero internet, zero location, zero background tracking).",
                    buttonLabel = "Grant Bluetooth",
                    onClick = onRequestPermissions,
                )
                Spacer(modifier = Modifier.height(16.dp))
            } else if (state.pairedLight == null || state.connectionState is ConnectionState.Error) {
                val msg = (state.connectionState as? ConnectionState.Error)?.message
                    ?: "Reset Bluetooth on your FH50Bi, then pair it once to create a private offline link."
                ActionBanner(
                    title = if (state.pairedLight == null) "Pair your FH50Bi" else "Connection issue",
                    subtitle = msg,
                    buttonLabel = "Pair / Setup",
                    onClick = { showPairSheet = true },
                )
                Spacer(modifier = Modifier.height(16.dp))
            } else if (state.connectionState is ConnectionState.Disconnected) {
                ActionBanner(
                    title = "Light disconnected",
                    subtitle = "Make sure your FH50Bi is powered on and nearby.",
                    buttonLabel = "Reconnect",
                    onClick = onReconnect,
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Big Power Toggle Card
            PowerCard(
                isOn = state.isPowerOn,
                enabled = controlsEnabled,
                cctColor = cctColor,
                brightness = state.brightness,
                cctKelvin = state.cctKelvin,
                onToggle = onTogglePower,
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Two Rotary Knobs matching the physical FH50Bi DIM & CCT knobs
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderSubtle),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RotaryKnob(
                        label = "DIM",
                        valueText = "${state.brightness}%",
                        value = state.brightness,
                        minValue = GodoxProtocol.MIN_BRIGHTNESS,
                        maxValue = GodoxProtocol.MAX_BRIGHTNESS,
                        step = 1,
                        accentColor = Color(0xFFFFC15E),
                        enabled = controlsEnabled,
                        onValueChange = onBrightnessChange,
                    )

                    RotaryKnob(
                        label = "CCT",
                        valueText = "${state.cctKelvin}K",
                        value = state.cctKelvin,
                        minValue = GodoxProtocol.FH50BI_MIN_CCT,
                        maxValue = GodoxProtocol.FH50BI_MAX_CCT,
                        step = GodoxProtocol.FH50BI_CCT_STEP,
                        accentColor = cctColor,
                        enabled = controlsEnabled,
                        onValueChange = onCctChange,
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Presets Header + Save Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "PRESETS",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                )
                FilledTonalButton(
                    onClick = { showSavePresetDialog = true },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color(0xFF222A38),
                        contentColor = TextPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save Current", fontSize = 13.sp)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Presets List
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.presets.forEach { preset ->
                    PresetRow(
                        preset = preset,
                        isActive = state.activePresetId == preset.id,
                        enabled = controlsEnabled,
                        onApply = { onApplyPreset(preset) },
                        onDelete = { onDeletePreset(preset.id) },
                    )
                }
                if (state.presets.isEmpty()) {
                    Text(
                        text = "No presets yet. Dial in your light and tap Save Current.",
                        color = TextSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Footer: Light setup / unpair button + privacy reassurance
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Offline · Disconnects in background",
                    color = Color(0xFF637083),
                    fontSize = 11.sp,
                )
                TextButton(onClick = { showPairSheet = true }) {
                    Icon(
                        imageVector = Icons.Rounded.SettingsBluetooth,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = TextSecondary,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Light Setup", color = TextSecondary, fontSize = 12.sp)
                }
            }
        }
    }

    // Save Preset Dialog
    if (showSavePresetDialog) {
        SavePresetDialog(
            brightness = state.brightness,
            cctKelvin = state.cctKelvin,
            onDismiss = { showSavePresetDialog = false },
            onSave = { name ->
                onSavePreset(name)
                showSavePresetDialog = false
            },
        )
    }

    // Pairing & Device Management Sheet
    if (showPairSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                onStopScan()
                showPairSheet = false
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color(0xFF151922),
            contentColor = TextPrimary,
        ) {
            PairingSheetContent(
                state = state,
                onStartScan = onStartPairingScan,
                onStopScan = onStopScan,
                onPairDevice = onPairDevice,
                onReconnect = {
                    onReconnect()
                    showPairSheet = false
                },
                onUnpair = { resetHw ->
                    onUnpair(resetHw)
                },
                onClose = {
                    onStopScan()
                    showPairSheet = false
                },
            )
        }
    }
}

@Composable
private fun ConnectionPill(
    connectionState: ConnectionState,
    hasPermissions: Boolean,
    onClick: () -> Unit,
    onLongAction: () -> Unit,
) {
    val (dotColor, label, spinning) = when {
        !hasPermissions -> Triple(Color(0xFFEF5350), "No BT Perm", false)
        connectionState is ConnectionState.Connected -> Triple(Color(0xFF4ADE80), "Connected", false)
        connectionState is ConnectionState.Connecting -> Triple(Color(0xFFFBBF24), "Connecting", true)
        connectionState is ConnectionState.Scanning -> Triple(Color(0xFFFBBF24), "Searching", true)
        connectionState is ConnectionState.Pairing -> Triple(Color(0xFF60A5FA), "Pairing", true)
        connectionState is ConnectionState.BluetoothOff -> Triple(Color(0xFFEF5350), "BT Off", false)
        connectionState is ConnectionState.Error -> Triple(Color(0xFFEF5350), "Error", false)
        connectionState is ConnectionState.Unpaired -> Triple(Color(0xFF94A3B8), "Pair Light", false)
        else -> Triple(Color(0xFF94A3B8), "Reconnect", false)
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = CardDark,
        border = BorderStroke(1.dp, BorderSubtle),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (spinning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 2.dp,
                    color = dotColor,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun ActionBanner(
    title: String,
    subtitle: String,
    buttonLabel: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF1D2433),
        border = BorderStroke(1.dp, Color(0xFF334155)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Spacer(modifier = Modifier.height(2.dp))
                Text(subtitle, color = TextSecondary, fontSize = 12.sp, lineHeight = 16.sp)
            }
            Spacer(modifier = Modifier.width(12.dp))
            Button(
                onClick = onClick,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(buttonLabel, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun PowerCard(
    isOn: Boolean,
    enabled: Boolean,
    cctColor: Color,
    brightness: Int,
    cctKelvin: Int,
    onToggle: () -> Unit,
) {
    val activeGlow = if (isOn && enabled) {
        cctColor.copy(alpha = 0.12f + 0.14f * (brightness / 100f))
    } else {
        Color.Transparent
    }
    val borderColor = if (isOn && enabled) cctColor.copy(alpha = 0.55f) else BorderSubtle

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(enabled = enabled, onClick = onToggle),
        shape = RoundedCornerShape(24.dp),
        color = CardDark,
        border = BorderStroke(1.5.dp, borderColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(activeGlow, Color.Transparent),
                    ),
                )
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(
                                if (isOn && enabled) cctColor else Color(0xFF232A36),
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = "Power",
                            tint = if (isOn && enabled) Color(0xFF101319) else TextSecondary,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Column {
                        Text(
                            text = if (isOn) "LIGHT ON" else "LIGHT OFF",
                            color = if (enabled) TextPrimary else TextSecondary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        )
                        Text(
                            text = "${brightness}%  ·  ${cctKelvin}K",
                            color = TextSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }

                Text(
                    text = if (isOn) "Tap to Turn Off" else "Tap to Turn On",
                    color = if (enabled) TextSecondary else Color(0xFF4B5563),
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun PresetRow(
    preset: LightPreset,
    isActive: Boolean,
    enabled: Boolean,
    onApply: () -> Unit,
    onDelete: () -> Unit,
) {
    val swatch = kelvinToColor(preset.cctKelvin)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onApply),
        shape = RoundedCornerShape(16.dp),
        color = if (isActive) Color(0xFF222A39) else CardDark,
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) swatch.copy(alpha = 0.75f) else BorderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(swatch)
                    .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preset.name,
                    color = if (enabled) TextPrimary else TextSecondary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "DIM ${preset.brightness}%   ·   CCT ${preset.cctKelvin}K",
                    color = TextSecondary,
                    fontSize = 12.sp,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete preset",
                    tint = Color(0xFF707D91),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun SavePresetDialog(
    brightness: Int,
    cctKelvin: Int,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A202B),
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = { Text("Save Preset") },
        text = {
            Column {
                Text("Saves DIM ${brightness}% · CCT ${cctKelvin}K", fontSize = 13.sp)
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text("e.g. Desk Key, Warm Night") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun PairingSheetContent(
    state: XodogUiState,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onPairDevice: (ScannedMeshDevice) -> Unit,
    onReconnect: () -> Unit,
    onUnpair: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
    ) {
        Text(
            text = "FH50Bi Light Setup",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))

        if (state.connectionState is ConnectionState.Pairing) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1F293B))
                    .padding(16.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Spacer(modifier = Modifier.width(14.dp))
                Text(state.connectionState.step, color = TextPrimary, fontSize = 14.sp)
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (state.pairedLight != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderSubtle),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("Paired Light", color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(state.pairedLight.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "MAC ${state.pairedLight.macAddress}  ·  Addr 0x${state.pairedLight.unicastAddress.toString(16).uppercase()}",
                        color = TextSecondary,
                        fontSize = 12.sp,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onReconnect, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reconnect", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { onUnpair(true) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Unpair & Reset", fontSize = 12.sp, color = Color(0xFFF87171))
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = BorderSubtle)
            Spacer(modifier = Modifier.height(14.dp))
        }

        Text(
            text = "To pair a fresh light: turn on your FH50Bi, reset Bluetooth on the light (until the BT icon blinks), then tap Scan.",
            color = TextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = if (state.isScanning) onStopScan else onStartScan,
                enabled = state.hasBlePermissions && state.connectionState !is ConnectionState.Pairing,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = if (state.isScanning) Icons.AutoMirrored.Rounded.BluetoothSearching else Icons.Rounded.Bluetooth,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (state.isScanning) "Stop Scan" else "Scan for Unpaired Light")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (state.scannedDevices.isEmpty()) {
            Text(
                text = if (state.isScanning) {
                    "Listening for Godox Bluetooth Mesh beacons..."
                } else {
                    "No unpaired lights shown yet."
                },
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.scannedDevices, key = { it.macAddress }) { dev ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onPairDevice(dev) },
                        shape = RoundedCornerShape(14.dp),
                        color = CardDark,
                        border = BorderStroke(1.dp, BorderSubtle),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dev.name, color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text("${dev.macAddress}  ·  ${dev.rssi} dBm", color = TextSecondary, fontSize = 12.sp)
                            }
                            Text("Pair", color = Color(0xFF60A5FA), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        if (state.connectionState is ConnectionState.Connected) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
                Text("Done")
            }
        }
    }
}
