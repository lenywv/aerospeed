package com.aerospeed.flight

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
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
    private var locationPermanentlyDenied by mutableStateOf(false)
    private var hasNotificationPermission by mutableStateOf(true)
    private var notificationPermanentlyDenied by mutableStateOf(false)
    private var notificationBannerDismissed by mutableStateOf(false)
    private var sentStartInCurrentOnStart = false
    private var lastLoggedPermSnapshot: String? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        TelemetryStore.markLocationPermissionRequested()
        hasLocationPermission = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            hasFineLocationPermission()
        updateLocationPermanentlyDenied()
        logPermissionState("loc_perm_result")
        if (hasLocationPermission) {
            TelemetryStore.userStoppedService = false
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_START)
            sentStartInCurrentOnStart = true
            maybeRequestNotificationPermission()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        TelemetryStore.markNotificationPermissionRequested()
        hasNotificationPermission = granted || hasNotificationPermissionGranted()
        updateNotificationPermanentlyDenied()
        logPermissionState("notif_perm_result")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        DiagnosticsLogger.init(applicationContext)
        TelemetryStore.init(applicationContext)

        hasLocationPermission = hasFineLocationPermission()
        hasNotificationPermission = hasNotificationPermissionGranted()
        updateLocationPermanentlyDenied()
        updateNotificationPermanentlyDenied()
        logPermissionState("onCreate")

        if (savedInstanceState == null) {
            if (!hasLocationPermission) {
                if (!locationPermanentlyDenied) {
                    requestLocationPermissions()
                }
            } else {
                maybeRequestNotificationPermission()
            }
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
                    locationPermanentlyDenied = locationPermanentlyDenied,
                    showNotificationSettingsBanner = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !hasNotificationPermission &&
                        notificationPermanentlyDenied &&
                        !notificationBannerDismissed,
                    onRequestLocationPermission = {
                        if (locationPermanentlyDenied) openAppSettings() else requestLocationPermissions()
                    },
                    onOpenAppSettings = { openAppSettings() },
                    onDismissNotificationBanner = { notificationBannerDismissed = true }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        TelemetryStore.isUiInForeground = true
        sentStartInCurrentOnStart = false
        val fineGranted = hasFineLocationPermission()
        val newlyGrantedFine = fineGranted && !hasLocationPermission
        hasLocationPermission = fineGranted
        if (!fineGranted &&
            FlightTrackingService.isServiceRunning &&
            !TelemetryStore.telemetry.value.isSimulating
        ) {
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_PERMISSION_REVOKED)
        } else if (newlyGrantedFine) {
            TelemetryStore.userStoppedService = false
            maybeRequestNotificationPermission()
        }
        if (FlightTrackingService.isServiceRunning) {
            if (!fineGranted && !TelemetryStore.telemetry.value.isSimulating) {
                FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_PERMISSION_REVOKED)
            } else {
                FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_UI_FOREGROUND)
            }
        } else if (fineGranted && !TelemetryStore.userStoppedService) {
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_START)
            sentStartInCurrentOnStart = true
        }
    }

    override fun onResume() {
        super.onResume()
        val fineGranted = hasFineLocationPermission()
        val newlyGrantedFine = fineGranted && !hasLocationPermission
        hasLocationPermission = fineGranted
        hasNotificationPermission = hasNotificationPermissionGranted()
        updateLocationPermanentlyDenied()
        updateNotificationPermanentlyDenied()
        logPermissionState("onResume", onlyOnChange = true)
        if (!fineGranted &&
            FlightTrackingService.isServiceRunning &&
            !TelemetryStore.telemetry.value.isSimulating
        ) {
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_PERMISSION_REVOKED)
        } else if (newlyGrantedFine) {
            TelemetryStore.userStoppedService = false
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_START)
            sentStartInCurrentOnStart = true
            maybeRequestNotificationPermission()
        } else if (fineGranted &&
            !TelemetryStore.userStoppedService &&
            !FlightTrackingService.isServiceRunning &&
            !sentStartInCurrentOnStart
        ) {
            FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_START)
            sentStartInCurrentOnStart = true
        }
    }

    override fun onStop() {
        sentStartInCurrentOnStart = false
        if (!isChangingConfigurations) {
            TelemetryStore.isUiInForeground = false
            if (FlightTrackingService.isServiceRunning) {
                FlightTrackingService.sendAction(this, FlightTrackingService.ACTION_UI_BACKGROUND)
            }
        }
        super.onStop()
    }

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermissionGranted(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    private fun updateLocationPermanentlyDenied() {
        locationPermanentlyDenied = !hasLocationPermission &&
            TelemetryStore.wasLocationPermissionRequested() &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun updateNotificationPermanentlyDenied() {
        notificationPermanentlyDenied = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            !hasNotificationPermission &&
                TelemetryStore.wasNotificationPermissionRequested() &&
                !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            false
        }
    }

    private fun logPermissionState(source: String, onlyOnChange: Boolean = false) {
        val fine = hasFineLocationPermission()
        val coarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val notif = hasNotificationPermissionGranted()
        val snapshot = "fine=$fine coarse=$coarse notif=$notif"
        if (!onlyOnChange || snapshot != lastLoggedPermSnapshot) {
            lastLoggedPermSnapshot = snapshot
            DiagnosticsLogger.log("PERM", "$source $snapshot")
        }
    }

    private fun requestLocationPermissions() {
        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (hasNotificationPermissionGranted()) return
        if (TelemetryStore.wasNotificationPermissionRequested()) return
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }.onFailure { err ->
            DiagnosticsLogger.log("PERM", "Failed to open app settings: ${err.message}")
        }
    }
}
