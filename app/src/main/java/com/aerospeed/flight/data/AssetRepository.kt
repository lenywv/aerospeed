package com.aerospeed.flight.data

import android.content.Context
import com.aerospeed.flight.service.DiagnosticsLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Loads ultra-lightweight bundled assets (~98 KB total in APK) AND optional
 * user-downloaded HD 50m offline vector packs stored persistently in filesDir/maps/.
 */
class AssetRepository(private val context: Context) {

    @Volatile var baseLandPolygons: List<FloatArray> = emptyList()
        private set
    @Volatile var hdLandPolygons: List<FloatArray> = emptyList()
        private set
    @Volatile var hdBorderLines: List<FloatArray> = emptyList()
        private set
    @Volatile var hdLakePolygons: List<FloatArray> = emptyList()
        private set
    @Volatile var hdCities: List<WorldCity> = emptyList()
        private set
    @Volatile var airports: List<Airport> = emptyList()
        private set
    @Volatile var egm96Grid: Array<DoubleArray> = emptyArray()
        private set

    private val _assetsRevision = MutableStateFlow(0)
    val assetsRevision: StateFlow<Int> = _assetsRevision.asStateFlow()

    val activeLandPolygons: List<FloatArray>
        get() = if (hdLandPolygons.isNotEmpty()) hdLandPolygons else baseLandPolygons

    val hasHdPack: Boolean
        get() = hdLandPolygons.isNotEmpty()

    private val mapsDir: File
        get() = File(context.filesDir, "maps").apply { mkdirs() }

    fun loadAll() {
        loadBundledAssets()
        reloadHdMapPack()
    }

    private fun loadBundledAssets() {
        // 1. Base 110m world land polygons (packed as flat [lon0, lat0, lon1, lat1, ...])
        try {
            val raw = context.assets.open("world_land_110m.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(raw)
            val polys = ArrayList<FloatArray>(arr.length())
            for (i in 0 until arr.length()) {
                val ring = arr.getJSONArray(i)
                val pts = FloatArray(ring.length() * 2)
                for (j in 0 until ring.length()) {
                    val p = ring.getJSONArray(j)
                    pts[j * 2] = p.getDouble(0).toFloat()
                    pts[j * 2 + 1] = p.getDouble(1).toFloat()
                }
                if (pts.size >= 6) polys.add(pts)
            }
            baseLandPolygons = polys
        } catch (e: Exception) {
            DiagnosticsLogger.log("ASSETS", "Failed loading world_land_110m.json: ${e::class.java.simpleName}: ${e.message}")
            baseLandPolygons = emptyList()
        }

        // 2. Airports (197 enriched Indian + global hubs)
        try {
            val raw = context.assets.open("airports.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(raw)
            val list = ArrayList<Airport>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    Airport(
                        code = o.getString("c"),
                        name = o.getString("n"),
                        country = o.optString("co", ""),
                        lat = o.getDouble("lat"),
                        lon = o.getDouble("lon"),
                        elevationFt = o.optInt("el", 100),
                        tzOffsetMin = o.optInt("tz", 0),
                        aliases = o.optString("al", ""),
                        tzId = o.optString("tzId", "").ifBlank { null }
                    )
                )
            }
            airports = list
        } catch (e: Exception) {
            DiagnosticsLogger.log("ASSETS", "Failed loading airports.json: ${e::class.java.simpleName}: ${e.message}")
            airports = emptyList()
        }

        // 3. EGM96 15-deg Geoid Grid
        try {
            val raw = context.assets.open("egm96_grid.json").bufferedReader().use { it.readText() }
            val obj = JSONObject(raw)
            val vals = obj.getJSONArray("values")
            egm96Grid = Array(vals.length()) { r ->
                val row = vals.getJSONArray(r)
                DoubleArray(row.length()) { c -> row.getDouble(c) }
            }
        } catch (e: Exception) {
            DiagnosticsLogger.log("ASSETS", "Failed loading egm96_grid.json: ${e::class.java.simpleName}: ${e.message}")
            egm96Grid = emptyArray()
        }
        _assetsRevision.update { it + 1 }
    }

    fun reloadHdMapPack() {
        val landFile = File(mapsDir, "hd_land_50m.json")
        val bordersFile = File(mapsDir, "hd_borders_50m.json")
        val lakesFile = File(mapsDir, "hd_lakes_50m.json")
        val citiesFile = File(mapsDir, "hd_cities_50m.json")

        hdLandPolygons = if (landFile.exists()) loadPackedRings(landFile) else emptyList()
        hdBorderLines = if (bordersFile.exists()) loadPackedRings(bordersFile) else emptyList()
        hdLakePolygons = if (lakesFile.exists()) loadPackedRings(lakesFile) else emptyList()
        hdCities = if (citiesFile.exists()) loadCities(citiesFile) else emptyList()
        _assetsRevision.update { it + 1 }
    }

    fun hdPackSizeBytes(): Long {
        val names = listOf("hd_land_50m.json", "hd_borders_50m.json", "hd_lakes_50m.json", "hd_cities_50m.json")
        return names.sumOf { File(mapsDir, it).let { f -> if (f.exists()) f.length() else 0L } }
    }

    private fun loadPackedRings(file: File): List<FloatArray> {
        return try {
            val arr = JSONArray(file.readText())
            val out = ArrayList<FloatArray>(arr.length())
            for (i in 0 until arr.length()) {
                val ring = arr.getJSONArray(i)
                val pts = FloatArray(ring.length())
                for (j in 0 until ring.length()) {
                    pts[j] = ring.getDouble(j).toFloat()
                }
                if (pts.size >= 4) out.add(pts)
            }
            out
        } catch (e: Exception) {
            DiagnosticsLogger.log("ASSETS", "Failed reading packed rings ${file.name}: ${e::class.java.simpleName}")
            emptyList()
        }
    }

    private fun loadCities(file: File): List<WorldCity> {
        return try {
            val arr = JSONArray(file.readText())
            val out = ArrayList<WorldCity>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    WorldCity(
                        name = o.getString("n"),
                        country = o.optString("co", ""),
                        lat = o.getDouble("lat"),
                        lon = o.getDouble("lon"),
                        rank = o.optInt("r", 5)
                    )
                )
            }
            out
        } catch (e: Exception) {
            DiagnosticsLogger.log("ASSETS", "Failed reading cities ${file.name}: ${e::class.java.simpleName}")
            emptyList()
        }
    }

    fun searchAirports(query: String, limit: Int = 30): List<Airport> =
        Companion.searchAirports(airports, query, limit)

    fun findAirportByCode(code: String?): Airport? =
        Companion.findAirportByCode(airports, code)

    fun findNearestAirport(lat: Double, lon: Double, maxDistMeters: Double = 25_000.0): Airport? {
        var bestDistM = maxDistMeters
        var best: Airport? = null
        for (apt in airports) {
            val d = AviationMath.haversineMeters(lat, lon, apt.lat, apt.lon)
            if (d <= bestDistM) {
                bestDistM = d
                best = apt
            }
        }
        return best
    }

    /** Offline "Flying Over / Nearest City or Airport" indicator */
    fun findNearestPlace(lat: Double, lon: Double): NearestPlace? {
        var bestDistM = Double.MAX_VALUE
        var bestName = ""
        var bestCode: String? = null
        var bestLat = 0.0
        var bestLon = 0.0

        for (apt in airports) {
            val d = AviationMath.haversineMeters(lat, lon, apt.lat, apt.lon)
            if (d < bestDistM) {
                bestDistM = d
                bestName = apt.name
                bestCode = apt.code
                bestLat = apt.lat
                bestLon = apt.lon
            }
        }
        for (city in hdCities) {
            val d = AviationMath.haversineMeters(lat, lon, city.lat, city.lon)
            if (d < bestDistM) {
                bestDistM = d
                bestName = city.name
                bestCode = null
                bestLat = city.lat
                bestLon = city.lon
            }
        }
        if (bestName.isEmpty()) return null

        val brgFromPlace = AviationMath.bearingDegrees(bestLat, bestLon, lat, lon)
        return NearestPlace(
            name = bestName,
            code = bestCode,
            distanceNm = bestDistM / AviationMath.METERS_PER_NM,
            bearingFromPlace = AviationMath.cardinalShort(brgFromPlace)
        )
    }

    companion object {
        /**
         * Ranked fuzzy search across IATA code, city name, country, and aliases.
         * Uses Locale.ROOT so Turkish/Azerbaijani locales match 'I'/'i' consistently.
         */
        fun searchAirports(airports: List<Airport>, query: String, limit: Int = 30): List<Airport> {
            val q = query.trim().lowercase(Locale.ROOT)
            if (q.isEmpty()) return airports.take(limit)

            return airports.mapNotNull { apt ->
                val code = apt.code.lowercase(Locale.ROOT)
                val name = apt.name.lowercase(Locale.ROOT)
                val country = apt.country.lowercase(Locale.ROOT)
                val aliases = apt.aliases.lowercase(Locale.ROOT)

                val score = when {
                    code == q -> 100
                    name == q -> 95
                    name.startsWith(q) -> 90
                    aliases.startsWith(q) || aliases.contains(" $q") -> 85
                    code.startsWith(q) -> 80
                    name.contains(q) -> 70
                    aliases.contains(q) -> 65
                    country.startsWith(q) -> 55
                    country.contains(q) -> 45
                    else -> 0
                }
                if (score > 0) apt to score else null
            }.sortedWith(compareByDescending<Pair<Airport, Int>> { it.second }.thenBy { it.first.code })
                .take(limit)
                .map { it.first }
        }

        fun findAirportByCode(airports: List<Airport>, code: String?): Airport? {
            if (code.isNullOrBlank()) return null
            val up = code.trim().uppercase(Locale.ROOT)
            return airports.firstOrNull { it.code == up }
        }
    }
}
