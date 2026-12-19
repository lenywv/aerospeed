package com.aerospeed.flight.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Crash-safe SQLite Flight Logbook (zero KSP/Room overhead).
 * Persists flight sessions and full track points immediately as you fly,
 * and exports standard GPX 1.1 files via Android FileProvider.
 */
class FlightDatabase(private val context: Context) :
    SQLiteOpenHelper(context, "aerospeed_flights.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE flights (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                start_time_ms INTEGER NOT NULL,
                end_time_ms INTEGER NOT NULL,
                dep_code TEXT,
                arr_code TEXT,
                max_speed_ms REAL NOT NULL,
                max_alt_m REAL NOT NULL,
                total_dist_m REAL NOT NULL,
                elapsed_sec INTEGER NOT NULL,
                min_g REAL NOT NULL,
                max_g REAL NOT NULL,
                point_count INTEGER NOT NULL,
                is_simulated INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE track_points (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                flight_id INTEGER NOT NULL,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                msl_alt_m REAL NOT NULL,
                wgs_alt_m REAL NOT NULL,
                speed_ms REAL NOT NULL,
                heading_deg REAL NOT NULL,
                pressure_hpa REAL,
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_track_flight ON track_points(flight_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun createFlight(depCode: String?, arrCode: String?, isSimulated: Boolean): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("start_time_ms", now)
            put("end_time_ms", now)
            put("dep_code", depCode)
            put("arr_code", arrCode)
            put("max_speed_ms", 0.0)
            put("max_alt_m", 0.0)
            put("total_dist_m", 0.0)
            put("elapsed_sec", 0L)
            put("min_g", 1.0f)
            put("max_g", 1.0f)
            put("point_count", 0)
            put("is_simulated", if (isSimulated) 1 else 0)
        }
        return writableDatabase.insert("flights", null, cv)
    }

    fun appendPointsAndUpdateFlight(
        flightId: Long,
        points: List<TrackPoint>,
        depCode: String?,
        arrCode: String?,
        maxSpeedMs: Double,
        maxAltM: Double,
        totalDistM: Double,
        elapsedSec: Long,
        minG: Float,
        maxG: Float,
        totalPointCount: Int
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (pt in points) {
                val pcv = ContentValues().apply {
                    put("flight_id", flightId)
                    put("lat", pt.lat)
                    put("lon", pt.lon)
                    put("msl_alt_m", pt.mslAltM)
                    put("wgs_alt_m", pt.wgsAltM)
                    put("speed_ms", pt.speedMs)
                    put("heading_deg", pt.headingDeg)
                    if (pt.pressureHpa != null) put("pressure_hpa", pt.pressureHpa) else putNull("pressure_hpa")
                    put("timestamp_ms", pt.timestampMs)
                }
                db.insert("track_points", null, pcv)
            }

            val fcv = ContentValues().apply {
                put("end_time_ms", System.currentTimeMillis())
                put("dep_code", depCode)
                put("arr_code", arrCode)
                put("max_speed_ms", maxSpeedMs)
                put("max_alt_m", maxAltM)
                put("total_dist_m", totalDistM)
                put("elapsed_sec", elapsedSec)
                put("min_g", minG)
                put("max_g", maxG)
                put("point_count", totalPointCount)
            }
            db.update("flights", fcv, "id = ?", arrayOf(flightId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getAllFlights(): List<FlightRecord> {
        val out = mutableListOf<FlightRecord>()
        readableDatabase.rawQuery(
            "SELECT id, start_time_ms, end_time_ms, dep_code, arr_code, max_speed_ms, max_alt_m, total_dist_m, elapsed_sec, min_g, max_g, point_count, is_simulated FROM flights ORDER BY start_time_ms DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readFlightRecord(c))
            }
        }
        return out
    }

    /**
     * Finds the most recent real flight updated after [minEndTimeMs] on a compatible route
     * so an unexpected crash or OS kill mid-flight resumes the same log instead of fragmenting it.
     */
    fun findResumableFlight(
        depCode: String?,
        arrCode: String?,
        minEndTimeMs: Long
    ): FlightRecord? {
        readableDatabase.rawQuery(
            "SELECT id, start_time_ms, end_time_ms, dep_code, arr_code, max_speed_ms, max_alt_m, total_dist_m, elapsed_sec, min_g, max_g, point_count, is_simulated FROM flights WHERE is_simulated = 0 AND end_time_ms >= ? ORDER BY end_time_ms DESC LIMIT 1",
            arrayOf(minEndTimeMs.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val rec = readFlightRecord(c)
            val routeCompatible =
                (rec.depCode == depCode && rec.arrCode == arrCode) ||
                    (rec.depCode.isNullOrBlank() && rec.arrCode.isNullOrBlank()) ||
                    (depCode.isNullOrBlank() && arrCode.isNullOrBlank())
            return if (routeCompatible) rec else null
        }
    }

    private fun readFlightRecord(c: android.database.Cursor): FlightRecord = FlightRecord(
        id = c.getLong(0),
        startTimeMs = c.getLong(1),
        endTimeMs = c.getLong(2),
        depCode = if (c.isNull(3)) null else c.getString(3),
        arrCode = if (c.isNull(4)) null else c.getString(4),
        maxSpeedMs = c.getDouble(5),
        maxAltM = c.getDouble(6),
        totalDistM = c.getDouble(7),
        elapsedSeconds = c.getLong(8),
        minG = c.getFloat(9),
        maxG = c.getFloat(10),
        pointCount = c.getInt(11),
        isSimulated = c.getInt(12) == 1
    )

    fun getRecentTrackPoints(flightId: Long, limit: Int = 900): List<TrackPoint> {
        val out = mutableListOf<TrackPoint>()
        readableDatabase.rawQuery(
            "SELECT lat, lon, msl_alt_m, wgs_alt_m, speed_ms, heading_deg, pressure_hpa, timestamp_ms FROM track_points WHERE flight_id = ? ORDER BY id DESC LIMIT ?",
            arrayOf(flightId.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    TrackPoint(
                        lat = c.getDouble(0),
                        lon = c.getDouble(1),
                        mslAltM = c.getDouble(2),
                        wgsAltM = c.getDouble(3),
                        speedMs = c.getDouble(4),
                        headingDeg = c.getDouble(5),
                        pressureHpa = if (c.isNull(6)) null else c.getFloat(6),
                        timestampMs = c.getLong(7)
                    )
                )
            }
        }
        out.reverse()
        return out
    }

    fun getTrackPoints(flightId: Long): List<TrackPoint> {
        val out = mutableListOf<TrackPoint>()
        readableDatabase.rawQuery(
            "SELECT lat, lon, msl_alt_m, wgs_alt_m, speed_ms, heading_deg, pressure_hpa, timestamp_ms FROM track_points WHERE flight_id = ? ORDER BY id ASC",
            arrayOf(flightId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    TrackPoint(
                        lat = c.getDouble(0),
                        lon = c.getDouble(1),
                        mslAltM = c.getDouble(2),
                        wgsAltM = c.getDouble(3),
                        speedMs = c.getDouble(4),
                        headingDeg = c.getDouble(5),
                        pressureHpa = if (c.isNull(6)) null else c.getFloat(6),
                        timestampMs = c.getLong(7)
                    )
                )
            }
        }
        return out
    }

    fun deleteFlight(flightId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("track_points", "flight_id = ?", arrayOf(flightId.toString()))
            db.delete("flights", "id = ?", arrayOf(flightId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun exportFlightToGpxUri(flight: FlightRecord, overridePoints: List<TrackPoint>? = null): Uri? {
        val pts = overridePoints ?: getTrackPoints(flight.id)
        if (pts.isEmpty()) return null

        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val routeLabel = if (!flight.depCode.isNullOrBlank() && !flight.arrCode.isNullOrBlank()) {
            "${flight.depCode}_to_${flight.arrCode}"
        } else {
            "Flight_${flight.id}"
        }

        val sb = StringBuilder(pts.size * 180 + 512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"AeroSpeed Android v3.0\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <metadata>\n")
        sb.append("    <name>$routeLabel - AeroSpeed</name>\n")
        sb.append("    <time>${iso.format(Date(flight.startTimeMs))}</time>\n")
        sb.append("  </metadata>\n")
        sb.append("  <trk>\n")
        sb.append("    <name>$routeLabel</name>\n")
        sb.append("    <trkseg>\n")
        for (pt in pts) {
            sb.append(
                String.format(
                    Locale.US,
                    "      <trkpt lat=\"%.6f\" lon=\"%.6f\"><ele>%.1f</ele><time>%s</time>" +
                        "<extensions><speed>%.2f</speed><course>%.1f</course>%s</extensions></trkpt>\n",
                    pt.lat,
                    pt.lon,
                    pt.mslAltM,
                    iso.format(Date(pt.timestampMs)),
                    pt.speedMs,
                    pt.headingDeg,
                    if (pt.pressureHpa != null) String.format(Locale.US, "<cabin_hpa>%.1f</cabin_hpa>", pt.pressureHpa) else ""
                )
            )
        }
        sb.append("    </trkseg>\n  </trk>\n</gpx>\n")

        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val fileName = "AeroSpeed_${routeLabel}_${flight.startTimeMs / 1000}.gpx"
        val outFile = File(exportsDir, fileName)
        outFile.writeText(sb.toString())

        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
    }
}
