package com.aerospeed.flight.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.aerospeed.flight.BuildConfig
import com.aerospeed.flight.service.DiagnosticsLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

/**
 * Handles on-demand offline map downloads so the APK stays tiny:
 * 1. HD World Vector Pack (Natural Earth 50m coastlines, country borders, lakes, ~1,200 cities)
 *    downloaded once on Wi-Fi and compacted into filesDir/maps/.
 * 2. Route Corridor & Regional Offline Tile Packs (Esri Dark Gray / Esri Satellite)
 *    saved into filesDir/tiles/ with dense corridor sampling (no Z7-Z10 gaps!).
 */
class MapDownloadManager(
    private val context: Context,
    private val assets: AssetRepository
) {
    private val mapsDir: File = File(context.filesDir, "maps").apply { mkdirs() }
    private val tilesDir: File = File(context.filesDir, "tiles").apply { mkdirs() }

    private val cancelFlag = AtomicBoolean(false)
    private val downloadErrorHandler = CoroutineExceptionHandler { _, err ->
        DiagnosticsLogger.log("MAPS", "Unhandled map task error: ${err::class.java.simpleName}: ${err.message}")
    }
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + downloadErrorHandler)
    private val downloadMutex = Mutex()
    private val activeDownloadJob = AtomicReference<Job?>(null)
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)

    private val _status = MutableStateFlow(MapPackStatus())
    val status: StateFlow<MapPackStatus> = _status.asStateFlow()

    // Fast in-memory LRU cache for offline tile Bitmaps (KB-bounded, zero disk I/O on UI thread!)
    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tileMemCache = object : LruCache<String, Bitmap>(
        min(16 * 1024, (Runtime.getRuntime().maxMemory() / 1024L / 10L).toInt().coerceAtLeast(4 * 1024))
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val inFlightDecodes = Collections.synchronizedSet(HashSet<String>())
    private val missingTiles = LruCache<String, Boolean>(2048)
    private val cacheGeneration = AtomicInteger(0)

    private val _tileRevision = MutableStateFlow(0)
    val tileRevision: StateFlow<Int> = _tileRevision.asStateFlow()

    private val _globePackRevision = MutableStateFlow(0)
    val globePackRevision: StateFlow<Int> = _globePackRevision.asStateFlow()

    @Volatile
    private var lastInspectedCorridor: Triple<Airport, Airport, MapLayerMode>? = null

    val globeDayFile: File get() = File(mapsDir, "globe_day.jpg")
    val globeElevFile: File get() = File(mapsDir, "globe_elev.jpg")
    val globeNightFile: File get() = File(mapsDir, "globe_night.jpg")

    fun hasGlobePack(): Boolean =
        globeDayFile.exists() && globeDayFile.length() > MIN_GLOBE_TEXTURE_BYTES &&
            globeElevFile.exists() && globeElevFile.length() > MIN_GLOBE_TEXTURE_BYTES &&
            globeNightFile.exists() && globeNightFile.length() > MIN_GLOBE_TEXTURE_BYTES

    private fun globePackSizeBytes(): Long =
        listOf(globeDayFile, globeElevFile, globeNightFile).sumOf { f ->
            if (f.exists()) f.length() else 0L
        }

    companion object {
        private const val NE_BASE = "https://raw.githubusercontent.com/martynafford/natural-earth-geojson/0b9a6ceb0a7032713abd9460ac1e995a9c60cd1e/50m"
        private const val URL_LAND_50M = "$NE_BASE/physical/ne_50m_land.json"
        private const val URL_BORDERS_50M = "$NE_BASE/cultural/ne_50m_admin_0_boundary_lines_land.json"
        private const val URL_LAKES_50M = "$NE_BASE/physical/ne_50m_lakes.json"
        private const val URL_CITIES_50M = "$NE_BASE/cultural/ne_50m_populated_places_simple.json"
        const val GLOBE_DAY_URL = "https://assets.science.nasa.gov/content/dam/science/esd/eo/images/bmng/bmng-base/july/world.200407.3x5400x2700.jpg"
        const val GLOBE_ELEV_URL = "https://assets.science.nasa.gov/content/dam/science/esd/eo/images/bmng/topography/gebco_08_rev_elev_5400x2700.jpg"
        const val GLOBE_NIGHT_URL = "https://assets.science.nasa.gov/content/dam/science/esd/eo/images/imagerecords/144000/144898/BlackMarble_2016_01deg.jpg"
        private const val MAX_GEOJSON_BYTES = 15 * 1024 * 1024
        private const val MAX_GLOBE_TEXTURE_BYTES = 8 * 1024 * 1024
        private const val MIN_GLOBE_TEXTURE_BYTES = 10_000L
        private const val MAX_TILE_BYTES = 512 * 1024
        private const val MAX_REDIRECTS = 3
        private const val MAX_DISK_TILE_BYTES = 100L * 1024L * 1024L
        private const val TARGET_DISK_TILE_BYTES = 85L * 1024L * 1024L
        private const val DARK_LAYER_KEY = "dark_v2"
        private const val LEGACY_DARK_LAYER_KEY = "dark"
        private const val SAT_LAYER_KEY = "sat"
        private val HD_VECTOR_FILENAMES = listOf(
            "hd_land_50m.json",
            "hd_borders_50m.json",
            "hd_lakes_50m.json",
            "hd_cities_50m.json"
        )
        private val ALLOWED_HOSTS = setOf(
            "raw.githubusercontent.com",
            "assets.science.nasa.gov",
            "server.arcgisonline.com",
            "services.arcgisonline.com"
        )
    }

    init {
        downloadScope.launch {
            purgeLegacyDarkTilesIfPresent()
        }
    }

    private fun purgeLegacyDarkTilesIfPresent() {
        val legacyDir = File(tilesDir, LEGACY_DARK_LAYER_KEY)
        if (legacyDir.exists()) {
            runCatching { legacyDir.deleteRecursively() }
        }
    }

    private data class FetchResult(
        val bytes: ByteArray?,
        val httpCode: Int,
        val retryAfterSec: Long?
    )

    private fun scanTileLayer(layerKey: String): Pair<Int, Long> {
        val dir = File(tilesDir, layerKey)
        if (!dir.exists()) return 0 to 0L
        var count = 0
        var bytes = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile && !f.name.endsWith(".tmp")) {
                count++
                bytes += f.length()
            }
        }
        return count to bytes
    }

    fun refreshStatus() {
        purgeLegacyDarkTilesIfPresent()
        val hdBytes = assets.hdPackSizeBytes()
        val globeReady = hasGlobePack()
        val globeBytes = globePackSizeBytes()
        val (darkCount, darkBytes) = scanTileLayer(DARK_LAYER_KEY)
        val (satCount, satBytes) = scanTileLayer(SAT_LAYER_KEY)
        _status.update {
            it.copy(
                hasHdVectorPack = assets.hasHdPack,
                hdVectorSizeMb = hdBytes / (1024f * 1024f),
                hasGlobePack = globeReady,
                globePackSizeMb = globeBytes / (1024.0 * 1024.0),
                darkTileCount = darkCount,
                darkTileSizeMb = darkBytes / (1024f * 1024f),
                satTileCount = satCount,
                satTileSizeMb = satBytes / (1024f * 1024f)
            )
        }
    }

    fun refreshStatusAsync() {
        downloadScope.launch { refreshStatus() }
    }

    fun startHdWorldVectorDownload() {
        if (_status.value.isDownloading) return
        val job = downloadScope.launch { downloadHdWorldVectorPack() }
        activeDownloadJob.set(job)
        job.invokeOnCompletion { activeDownloadJob.compareAndSet(job, null) }
    }

    fun startGlobePackDownload() {
        if (_status.value.isDownloading) return
        val job = downloadScope.launch { downloadGlobePack() }
        activeDownloadJob.set(job)
        job.invokeOnCompletion { activeDownloadJob.compareAndSet(job, null) }
    }

    fun startRouteCorridorDownload(
        dep: Airport,
        arr: Airport,
        layer: MapLayerMode,
        minZoom: Int = 3,
        maxZoom: Int = 7
    ) {
        if (_status.value.isDownloading) return
        val job = downloadScope.launch { downloadRouteCorridorTiles(dep, arr, layer, minZoom, maxZoom) }
        activeDownloadJob.set(job)
        job.invokeOnCompletion { activeDownloadJob.compareAndSet(job, null) }
    }

    fun startViewportDownload(
        layer: MapLayerMode,
        centerLat: Double,
        centerLon: Double,
        zoomLevel: Double,
        spanLatDeg: Double,
        spanLonDeg: Double
    ) {
        if (_status.value.isDownloading) return
        val job = downloadScope.launch {
            downloadViewportTiles(layer, centerLat, centerLon, zoomLevel, spanLatDeg, spanLonDeg)
        }
        activeDownloadJob.set(job)
        job.invokeOnCompletion { activeDownloadJob.compareAndSet(job, null) }
    }

    fun clearHdVectorPackAsync() {
        downloadScope.launch { clearHdVectorPack() }
    }

    fun clearGlobePackAsync() {
        downloadScope.launch { clearGlobePack() }
    }

    fun clearTileCacheAsync(layer: MapLayerMode? = null) {
        downloadScope.launch { clearTileCache(layer) }
    }

    fun inspectRouteCorridorAsync(dep: Airport?, arr: Airport?, layer: MapLayerMode) {
        decodeScope.launch { inspectRouteCorridor(dep, arr, layer) }
    }

    fun inspectRouteCorridor(dep: Airport?, arr: Airport?, layer: MapLayerMode) {
        if (dep == null || arr == null || dep.code == arr.code) {
            lastInspectedCorridor = null
            _status.update {
                it.copy(
                    corridorCachedTiles = 0,
                    corridorTotalTiles = 0,
                    corridorRouteKey = ""
                )
            }
            return
        }
        val effectiveLayer = if (layer == MapLayerMode.SATELLITE) MapLayerMode.SATELLITE else MapLayerMode.DARK_TILES
        lastInspectedCorridor = Triple(dep, arr, effectiveLayer)
        val tileLayerKey = if (effectiveLayer == MapLayerMode.SATELLITE) SAT_LAYER_KEY else DARK_LAYER_KEY
        val routeKey = "${dep.code}-${arr.code}-${effectiveLayer.name}"
        val (tiles, _) = computeRouteCorridorTiles(dep, arr)
        var cached = 0
        for ((z, x, y) in tiles) {
            if (isValidCachedTileFile(tileFile(tileLayerKey, z, x, y))) {
                cached++
            }
        }
        _status.update {
            it.copy(
                corridorCachedTiles = cached,
                corridorTotalTiles = tiles.size,
                corridorRouteKey = routeKey
            )
        }
    }

    private fun reInspectLastCorridorIfPresent() {
        val active = lastInspectedCorridor ?: return
        inspectRouteCorridor(active.first, active.second, active.third)
    }

    /**
     * Computes the exact list of `(z, x, y)` tiles covering a great-circle route corridor,
     * capped at 650 tiles. Pure & reusable for both inspection and download/resume.
     */
    fun computeRouteCorridorTiles(
        dep: Airport,
        arr: Airport,
        minZoom: Int = 3,
        maxZoom: Int = 7
    ): Pair<List<Triple<Int, Int, Int>>, Boolean> {
        val totalDistKm = AviationMath.haversineMeters(dep.lat, dep.lon, arr.lat, arr.lon) / 1000.0
        val maxAbsLat = max(abs(dep.lat), abs(arr.lat)).coerceAtMost(80.0)
        val latScale = cos(Math.toRadians(maxAbsLat)).coerceAtLeast(0.25)
        val tileCoords = LinkedHashSet<Triple<Int, Int, Int>>()
        for (z in minZoom..maxZoom) {
            val n = 1 shl z
            val tileWidthKm = (40075.0 / n) * latScale
            val steps = max(32, ceil(totalDistKm / (tileWidthKm * 0.45)).toInt()).coerceAtMost(600)
            val arc = AviationMath.greatCircleArc(dep.lat, dep.lon, arr.lat, arr.lon, steps)
            val radius = if (z <= 5) 1 else 0
            for ((lat, lon) in arc) {
                val cx = lonToTileX(lon, z)
                val cy = latToTileY(lat, z)
                for (dx in -radius..radius) {
                    for (dy in -radius..radius) {
                        val tx = ((cx + dx) % n + n) % n
                        val ty = (cy + dy).coerceIn(0, n - 1)
                        tileCoords.add(Triple(z, tx, ty))
                    }
                }
            }
        }
        val capped = tileCoords.size > 650
        val limited = tileCoords.take(650)
        return limited to capped
    }

    fun cancelDownloads() {
        cancelFlag.set(true)
        activeDownloadJob.get()?.cancel()
        decodeScope.launch {
            runCatching { activeConnection.getAndSet(null)?.disconnect() }
        }
    }

    /** Downloads Natural Earth 50m GeoJSON and compacts it into lean local JSON arrays */
    suspend fun downloadHdWorldVectorPack() = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            cancelFlag.set(false)
            _status.update {
                it.copy(
                    isDownloading = true,
                    downloadLabel = "Downloading HD 50m coastlines...",
                    downloadProgress = 0.05f,
                    lastMessage = ""
                )
            }

            val landTmp = File(mapsDir, "hd_land_50m.json.tmp")
            val bordersTmp = File(mapsDir, "hd_borders_50m.json.tmp")
            val lakesTmp = File(mapsDir, "hd_lakes_50m.json.tmp")
            val citiesTmp = File(mapsDir, "hd_cities_50m.json.tmp")
            val staged = listOf(
                landTmp to File(mapsDir, "hd_land_50m.json"),
                bordersTmp to File(mapsDir, "hd_borders_50m.json"),
                lakesTmp to File(mapsDir, "hd_lakes_50m.json"),
                citiesTmp to File(mapsDir, "hd_cities_50m.json")
            )

            try {
                // 1. Land 50m
                val landRaw = fetchText(URL_LAND_50M)
                if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                    finishCancelled()
                    return@withLock
                }
                _status.update { it.copy(downloadLabel = "Compacting coastlines...", downloadProgress = 0.25f) }
                val landRings = extractGeoJsonCoords(landRaw, isLineOnly = false, minPoints = 4)
                landTmp.writeText(landRings.toString())

                // 2. Country Borders 50m
                _status.update { it.copy(downloadLabel = "Downloading country borders...", downloadProgress = 0.45f) }
                val bordersRaw = fetchText(URL_BORDERS_50M)
                if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                    finishCancelled()
                    return@withLock
                }
                val borderLines = extractGeoJsonCoords(bordersRaw, isLineOnly = true, minPoints = 2)
                bordersTmp.writeText(borderLines.toString())

                // 3. Lakes 50m
                _status.update { it.copy(downloadLabel = "Downloading lakes & inland seas...", downloadProgress = 0.65f) }
                val lakesRaw = fetchText(URL_LAKES_50M)
                if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                    finishCancelled()
                    return@withLock
                }
                val lakeRings = extractGeoJsonCoords(lakesRaw, isLineOnly = false, minPoints = 4)
                lakesTmp.writeText(lakeRings.toString())

                // 4. World Cities 50m
                _status.update { it.copy(downloadLabel = "Downloading 1,200+ world cities...", downloadProgress = 0.82f) }
                val citiesRaw = fetchText(URL_CITIES_50M)
                if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                    finishCancelled()
                    return@withLock
                }
                val citiesArr = extractCities(citiesRaw)
                citiesTmp.writeText(citiesArr.toString())

                // Commit all 4 staged files together only after full download & parse succeed
                for ((tmp, target) in staged) {
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }

                assets.reloadHdMapPack()
                _status.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadLabel = "",
                        lastMessage = "HD 50m World Vector Pack ready offline!"
                    )
                }
                refreshStatus()
            } catch (e: CancellationException) {
                finishCancelled()
                throw e
            } catch (e: Exception) {
                _status.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 0f,
                        downloadLabel = "",
                        lastMessage = "Download failed: ${e.message ?: "Check Wi-Fi"}"
                    )
                }
            } finally {
                for ((tmp, _) in staged) {
                    runCatching { if (tmp.exists()) tmp.delete() }
                }
                activeConnection.set(null)
                if (_status.value.isDownloading) {
                    _status.update { it.copy(isDownloading = false, downloadLabel = "") }
                }
            }
        }
    }

    suspend fun clearHdVectorPack() = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            for (name in HD_VECTOR_FILENAMES) {
                runCatching { File(mapsDir, name).delete() }
                runCatching { File(mapsDir, "$name.tmp").delete() }
            }
            assets.reloadHdMapPack()
            _status.update { it.copy(lastMessage = "Cleared HD vector pack (using lightweight 110m base).") }
            refreshStatus()
        }
    }

    /** Downloads NASA Public Domain 3D Globe textures (Day, GEBCO Elevation, Night Lights) atomically. */
    suspend fun downloadGlobePack() = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            cancelFlag.set(false)
            _status.update {
                it.copy(
                    isDownloading = true,
                    downloadLabel = "Downloading 3D Globe Day...",
                    downloadProgress = 0.0f,
                    lastMessage = ""
                )
            }

            val dayTmp = File(mapsDir, "${globeDayFile.name}.tmp")
            val elevTmp = File(mapsDir, "${globeElevFile.name}.tmp")
            val nightTmp = File(mapsDir, "${globeNightFile.name}.tmp")
            val stages = listOf(
                Triple(GLOBE_DAY_URL, dayTmp to globeDayFile, "Downloading 3D Globe Day..." to 0.0f),
                Triple(GLOBE_ELEV_URL, elevTmp to globeElevFile, "Downloading 3D Elevation..." to 0.33f),
                Triple(GLOBE_NIGHT_URL, nightTmp to globeNightFile, "Downloading Night Lights..." to 0.66f)
            )

            try {
                for ((url, files, ui) in stages) {
                    val (label, progress) = ui
                    _status.update { it.copy(downloadLabel = label, downloadProgress = progress) }
                    if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                        finishCancelled()
                        return@withLock
                    }
                    val res = fetchBytes(url, MAX_GLOBE_TEXTURE_BYTES, requireImage = true)
                    if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                        finishCancelled()
                        return@withLock
                    }
                    val bytes = res.bytes
                    if (bytes == null || bytes.size <= MIN_GLOBE_TEXTURE_BYTES || !isValidGlobeImageBytes(bytes)) {
                        val reason = if (res.httpCode > 0 && res.httpCode !in 200..299) {
                            "HTTP ${res.httpCode}"
                        } else {
                            "Invalid or incomplete globe texture"
                        }
                        throw IllegalStateException(reason)
                    }
                    files.first.writeBytes(bytes)
                }

                // Commit all 3 staged textures together only after all 3 succeed and pass validation
                for ((_, files, _) in stages) {
                    val (tmp, target) = files
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }

                _globePackRevision.update { it + 1 }
                _status.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1.0f,
                        downloadLabel = "",
                        lastMessage = "3D Globe Pack ready offline!"
                    )
                }
                refreshStatus()
            } catch (e: CancellationException) {
                finishCancelled()
                throw e
            } catch (e: Exception) {
                _status.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 0f,
                        downloadLabel = "",
                        lastMessage = "3D Globe download failed: ${e.message ?: "Check Wi-Fi"}"
                    )
                }
            } finally {
                for ((_, files, _) in stages) {
                    runCatching { if (files.first.exists()) files.first.delete() }
                }
                activeConnection.set(null)
                if (_status.value.isDownloading) {
                    _status.update { it.copy(isDownloading = false, downloadLabel = "") }
                }
            }
        }
    }

    suspend fun clearGlobePack() = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            for (file in listOf(globeDayFile, globeElevFile, globeNightFile)) {
                runCatching { if (file.exists()) file.delete() }
                runCatching { File(mapsDir, "${file.name}.tmp").delete() }
            }
            _globePackRevision.update { it + 1 }
            _status.update { it.copy(lastMessage = "Cleared 3D Globe Pack.") }
            refreshStatus()
        }
    }

    /**
     * Downloads a continuous, gap-free offline tile corridor along the planned Great Circle route.
     * Samples the route densely enough for every zoom level so Z7-Z9 never have blank gaps!
     */
    suspend fun downloadRouteCorridorTiles(
        dep: Airport,
        arr: Airport,
        layer: MapLayerMode,
        minZoom: Int = 3,
        maxZoom: Int = 7
    ) = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            val effectiveLayer = if (layer == MapLayerMode.SATELLITE) MapLayerMode.SATELLITE else MapLayerMode.DARK_TILES
            lastInspectedCorridor = Triple(dep, arr, effectiveLayer)
            val tileLayerKey = if (effectiveLayer == MapLayerMode.SATELLITE) SAT_LAYER_KEY else DARK_LAYER_KEY
            val (limited, capped) = computeRouteCorridorTiles(dep, arr, minZoom, maxZoom)
            downloadTiles(tileLayerKey, limited, "${dep.code}→${arr.code}", capped, maxCap = 650)
        }
    }

    /**
     * Downloads offline tiles across Z3..Z7 (lowest zoom first so overview tiles are always included)
     * covering the requested viewport bounding box, hard-capped at 250 tiles.
     */
    suspend fun downloadViewportTiles(
        layer: MapLayerMode,
        centerLat: Double,
        centerLon: Double,
        @Suppress("UNUSED_PARAMETER") zoomLevel: Double,
        spanLatDeg: Double,
        spanLonDeg: Double
    ) = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            val tileLayerKey = if (layer == MapLayerMode.SATELLITE) SAT_LAYER_KEY else DARK_LAYER_KEY
            val safeCenterLat = if (centerLat.isFinite()) centerLat.coerceIn(-85.0, 85.0) else 0.0
            val safeCenterLon = if (centerLon.isFinite()) centerLon else 0.0
            val safeSpanLat = if (spanLatDeg.isFinite()) spanLatDeg.coerceIn(0.1, 160.0) else 10.0
            val safeSpanLon = if (spanLonDeg.isFinite()) spanLonDeg.coerceIn(0.1, 360.0) else 10.0

            val minLat = (safeCenterLat - safeSpanLat / 2.0).coerceIn(-85.0511, 85.0511)
            val maxLat = (safeCenterLat + safeSpanLat / 2.0).coerceIn(-85.0511, 85.0511)
            val westLon = safeCenterLon - safeSpanLon / 2.0
            val eastLon = safeCenterLon + safeSpanLon / 2.0

            val maxCap = 250
            val tileCoords = LinkedHashSet<Triple<Int, Int, Int>>(maxCap)
            var capped = false
            loop@ for (z in 3..7) {
                val n = 1 shl z
                val rawMinTx = floor(((westLon + 180.0) / 360.0) * n).toInt()
                val rawMaxTx = floor(((eastLon + 180.0) / 360.0) * n).toInt()
                val xSpan = (rawMaxTx - rawMinTx).coerceIn(0, n - 1)
                val minTy = latToTileY(maxLat, z)
                val maxTy = latToTileY(minLat, z)
                for (dx in 0..xSpan) {
                    val tx = ((rawMinTx + dx) % n + n) % n
                    for (ty in minTy..maxTy) {
                        if (tileCoords.size >= maxCap) {
                            capped = true
                            break@loop
                        }
                        tileCoords.add(Triple(z, tx, ty))
                    }
                }
            }

            downloadTiles(tileLayerKey, tileCoords.toList(), "Current Area", capped, maxCap = maxCap)
        }
    }

    private suspend fun downloadTiles(
        layerKey: String,
        tiles: List<Triple<Int, Int, Int>>,
        label: String,
        capped: Boolean = false,
        maxCap: Int = 650
    ) {
        cancelFlag.set(false)
        val total = tiles.size.coerceAtLeast(1)
        val existingTiles = ArrayList<File>(tiles.size)
        val pendingTiles = ArrayList<Triple<Int, Int, Int>>(tiles.size)
        for (coord in tiles) {
            val file = tileFile(layerKey, coord.first, coord.second, coord.third)
            if (isValidCachedTileFile(file)) {
                existingTiles.add(file)
            } else {
                pendingTiles.add(coord)
            }
        }
        val nowMs = System.currentTimeMillis()
        for (file in existingTiles) {
            runCatching { file.setLastModified(nowMs) }
        }

        val resumedCount = existingTiles.size
        var ok = resumedCount
        var done = resumedCount

        if (pendingTiles.isEmpty()) {
            _status.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = 1f,
                    downloadLabel = "",
                    lastMessage = "Already cached ($total/$total tiles) for $label!"
                )
            }
            refreshStatus()
            reInspectLastCorridorIfPresent()
            return
        }

        val verb = if (resumedCount > 0) "Resuming" else "Caching"
        _status.update {
            it.copy(
                isDownloading = true,
                downloadLabel = "$verb $label ($done/$total)...",
                downloadProgress = done.toFloat() / total,
                lastMessage = ""
            )
        }

        var newlyWritten = 0
        var sinceLastRevision = 0
        try {
            var consecutiveRateLimits = 0
            var rateLimitAborted = false
            var consecutiveNetworkErrors = 0
            var networkLostAborted = false

            for ((z, x, y) in pendingTiles) {
                if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                    finishCancelled(
                        notifyTilesChanged = newlyWritten > 0,
                        customMessage = "Paused $label ($ok/$total saved) — tap to resume."
                    )
                    reInspectLastCorridorIfPresent()
                    return
                }
                val file = tileFile(layerKey, z, x, y)
                try {
                    val urlStr = if (layerKey == SAT_LAYER_KEY) {
                        "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x"
                    } else {
                        "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/$z/$y/$x"
                    }
                    var attempt = 0
                    var tileRateLimited = false
                    var tileSucceeded = false
                    while (attempt <= 2) {
                        if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                            finishCancelled(
                                notifyTilesChanged = newlyWritten > 0,
                                customMessage = "Paused $label ($ok/$total saved) — tap to resume."
                            )
                            reInspectLastCorridorIfPresent()
                            return
                        }
                        val res = fetchBytes(urlStr, MAX_TILE_BYTES, requireImage = true)
                        if (res.httpCode == 429 || res.httpCode == 503) {
                            tileRateLimited = true
                            if (attempt < 2) {
                                val backoffMs = res.retryAfterSec
                                    ?.let { (it * 1000L).coerceIn(500L, 5_000L) }
                                    ?: (1_000L shl attempt).coerceAtMost(5_000L)
                                delay(backoffMs)
                                attempt++
                                continue
                            }
                            break
                        }
                        tileRateLimited = false
                        consecutiveRateLimits = 0
                        val bytes = res.bytes
                        if (bytes != null && bytes.size > 100 && isValidImageTileBytes(bytes)) {
                            writeBytesAtomically(file, bytes)
                            missingTiles.remove("$layerKey/$z/$x/$y")
                            ok++
                            newlyWritten++
                            sinceLastRevision++
                            tileSucceeded = true
                            consecutiveNetworkErrors = 0
                            if (sinceLastRevision >= 10) {
                                sinceLastRevision = 0
                                _tileRevision.update { it + 1 }
                            }
                        } else if (res.httpCode <= 0) {
                            consecutiveNetworkErrors++
                        }
                        break
                    }
                    if (tileRateLimited) {
                        consecutiveRateLimits++
                        if (consecutiveRateLimits >= 3) {
                            rateLimitAborted = true
                            break
                        }
                    } else if (!tileSucceeded && consecutiveNetworkErrors >= 5) {
                        networkLostAborted = true
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    consecutiveNetworkErrors++
                    if (consecutiveNetworkErrors >= 5) {
                        networkLostAborted = true
                        break
                    }
                }
                delay(50)
                done++
                if (done % 4 == 0 || done == total) {
                    _status.update {
                        it.copy(
                            downloadProgress = done.toFloat() / total,
                            downloadLabel = "$verb $label ($done/$total)..."
                        )
                    }
                }
            }

            pruneTileCacheIfNeeded()
            if (newlyWritten > 0) {
                _tileRevision.update { it + 1 }
            }

            val capSuffix = if (capped) " (capped at $maxCap)" else ""
            when {
                networkLostAborted -> {
                    DiagnosticsLogger.log("MAPS", "Aborted $label tile download after 5 consecutive network errors ($ok/$total saved)")
                    _status.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = ok.toFloat() / total,
                            downloadLabel = "",
                            lastMessage = "Connection lost; $ok/$total saved for $label — tap to resume."
                        )
                    }
                }
                rateLimitAborted -> {
                    DiagnosticsLogger.log("MAPS", "Aborted $label tile download after 3 consecutive rate-limit/503 responses ($ok/$total cached)")
                    _status.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 0f,
                            downloadLabel = "",
                            lastMessage = "Tile server rate-limited; cached $ok/$total tiles for $label. Try again later."
                        )
                    }
                }
                resumedCount > 0 -> {
                    _status.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 1f,
                            downloadLabel = "",
                            lastMessage = "Resumed $label: +$newlyWritten new ($ok/$total cached)$capSuffix!"
                        )
                    }
                }
                else -> {
                    _status.update {
                        it.copy(
                            isDownloading = false,
                            downloadProgress = 1f,
                            downloadLabel = "",
                            lastMessage = "Cached $ok/$total offline tiles for $label$capSuffix!"
                        )
                    }
                }
            }
            refreshStatus()
            reInspectLastCorridorIfPresent()
        } catch (e: CancellationException) {
            finishCancelled(
                notifyTilesChanged = newlyWritten > 0,
                customMessage = "Paused $label ($ok/$total saved) — tap to resume."
            )
            reInspectLastCorridorIfPresent()
            throw e
        } catch (e: Exception) {
            if (newlyWritten > 0) {
                _tileRevision.update { it + 1 }
            }
            _status.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = 0f,
                    downloadLabel = "",
                    lastMessage = "Tile download failed: ${e.message ?: "Check Wi-Fi"}"
                )
            }
            reInspectLastCorridorIfPresent()
        } finally {
            activeConnection.set(null)
            if (_status.value.isDownloading) {
                _status.update { it.copy(isDownloading = false, downloadLabel = "") }
            }
        }
    }

    suspend fun clearTileCache(layer: MapLayerMode? = null) = withContext(Dispatchers.IO) {
        if (layer == MapLayerMode.VECTOR || layer == MapLayerMode.GLOBE) return@withContext
        downloadMutex.withLock {
            cacheGeneration.incrementAndGet()
            val message = when (layer) {
                MapLayerMode.DARK_TILES -> {
                    val dir = File(tilesDir, DARK_LAYER_KEY)
                    if (dir.exists()) dir.deleteRecursively()
                    purgeLegacyDarkTilesIfPresent()
                    evictLayerFromMemory("$DARK_LAYER_KEY/")
                    "Cleared cached Dark Map tiles."
                }
                MapLayerMode.SATELLITE -> {
                    val dir = File(tilesDir, SAT_LAYER_KEY)
                    if (dir.exists()) dir.deleteRecursively()
                    evictLayerFromMemory("$SAT_LAYER_KEY/")
                    "Cleared cached Satellite tiles."
                }
                null, MapLayerMode.VECTOR, MapLayerMode.GLOBE -> {
                    tilesDir.deleteRecursively()
                    tilesDir.mkdirs()
                    tileMemCache.evictAll()
                    missingTiles.evictAll()
                    "Cleared cached map tiles."
                }
            }
            _tileRevision.update { it + 1 }
            _status.update { it.copy(lastMessage = message) }
            refreshStatus()
            reInspectLastCorridorIfPresent()
        }
    }

    private fun evictLayerFromMemory(prefix: String) {
        tileMemCache.snapshot().keys.forEach { key ->
            if (key.startsWith(prefix)) tileMemCache.remove(key)
        }
        missingTiles.snapshot().keys.forEach { key ->
            if (key.startsWith(prefix)) missingTiles.remove(key)
        }
    }

    class TileDrawMatch {
        var bitmap: Bitmap? = null
        var srcLeft = 0
        var srcTop = 0
        var srcRight = 0
        var srcBottom = 0
    }

    /**
     * Zero-allocation best-tile lookup with parent fallback (up to 2 ancestor zoom levels >= Z3).
     * Exact misses still kick off async decode so sharp tiles pop in smoothly via [tileRevision].
     */
    fun getBestCachedTile(layer: MapLayerMode, z: Int, x: Int, y: Int, out: TileDrawMatch): Boolean {
        val exact = getCachedTileBitmap(layer, z, x, y)
        if (exact != null && !exact.isRecycled) {
            out.bitmap = exact
            out.srcLeft = 0
            out.srcTop = 0
            out.srcRight = exact.width
            out.srcBottom = exact.height
            return true
        }
        for (dz in 1..2) {
            val pz = z - dz
            if (pz < 3) break
            val px = x shr dz
            val py = y shr dz
            val parent = getCachedTileBitmap(layer, pz, px, py) ?: continue
            if (parent.isRecycled) continue
            val scale = 1 shl dz
            val subX = x and (scale - 1)
            val subY = y and (scale - 1)
            val w = parent.width
            val h = parent.height
            out.bitmap = parent
            out.srcLeft = (subX * w) / scale
            out.srcTop = (subY * h) / scale
            out.srcRight = ((subX + 1) * w) / scale
            out.srcBottom = ((subY + 1) * h) / scale
            return true
        }
        out.bitmap = null
        return false
    }

    /** Non-blocking tile lookup safe to call from Compose Canvas. Decodes off the UI thread. */
    fun getCachedTileBitmap(layer: MapLayerMode, z: Int, x: Int, y: Int): Bitmap? {
        val layerKey = if (layer == MapLayerMode.SATELLITE) SAT_LAYER_KEY else DARK_LAYER_KEY
        val memKey = "$layerKey/$z/$x/$y"
        tileMemCache.get(memKey)?.let { return it }
        if (missingTiles.get(memKey) != null) return null

        val gen = cacheGeneration.get()
        if (inFlightDecodes.add(memKey)) {
            decodeScope.launch {
                try {
                    val file = tileFile(layerKey, z, x, y)
                    if (!file.exists()) {
                        missingTiles.put(memKey, true)
                    } else {
                        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
                        if (boundsOpts.outWidth !in 64..1024 || boundsOpts.outHeight !in 64..1024) {
                            runCatching { file.delete() }
                            missingTiles.put(memKey, true)
                        } else {
                            val opts = BitmapFactory.Options().apply {
                                inPreferredConfig = Bitmap.Config.RGB_565
                            }
                            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)
                            if (bmp != null) {
                                if (cacheGeneration.get() == gen) {
                                    tileMemCache.put(memKey, bmp)
                                    _tileRevision.update { it + 1 }
                                }
                            } else {
                                runCatching { file.delete() }
                                missingTiles.put(memKey, true)
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // Guard against corrupt tile files or OOM
                } finally {
                    inFlightDecodes.remove(memKey)
                }
            }
        }
        return null
    }

    private fun tileFile(layerKey: String, z: Int, x: Int, y: Int): File {
        return File(tilesDir, "$layerKey/$z/$x/$y.png")
    }

    private fun finishCancelled(notifyTilesChanged: Boolean = false, customMessage: String? = null) {
        if (notifyTilesChanged) {
            _tileRevision.update { it + 1 }
        }
        _status.update {
            it.copy(
                isDownloading = false,
                downloadProgress = 0f,
                downloadLabel = "",
                lastMessage = customMessage ?: "Download cancelled."
            )
        }
        refreshStatus()
    }

    private fun fetchText(urlStr: String): String {
        val res = fetchBytes(urlStr, MAX_GEOJSON_BYTES, requireImage = false)
        val bytes = res.bytes
            ?: throw IllegalStateException(
                if (res.httpCode > 0) "HTTP ${res.httpCode} response" else "Empty or invalid response"
            )
        return String(bytes, Charsets.UTF_8)
    }

    private fun isAllowedUrl(url: URL): Boolean {
        if (!url.protocol.equals("https", ignoreCase = true)) return false
        val host = url.host?.lowercase(Locale.ROOT) ?: return false
        return host in ALLOWED_HOSTS
    }

    private fun fetchBytes(urlStr: String, maxBytes: Int, requireImage: Boolean = false): FetchResult {
        var currentUrl = runCatching { URL(urlStr) }.getOrNull() ?: return FetchResult(null, -1, null)
        if (!isAllowedUrl(currentUrl)) return FetchResult(null, -1, null)

        for (redirectCount in 0..MAX_REDIRECTS) {
            if (cancelFlag.get()) return FetchResult(null, -1, null)
            val conn = currentUrl.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 25_000
            conn.setRequestProperty("User-Agent", "AeroSpeed-Android/${BuildConfig.VERSION_NAME}")
            activeConnection.set(conn)
            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == 307 || code == 308
                ) {
                    if (redirectCount >= MAX_REDIRECTS) return FetchResult(null, code, null)
                    val location = conn.getHeaderField("Location")?.trim()
                    if (location.isNullOrEmpty()) return FetchResult(null, code, null)
                    val nextUrl = runCatching { URL(currentUrl, location) }.getOrNull()
                        ?: return FetchResult(null, code, null)
                    if (!isAllowedUrl(nextUrl)) {
                        DiagnosticsLogger.log("MAPS", "Blocked disallowed redirect host: ${nextUrl.protocol}://${nextUrl.host}")
                        return FetchResult(null, code, null)
                    }
                    currentUrl = nextUrl
                    continue
                }

                if (code !in 200..299) {
                    val retryAfterSec = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.coerceAtLeast(0L)
                    return FetchResult(null, code, retryAfterSec)
                }

                if (!isAllowedUrl(conn.url)) return FetchResult(null, code, null)
                if (requireImage) {
                    val contentType = conn.contentType?.lowercase(Locale.ROOT)
                    if (contentType == null || !contentType.startsWith("image/")) {
                        return FetchResult(null, code, null)
                    }
                }

                val bytes = conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        if (cancelFlag.get()) return FetchResult(null, code, null)
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) return FetchResult(null, code, null)
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                }
                return FetchResult(bytes, code, null)
            } finally {
                activeConnection.compareAndSet(conn, null)
                conn.disconnect()
            }
        }
        return FetchResult(null, -1, null)
    }

    private fun pruneTileCacheIfNeeded() {
        val files = mutableListOf<File>()
        var totalBytes = 0L
        tilesDir.walkTopDown().forEach { f ->
            if (f.isFile) {
                files.add(f)
                totalBytes += f.length()
            }
        }
        if (totalBytes <= MAX_DISK_TILE_BYTES) return

        files.sortBy { it.lastModified() }
        var deletedCount = 0
        for (f in files) {
            if (totalBytes <= TARGET_DISK_TILE_BYTES) break
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) {
                totalBytes -= len
                deletedCount++
                pruneEmptyParentDirs(f.parentFile)
            }
        }
        if (deletedCount > 0) {
            DiagnosticsLogger.log("MAPS", "Pruned $deletedCount oldest cached tiles to stay within disk quota")
        }
    }

    private fun pruneEmptyParentDirs(startDir: File?) {
        val rootCanonical = runCatching { tilesDir.canonicalFile }.getOrElse { tilesDir.absoluteFile }
        var dir = startDir
        while (dir != null) {
            val dirCanonical = runCatching { dir.canonicalFile }.getOrElse { dir.absoluteFile }
            if (dirCanonical == rootCanonical) break
            if (!dirCanonical.path.startsWith(rootCanonical.path)) break
            val children = dir.listFiles()
            if (children != null && children.isEmpty()) {
                if (!runCatching { dir.delete() }.getOrDefault(false)) break
                dir = dir.parentFile
            } else {
                break
            }
        }
    }

    private fun isValidGlobeImageBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val isPng = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
        val isJpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        val isWebp = bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        if (!isPng && !isJpeg && !isWebp) return false
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        return boundsOpts.outWidth in 256..8192 && boundsOpts.outHeight in 128..4096
    }

    private fun isValidCachedTileFile(file: File): Boolean {
        if (!file.exists() || file.length() <= 100L) return false
        val header = ByteArray(12)
        val read = try {
            file.inputStream().use { it.read(header) }
        } catch (_: Exception) {
            runCatching { file.delete() }
            return false
        }
        if (read < 12) {
            runCatching { file.delete() }
            return false
        }
        val isPng = header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte() &&
            header[4] == 0x0D.toByte() && header[5] == 0x0A.toByte() &&
            header[6] == 0x1A.toByte() && header[7] == 0x0A.toByte()
        val isJpeg = header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()
        val isWebp = header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() &&
            header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte()
        if (!isPng && !isJpeg && !isWebp) {
            runCatching { file.delete() }
            return false
        }
        return true
    }

    private fun isValidImageTileBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val isPng = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
        val isJpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        val isWebp = bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        if (!isPng && !isJpeg && !isWebp) return false
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        return boundsOpts.outWidth in 64..1024 && boundsOpts.outHeight in 64..1024
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile
        parent?.mkdirs()
        val tmp = File(parent, "${target.name}.tmp")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            runCatching { if (tmp.exists()) tmp.delete() }
            throw e
        }
    }

    /** Compacts GeoJSON Polygon/MultiPolygon/LineString/MultiLineString into flat quantized coordinate arrays */
    private fun extractGeoJsonCoords(raw: String, isLineOnly: Boolean, minPoints: Int): JSONArray {
        val root = JSONObject(raw)
        val features = root.getJSONArray("features")
        val out = JSONArray()

        fun packRing(ring: JSONArray) {
            if (ring.length() < minPoints) return
            val flat = JSONArray()
            var lastLon = 999.0
            var lastLat = 999.0
            for (k in 0 until ring.length()) {
                val pt = ring.getJSONArray(k)
                val lon = (pt.getDouble(0) * 100.0).roundToInt() / 100.0
                val lat = (pt.getDouble(1) * 100.0).roundToInt() / 100.0
                if (k == 0 || k == ring.length() - 1 || abs(lon - lastLon) >= 0.04 || abs(lat - lastLat) >= 0.04) {
                    flat.put(lon)
                    flat.put(lat)
                    lastLon = lon
                    lastLat = lat
                }
            }
            if (flat.length() >= minPoints * 2) out.put(flat)
        }

        for (i in 0 until features.length()) {
            val geom = features.getJSONObject(i).optJSONObject("geometry") ?: continue
            val type = geom.optString("type")
            val coords = geom.optJSONArray("coordinates") ?: continue
            when (type) {
                "Polygon" -> if (!isLineOnly && coords.length() > 0) packRing(coords.getJSONArray(0))
                "MultiPolygon" -> if (!isLineOnly) {
                    for (p in 0 until coords.length()) {
                        val poly = coords.getJSONArray(p)
                        if (poly.length() > 0) packRing(poly.getJSONArray(0))
                    }
                }
                "LineString" -> packRing(coords)
                "MultiLineString" -> {
                    for (l in 0 until coords.length()) packRing(coords.getJSONArray(l))
                }
            }
        }
        return out
    }

    private fun extractCities(raw: String): JSONArray {
        val root = JSONObject(raw)
        val features = root.getJSONArray("features")
        val out = JSONArray()
        for (i in 0 until features.length()) {
            val f = features.getJSONObject(i)
            val props = f.optJSONObject("properties") ?: continue
            val geom = f.optJSONObject("geometry") ?: continue
            val coords = geom.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val name = props.optString("name", "").ifBlank { props.optString("NAME", "") }
            if (name.isBlank()) continue
            val country = props.optString("adm0name", "").ifBlank { props.optString("ADM0NAME", "") }
            val rank = props.optInt("scalerank", props.optInt("SCALERANK", 5))
            val obj = JSONObject()
            obj.put("n", name)
            obj.put("co", country)
            obj.put("lon", (coords.getDouble(0) * 1000.0).roundToInt() / 1000.0)
            obj.put("lat", (coords.getDouble(1) * 1000.0).roundToInt() / 1000.0)
            obj.put("r", rank)
            out.put(obj)
        }
        return out
    }

    fun lonToTileX(lon: Double, zoom: Int): Int {
        val n = 1 shl zoom
        return floor(((lon + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
    }

    fun latToTileY(lat: Double, zoom: Int): Int {
        val n = 1 shl zoom
        val y = floor(AviationMath.latToMercatorY(lat) * n).toInt()
        return y.coerceIn(0, n - 1)
    }
}
