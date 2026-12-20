package com.xodog.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xodog.app.ui.XodogScreen
import com.xodog.app.ui.XodogViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: XodogViewModel by viewModels()

    private val blePermissions = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
    )

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val granted = blePermissions.all { result[it] == true || hasPermission(it) }
        viewModel.onPermissionsChanged(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialGranted = hasAllBlePermissions()
        viewModel.onPermissionsChanged(initialGranted)
        if (!initialGranted) {
            permissionLauncher.launch(blePermissions)
        }

        val studioColors = darkColorScheme(
            primary = Color(0xFFFFB74D),
            onPrimary = Color(0xFF101319),
            background = Color(0xFF0F1115),
            surface = Color(0xFF171C24),
            onBackground = Color(0xFFF3F6FA),
            onSurface = Color(0xFFF3F6FA),
        )

        setContent {
            MaterialTheme(colorScheme = studioColors) {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current

                // Foreground-only Bluetooth lifecycle: disconnect immediately on ON_STOP
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> {
                                viewModel.onPermissionsChanged(hasAllBlePermissions())
                                viewModel.onForeground()
                            }
                            Lifecycle.Event.ON_STOP -> {
                                viewModel.onBackground()
                            }
                            else -> Unit
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                XodogScreen(
                    state = state,
                    onRequestPermissions = { permissionLauncher.launch(blePermissions) },
                    onTogglePower = viewModel::togglePower,
                    onBrightnessChange = viewModel::setBrightness,
                    onCctChange = viewModel::setCct,
                    onApplyPreset = viewModel::applyPreset,
                    onSavePreset = viewModel::saveCurrentAsPreset,
                    onDeletePreset = viewModel::deletePreset,
                    onStartPairingScan = viewModel::startPairingScan,
                    onStopScan = viewModel::stopScan,
                    onPairDevice = viewModel::pairDevice,
                    onReconnect = viewModel::reconnect,
                    onUnpair = viewModel::unpair,
                )
            }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasAllBlePermissions(): Boolean = blePermissions.all(::hasPermission)
}
