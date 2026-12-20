package com.aerospeed.flight.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aerospeed.flight.MainActivity
import com.aerospeed.flight.R
import com.aerospeed.flight.data.*
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.*

/**
 * Native Android Foreground Service:
 * - Continues recording 1 Hz GPS even when screen is locked (huge battery savings on long-haul flights)
 * - Streams raw GNSS satellite constellation & C/N0 signal data (GnssStatus.Callback)
 * - Streams real Cabin Barometric Pressure Altitude (Sensor.TYPE_PRESSURE)
 * - Streams smoothed G-Force (Sensor.TYPE_ACCELEROMETER) throttled cleanly to 5 Hz for UI efficiency
 * - Hosts an isolated Jet Demo Simulator that cleanly restores GPS state when stopped
 */
class FlightTrackingService : Service(), LocationListener, SensorEventListener {

    companion object {
        const val CHANNEL_ID = "aerospeed_tracking"
        const val NOTIF_ID = 3001

        const val ACTION_START = "com.aerospeed.action.START"
        const val ACTION_START_TRACKING = "com.aerospeed.action.START_TRACKING"
        const val ACTION_UI_FOREGROUND = "com.aerospeed.action.UI_FOREGROUND"
        const val ACTION_UI_BACKGROUND = "com.aerospeed.action.UI_BACKGROUND"
        const val ACTION_RESTART_GPS = "com.aerospeed.action.RESTART_GPS"
        const val ACTION_TOGGLE_RECORD = "com.aerospeed.action.TOGGLE_RECORD"
        const val ACTION_START_SIM = "com.aerospeed.action.START_SIM"
        const val ACTION_STOP_SIM = "com.aerospeed.action.STOP_SIM"
        const val ACTION_RESET = "com.aerospeed.action.RESET"
        const val ACTION_STOP_SERVICE = "com.aerospeed.action.STOP_SERVICE"
        const val ACTION_PERMISSION_REVOKED = "com.aerospeed.action.PERMISSION_REVOKED"

        private const val IDLE_BG_STOP_MS = 15_000L
        private const val DR_START_AGE_SEC = 15L
        private const val MAX_DR_NO_ROUTE_AGE_SEC = 1_800L
        private const val MAX_DR_ROUTE_AGE_SEC = 7_200L
        private const val DR_MIN_SPEED_MS = 50.0
        private const val DR_AIRBORNE_PHASE_MIN_SPEED_MS = 25.0

        @Volatile var isServiceRunning: Boolean = false
            private set

        fun sendAction(context: Context, action: String) {
            if (action == ACTION_STOP_SERVICE && !isServiceRunning) {
                TelemetryStore.userStoppedService = true
                TelemetryStore.updateTelemetry {
                    it.copy(
                        isTrackingActive = false,
                        gpsStatusLabel = "TRACKING STOPPED"
                    )
                }
                return
            }
            if ((action == ACTION_UI_FOREGROUND ||
                    action == ACTION_UI_BACKGROUND ||
                    action == ACTION_PERMISSION_REVOKED) &&
                !isServiceRunning
            ) {
                return
            }
            val intent = Intent(context, FlightTrackingService::class.java).apply { this.action = action }
            try {
                // Start as normal service from foreground UI so Android 12-17 never throws
                // ForegroundServiceDidNotStartInTimeException when location permission is absent
                // (e.g., running Demo Sim). The service promotes itself to FGS when permitted.
                context.startService(intent)
            } catch (_: Exception) {
                val hasFine = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    hasFine &&
                    action != ACTION_UI_FOREGROUND &&
                    action != ACTION_UI_BACKGROUND &&
                    action != ACTION_STOP_SERVICE &&
                    action != ACTION_PERMISSION_REVOKED
                ) {
                    runCatching {
                        context.startForegroundService(intent)
                    }.onFailure { err ->
                        DiagnosticsLogger.log(
                            "SVC",
                            "startForegroundService failed action=$action: ${err::class.java.simpleName}: ${err.message}"
                        )
                    }
                } else {
                    DiagnosticsLogger.logThrottled(
                        "svc_start_skip",
                        10_000L,
                        "SVC",
                        "startService fallback skipped action=$action hasFine=$hasFine"
                    )
                }
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private var pressureSensor: Sensor? = null
    private var accelSensor: Sensor? = null

    @Volatile private var foregroundActive = false
    @Volatile private var isStopping = false
    private var initializedRuntime = false
    private var pressureRegistered = false
    private var accelRegistered = false
    private var locationUpdatesRegistered = false
    private var gnssRegistered = false
    private var gnssCallback: GnssStatus.Callback? = null

    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var lastAltM = Double.NaN
    private var lastAcceptedAccuracyM = Float.POSITIVE_INFINITY
    @Volatile private var lastCallbackElapsedMs = 0L
    private var lastPosElapsedMs = 0L
    private var lastAltElapsedMs = 0L
    private var lastNearestLookupMs = 0L
    private var lastDrNearestLookupMs = 0L
    private var lastProfileSampleMs = 0L
    @Volatile private var lastNotifUpdateMs = 0L

    private data class DrAnchor(
        val lat: Double,
        val lon: Double,
        val speedMs: Double,
        val trackDeg: Double,
        val elapsedMs: Long
    )
    @Volatile private var drAnchor: DrAnchor? = null

    private var userPausedRecording = false
    private var lowSpeedGroundCount = 0

    // Coherent resync guards for cabin multipath horizontal & vertical jumps
    private var jumpCandidateLat = Double.NaN
    private var jumpCandidateLon = Double.NaN
    private var jumpCandidateTimeMs = 0L
    private var jumpCandidateCount = 0

    private var altCandidateM = Double.NaN
    private var altCandidateTimeMs = 0L
    private var altCandidateCount = 0

    // Flight phase dwell debounce (prevents 1-2s VSI noise from flickering CLIMB/CRUISE/DESCENT)
    private var pendingPhase: FlightPhase? = null
    private var pendingPhaseCount = 0

    // Barometer smoothing
    private var lastPressureHpa: Float? = null
    private var lastCabinAltFt: Double? = null
    private var lastCabinTimeMs = 0L
    private var smoothedCabinVsiFpm = 0.0

    // Accelerometer smoothing (throttled UI writes to ~5 Hz to save battery!)
    private var smoothedG = 1.0f
    private var lastAccelTsNs = 0L
    private var lastGPublishMs = 0L

    // Jobs
    private var timerJob: Job? = null
    private var simJob: Job? = null
    private var idleBgStopJob: Job? = null
    private var simAppliedDefaultRoute = false
    private var preSimDepAirport: Airport? = null
    private var preSimArrAirport: Airport? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        isStopping = false
        DiagnosticsLogger.init(this)
        TelemetryStore.init(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        pressureSensor = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)
        accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        DiagnosticsLogger.log(
            "SVC",
            "onCreate barometer=${pressureSensor != null} accel=${accelSensor != null}"
        )
        TelemetryStore.updateSensors { it.copy(hasBarometer = pressureSensor != null) }

        createNotificationChannel()
    }

    private fun ensureRuntimeStarted() {
        if (initializedRuntime) {
            promoteToForegroundIfPermitted("Standby — Ready for GPS")
            return
        }
        initializedRuntime = true
        promoteToForegroundIfPermitted("Standby — Ready for GPS")
        registerPressureSensor()
        registerAccelSensor()
        startGpsAndGnss()
        startHousekeepingTimer()
    }

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    private fun stickyMode(): Int =
        if (TelemetryStore.telemetry.value.let { it.isRecording && !it.isSimulating } ||
            TelemetryStore.wasRecordingActive()
        ) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        DiagnosticsLogger.log("SVC", "onStartCommand action=${action ?: "null"} startId=$startId")
        when (action) {
            ACTION_STOP_SERVICE -> {
                stopTrackingService("action_stop")
                return START_NOT_STICKY
            }
            ACTION_PERMISSION_REVOKED -> {
                stopTrackingService("permission_revoked")
                return START_NOT_STICKY
            }
            ACTION_UI_BACKGROUND -> {
                if (!initializedRuntime || isStopping) {
                    isServiceRunning = false
                    stopSelf()
                    return START_NOT_STICKY
                }
                handleUiBackground()
                return stickyMode()
            }
            ACTION_UI_FOREGROUND -> {
                if (!initializedRuntime || isStopping) {
                    isServiceRunning = false
                    stopSelf()
                    return START_NOT_STICKY
                }
                handleUiForeground()
                return stickyMode()
            }
            ACTION_RESET -> {
                if (!initializedRuntime && TelemetryStore.userStoppedService) {
                    TelemetryStore.resetCurrentSession()
                    isServiceRunning = false
                    stopSelf()
                    return START_NOT_STICKY
                }
                ensureRuntimeStarted()
                resetSession()
                return stickyMode()
            }
        }

        if (action == null) {
            val shouldContinue = hasFineLocationPermission() &&
                !TelemetryStore.userStoppedService &&
                (TelemetryStore.telemetry.value.isRecording ||
                    TelemetryStore.wasRecordingActive() ||
                    TelemetryStore.isUiInForeground)
            if (!shouldContinue) {
                isServiceRunning = false
                stopSelf()
                return START_NOT_STICKY
            }
            ensureRuntimeStarted()
            if (TelemetryStore.isUiInForeground) {
                cancelIdleBgStop()
                registerAccelSensor()
            } else {
                scheduleIdleBgStopIfNeeded()
            }
            startGpsAndGnss()
            return stickyMode()
        }

        if (action == ACTION_START_TRACKING || action == ACTION_RESTART_GPS || action == ACTION_TOGGLE_RECORD || action == ACTION_START_SIM) {
            TelemetryStore.userStoppedService = false
        }
        if (action == ACTION_START && TelemetryStore.userStoppedService) {
            if (!initializedRuntime) {
                isServiceRunning = false
                stopSelf()
                return START_NOT_STICKY
            }
            return stickyMode()
        }

        ensureRuntimeStarted()
        when (action) {
            ACTION_START, ACTION_START_TRACKING -> {
                if (TelemetryStore.isUiInForeground) {
                    cancelIdleBgStop()
                    registerAccelSensor()
                } else {
                    scheduleIdleBgStopIfNeeded()
                }
                startGpsAndGnss()
            }
            ACTION_RESTART_GPS -> {
                if (TelemetryStore.isUiInForeground) {
                    cancelIdleBgStop()
                    registerAccelSensor()
                } else {
                    scheduleIdleBgStopIfNeeded()
                }
                restartGpsAndGnss()
            }
            ACTION_TOGGLE_RECORD -> toggleRecording()
            ACTION_START_SIM -> startSimulator()
            ACTION_STOP_SIM -> stopSimulator()
        }
        return stickyMode()
    }

    private fun handleUiForeground() {
        TelemetryStore.isUiInForeground = true
        cancelIdleBgStop()
        registerAccelSensor()
    }

    private fun handleUiBackground() {
        TelemetryStore.isUiInForeground = false
        unregisterAccelSensor()
        scheduleIdleBgStopIfNeeded()
    }

    private fun cancelIdleBgStop() {
        idleBgStopJob?.cancel()
        idleBgStopJob = null
    }

    private fun scheduleIdleBgStopIfNeeded() {
        if (isStopping || TelemetryStore.isUiInForeground) return
        val cur = TelemetryStore.telemetry.value
        val awaitingRestore = TelemetryStore.wasRecordingActive() && !TelemetryStore.prefsRestored
        if (cur.isRecording || cur.isSimulating || awaitingRestore) {
            cancelIdleBgStop()
            return
        }
        if (idleBgStopJob?.isActive == true) return
        DiagnosticsLogger.log("SVC", "Scheduling idle background stop in ${IDLE_BG_STOP_MS / 1000L}s")
        idleBgStopJob = serviceScope.launch {
            delay(IDLE_BG_STOP_MS)
            withContext(Dispatchers.Main) {
                val latest = TelemetryStore.telemetry.value
                val stillAwaitingRestore = TelemetryStore.wasRecordingActive() && !TelemetryStore.prefsRestored
                if (!isStopping && !TelemetryStore.isUiInForeground && !latest.isRecording && !latest.isSimulating && !stillAwaitingRestore) {
                    stopTrackingService("idle_background")
                }
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val cur = TelemetryStore.telemetry.value
        if (!cur.isRecording && !cur.isSimulating) {
            stopTrackingService("task_removed_idle")
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun stopTrackingService(reason: String) {
        if (isStopping) return
        isStopping = true
        isServiceRunning = false
        cancelIdleBgStop()
        if (reason == "action_stop") {
            TelemetryStore.userStoppedService = true
        }
        DiagnosticsLogger.log("SVC", "Stopping service reason=$reason")
        stopSimulator(resetAfter = false)
        drAnchor = null
        lastDrNearestLookupMs = 0L
        TelemetryStore.flushPendingPointsBlocking()
        TelemetryStore.setRecordingState(false)
        TelemetryStore.updateTelemetry {
            it.copy(
                isTrackingActive = false,
                isEstimated = false,
                estimatedAgeSec = 0L,
                lat = it.estimatedAnchorLat ?: it.lat,
                lon = it.estimatedAnchorLon ?: it.lon,
                estimatedAnchorLat = null,
                estimatedAnchorLon = null,
                hasFix = false,
                hasAltitude = false,
                isSimulating = false,
                groundSpeedMs = 0.0,
                vsiFpm = 0.0,
                flightPhase = FlightPhase.STANDBY,
                satellites = emptyList(),
                satellitesInUse = 0,
                satellitesInView = 0,
                gpsStatusLabel = if (reason == "permission_revoked") "PRECISE LOCATION NEEDED" else "TRACKING STOPPED"
            )
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        foregroundActive = false
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        DiagnosticsLogger.log("SVC", "onDestroy fg=$foregroundActive")
        isServiceRunning = false
        isStopping = true
        cancelIdleBgStop()
        stopSimulator(resetAfter = false)
        timerJob?.cancel()
        serviceScope.cancel()
        unregisterSensors()
        stopGpsAndGnss()
        TelemetryStore.updateTelemetry { it.copy(isTrackingActive = false) }
        TelemetryStore.flushPendingPointsBlocking()
        super.onDestroy()
    }

    private fun promoteToForegroundIfPermitted(initialText: String): Boolean {
        if (foregroundActive) return true
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !hasFine) {
            DiagnosticsLogger.logThrottled(
                "fgs_skip_perm",
                30_000L,
                "SVC",
                "FGS promote skipped: missing ACCESS_FINE_LOCATION"
            )
            return false
        }

        val t = TelemetryStore.telemetry.value
        val content = if (t.hasFix || t.isSimulating || (t.depAirport != null && t.arrAirport != null)) {
            NotificationFormatter.formatFlightNotification(t, System.currentTimeMillis())
        } else {
            FlightNotificationContent(
                title = "AeroSpeed Flight Telemetry",
                contentText = initialText,
                expandedText = null,
                progressPercent = null
            )
        }
        val notification = buildNotification(content)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIF_ID, notification)
            }
            foregroundActive = true
            DiagnosticsLogger.log("SVC", "Promoted to location foreground service")
            true
        } catch (e: SecurityException) {
            DiagnosticsLogger.log("SVC", "FGS promote SecurityException: ${e.message}")
            false
        } catch (e: Exception) {
            DiagnosticsLogger.log("SVC", "FGS promote failed: ${e::class.java.simpleName}: ${e.message}")
            false
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "AeroSpeed Flight Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Live GPS speed, altitude, and background flight recording"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(content: FlightNotificationContent): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleRecIntent = Intent(this, FlightTrackingService::class.java).apply {
            action = ACTION_TOGGLE_RECORD
        }
        val toggleRecPending = PendingIntent.getService(
            this,
            2,
            toggleRecIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleRecLabel = if (TelemetryStore.telemetry.value.isRecording) "Pause" else "Record"
        val stopIntent = Intent(this, FlightTrackingService::class.java).apply {
            action = ACTION_STOP_SERVICE
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_flight)
            .setContentTitle(content.title)
            .setContentText(content.contentText)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(pending)
            .addAction(0, toggleRecLabel, toggleRecPending)
            .addAction(0, "Stop Tracking", stopPending)

        if (content.progressPercent != null) {
            builder.setProgress(100, content.progressPercent.coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, false)
        }

        if (!content.expandedText.isNullOrBlank()) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(content.expandedText))
        }

        return builder.build()
    }

    private fun updateNotificationIfDue(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && (now - lastNotifUpdateMs) < 3000L) return
        lastNotifUpdateMs = now

        if (!foregroundActive) return
        val content = NotificationFormatter.formatFlightNotification(
            TelemetryStore.telemetry.value,
            System.currentTimeMillis()
        )
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildNotification(content))
        }
    }

    private fun registerPressureSensor() {
        if (pressureRegistered || isStopping) return
        pressureSensor?.let {
            if (sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)) {
                pressureRegistered = true
            }
        }
    }

    private fun registerAccelSensor() {
        if (accelRegistered || !TelemetryStore.isUiInForeground || isStopping) return
        accelSensor?.let {
            if (sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)) {
                accelRegistered = true
            }
        }
    }

    private fun unregisterAccelSensor() {
        if (!accelRegistered) return
        accelSensor?.let { sensorManager.unregisterListener(this, it) }
        accelRegistered = false
        lastAccelTsNs = 0L
    }

    private fun unregisterSensors() {
        sensorManager.unregisterListener(this)
        pressureRegistered = false
        accelRegistered = false
        lastAccelTsNs = 0L
    }

    private fun clearTrackingAnchors() {
        lastLat = Double.NaN
        lastLon = Double.NaN
        lastAltM = Double.NaN
        lastAcceptedAccuracyM = Float.POSITIVE_INFINITY
        lastCallbackElapsedMs = 0L
        lastPosElapsedMs = 0L
        lastAltElapsedMs = 0L
        jumpCandidateCount = 0
        jumpCandidateLat = Double.NaN
        jumpCandidateLon = Double.NaN
        jumpCandidateTimeMs = 0L
        altCandidateCount = 0
        altCandidateM = Double.NaN
        altCandidateTimeMs = 0L
        pendingPhase = null
        pendingPhaseCount = 0
        drAnchor = null
        lastDrNearestLookupMs = 0L
    }

    private fun computeRealGpsStatusLabel(): String {
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) return "PRECISE LOCATION NEEDED"
        val hasGpsProvider = runCatching {
            locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)
        if (!hasGpsProvider) return "NO GPS HARDWARE"
        val gpsEnabled = runCatching {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)
        return if (gpsEnabled) "SEARCHING SATELLITES" else "GPS OFF IN SETTINGS"
    }

    private fun restartGpsAndGnss() {
        DiagnosticsLogger.log("GPS", "Manual GPS/GNSS restart requested")
        stopGpsAndGnss()
        clearTrackingAnchors()
        TelemetryStore.updateTelemetry {
            it.copy(
                hasFix = false,
                isEstimated = false,
                estimatedAgeSec = 0L,
                lat = it.estimatedAnchorLat ?: it.lat,
                lon = it.estimatedAnchorLon ?: it.lon,
                estimatedAnchorLat = null,
                estimatedAnchorLon = null,
                gpsStatusLabel = "RESTARTING GPS...",
                searchStartEpochMs = System.currentTimeMillis()
            )
        }
        startGpsAndGnss()
        updateNotificationIfDue(force = true)
    }

    private fun startGpsAndGnss() {
        val wasRegistered = locationUpdatesRegistered && gnssRegistered
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            DiagnosticsLogger.logThrottled("gps_no_fine", 30_000L, "GPS", "startGpsAndGnss aborted: ACCESS_FINE_LOCATION not granted")
            TelemetryStore.updateTelemetry {
                it.copy(
                    isTrackingActive = false,
                    gpsStatusLabel = "PRECISE LOCATION NEEDED"
                )
            }
            return
        }

        val hasGpsProvider = runCatching {
            locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)

        if (!hasGpsProvider) {
            DiagnosticsLogger.log("GPS", "NO GPS HARDWARE reported by LocationManager")
            TelemetryStore.updateTelemetry {
                it.copy(
                    isTrackingActive = false,
                    gpsStatusLabel = "NO GPS HARDWARE"
                )
            }
            return
        }

        val gpsEnabled = runCatching {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)

        try {
            if (!locationUpdatesRegistered) {
                // Register even if GPS is currently toggled off so Android delivers fixes immediately once enabled
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1000L,
                    0f,
                    this,
                    Looper.getMainLooper()
                )
                locationUpdatesRegistered = true
            }

            if (!gnssRegistered) {
                val cb = object : GnssStatus.Callback() {
                    override fun onSatelliteStatusChanged(status: GnssStatus) {
                        if (TelemetryStore.telemetry.value.isSimulating) return
                        val count = status.satelliteCount
                        val sats = ArrayList<SatelliteInfo>(count)
                        var used = 0
                        for (i in 0 until count) {
                            val inUse = status.usedInFix(i)
                            if (inUse) used++
                            sats.add(
                                SatelliteInfo(
                                    svid = status.getSvid(i),
                                    constellation = mapConstellation(status.getConstellationType(i)),
                                    cn0DbHz = status.getCn0DbHz(i),
                                    elevationDeg = status.getElevationDegrees(i),
                                    azimuthDeg = status.getAzimuthDegrees(i),
                                    usedInFix = inUse
                                )
                            )
                        }
                        sats.sortWith(compareByDescending<SatelliteInfo> { it.usedInFix }.thenByDescending { it.cn0DbHz })
                        TelemetryStore.updateTelemetry {
                            it.copy(
                                satellites = sats,
                                satellitesInUse = used,
                                satellitesInView = count
                            )
                        }
                    }
                }
                val registered = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        locationManager.registerGnssStatusCallback(mainExecutor, cb)
                    } else {
                        @Suppress("DEPRECATION")
                        locationManager.registerGnssStatusCallback(cb, mainHandler)
                    }
                }.getOrDefault(false)
                if (registered) {
                    gnssCallback = cb
                    gnssRegistered = true
                }
            }

            if (!wasRegistered) {
                DiagnosticsLogger.log("GPS", "Started GPS+GNSS listeners gpsEnabled=$gpsEnabled gnss=$gnssRegistered")
            }
            val cur = TelemetryStore.telemetry.value
            if (!wasRegistered || (!cur.hasFix && !cur.isSimulating) || !cur.isTrackingActive) {
                TelemetryStore.updateTelemetry {
                    it.copy(
                        isTrackingActive = true,
                        gpsStatusLabel = if (!wasRegistered || (!it.hasFix && !it.isSimulating)) {
                            if (gpsEnabled) "SEARCHING SATELLITES" else "GPS OFF IN SETTINGS"
                        } else {
                            it.gpsStatusLabel
                        },
                        searchStartEpochMs = if (!wasRegistered) System.currentTimeMillis() else it.searchStartEpochMs
                    )
                }
            }
        } catch (e: SecurityException) {
            DiagnosticsLogger.log("GPS", "SecurityException starting GPS: ${e.message}")
            TelemetryStore.updateTelemetry {
                it.copy(
                    isTrackingActive = false,
                    gpsStatusLabel = "LOCATION DENIED"
                )
            }
        } catch (e: Exception) {
            DiagnosticsLogger.log("GPS", "Error starting GPS: ${e::class.java.simpleName}: ${e.message}")
            TelemetryStore.updateTelemetry {
                it.copy(
                    isTrackingActive = false,
                    gpsStatusLabel = "GPS INIT ERROR"
                )
            }
        }
    }

    private fun stopGpsAndGnss() {
        if (locationUpdatesRegistered) {
            runCatching { locationManager.removeUpdates(this) }
            locationUpdatesRegistered = false
        }
        if (gnssRegistered) {
            runCatching { gnssCallback?.let { locationManager.unregisterGnssStatusCallback(it) } }
            gnssCallback = null
            gnssRegistered = false
        }
    }

    private fun mapConstellation(type: Int): Constellation = when (type) {
        GnssStatus.CONSTELLATION_GPS -> Constellation.GPS
        GnssStatus.CONSTELLATION_GALILEO -> Constellation.GALILEO
        GnssStatus.CONSTELLATION_GLONASS -> Constellation.GLONASS
        GnssStatus.CONSTELLATION_BEIDOU -> Constellation.BEIDOU
        GnssStatus.CONSTELLATION_IRNSS -> Constellation.NAVIC
        GnssStatus.CONSTELLATION_QZSS -> Constellation.QZSS
        GnssStatus.CONSTELLATION_SBAS -> Constellation.SBAS
        else -> Constellation.OTHER
    }

    private fun startHousekeepingTimer() {
        timerJob?.cancel()
        timerJob = serviceScope.launch {
            var lastTickElapsedMs = SystemClock.elapsedRealtime()
            var elapsedAccumMs = 0L
            while (isActive) {
                delay(1000L)
                val nowElapsed = SystemClock.elapsedRealtime()
                val dtMs = (nowElapsed - lastTickElapsedMs).coerceAtLeast(0L)
                lastTickElapsedMs = nowElapsed
                val cur = TelemetryStore.telemetry.value
                if (cur.isRecording) {
                    elapsedAccumMs += dtMs
                    val wholeSec = elapsedAccumMs / 1000L
                    if (wholeSec > 0L) {
                        elapsedAccumMs -= wholeSec * 1000L
                        TelemetryStore.updateTelemetry {
                            if (it.isRecording) it.copy(elapsedSeconds = it.elapsedSeconds + wholeSec) else it
                        }
                    }
                } else {
                    elapsedAccumMs = 0L
                }
                if (!cur.isSimulating && cur.hasFix && lastCallbackElapsedMs > 0L) {
                    val ageSec = (nowElapsed - lastCallbackElapsedMs) / 1000L
                    val terminalLabels = setOf(
                        "GPS OFF IN SETTINGS",
                        "TRACKING STOPPED",
                        "PRECISE LOCATION NEEDED",
                        "LOCATION DENIED",
                        "NO GPS HARDWARE"
                    )
                    if (ageSec >= DR_START_AGE_SEC && cur.gpsStatusLabel !in terminalLabels) {
                        val wasEstimated = cur.isEstimated
                        var nowEstimated = false
                        val anchor = drAnchor
                        val hasRoute = cur.arrAirport != null
                        val maxDrAge = if (hasRoute) MAX_DR_ROUTE_AGE_SEC else MAX_DR_NO_ROUTE_AGE_SEC
                        val airborneEnough = anchor != null &&
                            anchor.trackDeg.isFinite() &&
                            (anchor.speedMs >= DR_MIN_SPEED_MS ||
                                (anchor.speedMs >= DR_AIRBORNE_PHASE_MIN_SPEED_MS &&
                                    cur.flightPhase in setOf(FlightPhase.CLIMB, FlightPhase.CRUISE, FlightPhase.DESCENT)))

                        if (cur.deadReckoningEnabled && cur.isTrackingActive && airborneEnough && ageSec <= maxDrAge) {
                            val dr = anchor!!
                            val dtSec = ((nowElapsed - dr.elapsedMs) / 1000.0).coerceIn(0.0, maxDrAge.toDouble())
                            val proj = AviationMath.projectDeadReckoning(
                                anchorLat = dr.lat,
                                anchorLon = dr.lon,
                                anchorTrackDeg = dr.trackDeg,
                                speedMs = dr.speedMs,
                                elapsedSec = dtSec,
                                destLat = cur.arrAirport?.lat,
                                destLon = cur.arrAirport?.lon
                            )
                            val refreshedNearest: NearestPlace? = if (nowElapsed - lastDrNearestLookupMs >= 10_000L || !wasEstimated) {
                                lastDrNearestLookupMs = nowElapsed
                                TelemetryStore.assets.findNearestPlace(proj.lat, proj.lon)
                            } else null

                            TelemetryStore.updateTelemetry { latest ->
                                if (drAnchor === anchor &&
                                    !latest.isSimulating &&
                                    latest.hasFix &&
                                    latest.isTrackingActive &&
                                    latest.deadReckoningEnabled &&
                                    (SystemClock.elapsedRealtime() - lastCallbackElapsedMs) >= DR_START_AGE_SEC * 1000L
                                ) {
                                    nowEstimated = true
                                    latest.copy(
                                        isEstimated = true,
                                        estimatedAgeSec = ageSec,
                                        estimatedAnchorLat = dr.lat,
                                        estimatedAnchorLon = dr.lon,
                                        lat = proj.lat,
                                        lon = proj.lon,
                                        trackDeg = proj.trackDeg,
                                        gpsStatusLabel = "ESTIMATED (${AviationMath.formatCompactAge(ageSec)})",
                                        nearestPlace = refreshedNearest ?: latest.nearestPlace
                                    )
                                } else {
                                    latest
                                }
                            }
                            DiagnosticsLogger.logThrottled(
                                "gps_dr",
                                60_000L,
                                "GPS",
                                "Dead reckoning active age=${ageSec}s clamped=${proj.clampedToDestination} sats=${cur.satellitesInUse}/${cur.satellitesInView}"
                            )
                        } else {
                            DiagnosticsLogger.logThrottled(
                                "gps_stale",
                                30_000L,
                                "GPS",
                                "Signal stale age=${ageSec}s sats=${cur.satellitesInUse}/${cur.satellitesInView}"
                            )
                            TelemetryStore.updateTelemetry { latest ->
                                if (latest.isEstimated) {
                                    latest.copy(
                                        isEstimated = false,
                                        estimatedAgeSec = 0L,
                                        lat = latest.estimatedAnchorLat ?: latest.lat,
                                        lon = latest.estimatedAnchorLon ?: latest.lon,
                                        estimatedAnchorLat = null,
                                        estimatedAnchorLon = null,
                                        gpsStatusLabel = "SIGNAL STALE (${ageSec}s)"
                                    )
                                } else {
                                    latest.copy(gpsStatusLabel = "SIGNAL STALE (${ageSec}s)")
                                }
                            }
                        }
                        if (wasEstimated != nowEstimated) {
                            updateNotificationIfDue(force = true)
                        }
                    }
                }
                updateNotificationIfDue()
            }
        }
    }

    private fun toggleRecording() {
        val cur = TelemetryStore.telemetry.value
        val next = !cur.isRecording
        if (next) {
            userPausedRecording = false
            lowSpeedGroundCount = 0
            cancelIdleBgStop()
            TelemetryStore.ensureActiveFlightIdAsync(cur.isSimulating) { id ->
                mainHandler.post {
                    if (id > 0L) {
                        if (!userPausedRecording && !isStopping) {
                            cancelIdleBgStop()
                            TelemetryStore.setRecordingState(true)
                            DiagnosticsLogger.log("FLIGHT", "Recording started flightId=$id isSim=${cur.isSimulating}")
                        }
                    } else {
                        DiagnosticsLogger.log("FLIGHT", "Recording start aborted: invalid flightId=$id")
                    }
                    updateNotificationIfDue(force = true)
                }
            }
        } else {
            userPausedRecording = true
            TelemetryStore.setRecordingState(false)
            TelemetryStore.flushPendingPoints()
            TelemetryStore.refreshSavedFlights()
            DiagnosticsLogger.log("FLIGHT", "Recording paused flightId=${cur.activeFlightId} pts=${cur.recordedPointCount}")
            scheduleIdleBgStopIfNeeded()
        }
        updateNotificationIfDue(force = true)
    }

    private fun resetSession(scheduleIdleStop: Boolean = true) {
        DiagnosticsLogger.log("FLIGHT", "Session reset requested prevFlightId=${TelemetryStore.telemetry.value.activeFlightId}")
        userPausedRecording = false
        lowSpeedGroundCount = 0
        clearTrackingAnchors()
        TelemetryStore.resetCurrentSession()
        if (scheduleIdleStop) {
            scheduleIdleBgStopIfNeeded()
        }
        updateNotificationIfDue(force = true)
    }

    // --- LocationListener ---
    override fun onLocationChanged(location: Location) {
        if (TelemetryStore.telemetry.value.isSimulating) return
        val nativeMslM = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && location.hasMslAltitude()) {
            location.mslAltitudeMeters
        } else null
        val vertAccM = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters else null
        val fixElapsedMs = if (location.elapsedRealtimeNanos > 0L) {
            location.elapsedRealtimeNanos / 1_000_000L
        } else {
            SystemClock.elapsedRealtime()
        }

        processPosition(
            lat = location.latitude,
            lon = location.longitude,
            wgsAltM = if (location.hasAltitude()) location.altitude else null,
            nativeMslAltM = nativeMslM,
            verticalAccuracyM = vertAccM,
            speedMs = if (location.hasSpeed()) location.speed.toDouble() else null,
            bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null,
            accuracyM = if (location.hasAccuracy()) location.accuracy else 15f,
            epochMs = if (location.time > 0) location.time else System.currentTimeMillis(),
            fixElapsedMs = fixElapsedMs,
            isSim = false
        )
    }

    @Deprecated("Required for older Android API compatibility")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER && !TelemetryStore.telemetry.value.isSimulating) {
            DiagnosticsLogger.log("GPS", "GPS_PROVIDER disabled in settings")
            drAnchor = null
            lastDrNearestLookupMs = 0L
            TelemetryStore.updateTelemetry {
                it.copy(
                    isEstimated = false,
                    estimatedAgeSec = 0L,
                    lat = it.estimatedAnchorLat ?: it.lat,
                    lon = it.estimatedAnchorLon ?: it.lon,
                    estimatedAnchorLat = null,
                    estimatedAnchorLon = null,
                    gpsStatusLabel = "GPS OFF IN SETTINGS"
                )
            }
        }
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER && !TelemetryStore.telemetry.value.isSimulating) {
            DiagnosticsLogger.log("GPS", "GPS_PROVIDER enabled in settings")
            startGpsAndGnss()
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "SEARCHING SATELLITES") }
        }
    }

    // --- SensorEventListener (Barometer + Accelerometer) ---
    override fun onSensorChanged(event: SensorEvent) {
        if (TelemetryStore.telemetry.value.isSimulating) return
        when (event.sensor.type) {
            Sensor.TYPE_PRESSURE -> {
                val hPa = event.values[0]
                if (hPa.isFinite() && hPa in 200f..1100f) {
                    val cabAltFt = AviationMath.pressureToAltitudeFeet(hPa)
                    val now = SystemClock.elapsedRealtime()
                    if (lastCabinAltFt != null && lastCabinTimeMs > 0L) {
                        val dtSec = (now - lastCabinTimeMs) / 1000.0
                        if (dtSec >= 1.5) {
                            val instVsi = ((cabAltFt - lastCabinAltFt!!) / dtSec) * 60.0
                            if (abs(instVsi) < 4000.0) {
                                smoothedCabinVsiFpm = smoothedCabinVsiFpm * 0.75 + instVsi * 0.25
                            }
                            lastCabinAltFt = cabAltFt
                            lastCabinTimeMs = now
                        }
                    } else {
                        lastCabinAltFt = cabAltFt
                        lastCabinTimeMs = now
                    }
                    lastPressureHpa = hPa
                    TelemetryStore.updateSensors {
                        it.copy(
                            hasBarometer = true,
                            cabinPressureHpa = hPa,
                            cabinAltFt = cabAltFt,
                            cabinVsiFpm = smoothedCabinVsiFpm
                        )
                    }
                }
            }

            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
                val g = sqrt(x * x + y * y + z * z) / 9.80665f
                val dt = if (lastAccelTsNs > 0L) {
                    ((event.timestamp - lastAccelTsNs) / 1e9f).coerceIn(0.005f, 0.2f)
                } else 0.05f
                lastAccelTsNs = event.timestamp
                val alpha = 1f - exp(-dt / 0.22f)
                smoothedG += alpha * (g - smoothedG)

                // Publish to SensorTelemetry StateFlow at ~5 Hz (instead of 100-200 Hz) to protect battery
                val now = SystemClock.elapsedRealtime()
                if (now - lastGPublishMs >= 200L) {
                    lastGPublishMs = now
                    TelemetryStore.updateSensors {
                        it.copy(
                            gForce = smoothedG,
                            gMin = min(it.gMin, smoothedG),
                            gMax = max(it.gMax, smoothedG)
                        )
                    }
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // --- Core Telemetry Processor ---
    private fun processPosition(
        lat: Double,
        lon: Double,
        wgsAltM: Double?,
        nativeMslAltM: Double? = null,
        verticalAccuracyM: Float? = null,
        speedMs: Double?,
        bearingDeg: Double?,
        accuracyM: Float,
        epochMs: Long,
        fixElapsedMs: Long = SystemClock.elapsedRealtime(),
        isSim: Boolean
    ) {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        if (!isSim && lastPosElapsedMs > 0L && fixElapsedMs < lastPosElapsedMs) return
        val cur = TelemetryStore.telemetry.value
        val nowWallElapsedMs = SystemClock.elapsedRealtime()
        val safeAccM = if (accuracyM.isFinite() && accuracyM >= 0f) accuracyM else 9999f
        val safeVertAccM = verticalAccuracyM?.takeIf { it.isFinite() && it >= 0f }

        // Reject severely degraded cabin multipath fixes (> 1200m) including first fix,
        // without updating lastCallbackElapsedMs, lastPosElapsedMs, or lastAltElapsedMs.
        if (!isSim && safeAccM > 1200f) {
            DiagnosticsLogger.logThrottled(
                "weak_fix",
                10_000L,
                "GPS_FILTER",
                "Rejected degraded fix hAcc=${safeAccM.roundToInt()}m"
            )
            TelemetryStore.updateTelemetry {
                it.copy(
                    gpsAccuracyM = safeAccM,
                    gpsStatusLabel = if (it.isEstimated) it.gpsStatusLabel else "WEAK GPS (±${safeAccM.roundToInt()}m)",
                    lastFixEpochMs = System.currentTimeMillis()
                )
            }
            return
        }

        // Reject physically impossible horizontal multipath teleports (> 380 m/s ≈ 738 kts)
        // for ANY positive dt (no 180s loophole). Requires 5 tight-accuracy coherent fixes to resync,
        // and never resyncs across impossible continental teleports (> 50 km beyond max aircraft reach)
        // unless recovering from a coarse initial lock (> 200m).
        if (!isSim && !lastLat.isNaN() && lastPosElapsedMs > 0L) {
            val dtSecCheck = ((fixElapsedMs - lastPosElapsedMs) / 1000.0).coerceAtLeast(0.2)
            val jumpDistM = AviationMath.haversineMeters(lastLat, lastLon, lat, lon)
            val jumpSpeedMs = jumpDistM / dtSecCheck
            val tolM = max(400.0, min(safeAccM * 2.0, 900.0))
            if (jumpSpeedMs > 380.0 && jumpDistM > tolM) {
                val maxPlausibleReachM = max(50_000.0, 380.0 * dtSecCheck * 1.5)
                val tightAcc = safeAccM <= 80f && (safeVertAccM == null || safeVertAccM <= 80f)
                val allowDistanceResync = jumpDistM <= maxPlausibleReachM || lastAcceptedAccuracyM > 200f
                if (!allowDistanceResync || !tightAcc) {
                    jumpCandidateCount = 0
                    DiagnosticsLogger.logThrottled(
                        "h_jump_drop",
                        5_000L,
                        "GPS_FILTER",
                        "Rejected H-jump dist=${jumpDistM.roundToInt()}m spd=${jumpSpeedMs.roundToInt()}m/s dt=${String.format(Locale.US, "%.1f", dtSecCheck)}s hAcc=${safeAccM.roundToInt()}m vAcc=${safeVertAccM?.roundToInt() ?: -1}m"
                    )
                    return
                }

                val coherentWithPrevCandidate = if (jumpCandidateCount > 0 && !jumpCandidateLat.isNaN()) {
                    val candDt = ((fixElapsedMs - jumpCandidateTimeMs) / 1000.0).coerceAtLeast(0.2)
                    val candDist = AviationMath.haversineMeters(jumpCandidateLat, jumpCandidateLon, lat, lon)
                    (candDist / candDt) <= 380.0
                } else false

                jumpCandidateCount = if (coherentWithPrevCandidate) jumpCandidateCount + 1 else 1
                jumpCandidateLat = lat
                jumpCandidateLon = lon
                jumpCandidateTimeMs = fixElapsedMs

                if (jumpCandidateCount < 5) {
                    DiagnosticsLogger.logThrottled(
                        "h_jump_cand",
                        5_000L,
                        "GPS_FILTER",
                        "H-jump candidate $jumpCandidateCount/5 dist=${jumpDistM.roundToInt()}m spd=${jumpSpeedMs.roundToInt()}m/s hAcc=${safeAccM.roundToInt()}m"
                    )
                    return
                }
                // 5 consecutive tight-accuracy coherent fixes: resync horizontal anchor cleanly.
                // Keep lastAltM intact unless vertical accuracy is also tight (prevents 2D ghost flips).
                DiagnosticsLogger.log(
                    "GPS_FILTER",
                    "H-anchor resynced after 5 coherent fixes dist=${jumpDistM.roundToInt()}m hAcc=${safeAccM.roundToInt()}m vAcc=${safeVertAccM?.roundToInt() ?: -1}m"
                )
                jumpCandidateCount = 0
                lastLat = Double.NaN
                lastLon = Double.NaN
                lastPosElapsedMs = 0L
                if (safeVertAccM != null && safeVertAccM <= 60f) {
                    lastAltM = Double.NaN
                    lastAltElapsedMs = 0L
                }
            } else {
                jumpCandidateCount = 0
            }
        }

        lastCallbackElapsedMs = nowWallElapsedMs

        // Geoid undulation N (m): H_msl = h_wgs84 - N (prefer Android 14+ native MSL when available)
        val geoidN = AviationMath.geoidUndulationMeters(lat, lon, TelemetryStore.assets.egm96Grid)
        val hasRawAlt = (nativeMslAltM != null && nativeMslAltM.isFinite()) || (wgsAltM != null && wgsAltM.isFinite())
        val candidateWgsAltM = if (wgsAltM != null && wgsAltM.isFinite()) wgsAltM else if (nativeMslAltM != null && nativeMslAltM.isFinite()) nativeMslAltM + geoidN else 0.0
        val candidateMslAltM = if (nativeMslAltM != null && nativeMslAltM.isFinite()) nativeMslAltM else candidateWgsAltM - geoidN

        // Reject physically impossible vertical multipath flips (> 120 m/s ≈ 23,600 fpm) using dedicated lastAltElapsedMs,
        // with a 4-fix tight-VDOP vertical resync so altitude can never permanently freeze.
        var acceptNewAlt = hasRawAlt
        var altResynced = false
        if (!isSim && acceptNewAlt && cur.hasAltitude && !lastAltM.isNaN() && lastAltElapsedMs > 0L) {
            val dtSecAlt = ((fixElapsedMs - lastAltElapsedMs) / 1000.0).coerceAtLeast(0.5)
            val dAltM = abs(candidateMslAltM - lastAltM)
            val vertSpeedMs = dAltM / dtSecAlt
            val poorVdop = safeVertAccM != null && safeVertAccM > 250f && dAltM > 150.0
            val impossibleJump = vertSpeedMs > 120.0 && dAltM > 200.0

            if (poorVdop || impossibleJump) {
                val tightVdop = safeVertAccM == null || safeVertAccM <= 60f
                if (tightVdop) {
                    val coherentAlt = if (altCandidateCount > 0 && !altCandidateM.isNaN()) {
                        val candDt = ((fixElapsedMs - altCandidateTimeMs) / 1000.0).coerceAtLeast(0.5)
                        (abs(candidateMslAltM - altCandidateM) / candDt) <= 35.0
                    } else false
                    altCandidateCount = if (coherentAlt) altCandidateCount + 1 else 1
                    altCandidateM = candidateMslAltM
                    altCandidateTimeMs = fixElapsedMs

                    if (altCandidateCount >= 4) {
                        DiagnosticsLogger.log(
                            "GPS_FILTER",
                            "V-anchor resynced after 4 tight-VDOP fixes dAlt=${dAltM.roundToInt()}m vAcc=${safeVertAccM?.roundToInt() ?: -1}m"
                        )
                        altCandidateCount = 0
                        altResynced = true
                        acceptNewAlt = true
                    } else {
                        DiagnosticsLogger.logThrottled(
                            "v_jump_drop",
                            5_000L,
                            "GPS_FILTER",
                            "Held altitude on V-spike cand=$altCandidateCount/4 dAlt=${dAltM.roundToInt()}m vSpd=${vertSpeedMs.roundToInt()}m/s vAcc=${safeVertAccM?.roundToInt() ?: -1}m"
                        )
                        acceptNewAlt = false
                    }
                } else {
                    altCandidateCount = 0
                    DiagnosticsLogger.logThrottled(
                        "v_jump_drop",
                        5_000L,
                        "GPS_FILTER",
                        "Held altitude on poor-VDOP V-spike dAlt=${dAltM.roundToInt()}m vSpd=${vertSpeedMs.roundToInt()}m/s vAcc=${safeVertAccM?.roundToInt() ?: -1}m"
                    )
                    acceptNewAlt = false
                }
            } else {
                altCandidateCount = 0
            }
        }

        val hasNewAlt = acceptNewAlt
        val finalWgsAltM = if (hasNewAlt) candidateWgsAltM else if (cur.hasAltitude) cur.wgsAltM else 0.0
        val finalMslAltM = if (hasNewAlt) candidateMslAltM else if (cur.hasAltitude) cur.mslAltM else 0.0
        val effectiveGeoidN = if (hasNewAlt) finalWgsAltM - finalMslAltM else geoidN
        val hasAltitude = hasNewAlt || cur.hasAltitude

        var computedSpeed = speedMs?.takeIf { it.isFinite() && it >= 0.0 && it <= 420.0 }
        var computedBearing = bearingDeg?.takeIf { it.isFinite() && it >= 0.0 }
        var deltaDistM = 0.0
        var newVsiFpm = cur.vsiFpm

        if (!lastLat.isNaN() && lastPosElapsedMs > 0L) {
            val dtSec = (fixElapsedMs - lastPosElapsedMs) / 1000.0
            if (dtSec >= 0.4) {
                val distM = AviationMath.haversineMeters(lastLat, lastLon, lat, lon)
                val impliedSpeed = distM / dtSec
                if (impliedSpeed <= 380.0) {
                    if (safeAccM <= 600f && distM > max(8.0, safeAccM * 0.5)) {
                        deltaDistM = distM
                    }
                    if (computedSpeed == null) {
                        computedSpeed = if (distM < max(5.0, safeAccM * 0.6)) 0.0 else impliedSpeed
                    }
                    if (computedBearing == null && distM > max(12.0, safeAccM * 0.5)) {
                        computedBearing = AviationMath.bearingDegrees(lastLat, lastLon, lat, lon)
                    }
                }
            }
        }

        if (hasNewAlt && !altResynced && !lastAltM.isNaN() && lastAltElapsedMs > 0L) {
            val dtAltSec = (fixElapsedMs - lastAltElapsedMs) / 1000.0
            if (dtAltSec >= 0.8) {
                val dAltFt = (finalMslAltM - lastAltM) * AviationMath.FT_PER_M
                val instVsi = (dAltFt / dtAltSec) * 60.0
                if (abs(instVsi) < 12000.0) {
                    newVsiFpm = newVsiFpm * 0.72 + instVsi * 0.28
                }
            }
        }

        val rawSpeed = computedSpeed ?: 0.0
        val smoothedSpeed = if (!lastLat.isNaN()) cur.groundSpeedMs * 0.3 + rawSpeed * 0.7 else rawSpeed
        val speedKts = smoothedSpeed * AviationMath.KTS_PER_MS

        if (!isSim) {
            if (speedKts < 40.0) {
                lowSpeedGroundCount++
                if (lowSpeedGroundCount >= 30) {
                    userPausedRecording = false
                }
            } else {
                lowSpeedGroundCount = 0
            }
        }

        // Slowly smoothed ground speed for stable ETA (prevents wild ETA jumps during climb/turbulence)
        val etaSpeed = when {
            speedKts < 60.0 -> 0.0
            cur.smoothedEtaSpeedMs < 30.0 -> smoothedSpeed
            else -> cur.smoothedEtaSpeedMs * 0.92 + smoothedSpeed * 0.08
        }

        val finalTrack = if (computedBearing != null && smoothedSpeed > 1.5) computedBearing else cur.trackDeg
        val nearestAirport = TelemetryStore.assets.findNearestAirport(lat, lon)
        val rawPhase = AviationMath.detectFlightPhase(
            hasFix = true,
            isSimulating = isSim,
            speedKts = speedKts,
            mslAltFt = finalMslAltM * AviationMath.FT_PER_M,
            vsiFpm = newVsiFpm,
            depAirport = cur.depAirport,
            arrAirport = cur.arrAirport,
            lat = lat,
            lon = lon,
            currentPhase = cur.flightPhase,
            nearestAirport = nearestAirport
        )
        val phase = if (cur.flightPhase == FlightPhase.STANDBY || rawPhase == cur.flightPhase || isSim) {
            pendingPhase = null
            pendingPhaseCount = 0
            rawPhase
        } else {
            if (pendingPhase == rawPhase) {
                pendingPhaseCount++
            } else {
                pendingPhase = rawPhase
                pendingPhaseCount = 1
            }
            val requiredDwell = if (rawPhase == FlightPhase.TAKEOFF) 2 else 4
            if (pendingPhaseCount >= requiredDwell) {
                pendingPhase = null
                pendingPhaseCount = 0
                rawPhase
            } else {
                cur.flightPhase
            }
        }

        // Auto-start recording when airborne (> 75 kts) unless user explicitly paused mid-flight
        val isRecording = cur.isRecording
        if (!isRecording && !isSim && !userPausedRecording && speedKts > 75.0) {
            val capturedSpeedKts = speedKts.roundToInt()
            TelemetryStore.ensureActiveFlightIdAsync(false) { id ->
                mainHandler.post {
                    if (id > 0L && !userPausedRecording && !isStopping && !TelemetryStore.telemetry.value.isSimulating) {
                        cancelIdleBgStop()
                        TelemetryStore.setRecordingState(true)
                        DiagnosticsLogger.log("FLIGHT", "Auto-started recording (>75 kts) flightId=$id spd=${capturedSpeedKts}kts")
                        updateNotificationIfDue(force = true)
                    }
                }
            }
        }

        val altSource: String? = when {
            !hasAltitude -> null
            isSim -> "SIM"
            !hasNewAlt -> "HELD"
            nativeMslAltM != null && nativeMslAltM.isFinite() -> "MSL_NATIVE"
            else -> "WGS84_EGM96"
        }
        val satSnapshot = TelemetryStore.telemetry.value

        val trackPoint = TrackPoint(
            lat = lat,
            lon = lon,
            mslAltM = finalMslAltM,
            wgsAltM = finalWgsAltM,
            speedMs = smoothedSpeed,
            headingDeg = finalTrack ?: 0.0,
            pressureHpa = lastPressureHpa,
            timestampMs = epochMs,
            hAccM = accuracyM.takeIf { it.isFinite() && it >= 0f },
            vAccM = safeVertAccM,
            satsUsed = satSnapshot.satellitesInUse,
            satsInView = satSnapshot.satellitesInView,
            flightPhase = phase.name,
            altSource = altSource
        )

        val shouldAddProfile = nowWallElapsedMs - lastProfileSampleMs >= 2000L || lastProfileSampleMs == 0L
        if (shouldAddProfile) {
            lastProfileSampleMs = nowWallElapsedMs
        }

        // Periodic nearest city/airport lookup (every 5s to keep CPU light)
        val refreshedNearest: NearestPlace? = if (nowWallElapsedMs - lastNearestLookupMs >= 5000L || cur.nearestPlace == null) {
            lastNearestLookupMs = nowWallElapsedMs
            TelemetryStore.assets.findNearestPlace(lat, lon)
        } else null

        lastLat = lat
        lastLon = lon
        lastPosElapsedMs = fixElapsedMs
        lastAcceptedAccuracyM = safeAccM
        if (hasNewAlt) {
            lastAltM = finalMslAltM
            lastAltElapsedMs = fixElapsedMs
        }

        val statusLabel = when {
            isSim -> "SIMULATOR ACTIVE"
            safeAccM > 400f -> "WEAK GPS (±${safeAccM.roundToInt()}m)"
            else -> "GPS LOCKED (±${safeAccM.roundToInt()}m)"
        }
        val instMach = smoothedSpeed / AviationMath.isaAtmosphere(if (hasAltitude) finalMslAltM else 0.0).first
        val resolvedAltLabel = when (altSource) {
            "MSL_NATIVE" -> "MSL NATIVE"
            else -> "EGM96"
        }

        drAnchor = if (!isSim && finalTrack != null && smoothedSpeed.isFinite()) {
            DrAnchor(lat, lon, smoothedSpeed, finalTrack, nowWallElapsedMs)
        } else null
        lastDrNearestLookupMs = 0L

        TelemetryStore.updateTelemetry {
            val updatedDist = if (isRecording) it.totalDistanceM + deltaDistM else it.totalDistanceM
            val updatedCount = if (isRecording) it.recordedPointCount + 1 else it.recordedPointCount
            val updatedTrail = appendDecimated(it.liveTrail, trackPoint, 900)
            val updatedProfiles = if (shouldAddProfile) {
                appendDecimated(it.profileSamples, ProfileSample(epochMs, finalMslAltM, smoothedSpeed), 240)
            } else {
                it.profileSamples
            }
            val updatedMaxAlt = if (hasAltitude) {
                if (it.hasMaxAlt) max(it.maxAltM, finalMslAltM) else finalMslAltM
            } else it.maxAltM
            it.copy(
                hasFix = true,
                hasAltitude = hasAltitude,
                isEstimated = false,
                estimatedAgeSec = 0L,
                estimatedAnchorLat = null,
                estimatedAnchorLon = null,
                isRecording = isRecording,
                gpsStatusLabel = statusLabel,
                gpsAccuracyM = safeAccM,
                lastFixEpochMs = System.currentTimeMillis(),
                lat = lat,
                lon = lon,
                groundSpeedMs = smoothedSpeed,
                smoothedEtaSpeedMs = etaSpeed,
                maxSpeedMs = max(it.maxSpeedMs, smoothedSpeed),
                maxMach = max(it.maxMach, instMach),
                wgsAltM = finalWgsAltM,
                mslAltM = finalMslAltM,
                geoidOffsetM = effectiveGeoidN,
                altSourceLabel = resolvedAltLabel,
                maxAltM = updatedMaxAlt,
                hasMaxAlt = hasAltitude || it.hasMaxAlt,
                vsiFpm = newVsiFpm,
                trackDeg = finalTrack,
                flightPhase = phase,
                totalDistanceM = updatedDist,
                recordedPointCount = updatedCount,
                liveTrail = updatedTrail,
                profileSamples = updatedProfiles,
                nearestPlace = refreshedNearest ?: it.nearestPlace
            )
        }
        if (isRecording) {
            TelemetryStore.queueRecordedPoint(trackPoint)
        }
        updateNotificationIfDue(force = cur.isEstimated)
    }

    /**
     * Dynamically halves sample density when capacity is reached so liveTrail and profileSamples
     * retain the entire flight from takeoff to landing within a fixed memory cap.
     */
    private fun <T> appendDecimated(existing: List<T>, item: T, maxSize: Int): List<T> {
        if (existing.size < maxSize) return existing + item
        val out = ArrayList<T>((maxSize / 2) + 2)
        for (i in existing.indices step 2) {
            out.add(existing[i])
        }
        out.add(item)
        return out
    }

    // --- Realistic Built-in Jet Demo Simulator ---
    private fun startSimulator() {
        cancelIdleBgStop()
        stopSimulator(resetAfter = false)
        drAnchor = null
        lastDrNearestLookupMs = 0L
        // Flush any existing real flight safely first so we never destroy user's recorded data!
        TelemetryStore.flushPendingPoints()
        resetSession(scheduleIdleStop = false)
        DiagnosticsLogger.log("SIM", "Demo simulator started")

        val cur = TelemetryStore.telemetry.value
        preSimDepAirport = cur.depAirport
        preSimArrAirport = cur.arrAirport
        val dep = cur.depAirport ?: TelemetryStore.assets.findAirportByCode("DEL")
        val arr = cur.arrAirport ?: TelemetryStore.assets.findAirportByCode("DXB")
        if (cur.depAirport == null || cur.arrAirport == null) {
            simAppliedDefaultRoute = true
            if (dep != null && arr != null) {
                TelemetryStore.setSimRoute(dep, arr)
            }
        } else {
            simAppliedDefaultRoute = false
        }

        val arc = if (dep != null && arr != null) {
            AviationMath.greatCircleArc(dep.lat, dep.lon, arr.lat, arr.lon, 360)
        } else {
            AviationMath.greatCircleArc(28.5562, 77.1000, 25.2532, 55.3657, 360)
        }

        val simFlightReady = CompletableDeferred<Long>()
        TelemetryStore.ensureActiveFlightIdAsync(isSimulated = true) { id ->
            simFlightReady.complete(id)
        }
        TelemetryStore.updateSensors { it.copy(hasBarometer = true) }
        TelemetryStore.updateTelemetry {
            it.copy(
                isSimulating = true,
                isRecording = true,
                satellites = generateSimulatedSatellites(),
                satellitesInUse = 11,
                satellitesInView = 15
            )
        }
        updateNotificationIfDue(force = true)

        simJob = serviceScope.launch {
            withTimeoutOrNull(5_000L) { simFlightReady.await() }
            if (!isActive) return@launch
            var idx = 0
            var simAltM = 300.0
            var simSpeedKts = 160.0
            var cabinAltFt = 1000.0

            while (isActive) {
                if (idx >= arc.size - 1) idx = 0
                val (lat1, lon1) = arc[idx]
                val (lat2, lon2) = arc[min(idx + 1, arc.size - 1)]
                val heading = AviationMath.bearingDegrees(lat1, lon1, lat2, lon2)
                val progress = idx.toDouble() / (arc.size - 1)

                when {
                    progress < 0.14 -> {
                        simAltM = min(11278.0, simAltM + 220.0)
                        simSpeedKts = min(485.0, simSpeedKts + 9.0)
                        cabinAltFt = min(6800.0, cabinAltFt + 140.0)
                    }
                    progress > 0.86 -> {
                        simAltM = max(220.0, simAltM - 210.0)
                        simSpeedKts = max(155.0, simSpeedKts - 7.0)
                        cabinAltFt = max(400.0, cabinAltFt - 130.0)
                    }
                    else -> {
                        simAltM = 11278.0 + (Math.random() - 0.5) * 14.0
                        simSpeedKts = 485.0 + (Math.random() - 0.5) * 8.0
                        cabinAltFt = 6800.0 + (Math.random() - 0.5) * 20.0
                    }
                }

                // Simulated cabin pressure from simulated cabin altitude
                val simPressureHpa = (1013.25 * (1.0 - (cabinAltFt / AviationMath.FT_PER_M) / 44330.77).pow(5.25588)).toFloat()
                val simCabinVsiFpm = if (progress < 0.14) 420.0 else if (progress > 0.86) -360.0 else 0.0
                val geoidN = AviationMath.geoidUndulationMeters(lat1, lon1, TelemetryStore.assets.egm96Grid)
                val wgsAlt = simAltM + geoidN
                val spdMs = simSpeedKts / AviationMath.KTS_PER_MS
                val nowEpoch = System.currentTimeMillis()
                val nowElapsed = SystemClock.elapsedRealtime()

                withContext(Dispatchers.Main) {
                    if (!isActive || !TelemetryStore.telemetry.value.isSimulating) return@withContext
                    lastPressureHpa = simPressureHpa
                    TelemetryStore.updateSensors {
                        it.copy(
                            hasBarometer = true,
                            cabinPressureHpa = simPressureHpa,
                            cabinAltFt = cabinAltFt,
                            cabinVsiFpm = simCabinVsiFpm
                        )
                    }
                    processPosition(
                        lat = lat1,
                        lon = lon1,
                        wgsAltM = wgsAlt,
                        speedMs = spdMs,
                        bearingDeg = heading,
                        accuracyM = 3.6f,
                        epochMs = nowEpoch,
                        fixElapsedMs = nowElapsed,
                        isSim = true
                    )
                }
                idx++
                delay(1000L)
            }
        }
    }

    private fun stopSimulator(resetAfter: Boolean = true) {
        val wasRunning = simJob != null
        simJob?.cancel()
        simJob = null
        if (resetAfter) {
            TelemetryStore.updateTelemetry { it.copy(isSimulating = false) }
        }
        if (wasRunning && resetAfter) {
            TelemetryStore.flushPendingPoints()
        }
        if (wasRunning) {
            DiagnosticsLogger.log("SIM", "Demo simulator stopped resetAfter=$resetAfter")
        }
        if (resetAfter) {
            resetSession()
            lastPressureHpa = null
            lastCabinAltFt = null
            lastCabinTimeMs = 0L
            smoothedCabinVsiFpm = 0.0
            if (simAppliedDefaultRoute) {
                TelemetryStore.setSimRoute(preSimDepAirport, preSimArrAirport)
                simAppliedDefaultRoute = false
            }
            preSimDepAirport = null
            preSimArrAirport = null
            val realStatus = computeRealGpsStatusLabel()
            TelemetryStore.updateSensors {
                it.copy(
                    hasBarometer = (pressureSensor != null),
                    cabinPressureHpa = null,
                    cabinAltFt = null,
                    cabinVsiFpm = 0.0
                )
            }
            TelemetryStore.updateTelemetry {
                it.copy(
                    isSimulating = false,
                    isEstimated = false,
                    estimatedAgeSec = 0L,
                    estimatedAnchorLat = null,
                    estimatedAnchorLon = null,
                    isTrackingActive = locationUpdatesRegistered,
                    hasFix = false,
                    hasAltitude = false,
                    groundSpeedMs = 0.0,
                    wgsAltM = 0.0,
                    mslAltM = 0.0,
                    trackDeg = null,
                    nearestPlace = null,
                    gpsStatusLabel = realStatus,
                    satellites = emptyList(),
                    satellitesInUse = 0,
                    satellitesInView = 0,
                    flightPhase = FlightPhase.STANDBY
                )
            }
            updateNotificationIfDue(force = true)
            scheduleIdleBgStopIfNeeded()
        }
    }

    private fun generateSimulatedSatellites(): List<SatelliteInfo> = listOf(
        SatelliteInfo(12, Constellation.GPS, 42f, 68f, 35f, true),
        SatelliteInfo(19, Constellation.GPS, 38f, 52f, 125f, true),
        SatelliteInfo(24, Constellation.GPS, 34f, 31f, 210f, true),
        SatelliteInfo(31, Constellation.GPS, 29f, 22f, 315f, true),
        SatelliteInfo(4, Constellation.GALILEO, 40f, 74f, 195f, true),
        SatelliteInfo(11, Constellation.GALILEO, 36f, 45f, 280f, true),
        SatelliteInfo(27, Constellation.GALILEO, 24f, 18f, 72f, false),
        SatelliteInfo(68, Constellation.GLONASS, 35f, 58f, 350f, true),
        SatelliteInfo(75, Constellation.GLONASS, 31f, 39f, 92f, true),
        SatelliteInfo(209, Constellation.BEIDOU, 39f, 62f, 155f, true),
        SatelliteInfo(216, Constellation.BEIDOU, 33f, 28f, 245f, true),
        SatelliteInfo(5, Constellation.NAVIC, 41f, 66f, 168f, true),
        SatelliteInfo(9, Constellation.NAVIC, 22f, 14f, 140f, false),
        SatelliteInfo(193, Constellation.QZSS, 26f, 19f, 110f, false),
        SatelliteInfo(8, Constellation.GPS, 17f, 9f, 295f, false)
    )
}
