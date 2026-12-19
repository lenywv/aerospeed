package com.aerospeed.flight.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import androidx.core.content.FileProvider
import com.aerospeed.flight.BuildConfig
import com.aerospeed.flight.service.DiagnosticsLogger
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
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
    SQLiteOpenHelper(context, "aerospeed_flights.db", null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
    }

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
                flight_id INTEGER NOT NULL REFERENCES flights(id) ON DELETE CASCADE,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                msl_alt_m REAL NOT NULL,
                wgs_alt_m REAL NOT NULL,
                speed_ms REAL NOT NULL,
                heading_deg REAL NOT NULL,
                pressure_hpa REAL,
                timestamp_ms INTEGER NOT NULL,
                h_acc_m REAL,
                v_acc_m REAL,
                sats_used INTEGER,
                sats_view INTEGER,
                flight_phase TEXT,
                alt_source TEXT
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_track_flight ON track_points(flight_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            val existingColumns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(track_points)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0) existingColumns.add(c.getString(nameIdx))
                }
            }
            val migrations = listOf(
                "h_acc_m" to "ALTER TABLE track_points ADD COLUMN h_acc_m REAL",
                "v_acc_m" to "ALTER TABLE track_points ADD COLUMN v_acc_m REAL",
                "sats_used" to "ALTER TABLE track_points ADD COLUMN sats_used INTEGER",
                "sats_view" to "ALTER TABLE track_points ADD COLUMN sats_view INTEGER",
                "flight_phase" to "ALTER TABLE track_points ADD COLUMN flight_phase TEXT",
                "alt_source" to "ALTER TABLE track_points ADD COLUMN alt_source TEXT"
            )
            for ((col, sql) in migrations) {
                if (col !in existingColumns) {
                    db.execSQL(sql)
                }
            }
        }
    }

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
        db.beginTransactionNonExclusive()
        try {
            for (pt in points) {
                db.insert("track_points", null, trackPointContentValues(flightId, pt))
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
            val updatedRows = db.update("flights", fcv, "id = ?", arrayOf(flightId.toString()))
            if (updatedRows > 0) {
                db.setTransactionSuccessful()
            } else {
                DiagnosticsLogger.log("DB", "Skipped batch commit for missing/deleted flightId=$flightId")
            }
        } finally {
            db.endTransaction()
        }
    }

    private fun trackPointContentValues(flightId: Long, pt: TrackPoint): ContentValues =
        ContentValues().apply {
            put("flight_id", flightId)
            put("lat", pt.lat)
            put("lon", pt.lon)
            put("msl_alt_m", pt.mslAltM)
            put("wgs_alt_m", pt.wgsAltM)
            put("speed_ms", pt.speedMs)
            put("heading_deg", pt.headingDeg)
            if (pt.pressureHpa != null) put("pressure_hpa", pt.pressureHpa) else putNull("pressure_hpa")
            put("timestamp_ms", pt.timestampMs)
            if (pt.hAccM != null) put("h_acc_m", pt.hAccM) else putNull("h_acc_m")
            if (pt.vAccM != null) put("v_acc_m", pt.vAccM) else putNull("v_acc_m")
            if (pt.satsUsed != null) put("sats_used", pt.satsUsed) else putNull("sats_used")
            if (pt.satsInView != null) put("sats_view", pt.satsInView) else putNull("sats_view")
            if (pt.flightPhase != null) put("flight_phase", pt.flightPhase) else putNull("flight_phase")
            if (pt.altSource != null) put("alt_source", pt.altSource) else putNull("alt_source")
        }

    fun importGpxStream(inputStream: InputStream, displayName: String? = null): FlightRecord? {
        val parsed = GpxParser.parse(inputStream, displayName) ?: return null
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val fcv = ContentValues().apply {
                put("start_time_ms", parsed.startTimeMs)
                put("end_time_ms", parsed.endTimeMs)
                if (parsed.depCode != null) put("dep_code", parsed.depCode) else putNull("dep_code")
                if (parsed.arrCode != null) put("arr_code", parsed.arrCode) else putNull("arr_code")
                put("max_speed_ms", parsed.maxSpeedMs)
                put("max_alt_m", parsed.maxAltM)
                put("total_dist_m", parsed.totalDistM)
                put("elapsed_sec", parsed.elapsedSeconds)
                put("min_g", 1.0f)
                put("max_g", 1.0f)
                put("point_count", parsed.points.size)
                put("is_simulated", 0)
            }
            val flightId = db.insert("flights", null, fcv)
            if (flightId == -1L) return null

            for (pt in parsed.points) {
                db.insert("track_points", null, trackPointContentValues(flightId, pt))
            }
            db.setTransactionSuccessful()
            return FlightRecord(
                id = flightId,
                startTimeMs = parsed.startTimeMs,
                endTimeMs = parsed.endTimeMs,
                depCode = parsed.depCode,
                arrCode = parsed.arrCode,
                maxSpeedMs = parsed.maxSpeedMs,
                maxAltM = parsed.maxAltM,
                totalDistM = parsed.totalDistM,
                elapsedSeconds = parsed.elapsedSeconds,
                minG = 1.0f,
                maxG = 1.0f,
                pointCount = parsed.points.size,
                isSimulated = false
            )
        } finally {
            db.endTransaction()
        }
    }

    fun updateFlightRoute(flightId: Long, depCode: String?, arrCode: String?) {
        val cleanDep = depCode?.trim()?.takeIf { it.isNotEmpty() }
        val cleanArr = arrCode?.trim()?.takeIf { it.isNotEmpty() }
        val cv = ContentValues().apply {
            if (cleanDep != null) put("dep_code", cleanDep) else putNull("dep_code")
            if (cleanArr != null) put("arr_code", cleanArr) else putNull("arr_code")
        }
        writableDatabase.update("flights", cv, "id = ?", arrayOf(flightId.toString()))
    }

    fun deleteEmptyFlights(excludeFlightId: Long? = null) {
        val db = writableDatabase
        if (excludeFlightId != null) {
            db.delete("flights", "point_count = 0 AND id != ?", arrayOf(excludeFlightId.toString()))
        } else {
            db.delete("flights", "point_count = 0", null)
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

    private fun readTrackPoint(c: Cursor): TrackPoint = TrackPoint(
        lat = c.getDouble(0),
        lon = c.getDouble(1),
        mslAltM = c.getDouble(2),
        wgsAltM = c.getDouble(3),
        speedMs = c.getDouble(4),
        headingDeg = c.getDouble(5),
        pressureHpa = if (c.isNull(6)) null else c.getFloat(6),
        timestampMs = c.getLong(7),
        hAccM = if (c.isNull(8)) null else c.getFloat(8),
        vAccM = if (c.isNull(9)) null else c.getFloat(9),
        satsUsed = if (c.isNull(10)) null else c.getInt(10),
        satsInView = if (c.isNull(11)) null else c.getInt(11),
        flightPhase = if (c.isNull(12)) null else c.getString(12),
        altSource = if (c.isNull(13)) null else c.getString(13)
    )

    fun getRecentTrackPoints(flightId: Long, limit: Int = 900): List<TrackPoint> {
        val out = mutableListOf<TrackPoint>()
        readableDatabase.rawQuery(
            "SELECT $TRACK_POINT_COLUMNS FROM track_points WHERE flight_id = ? ORDER BY id DESC LIMIT ?",
            arrayOf(flightId.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readTrackPoint(c))
            }
        }
        out.reverse()
        return out
    }

    fun getTrackPoints(flightId: Long): List<TrackPoint> {
        val out = mutableListOf<TrackPoint>()
        readableDatabase.rawQuery(
            "SELECT $TRACK_POINT_COLUMNS FROM track_points WHERE flight_id = ? ORDER BY id ASC",
            arrayOf(flightId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(readTrackPoint(c))
            }
        }
        return out
    }

    fun deleteFlight(flightId: Long) {
        var startTimeMs: Long? = null
        var depCode: String? = null
        var arrCode: String? = null
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.rawQuery(
                "SELECT start_time_ms, dep_code, arr_code FROM flights WHERE id = ?",
                arrayOf(flightId.toString())
            ).use { c ->
                if (c.moveToFirst()) {
                    startTimeMs = c.getLong(0)
                    depCode = if (c.isNull(1)) null else c.getString(1)
                    arrCode = if (c.isNull(2)) null else c.getString(2)
                }
            }
            db.delete("track_points", "flight_id = ?", arrayOf(flightId.toString()))
            db.delete("flights", "id = ?", arrayOf(flightId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        // Best-effort cleanup of cached GPX exports for the deleted flight
        runCatching {
            val exportsDir = File(context.cacheDir, "exports")
            if (exportsDir.isDirectory) {
                val startSec = startTimeMs?.let { it / 1000L }
                if (startSec != null) {
                    val label = if (!depCode.isNullOrBlank() && !arrCode.isNullOrBlank()) {
                        "${depCode}_to_${arrCode}"
                    } else {
                        "Flight_$flightId"
                    }
                    File(exportsDir, "AeroSpeed_${label}_${startSec}.gpx").takeIf { it.isFile }?.delete()
                    File(exportsDir, "AeroSpeed_${label}_${startSec}.gpx.tmp").takeIf { it.isFile }?.delete()
                }
                val prefix = "AeroSpeed_Flight_${flightId}_"
                exportsDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.startsWith(prefix) && (f.name.endsWith(".gpx") || f.name.endsWith(".gpx.tmp"))) {
                        f.delete()
                    }
                }
            }
        }
    }

    fun exportFlightToGpxUri(flight: FlightRecord, overridePoints: List<TrackPoint>? = null): Uri? {
        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        pruneOldExports(exportsDir)
        val routeLabel = routeLabelFor(flight)
        val fileName = "AeroSpeed_${routeLabel}_${flight.startTimeMs / 1000}.gpx"
        val outFile = File(exportsDir, fileName)
        val tmpFile = File(exportsDir, "$fileName.tmp")

        val writtenCount = try {
            BufferedWriter(OutputStreamWriter(FileOutputStream(tmpFile), Charsets.UTF_8), 32 * 1024).use { writer ->
                if (overridePoints != null) {
                    writeGpxXml(writer, flight, overridePoints.asSequence())
                } else {
                    readableDatabase.rawQuery(
                        "SELECT $TRACK_POINT_COLUMNS FROM track_points WHERE flight_id = ? ORDER BY id ASC",
                        arrayOf(flight.id.toString())
                    ).use { c ->
                        writeGpxXml(
                            writer,
                            flight,
                            sequence {
                                while (c.moveToNext()) {
                                    yield(readTrackPoint(c))
                                }
                            }
                        )
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw e
        }

        if (writtenCount == 0) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            return null
        }

        if (!tmpFile.renameTo(outFile)) {
            try {
                tmpFile.copyTo(outFile, overwrite = true)
            } finally {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
            }
        }

        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
    }

    companion object {
        const val DB_VERSION = 2
        const val GPX_EXT_NS = "https://aerospeed.app/gpx/1"

        private const val TRACK_POINT_COLUMNS =
            "lat, lon, msl_alt_m, wgs_alt_m, speed_ms, heading_deg, pressure_hpa, timestamp_ms, " +
                "h_acc_m, v_acc_m, sats_used, sats_view, flight_phase, alt_source"

        fun pruneOldExports(exportsDir: File, maxAgeMs: Long = 24L * 60L * 60L * 1000L) {
            runCatching {
                val cutoff = System.currentTimeMillis() - maxAgeMs
                exportsDir.listFiles()?.forEach { f ->
                    if (f.isFile && (f.name.endsWith(".tmp") || f.lastModified() < cutoff)) {
                        f.delete()
                    }
                }
            }
        }

        private fun routeLabelFor(flight: FlightRecord): String =
            if (!flight.depCode.isNullOrBlank() && !flight.arrCode.isNullOrBlank()) {
                "${flight.depCode}_to_${flight.arrCode}"
            } else {
                "Flight_${flight.id}"
            }

        private fun escapeXml(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(ch)
                }
            }
        }

        fun writeGpxXml(writer: Appendable, flight: FlightRecord, points: Sequence<TrackPoint>): Int {
            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val reusableDate = Date(flight.startTimeMs)
            val safeLabel = escapeXml(routeLabelFor(flight))

            writer.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            writer.append("<gpx version=\"1.1\" creator=\"AeroSpeed Android v${BuildConfig.VERSION_NAME}\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:as=\"$GPX_EXT_NS\">\n")
            writer.append("  <metadata>\n")
            writer.append("    <name>$safeLabel - AeroSpeed</name>\n")
            writer.append("    <time>${iso.format(reusableDate)}</time>\n")
            writer.append("  </metadata>\n")
            writer.append("  <trk>\n")
            writer.append("    <name>$safeLabel</name>\n")
            writer.append("    <trkseg>\n")

            var count = 0
            for (pt in points) {
                if (!pt.lat.isFinite() || !pt.lon.isFinite() || pt.lat !in -90.0..90.0 || pt.lon !in -180.0..180.0) {
                    continue
                }
                val safeEle = if (pt.mslAltM.isFinite()) pt.mslAltM else 0.0
                reusableDate.time = pt.timestampMs

                writer.append(
                    String.format(
                        Locale.US,
                        "      <trkpt lat=\"%.6f\" lon=\"%.6f\"><ele>%.1f</ele><time>%s</time><extensions>",
                        pt.lat,
                        pt.lon,
                        safeEle,
                        iso.format(reusableDate)
                    )
                )
                if (pt.speedMs.isFinite()) {
                    writer.append(String.format(Locale.US, "<as:speed>%.2f</as:speed>", pt.speedMs))
                }
                if (pt.headingDeg.isFinite()) {
                    writer.append(String.format(Locale.US, "<as:course>%.1f</as:course>", pt.headingDeg))
                }
                if (pt.pressureHpa != null && pt.pressureHpa.isFinite()) {
                    writer.append(String.format(Locale.US, "<as:cabin_hpa>%.1f</as:cabin_hpa>", pt.pressureHpa))
                }
                if (pt.hAccM != null && pt.hAccM.isFinite()) {
                    writer.append(String.format(Locale.US, "<as:h_acc>%.1f</as:h_acc>", pt.hAccM))
                }
                if (pt.vAccM != null && pt.vAccM.isFinite()) {
                    writer.append(String.format(Locale.US, "<as:v_acc>%.1f</as:v_acc>", pt.vAccM))
                }
                if (pt.satsUsed != null && pt.satsInView != null) {
                    writer.append(String.format(Locale.US, "<as:sats>%d/%d</as:sats>", pt.satsUsed, pt.satsInView))
                }
                if (!pt.flightPhase.isNullOrBlank()) {
                    writer.append("<as:phase>").append(escapeXml(pt.flightPhase)).append("</as:phase>")
                }
                if (!pt.altSource.isNullOrBlank()) {
                    writer.append("<as:alt_src>").append(escapeXml(pt.altSource)).append("</as:alt_src>")
                }
                writer.append("</extensions></trkpt>\n")
                count++
            }
            writer.append("    </trkseg>\n  </trk>\n</gpx>\n")
            return count
        }

        fun buildGpxXml(flight: FlightRecord, pts: List<TrackPoint>): String {
            val sb = StringBuilder(pts.size * 280 + 512)
            writeGpxXml(sb, flight, pts.asSequence())
            return sb.toString()
        }
    }
}
