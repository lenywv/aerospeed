package com.aerospeed.flight

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import com.aerospeed.flight.service.DiagnosticsLogger
import com.aerospeed.flight.service.FlightTrackingService
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.screens.AeroSpeedRoot
import com.aerospeed.flight.ui.theme.AeroSpeedTheme

class MainActivity : ComponentActivity() {

    private var hasLocationPermission by mutableStateOf(false)
    private var lastLoggedPermSnapshot: String? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasLocationPermission = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        logPermissionState("perm_result")
        if (hasLocationPermission) {
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_START)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DiagnosticsLogger.init(applicationContext)
        TelemetryStore.init(applicationContext)

        hasLocationPermission = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        logPermissionState("onCreate")

        if (hasLocationPermission) {
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_START)
        } else {
            requestNeededPermissions()
        }

        setContent {
            val telemetry by TelemetryStore.telemetry.collectAsState()

            // Manage Wake Lock flag & optional OLED Dimmed Battery Saver
            LaunchedEffect(telemetry.keepScreenOn, telemetry.hudOpen, telemetry.batterySaverDim) {
                if (telemetry.keepScreenOn || telemetry.hudOpen) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                val lp = window.attributes
                lp.screenBrightness = when {
                    telemetry.hudOpen -> 1.0f // Bright for crisp window reflection
                    telemetry.batterySaverDim -> 0.08f
                    else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                window.attributes = lp
            }

            AeroSpeedTheme(themeMode = telemetry.cockpitTheme) {
                AeroSpeedRoot(
                    telemetry = telemetry,
                    hasLocationPermission = hasLocationPermission,
                    onRequestLocationPermission = { requestNeededPermissions() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        hasLocationPermission = fineGranted
        logPermissionState("onResume", onlyOnChange = true)
        if (fineGranted) {
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_START)
        }
    }

    private fun logPermissionState(source: String, onlyOnChange: Boolean = false) {
        val fine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val bg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else true
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else true
        val snapshot = "fine=$fine coarse=$coarse bg=$bg notif=$notif"
        if (!onlyOnChange || snapshot != lastLoggedPermSnapshot) {
            lastLoggedPermSnapshot = snapshot
            DiagnosticsLogger.log("PERM", "$source $snapshot")
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }
}
