package com.aerospeed.flight.service

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import com.aerospeed.flight.data.*
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Central state coordinator shared by FlightTrackingService (background foreground service)
 * and Compose UI screens. Uses throttled SQLite batching so flight tracks are crash-safe.
 */
object TelemetryStore {
    private const val PREFS_NAME = "aerospeed_prefs_v3"
    private const val KEY_LAST_RESET_MS = "last_explicit_reset_ms"
    private const val KEY_WAS_RECORDING = "was_recording_active"
    private const val KEY_LOC_PERM_REQUESTED = "loc_permission_requested"
    private const val KEY_NOTIF_PERM_REQUESTED = "notif_permission_requested"
    private const val KEY_DEAD_RECKONING = "dead_reckoning_enabled"
    private const val RESUME_WINDOW_MS = 30L * 60_000L

    private val scopeErrorHandler = CoroutineExceptionHandler { _, throwable ->
        DiagnosticsLogger.log("STORE", "Unhandled IO error: ${throwable::class.java.simpleName}: ${throwable.message}")
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + scopeErrorHandler)

    lateinit var assets: AssetRepository
        private set
    lateinit var maps: MapDownloadManager
        private set
    lateinit var db: FlightDatabase
        private set
    private lateinit var prefs: SharedPreferences

    @Volatile private var initialized = false
    @Volatile var isUiInForeground: Boolean = false
    @Volatile var userStoppedService: Boolean = false
    @Volatile var prefsRestored: Boolean = false
        private set

    private val prefLock = Any()
    private val userModifiedPrefs = mutableSetOf<String>()

    private val _assetsReady = MutableStateFlow(false)
    val assetsReady: StateFlow<Boolean> = _assetsReady.asStateFlow()

    private val _telemetry = MutableStateFlow(TelemetryState())
    val telemetry: StateFlow<TelemetryState> = _telemetry.asStateFlow()

    private val _sensors = MutableStateFlow(SensorTelemetry())
    val sensors: StateFlow<SensorTelemetry> = _sensors.asStateFlow()

    private val _mapUiState = MutableStateFlow(MapUiState())
    val mapUiState: StateFlow<MapUiState> = _mapUiState.asStateFlow()

    private val _savedFlights = MutableStateFlow<List<FlightRecord>>(emptyList())
    val savedFlights: StateFlow<List<FlightRecord>> = _savedFlights.asStateFlow()

    private val _viewingSavedFlight = MutableStateFlow<SavedFlightTrack?>(null)
    val viewingSavedFlight: StateFlow<SavedFlightTrack?> = _viewingSavedFlight.asStateFlow()

    // Pending DB batch flushed periodically on a single-threaded FIFO executor
    private val pendingDbPoints = mutableListOf<TrackPoint>()
    private val dbExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AeroSpeed-DB").apply { isDaemon = true }
    }
    private val creatingActiveFlight = AtomicBoolean(false)
    private var lastDbFlushMs = 0L
    private var lastSavedFlightsRefreshMs = 0L

    fun init(appContext: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val ctx = appContext.applicationContext
            prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            assets = AssetRepository(ctx)
            maps = MapDownloadManager(ctx, assets)
            db = FlightDatabase(ctx)
            initialized = true

            scope.launch {
                assets.loadAll()
                _assetsReady.value = true
                restorePreferences()
                refreshSavedFlights()
            }
            // Decouple tile directory scanning so it never delays assets/preferences/auto-resume
            scope.launch {
                maps.refreshStatus()
            }
        }
    }

    private fun restorePreferences() {
        try {
            val speedUnit = runCatching {
                SpeedUnit.valueOf(prefs.getString("speed_unit", SpeedUnit.KTS.name) ?: SpeedUnit.KTS.name)
            }.getOrDefault(SpeedUnit.KTS)
            val altUnit = runCatching {
                AltUnit.valueOf(prefs.getString("alt_unit", AltUnit.FT.name) ?: AltUnit.FT.name)
            }.getOrDefault(AltUnit.FT)
            val theme = runCatching {
                CockpitTheme.valueOf(prefs.getString("theme", CockpitTheme.GLASS_CYAN.name) ?: CockpitTheme.GLASS_CYAN.name)
            }.getOrDefault(CockpitTheme.GLASS_CYAN)
            val useMsl = prefs.getBoolean("use_msl", true)
            val keepScreen = prefs.getBoolean("keep_screen", true)
            val deadReckoning = prefs.getBoolean(KEY_DEAD_RECKONING, true)
            val dep = assets.findAirportByCode(prefs.getString("dep_code", null))
            val arr = assets.findAirportByCode(prefs.getString("arr_code", null))
            val arc = if (dep != null && arr != null && dep.code != arr.code) {
                AviationMath.greatCircleArc(dep.lat, dep.lon, arr.lat, arr.lon, 96)
            } else {
                emptyList()
            }

            synchronized(prefLock) {
                val modified = userModifiedPrefs.toSet()
                val applyRoute = "dep_code" !in modified && "arr_code" !in modified
                _telemetry.update {
                    it.copy(
                        speedUnit = if ("speed_unit" !in modified) speedUnit else it.speedUnit,
                        altUnit = if ("alt_unit" !in modified) altUnit else it.altUnit,
                        cockpitTheme = if ("theme" !in modified) theme else it.cockpitTheme,
                        useMslCorrection = if ("use_msl" !in modified) useMsl else it.useMslCorrection,
                        keepScreenOn = if ("keep_screen" !in modified) keepScreen else it.keepScreenOn,
                        deadReckoningEnabled = if ("dead_reckoning" !in modified) deadReckoning else it.deadReckoningEnabled,
                        depAirport = if (applyRoute) dep else it.depAirport,
                        arrAirport = if (applyRoute) arr else it.arrAirport,
                        routeArc = if (applyRoute) arc else it.routeArc
                    )
                }
            }

            // If the app crashed or was manually restarted while actively recording (not paused/reset),
            // restore the in-progress flight so live stats, trail, and SQLite log continue seamlessly.
            synchronized(this) {
                val cur = _telemetry.value
                if (cur.activeFlightId != null || cur.isSimulating) return
                if (!prefs.getBoolean(KEY_WAS_RECORDING, false)) return

                val minEndMs = maxOf(
                    System.currentTimeMillis() - RESUME_WINDOW_MS,
                    prefs.getLong(KEY_LAST_RESET_MS, 0L)
                )
                val resumable = runCatching {
                    db.findResumableFlight(dep?.code, arr?.code, minEndMs)
                }.getOrNull()
                if (resumable != null && resumable.pointCount > 0) {
                    DiagnosticsLogger.log(
                        "FLIGHT",
                        "Auto-resumed flightId=${resumable.id} pts=${resumable.pointCount} elapsed=${resumable.elapsedSeconds}s (startup)"
                    )
                    val recentPoints = runCatching { db.getRecentTrackPoints(resumable.id, 900) }.getOrDefault(emptyList())
                    val profile = recentPoints
                        .filterIndexed { idx, _ -> idx % 2 == 0 }
                        .takeLast(240)
                        .map { ProfileSample(it.timestampMs, it.mslAltM, it.speedMs) }
                    _sensors.update {
                        it.copy(
                            gMin = minOf(it.gMin, resumable.minG),
                            gMax = maxOf(it.gMax, resumable.maxG)
                        )
                    }
                    _telemetry.update {
                        if (it.activeFlightId != null || it.isSimulating) it else it.copy(
                            activeFlightId = resumable.id,
                            isRecording = true,
                            maxSpeedMs = maxOf(it.maxSpeedMs, resumable.maxSpeedMs),
                            maxMach = maxOf(it.maxMach, resumable.maxSpeedMs / AviationMath.isaAtmosphere(resumable.maxAltM).first),
                            maxAltM = if (it.hasMaxAlt) maxOf(it.maxAltM, resumable.maxAltM) else resumable.maxAltM,
                            hasMaxAlt = it.hasMaxAlt || resumable.pointCount > 0,
                            totalDistanceM = maxOf(it.totalDistanceM, resumable.totalDistM),
                            elapsedSeconds = maxOf(it.elapsedSeconds, resumable.elapsedSeconds),
                            recordedPointCount = maxOf(it.recordedPointCount, resumable.pointCount),
                            liveTrail = if (it.liveTrail.isEmpty()) recentPoints else it.liveTrail,
                            profileSamples = if (it.profileSamples.isEmpty()) profile else it.profileSamples
                        )
                    }
                } else {
                    prefs.edit().putBoolean(KEY_WAS_RECORDING, false).apply()
                }
            }
            // Clean up abandoned 0-point ghost flights while preserving any active session
            val keepFlightId = _telemetry.value.activeFlightId
            runCatching { db.deleteEmptyFlights(excludeFlightId = keepFlightId) }
                .onFailure { err ->
                    DiagnosticsLogger.log("DB", "deleteEmptyFlights (restore) failed: ${err::class.java.simpleName}: ${err.message}")
                }
        } finally {
            prefsRestored = true
        }
    }

    fun updateTelemetry(transform: (TelemetryState) -> TelemetryState) {
        _telemetry.update(transform)
    }

    fun updateSensors(transform: (SensorTelemetry) -> SensorTelemetry) {
        _sensors.update(transform)
    }

    fun updateMapUiState(transform: (MapUiState) -> MapUiState) {
        _mapUiState.update(transform)
    }

    fun setSpeedUnit(unit: SpeedUnit) {
        synchronized(prefLock) { userModifiedPrefs.add("speed_unit") }
        prefs.edit().putString("speed_unit", unit.name).apply()
        _telemetry.update { it.copy(speedUnit = unit) }
    }

    fun setAltUnit(unit: AltUnit) {
        synchronized(prefLock) { userModifiedPrefs.add("alt_unit") }
        prefs.edit().putString("alt_unit", unit.name).apply()
        _telemetry.update { it.copy(altUnit = unit) }
    }

    fun toggleTheme() {
        val next = if (_telemetry.value.cockpitTheme == CockpitTheme.GLASS_CYAN) {
            CockpitTheme.NIGHT_RED
        } else {
            CockpitTheme.GLASS_CYAN
        }
        synchronized(prefLock) { userModifiedPrefs.add("theme") }
        prefs.edit().putString("theme", next.name).apply()
        _telemetry.update { it.copy(cockpitTheme = next) }
    }

    fun toggleMslCorrection() {
        val next = !_telemetry.value.useMslCorrection
        synchronized(prefLock) { userModifiedPrefs.add("use_msl") }
        prefs.edit().putBoolean("use_msl", next).apply()
        _telemetry.update { it.copy(useMslCorrection = next) }
    }

    fun toggleKeepScreenOn() {
        val next = !_telemetry.value.keepScreenOn
        synchronized(prefLock) { userModifiedPrefs.add("keep_screen") }
        prefs.edit().putBoolean("keep_screen", next).apply()
        _telemetry.update { it.copy(keepScreenOn = next) }
    }

    fun toggleBatterySaverDim() {
        _telemetry.update { it.copy(batterySaverDim = !it.batterySaverDim) }
    }

    fun toggleDeadReckoning() {
        val next = !_telemetry.value.deadReckoningEnabled
        synchronized(prefLock) { userModifiedPrefs.add("dead_reckoning") }
        prefs.edit().putBoolean(KEY_DEAD_RECKONING, next).apply()
        _telemetry.update {
            if (!next && it.isEstimated) {
                it.copy(
                    deadReckoningEnabled = false,
                    isEstimated = false,
                    estimatedAgeSec = 0L,
                    lat = it.estimatedAnchorLat ?: it.lat,
                    lon = it.estimatedAnchorLon ?: it.lon,
                    estimatedAnchorLat = null,
                    estimatedAnchorLon = null,
                    gpsStatusLabel = "SIGNAL STALE (${it.estimatedAgeSec.coerceAtLeast(15L)}s)"
                )
            } else {
                it.copy(deadReckoningEnabled = next)
            }
        }
    }

    fun setHudOpen(open: Boolean) {
        _telemetry.update { it.copy(hudOpen = open) }
    }

    fun cycleHudMirrorMode() {
        val modes = HudMirrorMode.entries
        val next = modes[(modes.indexOf(_telemetry.value.hudMirrorMode) + 1) % modes.size]
        _telemetry.update { it.copy(hudMirrorMode = next) }
    }

    fun cycleHudColor() {
        val colors = HudColor.entries
        val next = colors[(colors.indexOf(_telemetry.value.hudColor) + 1) % colors.size]
        _telemetry.update { it.copy(hudColor = next) }
    }

    fun setRoute(dep: Airport?, arr: Airport?) {
        val arc = if (dep != null && arr != null && dep.code != arr.code) {
            AviationMath.greatCircleArc(dep.lat, dep.lon, arr.lat, arr.lon, 96)
        } else {
            emptyList()
        }
        synchronized(prefLock) {
            userModifiedPrefs.add("dep_code")
            userModifiedPrefs.add("arr_code")
        }
        prefs.edit()
            .putString("dep_code", dep?.code)
            .putString("arr_code", arr?.code)
            .apply()
        _telemetry.update {
            it.copy(depAirport = dep, arrAirport = arr, routeArc = arc)
        }
    }

    fun setSimRoute(dep: Airport?, arr: Airport?) {
        val arc = if (dep != null && arr != null && dep.code != arr.code) {
            AviationMath.greatCircleArc(dep.lat, dep.lon, arr.lat, arr.lon, 96)
        } else {
            emptyList()
        }
        synchronized(prefLock) {
            userModifiedPrefs.add("dep_code")
            userModifiedPrefs.add("arr_code")
        }
        _telemetry.update {
            it.copy(depAirport = dep, arrAirport = arr, routeArc = arc)
        }
    }

    fun swapRoute() {
        val cur = _telemetry.value
        setRoute(cur.arrAirport, cur.depAirport)
    }

    fun resetGPeaks() {
        _sensors.update { it.copy(gMin = it.gForce, gMax = it.gForce) }
    }

    fun setRecordingState(recording: Boolean) {
        if (!_telemetry.value.isSimulating) {
            prefs.edit().putBoolean(KEY_WAS_RECORDING, recording).apply()
        }
        _telemetry.update { it.copy(isRecording = recording) }
    }

    fun wasRecordingActive(): Boolean =
        initialized && prefs.getBoolean(KEY_WAS_RECORDING, false)

    fun wasLocationPermissionRequested(): Boolean =
        initialized && prefs.getBoolean(KEY_LOC_PERM_REQUESTED, false)

    fun markLocationPermissionRequested() {
        if (initialized) prefs.edit().putBoolean(KEY_LOC_PERM_REQUESTED, true).apply()
    }

    fun wasNotificationPermissionRequested(): Boolean =
        initialized && prefs.getBoolean(KEY_NOTIF_PERM_REQUESTED, false)

    fun markNotificationPermissionRequested() {
        if (initialized) prefs.edit().putBoolean(KEY_NOTIF_PERM_REQUESTED, true).apply()
    }

    fun ensureActiveFlightId(isSimulated: Boolean): Long {
        synchronized(this) {
            val cur = _telemetry.value
            cur.activeFlightId?.let { return it }

            if (!isSimulated) {
                val minEndMs = maxOf(
                    System.currentTimeMillis() - RESUME_WINDOW_MS,
                    prefs.getLong(KEY_LAST_RESET_MS, 0L)
                )
                val resumable = runCatching {
                    db.findResumableFlight(cur.depAirport?.code, cur.arrAirport?.code, minEndMs)
                }.getOrNull()
                if (resumable != null) {
                    DiagnosticsLogger.log(
                        "FLIGHT",
                        "Auto-resumed flightId=${resumable.id} pts=${resumable.pointCount} elapsed=${resumable.elapsedSeconds}s (ensure)"
                    )
                    val recentPoints = runCatching { db.getRecentTrackPoints(resumable.id, 900) }.getOrDefault(emptyList())
                    val profile = recentPoints
                        .filterIndexed { idx, _ -> idx % 2 == 0 }
                        .takeLast(240)
                        .map { ProfileSample(it.timestampMs, it.mslAltM, it.speedMs) }
                    _sensors.update {
                        it.copy(
                            gMin = minOf(it.gMin, resumable.minG),
                            gMax = maxOf(it.gMax, resumable.maxG)
                        )
                    }
                    _telemetry.update {
                        it.copy(
                            activeFlightId = resumable.id,
                            maxSpeedMs = maxOf(it.maxSpeedMs, resumable.maxSpeedMs),
                            maxMach = maxOf(it.maxMach, resumable.maxSpeedMs / AviationMath.isaAtmosphere(resumable.maxAltM).first),
                            maxAltM = if (it.hasMaxAlt) maxOf(it.maxAltM, resumable.maxAltM) else resumable.maxAltM,
                            hasMaxAlt = it.hasMaxAlt || resumable.pointCount > 0,
                            totalDistanceM = maxOf(it.totalDistanceM, resumable.totalDistM),
                            elapsedSeconds = maxOf(it.elapsedSeconds, resumable.elapsedSeconds),
                            recordedPointCount = maxOf(it.recordedPointCount, resumable.pointCount),
                            liveTrail = if (it.liveTrail.isEmpty()) recentPoints else it.liveTrail,
                            profileSamples = if (it.profileSamples.isEmpty()) profile else it.profileSamples
                        )
                    }
                    return resumable.id
                }
            }

            val newId = runCatching {
                db.createFlight(cur.depAirport?.code, cur.arrAirport?.code, isSimulated)
            }.onFailure { err ->
                DiagnosticsLogger.log("DB", "createFlight failed isSim=$isSimulated: ${err::class.java.simpleName}: ${err.message}")
            }.getOrDefault(-1L)
            if (newId <= 0L) {
                DiagnosticsLogger.log("DB", "createFlight returned invalid id=$newId isSim=$isSimulated")
                return -1L
            }
            DiagnosticsLogger.log("FLIGHT", "Created flightId=$newId isSim=$isSimulated")
            _telemetry.update { it.copy(activeFlightId = newId) }
            refreshSavedFlights()
            return newId
        }
    }

    fun ensureActiveFlightIdAsync(isSimulated: Boolean, onReady: ((Long) -> Unit)? = null) {
        val existingId = _telemetry.value.activeFlightId
        if (existingId != null) {
            onReady?.invoke(existingId)
            return
        }
        if (!creatingActiveFlight.compareAndSet(false, true)) {
            if (onReady != null) {
                dbExecutor.execute {
                    onReady(_telemetry.value.activeFlightId ?: -1L)
                }
            }
            return
        }
        dbExecutor.execute {
            try {
                val id = ensureActiveFlightId(isSimulated)
                if (id > 0L) {
                    val cur = _telemetry.value
                    val curSensors = _sensors.value
                    val batch: List<TrackPoint>
                    synchronized(pendingDbPoints) {
                        if (pendingDbPoints.isNotEmpty()) {
                            batch = ArrayList(pendingDbPoints)
                            pendingDbPoints.clear()
                            lastDbFlushMs = SystemClock.elapsedRealtime()
                        } else {
                            batch = emptyList()
                        }
                    }
                    if (batch.isNotEmpty()) {
                        writeBatchOnDbThread(id, batch, cur, curSensors)
                        refreshSavedFlightsSync()
                    }
                }
                onReady?.invoke(id)
            } finally {
                creatingActiveFlight.set(false)
            }
        }
    }

    fun queueRecordedPoint(point: TrackPoint, forceFlush: Boolean = false) {
        val shouldFlush: Boolean
        synchronized(pendingDbPoints) {
            pendingDbPoints.add(point)
            val now = SystemClock.elapsedRealtime()
            shouldFlush = forceFlush || lastDbFlushMs == 0L || (now - lastDbFlushMs) >= 5000L || pendingDbPoints.size >= 10
        }
        if (shouldFlush) {
            flushPendingPoints()
        }
    }

    fun flushPendingPoints() {
        val cur = _telemetry.value
        val curSensors = _sensors.value
        val flightId = cur.activeFlightId ?: return
        val batch: List<TrackPoint>
        synchronized(pendingDbPoints) {
            if (pendingDbPoints.isEmpty()) return
            batch = ArrayList(pendingDbPoints)
            pendingDbPoints.clear()
            lastDbFlushMs = SystemClock.elapsedRealtime()
        }
        dbExecutor.execute {
            writeBatchOnDbThread(flightId, batch, cur, curSensors)
            val now = SystemClock.elapsedRealtime()
            if (lastSavedFlightsRefreshMs == 0L || (now - lastSavedFlightsRefreshMs) >= 30_000L) {
                refreshSavedFlightsSync()
            }
        }
    }

    /** Synchronous FIFO barrier flush for GPX export and service shutdown. */
    fun flushPendingPointsBlocking() {
        val cur = _telemetry.value
        val curSensors = _sensors.value
        val flightId = cur.activeFlightId
        val batch: List<TrackPoint>
        synchronized(pendingDbPoints) {
            batch = if (flightId != null && pendingDbPoints.isNotEmpty()) {
                lastDbFlushMs = SystemClock.elapsedRealtime()
                ArrayList(pendingDbPoints).also { pendingDbPoints.clear() }
            } else {
                emptyList()
            }
        }
        val future = dbExecutor.submit {
            if (flightId != null && batch.isNotEmpty()) {
                writeBatchOnDbThread(flightId, batch, cur, curSensors)
            }
            if (!cur.isRecording) {
                runCatching { db.deleteEmptyFlights(excludeFlightId = _telemetry.value.activeFlightId) }
                    .onFailure { err ->
                        DiagnosticsLogger.log("DB", "deleteEmptyFlights (flush) failed: ${err::class.java.simpleName}: ${err.message}")
                    }
            }
            if ((flightId != null && batch.isNotEmpty()) || !cur.isRecording) {
                refreshSavedFlightsSync()
            }
        }
        runCatching {
            future.get(5, TimeUnit.SECONDS)
        }.onFailure { err ->
            DiagnosticsLogger.log("DB", "Blocking flush barrier failed: ${err::class.java.simpleName}: ${err.message}")
        }
    }

    private fun writeBatchOnDbThread(
        flightId: Long,
        batch: List<TrackPoint>,
        cur: TelemetryState,
        sensors: SensorTelemetry
    ) {
        runCatching {
            db.appendPointsAndUpdateFlight(
                flightId = flightId,
                points = batch,
                depCode = cur.depAirport?.code,
                arrCode = cur.arrAirport?.code,
                maxSpeedMs = cur.maxSpeedMs,
                maxAltM = cur.maxAltM,
                totalDistM = cur.totalDistanceM,
                elapsedSec = cur.elapsedSeconds,
                minG = sensors.gMin,
                maxG = sensors.gMax,
                totalPointCount = cur.recordedPointCount
            )
        }.onFailure { err ->
            DiagnosticsLogger.log("DB", "DB batch write failed flightId=$flightId: ${err::class.java.simpleName}: ${err.message}")
        }
    }

    private fun refreshSavedFlightsSync() {
        runCatching { db.getAllFlights() }
            .onSuccess {
                lastSavedFlightsRefreshMs = SystemClock.elapsedRealtime()
                _savedFlights.value = it
            }
            .onFailure { err ->
                DiagnosticsLogger.log("DB", "getAllFlights failed: ${err::class.java.simpleName}: ${err.message}")
            }
    }

    fun resetCurrentSession() {
        flushPendingPoints()
        synchronized(pendingDbPoints) { pendingDbPoints.clear() }
        prefs.edit()
            .putLong(KEY_LAST_RESET_MS, System.currentTimeMillis())
            .putBoolean(KEY_WAS_RECORDING, false)
            .apply()
        _sensors.update { it.copy(gMin = 1.0f, gMax = 1.0f) }
        _telemetry.update {
            it.copy(
                isRecording = false,
                activeFlightId = null,
                maxSpeedMs = 0.0,
                maxMach = 0.0,
                maxAltM = 0.0,
                hasMaxAlt = false,
                altSourceLabel = "EGM96",
                totalDistanceM = 0.0,
                elapsedSeconds = 0L,
                recordedPointCount = 0,
                liveTrail = emptyList(),
                profileSamples = emptyList(),
                vsiFpm = 0.0,
                smoothedEtaSpeedMs = 0.0,
                isEstimated = false,
                estimatedAgeSec = 0L,
                estimatedAnchorLat = null,
                estimatedAnchorLon = null
            )
        }
        dbExecutor.execute {
            runCatching { db.deleteEmptyFlights(excludeFlightId = _telemetry.value.activeFlightId) }
                .onFailure { err ->
                    DiagnosticsLogger.log("DB", "deleteEmptyFlights (reset) failed: ${err::class.java.simpleName}: ${err.message}")
                }
            refreshSavedFlightsSync()
        }
    }

    fun openSavedFlightOnMap(flight: FlightRecord, onLoaded: () -> Unit) {
        scope.launch {
            flushPendingPointsBlocking()
            val points = runCatching { db.getTrackPoints(flight.id) }.getOrDefault(emptyList())
            val dep = assets.findAirportByCode(flight.depCode)
            val arr = assets.findAirportByCode(flight.arrCode)
            _viewingSavedFlight.value = SavedFlightTrack(
                flight = flight,
                points = points,
                depAirport = dep,
                arrAirport = arr
            )
            withContext(Dispatchers.Main) {
                onLoaded()
            }
        }
    }

    fun clearViewingSavedFlight() {
        _viewingSavedFlight.value = null
        _mapUiState.update { it.copy(followPlane = true) }
    }

    fun updateSavedFlightRoute(flightId: Long, depCode: String?, arrCode: String?) {
        val cleanDep = depCode?.trim()?.takeIf { it.isNotEmpty() }
        val cleanArr = arrCode?.trim()?.takeIf { it.isNotEmpty() }
        dbExecutor.execute {
            runCatching { db.updateFlightRoute(flightId, cleanDep, cleanArr) }
                .onFailure { err ->
                    DiagnosticsLogger.log("DB", "updateFlightRoute failed flightId=$flightId: ${err::class.java.simpleName}: ${err.message}")
                }
            refreshSavedFlightsSync()
            val currentViewing = _viewingSavedFlight.value
            if (currentViewing != null && currentViewing.flight.id == flightId) {
                _viewingSavedFlight.value = currentViewing.copy(
                    flight = currentViewing.flight.copy(depCode = cleanDep, arrCode = cleanArr),
                    depAirport = assets.findAirportByCode(cleanDep),
                    arrAirport = assets.findAirportByCode(cleanArr)
                )
            }
        }
    }

    fun importGpxUri(context: Context, uri: Uri, onResult: (FlightRecord?) -> Unit) {
        val appCtx = context.applicationContext
        dbExecutor.execute {
            val imported = runCatching {
                val displayName = runCatching {
                    appCtx.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                    }
                }.getOrNull()
                appCtx.contentResolver.openInputStream(uri)?.use { input ->
                    db.importGpxStream(input, displayName)
                }
            }.onFailure { err ->
                DiagnosticsLogger.log("DB", "importGpxUri failed: ${err::class.java.simpleName}: ${err.message}")
            }.getOrNull()
            if (imported != null) {
                refreshSavedFlightsSync()
            }
            scope.launch(Dispatchers.Main) {
                onResult(imported)
            }
        }
    }

    fun refreshSavedFlights() {
        dbExecutor.execute {
            refreshSavedFlightsSync()
        }
    }

    fun deleteSavedFlight(flightId: Long) {
        if (_viewingSavedFlight.value?.flight?.id == flightId) {
            clearViewingSavedFlight()
        }
        if (_telemetry.value.activeFlightId == flightId) {
            synchronized(pendingDbPoints) { pendingDbPoints.clear() }
            prefs.edit().putBoolean(KEY_WAS_RECORDING, false).apply()
            _telemetry.update { it.copy(activeFlightId = null, isRecording = false) }
        }
        dbExecutor.execute {
            runCatching { db.deleteFlight(flightId) }
                .onFailure { err ->
                    DiagnosticsLogger.log("DB", "deleteFlight failed flightId=$flightId: ${err::class.java.simpleName}: ${err.message}")
                }
            refreshSavedFlightsSync()
        }
    }
}
