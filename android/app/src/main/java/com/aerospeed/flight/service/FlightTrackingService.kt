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
        const val ACTION_TOGGLE_RECORD = "com.aerospeed.action.TOGGLE_RECORD"
        const val ACTION_START_SIM = "com.aerospeed.action.START_SIM"
        const val ACTION_STOP_SIM = "com.aerospeed.action.STOP_SIM"
        const val ACTION_RESET = "com.aerospeed.action.RESET"
        const val ACTION_STOP_SERVICE = "com.aerospeed.action.STOP_SERVICE"

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, FlightTrackingService::class.java).apply { this.action = action }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                // Fallback if Android 14+ blocks background FGS start; try normal startService if app is foreground
                runCatching { context.startService(intent) }
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var locationManager: LocationManager
    private lateinit var sensorManager: SensorManager
    private var pressureSensor: Sensor? = null
    private var accelSensor: Sensor? = null

    private var locationUpdatesRegistered = false
    private var gnssRegistered = false
    private var gnssCallback: GnssStatus.Callback? = null

    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var lastAltM = Double.NaN
    private var lastFixElapsedMs = 0L
    private var lastNearestLookupMs = 0L
    private var lastProfileSampleMs = 0L
    private var lastNotifUpdateMs = 0L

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

    override fun onCreate() {
        super.onCreate()
        TelemetryStore.init(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        pressureSensor = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)
        accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        TelemetryStore.updateTelemetry { it.copy(hasBarometer = pressureSensor != null) }

        createNotificationChannel()
        if (!startForegroundCompat(buildNotification("Standby — Ready for GPS"))) {
            // On Android 14+, starting a location FGS without location permission or from background fails.
            // Stop cleanly instead of crashing with SecurityException / ForegroundServiceDidNotStartInTimeException.
            stopSelf()
            return
        }
        registerSensors()
        startGpsAndGnss()
        startHousekeepingTimer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startGpsAndGnss()
            ACTION_TOGGLE_RECORD -> toggleRecording()
            ACTION_START_SIM -> startSimulator()
            ACTION_STOP_SIM -> stopSimulator()
            ACTION_RESET -> resetSession()
            ACTION_STOP_SERVICE -> {
                TelemetryStore.flushPendingPoints()
                stopSelf()
                return START_NOT_STICKY
            }
            null -> {
                // OS restarted service after process death; ensure GPS is attached if permitted
                startGpsAndGnss()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopSimulator(resetAfter = false)
        timerJob?.cancel()
        serviceScope.cancel()
        unregisterSensors()
        stopGpsAndGnss()
        TelemetryStore.flushPendingPoints()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (hasFine || hasCoarse) {
                    startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                    true
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    // Android 14+ forbids calling startForeground() without the declared foregroundServiceType
                    // and forbids FOREGROUND_SERVICE_TYPE_LOCATION without location permission.
                    TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "LOCATION PERMISSION NEEDED") }
                    false
                } else {
                    startForeground(NOTIF_ID, notification)
                    true
                }
            } else {
                startForeground(NOTIF_ID, notification)
                true
            }
        } catch (_: Exception) {
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "LOCATION PERMISSION NEEDED") }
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

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("AeroSpeed Flight Telemetry")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pending)
            .build()
    }

    private fun updateNotificationIfDue(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastNotifUpdateMs) < 3000L) return
        lastNotifUpdateMs = now

        val t = TelemetryStore.telemetry.value
        val text = if (t.hasFix || t.isSimulating) {
            val spd = AviationMath.formatSpeed(t.groundSpeedMs, t.speedUnit, t.activeAltM)
            val (altStr, altU) = AviationMath.formatAltitude(t.activeAltM, t.altUnit, t.hasAltitude)
            val rec = if (t.isRecording) "● REC • " else ""
            val sim = if (t.isSimulating) "[SIM] " else ""
            "$sim$rec$spd ${t.speedUnit.label} • $altStr $altU • ${t.flightPhase.label}"
        } else {
            "Searching satellites (${t.satellitesInUse}/${t.satellitesInView} sats)"
        }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIF_ID, buildNotification(text))
        }
    }

    private fun registerSensors() {
        pressureSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
        accelSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    private fun unregisterSensors() {
        sensorManager.unregisterListener(this)
    }

    private fun startGpsAndGnss() {
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "PRECISE LOCATION NEEDED") }
            return
        }

        val hasGpsProvider = runCatching {
            locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)

        if (!hasGpsProvider) {
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "NO GPS HARDWARE") }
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
                gnssCallback = cb
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        locationManager.registerGnssStatusCallback(mainExecutor, cb)
                    } else {
                        @Suppress("DEPRECATION")
                        locationManager.registerGnssStatusCallback(cb, mainHandler)
                    }
                    gnssRegistered = true
                }
            }

            TelemetryStore.updateTelemetry {
                it.copy(
                    gpsStatusLabel = if (gpsEnabled) "SEARCHING SATELLITES" else "GPS OFF IN SETTINGS",
                    searchStartEpochMs = System.currentTimeMillis()
                )
            }
        } catch (e: SecurityException) {
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "LOCATION DENIED") }
        } catch (e: Exception) {
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "GPS INIT ERROR") }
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
            while (isActive) {
                delay(1000L)
                val cur = TelemetryStore.telemetry.value
                if (cur.isRecording) {
                    TelemetryStore.updateTelemetry { it.copy(elapsedSeconds = it.elapsedSeconds + 1L) }
                }
                if (!cur.isSimulating && cur.hasFix && lastFixElapsedMs > 0L) {
                    val ageSec = (SystemClock.elapsedRealtime() - lastFixElapsedMs) / 1000L
                    if (ageSec >= 15L) {
                        TelemetryStore.updateTelemetry {
                            it.copy(gpsStatusLabel = "SIGNAL STALE (${ageSec}s)")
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
            TelemetryStore.ensureActiveFlightId(cur.isSimulating)
            TelemetryStore.updateTelemetry { it.copy(isRecording = true) }
        } else {
            TelemetryStore.updateTelemetry { it.copy(isRecording = false) }
            TelemetryStore.flushPendingPoints()
        }
        updateNotificationIfDue(force = true)
    }

    private fun resetSession() {
        lastLat = Double.NaN
        lastLon = Double.NaN
        lastAltM = Double.NaN
        lastFixElapsedMs = 0L
        TelemetryStore.resetCurrentSession()
        updateNotificationIfDue(force = true)
    }

    // --- LocationListener ---
    override fun onLocationChanged(location: Location) {
        if (TelemetryStore.telemetry.value.isSimulating) return
        processPosition(
            lat = location.latitude,
            lon = location.longitude,
            wgsAltM = if (location.hasAltitude()) location.altitude else null,
            speedMs = if (location.hasSpeed()) location.speed.toDouble() else null,
            bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null,
            accuracyM = if (location.hasAccuracy()) location.accuracy else 15f,
            epochMs = if (location.time > 0) location.time else System.currentTimeMillis(),
            isSim = false
        )
    }

    @Deprecated("Required for older Android API compatibility")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER && !TelemetryStore.telemetry.value.isSimulating) {
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "GPS OFF IN SETTINGS") }
        }
    }

    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER && !TelemetryStore.telemetry.value.isSimulating) {
            startGpsAndGnss()
            TelemetryStore.updateTelemetry { it.copy(gpsStatusLabel = "SEARCHING SATELLITES") }
        }
    }

    // --- SensorEventListener (Barometer + Accelerometer) ---
    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_PRESSURE -> {
                val hPa = event.values[0]
                if (hPa in 200f..1100f) {
                    val cabAltFt = AviationMath.pressureToAltitudeFeet(hPa)
                    val now = System.currentTimeMillis()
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
                    TelemetryStore.updateTelemetry {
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
                val g = sqrt(x * x + y * y + z * z) / 9.80665f
                val dt = if (lastAccelTsNs > 0L) {
                    ((event.timestamp - lastAccelTsNs) / 1e9f).coerceIn(0.005f, 0.2f)
                } else 0.05f
                lastAccelTsNs = event.timestamp
                val alpha = 1f - exp(-dt / 0.22f)
                smoothedG += alpha * (g - smoothedG)

                // Publish to StateFlow at ~5 Hz (instead of 100-200 Hz) to protect battery
                val now = System.currentTimeMillis()
                if (now - lastGPublishMs >= 200L) {
                    lastGPublishMs = now
                    TelemetryStore.updateTelemetry {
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
        speedMs: Double?,
        bearingDeg: Double?,
        accuracyM: Float,
        epochMs: Long,
        isSim: Boolean
    ) {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        val cur = TelemetryStore.telemetry.value
        val nowElapsedMs = SystemClock.elapsedRealtime()

        // Reject severely degraded cabin multipath fixes once locked (> 1200m),
        // while keeping status honest instead of freezing into SIGNAL STALE.
        if (!isSim && cur.hasFix && accuracyM > 1200f) {
            lastFixElapsedMs = nowElapsedMs
            TelemetryStore.updateTelemetry {
                it.copy(
                    gpsAccuracyM = accuracyM,
                    gpsStatusLabel = "WEAK GPS (±${accuracyM.roundToInt()}m)",
                    lastFixEpochMs = System.currentTimeMillis()
                )
            }
            return
        }

        // Geoid undulation N (m): H_msl = h_wgs84 - N
        val geoidN = AviationMath.geoidUndulationMeters(lat, lon, TelemetryStore.assets.egm96Grid)
        val hasNewAlt = wgsAltM != null && wgsAltM.isFinite()
        val finalWgsAltM = if (hasNewAlt) wgsAltM!! else if (cur.hasAltitude) cur.wgsAltM else 0.0
        val finalMslAltM = if (hasNewAlt) finalWgsAltM - geoidN else if (cur.hasAltitude) cur.mslAltM else 0.0
        val hasAltitude = hasNewAlt || cur.hasAltitude

        var computedSpeed = speedMs?.takeIf { it.isFinite() && it >= 0.0 && it <= 420.0 }
        var computedBearing = bearingDeg?.takeIf { it.isFinite() && it >= 0.0 }
        var deltaDistM = 0.0
        var newVsiFpm = cur.vsiFpm

        if (!lastLat.isNaN() && lastFixElapsedMs > 0L) {
            val dtSec = (nowElapsedMs - lastFixElapsedMs) / 1000.0
            if (dtSec >= 0.4) {
                val distM = AviationMath.haversineMeters(lastLat, lastLon, lat, lon)
                val impliedSpeed = distM / dtSec
                if (impliedSpeed <= 380.0) {
                    if (accuracyM <= 600f && distM > max(8.0, accuracyM * 0.5)) {
                        deltaDistM = distM
                    }
                    if (computedSpeed == null) {
                        computedSpeed = if (distM < max(5.0, accuracyM * 0.6)) 0.0 else impliedSpeed
                    }
                    if (computedBearing == null && distM > max(12.0, accuracyM * 0.5)) {
                        computedBearing = AviationMath.bearingDegrees(lastLat, lastLon, lat, lon)
                    }
                }
                if (hasNewAlt && !lastAltM.isNaN() && dtSec >= 0.8) {
                    val dAltFt = (finalMslAltM - lastAltM) * AviationMath.FT_PER_M
                    val instVsi = (dAltFt / dtSec) * 60.0
                    if (abs(instVsi) < 12000.0) {
                        newVsiFpm = newVsiFpm * 0.72 + instVsi * 0.28
                    }
                }
            }
        }

        val rawSpeed = computedSpeed ?: 0.0
        val smoothedSpeed = if (!lastLat.isNaN()) cur.groundSpeedMs * 0.3 + rawSpeed * 0.7 else rawSpeed
        val speedKts = smoothedSpeed * AviationMath.KTS_PER_MS

        // Slowly smoothed ground speed for stable ETA (prevents wild ETA jumps during climb/turbulence)
        val etaSpeed = when {
            speedKts < 60.0 -> 0.0
            cur.smoothedEtaSpeedMs < 30.0 -> smoothedSpeed
            else -> cur.smoothedEtaSpeedMs * 0.92 + smoothedSpeed * 0.08
        }

        val finalTrack = if (computedBearing != null && smoothedSpeed > 1.5) computedBearing else cur.trackDeg
        val phase = AviationMath.detectFlightPhase(
            hasFix = true,
            isSimulating = isSim,
            speedKts = speedKts,
            mslAltFt = finalMslAltM * AviationMath.FT_PER_M,
            vsiFpm = newVsiFpm,
            depAirport = cur.depAirport,
            arrAirport = cur.arrAirport,
            lat = lat,
            lon = lon
        )

        // Auto-start recording when airborne (> 75 kts) so passengers never lose a flight
        var isRecording = cur.isRecording
        if (!isRecording && !isSim && speedKts > 75.0) {
            TelemetryStore.ensureActiveFlightId(false)
            isRecording = true
        }

        val trackPoint = TrackPoint(
            lat = lat,
            lon = lon,
            mslAltM = finalMslAltM,
            wgsAltM = finalWgsAltM,
            speedMs = smoothedSpeed,
            headingDeg = finalTrack ?: 0.0,
            pressureHpa = lastPressureHpa,
            timestampMs = epochMs
        )

        val newTrail = (cur.liveTrail + trackPoint).takeLast(900)
        val newProfiles = if (epochMs - lastProfileSampleMs >= 2000L) {
            lastProfileSampleMs = epochMs
            (cur.profileSamples + ProfileSample(epochMs, finalMslAltM, smoothedSpeed)).takeLast(240)
        } else cur.profileSamples

        // Periodic nearest city/airport lookup (every 5s to keep CPU light)
        val nearest = if (epochMs - lastNearestLookupMs >= 5000L || cur.nearestPlace == null) {
            lastNearestLookupMs = epochMs
            TelemetryStore.assets.findNearestPlace(lat, lon)
        } else cur.nearestPlace

        val newDist = if (isRecording) cur.totalDistanceM + deltaDistM else cur.totalDistanceM
        val newRecCount = if (isRecording) cur.recordedPointCount + 1 else cur.recordedPointCount
        if (isRecording) {
            TelemetryStore.queueRecordedPoint(trackPoint)
        }

        lastLat = lat
        lastLon = lon
        if (hasNewAlt) lastAltM = finalMslAltM
        lastFixElapsedMs = nowElapsedMs

        val statusLabel = when {
            isSim -> "SIMULATOR ACTIVE"
            accuracyM > 400f -> "WEAK GPS (±${accuracyM.roundToInt()}m)"
            else -> "GPS LOCKED (±${accuracyM.roundToInt()}m)"
        }

        TelemetryStore.updateTelemetry {
            it.copy(
                hasFix = true,
                hasAltitude = hasAltitude,
                isRecording = isRecording,
                gpsStatusLabel = statusLabel,
                gpsAccuracyM = accuracyM,
                lastFixEpochMs = System.currentTimeMillis(),
                lat = lat,
                lon = lon,
                groundSpeedMs = smoothedSpeed,
                smoothedEtaSpeedMs = etaSpeed,
                maxSpeedMs = max(it.maxSpeedMs, smoothedSpeed),
                wgsAltM = finalWgsAltM,
                mslAltM = finalMslAltM,
                geoidOffsetM = geoidN,
                maxAltM = if (hasAltitude) max(it.maxAltM, finalMslAltM) else it.maxAltM,
                vsiFpm = newVsiFpm,
                trackDeg = finalTrack,
                flightPhase = phase,
                totalDistanceM = newDist,
                recordedPointCount = newRecCount,
                liveTrail = newTrail,
                profileSamples = newProfiles,
                nearestPlace = nearest
            )
        }
        updateNotificationIfDue()
    }

    // --- Realistic Built-in Jet Demo Simulator ---
    private fun startSimulator() {
        stopSimulator(resetAfter = false)
        // Flush any existing real flight safely first so we never destroy user's recorded data!
        TelemetryStore.flushPendingPoints()
        resetSession()

        val cur = TelemetryStore.telemetry.value
        val dep = cur.depAirport ?: TelemetryStore.assets.findAirportByCode("DEL")
        val arr = cur.arrAirport ?: TelemetryStore.assets.findAirportByCode("DXB")
        if (dep != null && arr != null) {
            TelemetryStore.setRoute(dep, arr)
        }

        val arc = if (dep != null && arr != null) {
            AviationMath.greatCircleArc(dep.lat, dep.lon, arr.lat, arr.lon, 360)
        } else {
            AviationMath.greatCircleArc(28.5562, 77.1000, 25.2532, 55.3657, 360)
        }

        TelemetryStore.ensureActiveFlightId(isSimulated = true)
        TelemetryStore.updateTelemetry {
            it.copy(
                isSimulating = true,
                isRecording = true,
                hasBarometer = true,
                satellites = generateSimulatedSatellites(),
                satellitesInUse = 11,
                satellitesInView = 15
            )
        }
        updateNotificationIfDue(force = true)

        simJob = serviceScope.launch {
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
                lastPressureHpa = simPressureHpa
                TelemetryStore.updateTelemetry {
                    it.copy(
                        cabinPressureHpa = simPressureHpa,
                        cabinAltFt = cabinAltFt,
                        cabinVsiFpm = if (progress < 0.14) 420.0 else if (progress > 0.86) -360.0 else 0.0
                    )
                }

                val geoidN = AviationMath.geoidUndulationMeters(lat1, lon1, TelemetryStore.assets.egm96Grid)
                processPosition(
                    lat = lat1,
                    lon = lon1,
                    wgsAltM = simAltM + geoidN,
                    speedMs = simSpeedKts / AviationMath.KTS_PER_MS,
                    bearingDeg = heading,
                    accuracyM = 3.6f,
                    epochMs = System.currentTimeMillis(),
                    isSim = true
                )
                idx++
                delay(1000L)
            }
        }
    }

    private fun stopSimulator(resetAfter: Boolean = true) {
        simJob?.cancel()
        simJob = null
        TelemetryStore.flushPendingPoints()
        if (resetAfter) {
            resetSession()
            TelemetryStore.updateTelemetry {
                it.copy(
                    isSimulating = false,
                    hasFix = false,
                    hasAltitude = false,
                    gpsStatusLabel = "SEARCHING SATELLITES",
                    satellites = emptyList(),
                    satellitesInUse = 0,
                    satellitesInView = 0,
                    flightPhase = FlightPhase.STANDBY
                )
            }
            updateNotificationIfDue(force = true)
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
