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
 * 2. Route Corridor & Regional Offline Tile Packs (Carto Dark / Esri Satellite)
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

    companion object {
        private const val NE_BASE = "https://raw.githubusercontent.com/martynafford/natural-earth-geojson/master/50m"
        private const val URL_LAND_50M = "$NE_BASE/physical/ne_50m_land.json"
        private const val URL_BORDERS_50M = "$NE_BASE/cultural/ne_50m_admin_0_boundary_lines_land.json"
        private const val URL_LAKES_50M = "$NE_BASE/physical/ne_50m_lakes.json"
        private const val URL_CITIES_50M = "$NE_BASE/cultural/ne_50m_populated_places_simple.json"
        private const val MAX_GEOJSON_BYTES = 15 * 1024 * 1024
        private const val MAX_TILE_BYTES = 512 * 1024
        private val CARTO_SHARDS = arrayOf("a", "b", "c", "d")
    }

    fun refreshStatus() {
        val hdBytes = assets.hdPackSizeBytes()
        var tileCount = 0
        var tileBytes = 0L
        tilesDir.walkTopDown().forEach { f ->
            if (f.isFile) {
                tileCount++
                tileBytes += f.length()
            }
        }
        _status.update {
            it.copy(
                hasHdVectorPack = assets.hasHdPack,
                hdVectorSizeMb = hdBytes / (1024f * 1024f),
                cachedTileCount = tileCount,
                cachedTileSizeMb = tileBytes / (1024f * 1024f)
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

    fun clearHdVectorPackAsync() {
        downloadScope.launch { clearHdVectorPack() }
    }

    fun clearTileCacheAsync() {
        downloadScope.launch { clearTileCache() }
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
            mapsDir.listFiles()?.forEach { it.delete() }
            assets.reloadHdMapPack()
            _status.update { it.copy(lastMessage = "Cleared HD vector pack (using lightweight 110m base).") }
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
            val tileLayerKey = if (layer == MapLayerMode.SATELLITE) "sat" else "dark"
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

            // Cap at 650 tiles per click to be fast and polite to free tile servers
            val capped = tileCoords.size > 650
            val limited = tileCoords.take(650)
            downloadTiles(tileLayerKey, limited, "${dep.code}→${arr.code}", capped)
        }
    }

    private suspend fun downloadTiles(
        layerKey: String,
        tiles: List<Triple<Int, Int, Int>>,
        label: String,
        capped: Boolean = false
    ) {
        cancelFlag.set(false)
        _status.update {
            it.copy(
                isDownloading = true,
                downloadLabel = "Caching $label (${tiles.size} tiles)...",
                downloadProgress = 0f,
                lastMessage = ""
            )
        }

        try {
            var done = 0
            var ok = 0
            val total = tiles.size.coerceAtLeast(1)

            for ((z, x, y) in tiles) {
                if (cancelFlag.get() || !currentCoroutineContext().isActive) {
                    finishCancelled()
                    return
                }
                val file = tileFile(layerKey, z, x, y)
                if (file.exists() && file.length() > 100) {
                    ok++
                } else {
                    try {
                        val urlStr = if (layerKey == "sat") {
                            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x"
                        } else {
                            val shard = CARTO_SHARDS[(x + y) and 3]
                            "https://$shard.basemaps.cartocdn.com/dark_all/$z/$x/$y.png"
                        }
                        val bytes = fetchBytes(urlStr, MAX_TILE_BYTES, requireImage = true)
                        if (bytes != null && bytes.size > 100 && isValidImageTileBytes(bytes)) {
                            writeBytesAtomically(file, bytes)
                            missingTiles.remove("$layerKey/$z/$x/$y")
                            ok++
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Skip failed tile gracefully
                    }
                    delay(35)
                }
                done++
                if (done % 4 == 0 || done == total) {
                    _status.update {
                        it.copy(
                            downloadProgress = done.toFloat() / total,
                            downloadLabel = "Caching $label ($done/$total)..."
                        )
                    }
                }
            }

            val capSuffix = if (capped) " (capped at 650)" else ""
            _status.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = 1f,
                    downloadLabel = "",
                    lastMessage = "Cached $ok/$total offline tiles for $label$capSuffix!"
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
                    lastMessage = "Tile download failed: ${e.message ?: "Check Wi-Fi"}"
                )
            }
        } finally {
            activeConnection.set(null)
            if (_status.value.isDownloading) {
                _status.update { it.copy(isDownloading = false, downloadLabel = "") }
            }
        }
    }

    suspend fun clearTileCache() = withContext(Dispatchers.IO) {
        downloadMutex.withLock {
            cacheGeneration.incrementAndGet()
            tilesDir.deleteRecursively()
            tilesDir.mkdirs()
            tileMemCache.evictAll()
            missingTiles.evictAll()
            _tileRevision.update { it + 1 }
            _status.update { it.copy(lastMessage = "Cleared cached map tiles.") }
            refreshStatus()
        }
    }

    /** Non-blocking tile lookup safe to call from Compose Canvas. Decodes off the UI thread. */
    fun getCachedTileBitmap(layer: MapLayerMode, z: Int, x: Int, y: Int): Bitmap? {
        val layerKey = if (layer == MapLayerMode.SATELLITE) "sat" else "dark"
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

    private fun finishCancelled() {
        _status.update {
            it.copy(
                isDownloading = false,
                downloadProgress = 0f,
                downloadLabel = "",
                lastMessage = "Download cancelled."
            )
        }
        refreshStatus()
    }

    private fun fetchText(urlStr: String): String {
        val bytes = fetchBytes(urlStr, MAX_GEOJSON_BYTES, requireImage = false)
            ?: throw IllegalStateException("Empty or invalid response")
        return String(bytes, Charsets.UTF_8)
    }

    private fun fetchBytes(urlStr: String, maxBytes: Int, requireImage: Boolean = false): ByteArray? {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 25_000
        conn.setRequestProperty("User-Agent", "AeroSpeed-Android/${BuildConfig.VERSION_NAME}")
        activeConnection.set(conn)
        return try {
            if (conn.responseCode !in 200..299) return null
            if (!conn.url.protocol.equals("https", ignoreCase = true)) return null
            if (requireImage) {
                val contentType = conn.contentType?.lowercase(Locale.ROOT)
                if (contentType == null || !contentType.startsWith("image/")) return null
            }
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    if (cancelFlag.get()) return null
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        } finally {
            activeConnection.compareAndSet(conn, null)
            conn.disconnect()
        }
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
