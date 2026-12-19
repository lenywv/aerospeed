package com.aerospeed.flight.data

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.*

object AviationMath {
    private const val EARTH_RADIUS_M = 6371000.0
    const val METERS_PER_NM = 1852.0
    const val METERS_PER_KM = 1000.0
    const val METERS_PER_MI = 1609.344
    const val KTS_PER_MS = 1.94384449
    const val KMH_PER_MS = 3.6
    const val MPH_PER_MS = 2.23693629
    const val FT_PER_M = 3.2808399

    fun shortestAngleDelta(fromDeg: Double, toDeg: Double): Double {
        if (!fromDeg.isFinite() || !toDeg.isFinite()) return 0.0
        return ((((toDeg - fromDeg + 540.0) % 360.0) + 360.0) % 360.0) - 180.0
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).pow(2)
        return EARTH_RADIUS_M * 2.0 * atan2(sqrt(a), sqrt(max(0.0, 1.0 - a)))
    }

    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    data class DeadReckonResult(
        val lat: Double,
        val lon: Double,
        val trackDeg: Double,
        val clampedToDestination: Boolean
    )

    fun destinationPoint(
        latDeg: Double,
        lonDeg: Double,
        bearingDeg: Double,
        distanceMeters: Double
    ): Pair<Double, Double> {
        if (!latDeg.isFinite() || !lonDeg.isFinite()) return 0.0 to 0.0
        val clampedLat = latDeg.coerceIn(-90.0, 90.0)
        val normLon = if (lonDeg >= -180.0 && lonDeg < 180.0) lonDeg else {
            ((((lonDeg + 180.0) % 360.0) + 360.0) % 360.0) - 180.0
        }
        if (!bearingDeg.isFinite() || !distanceMeters.isFinite() || distanceMeters <= 0.0) {
            return clampedLat to normLon
        }
        val phi1 = Math.toRadians(clampedLat)
        val lam1 = Math.toRadians(normLon)
        val theta = Math.toRadians(bearingDeg)
        val delta = distanceMeters / EARTH_RADIUS_M
        val sinPhi1 = sin(phi1)
        val cosPhi1 = cos(phi1)
        val sinDelta = sin(delta)
        val cosDelta = cos(delta)
        val sinPhi2 = (sinPhi1 * cosDelta + cosPhi1 * sinDelta * cos(theta)).coerceIn(-1.0, 1.0)
        val phi2 = asin(sinPhi2)
        val y = sin(theta) * sinDelta * cosPhi1
        val x = cosDelta - sinPhi1 * sinPhi2
        val lam2 = lam1 + atan2(y, x)
        val lat2 = Math.toDegrees(phi2).coerceIn(-90.0, 90.0)
        val lon2 = ((((Math.toDegrees(lam2) + 180.0) % 360.0) + 360.0) % 360.0) - 180.0
        return lat2 to lon2
    }

    fun projectDeadReckoning(
        anchorLat: Double,
        anchorLon: Double,
        anchorTrackDeg: Double,
        speedMs: Double,
        elapsedSec: Double,
        destLat: Double? = null,
        destLon: Double? = null,
        destStopBufferM: Double = 5_000.0
    ): DeadReckonResult {
        val safeLat = if (anchorLat.isFinite()) anchorLat.coerceIn(-90.0, 90.0) else 0.0
        val safeLon = if (anchorLon.isFinite()) {
            if (anchorLon >= -180.0 && anchorLon < 180.0) anchorLon else {
                ((((anchorLon + 180.0) % 360.0) + 360.0) % 360.0) - 180.0
            }
        } else 0.0
        val normTrack = if (anchorTrackDeg.isFinite()) ((anchorTrackDeg % 360.0) + 360.0) % 360.0 else 0.0
        if (!anchorLat.isFinite() || !anchorLon.isFinite() || !anchorTrackDeg.isFinite() ||
            !speedMs.isFinite() || !elapsedSec.isFinite() || speedMs <= 0.0 || elapsedSec <= 0.0
        ) {
            return DeadReckonResult(safeLat, safeLon, normTrack, clampedToDestination = false)
        }
        val safeBuffer = if (destStopBufferM.isFinite() && destStopBufferM >= 0.0) destStopBufferM else 0.0
        val rawDistM = speedMs * elapsedSec

        if (destLat != null && destLon != null && destLat.isFinite() && destLon.isFinite()) {
            val safeDestLat = destLat.coerceIn(-90.0, 90.0)
            val safeDestLon = if (destLon >= -180.0 && destLon < 180.0) destLon else {
                ((((destLon + 180.0) % 360.0) + 360.0) % 360.0) - 180.0
            }
            val distToDest = haversineMeters(safeLat, safeLon, safeDestLat, safeDestLon)
            val brngToDest = bearingDegrees(safeLat, safeLon, safeDestLat, safeDestLon)
            if (abs(shortestAngleDelta(normTrack, brngToDest)) <= 45.0) {
                if (distToDest <= safeBuffer) {
                    return DeadReckonResult(safeLat, safeLon, brngToDest, clampedToDestination = true)
                }
                val maxDist = distToDest - safeBuffer
                val clamped = rawDistM >= maxDist
                val stepM = if (clamped) maxDist else rawDistM
                val (estLat, estLon) = destinationPoint(safeLat, safeLon, brngToDest, stepM)
                val updatedTrack = if (haversineMeters(estLat, estLon, safeDestLat, safeDestLon) > 1.0) {
                    bearingDegrees(estLat, estLon, safeDestLat, safeDestLon)
                } else {
                    brngToDest
                }
                return DeadReckonResult(estLat, estLon, updatedTrack, clampedToDestination = clamped)
            }
        }

        val (estLat, estLon) = destinationPoint(safeLat, safeLon, normTrack, rawDistM)
        val movedM = haversineMeters(safeLat, safeLon, estLat, estLon)
        val fwdTrack = if (movedM > 100.0 && abs(estLat) < 89.99) {
            (bearingDegrees(estLat, estLon, safeLat, safeLon) + 180.0) % 360.0
        } else {
            normTrack
        }
        return DeadReckonResult(estLat, estLon, fwdTrack, clampedToDestination = false)
    }

    fun greatCircleArc(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
        steps: Int = 96
    ): List<Pair<Double, Double>> {
        if (!lat1.isFinite() || !lon1.isFinite() || !lat2.isFinite() || !lon2.isFinite()) {
            return emptyList()
        }
        val safeSteps = steps.coerceAtLeast(1)
        val p1 = Math.toRadians(lat1)
        val l1 = Math.toRadians(lon1)
        val p2 = Math.toRadians(lat2)
        val l2 = Math.toRadians(lon2)

        val x1 = cos(p1) * cos(l1)
        val y1 = cos(p1) * sin(l1)
        val z1 = sin(p1)
        val x2 = cos(p2) * cos(l2)
        val y2 = cos(p2) * sin(l2)
        val z2 = sin(p2)

        val dot = (x1 * x2 + y1 * y2 + z1 * z2).coerceIn(-1.0, 1.0)
        val omega = acos(dot)
        if (omega < 1e-6) return listOf(lat1 to lon1, lat2 to lon2)

        val sinOmega = sin(omega)
        if (sinOmega < 1e-6) {
            // Nearly antipodal points: pick an orthogonal unit axis perpendicular to p1
            val ax = if (abs(z1) > 0.9) 1.0 else 0.0
            val ay = 0.0
            val az = if (abs(z1) > 0.9) 0.0 else 1.0
            var ux = y1 * az - z1 * ay
            var uy = z1 * ax - x1 * az
            var uz = x1 * ay - y1 * ax
            val uNorm = sqrt(ux * ux + uy * uy + uz * uz).coerceAtLeast(1e-9)
            ux /= uNorm
            uy /= uNorm
            uz /= uNorm
            return (0..safeSteps).map { i ->
                val theta = (i.toDouble() / safeSteps) * PI
                val c = cos(theta)
                val s = sin(theta)
                val x = c * x1 + s * ux
                val y = c * y1 + s * uy
                val z = c * z1 + s * uz
                val lat = Math.toDegrees(atan2(z, sqrt(x * x + y * y)))
                val lon = Math.toDegrees(atan2(y, x))
                lat to lon
            }
        }

        return (0..safeSteps).map { i ->
            val f = i.toDouble() / safeSteps
            val a = sin((1.0 - f) * omega) / sinOmega
            val b = sin(f * omega) / sinOmega
            val x = a * x1 + b * x2
            val y = a * y1 + b * y2
            val z = a * z1 + b * z2
            val lat = Math.toDegrees(atan2(z, sqrt(x * x + y * y)))
            val lon = Math.toDegrees(atan2(y, x))
            lat to lon
        }
    }

    /** Returns Pair(speedOfSoundMS, oatCelsius) using ISA standard troposphere/tropopause model */
    fun isaAtmosphere(altMeters: Double): Pair<Double, Double> {
        val safeAlt = if (altMeters.isFinite()) altMeters else 0.0
        val clamped = max(0.0, safeAlt)
        val tempC = if (clamped <= 11000.0) 15.0 - 0.0065 * clamped else -56.5
        val tempK = max(1.0, tempC + 273.15)
        val speedOfSound = 20.0468 * sqrt(tempK)
        return speedOfSound to tempC
    }

    /** Standard barometric pressure altitude in feet (cabin altitude inside pressurized aircraft) */
    fun pressureToAltitudeFeet(hPa: Float): Double {
        if (!hPa.isFinite() || hPa <= 10f) return 0.0
        val altM = 44330.77 * (1.0 - (hPa.toDouble() / 1013.25).pow(0.1902632))
        return altM * FT_PER_M
    }

    /** Bilinear interpolation on EGM96 15-deg global geoid undulation grid (meters) */
    fun geoidUndulationMeters(lat: Double, lon: Double, grid: Array<DoubleArray>): Double {
        if (!lat.isFinite() || !lon.isFinite() || grid.size < 2 || grid[0].size < 2) return 0.0
        val clampedLat = lat.coerceIn(-90.0, 90.0)
        val normLon = ((((lon + 180.0) % 360.0) + 360.0) % 360.0) - 180.0

        val rowF = (90.0 - clampedLat) / 15.0
        val colF = (normLon + 180.0) / 15.0

        val r0 = floor(rowF).toInt().coerceIn(0, grid.size - 2)
        val c0 = floor(colF).toInt().coerceIn(0, grid[0].size - 2)
        val r1 = r0 + 1
        val c1 = c0 + 1

        val dr = (rowF - r0).coerceIn(0.0, 1.0)
        val dc = (colF - c0).coerceIn(0.0, 1.0)

        val top = grid[r0][c0] * (1.0 - dc) + grid[r0][c1] * dc
        val bot = grid[r1][c0] * (1.0 - dc) + grid[r1][c1] * dc
        return top * (1.0 - dr) + bot * dr
    }

    /**
     * Elevation-aware flight phase detection with VSI hysteresis — fixes false "IN FLIGHT" at
     * high-elevation airports (BLR, IXL, DEN, MEX) and prevents CLIMB/CRUISE/DESCENT flicker.
     */
    fun detectFlightPhase(
        hasFix: Boolean,
        isSimulating: Boolean,
        speedKts: Double,
        mslAltFt: Double,
        vsiFpm: Double,
        depAirport: Airport?,
        arrAirport: Airport?,
        lat: Double,
        lon: Double,
        currentPhase: FlightPhase = FlightPhase.STANDBY,
        nearestAirport: Airport? = null
    ): FlightPhase {
        if (!hasFix && !isSimulating) return FlightPhase.STANDBY

        // Estimate AGL using the closest nearby airport (selected route or nearest database airport)
        var bestDistM = 25_000.0
        var refElevFt: Double? = null
        for (apt in listOfNotNull(depAirport, arrAirport, nearestAirport)) {
            val d = haversineMeters(lat, lon, apt.lat, apt.lon)
            if (d < bestDistM) {
                bestDistM = d
                refElevFt = apt.elevationFt.toDouble()
            }
        }
        val aglFt = if (refElevFt != null) mslAltFt - refElevFt else null

        if (speedKts < 12.0 && abs(vsiFpm) < 250.0 && (aglFt == null || aglFt < 500.0)) {
            return FlightPhase.GROUND
        }
        if (speedKts < 60.0 && abs(vsiFpm) < 300.0 && (aglFt == null || aglFt < 800.0)) {
            return FlightPhase.TAXI
        }

        // Hysteresis thresholds prevent rapid oscillation when cabin GPS VSI fluctuates by ±200-350 fpm
        val climbingNow = currentPhase == FlightPhase.CLIMB || currentPhase == FlightPhase.TAKEOFF
        val descendingNow = currentPhase == FlightPhase.DESCENT || currentPhase == FlightPhase.APPROACH
        val climbThresh = if (climbingNow) 180.0 else 400.0
        val descentThresh = if (descendingNow) -180.0 else -400.0
        val takeoffVsiThresh = if (currentPhase == FlightPhase.TAKEOFF) 200.0 else 350.0
        val lowAltForTakeoff = aglFt?.let { it < 4000.0 } ?: (mslAltFt < 6000.0)

        if (speedKts >= 65.0 && vsiFpm > takeoffVsiThresh && lowAltForTakeoff) {
            return FlightPhase.TAKEOFF
        }

        val wasAirborne = currentPhase == FlightPhase.TAKEOFF ||
            currentPhase == FlightPhase.CLIMB ||
            currentPhase == FlightPhase.CRUISE ||
            currentPhase == FlightPhase.DESCENT ||
            currentPhase == FlightPhase.APPROACH
        val likelyAirborne = speedKts >= 80.0 || (speedKts >= 60.0 && (wasAirborne || (aglFt != null && aglFt >= 500.0)))

        if (likelyAirborne) {
            if (vsiFpm > climbThresh) return FlightPhase.CLIMB
            if (vsiFpm < descentThresh) {
                return if (aglFt != null && aglFt < 5000.0) FlightPhase.APPROACH else FlightPhase.DESCENT
            }
            return if (descendingNow && aglFt != null && aglFt < 4000.0) FlightPhase.APPROACH else FlightPhase.CRUISE
        }

        if (speedKts >= 12.0 && (aglFt == null || aglFt < 800.0)) {
            return FlightPhase.TAXI
        }
        return FlightPhase.GROUND
    }

    fun convertSpeed(ms: Double, unit: SpeedUnit, altMeters: Double): Double = when (unit) {
        SpeedUnit.KTS -> ms * KTS_PER_MS
        SpeedUnit.KMH -> ms * KMH_PER_MS
        SpeedUnit.MPH -> ms * MPH_PER_MS
        SpeedUnit.MACH -> {
            val (sos, _) = isaAtmosphere(altMeters)
            ms / sos
        }
    }

    fun formatSpeed(ms: Double, unit: SpeedUnit, altMeters: Double): String {
        val v = convertSpeed(ms, unit, altMeters)
        if (!v.isFinite()) return "---"
        return if (unit == SpeedUnit.MACH) String.format(Locale.US, "%.2f", v) else v.roundToInt().toString()
    }

    fun distanceUnitLabel(speedUnit: SpeedUnit): String = when (speedUnit) {
        SpeedUnit.KTS, SpeedUnit.MACH -> "NM"
        SpeedUnit.KMH -> "KM"
        SpeedUnit.MPH -> "MI"
    }

    fun convertDistanceMeters(meters: Double, speedUnit: SpeedUnit): Double {
        if (!meters.isFinite()) return 0.0
        return when (speedUnit) {
            SpeedUnit.KTS, SpeedUnit.MACH -> meters / METERS_PER_NM
            SpeedUnit.KMH -> meters / METERS_PER_KM
            SpeedUnit.MPH -> meters / METERS_PER_MI
        }
    }

    fun formatDistance(meters: Double, speedUnit: SpeedUnit, decimals: Int = 0): String {
        val label = distanceUnitLabel(speedUnit)
        if (!meters.isFinite()) return "--- $label"
        val safeDecimals = decimals.coerceAtLeast(0)
        val value = convertDistanceMeters(meters, speedUnit)
        return String.format(Locale.US, "%.${safeDecimals}f %s", value, label)
    }

    fun formatAltitude(meters: Double, unit: AltUnit, hasAltitude: Boolean): Pair<String, String> {
        if (!hasAltitude || !meters.isFinite()) return "---" to unit.label
        return when (unit) {
            AltUnit.FT -> String.format(Locale.US, "%,d", (meters * FT_PER_M).roundToInt()) to "FT"
            AltUnit.M -> String.format(Locale.US, "%,d", meters.roundToInt()) to "M"
            AltUnit.FL -> {
                val fl = max(0, ((meters * FT_PER_M) / 100.0).roundToInt())
                "FL${fl.toString().padStart(3, '0')}" to ""
            }
        }
    }

    fun formatHeadingDegrees(deg: Double?): String {
        if (deg == null || !deg.isFinite()) return "---°"
        val norm = (((deg % 360.0) + 360.0) % 360.0).roundToInt() % 360
        return "${norm.toString().padStart(3, '0')}°"
    }

    fun cardinalShort(deg: Double): String {
        if (!deg.isFinite()) return "---"
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val norm = ((deg % 360.0) + 360.0) % 360.0
        return dirs[((norm / 45.0).roundToInt()) % 8]
    }

    fun cardinalFull(deg: Double): String {
        if (!deg.isFinite()) return "---"
        val dirs = arrayOf(
            "NORTH", "NORTH-EAST", "EAST", "SOUTH-EAST",
            "SOUTH", "SOUTH-WEST", "WEST", "NORTH-WEST"
        )
        val norm = ((deg % 360.0) + 360.0) % 360.0
        return dirs[((norm / 45.0).roundToInt()) % 8]
    }

    fun formatDurationHms(totalSec: Long): String {
        val s = max(0L, totalSec)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
    }

    fun formatRemainingHm(remSec: Long): String {
        val s = max(0L, remSec)
        val h = s / 3600
        val m = (s % 3600) / 60
        return "${h}h ${m.toString().padStart(2, '0')}m"
    }

    fun formatCompactAge(ageSec: Long): String {
        val s = max(0L, ageSec)
        return when {
            s < 60L -> "${s}s"
            s < 3600L -> String.format(Locale.US, "%dm %02ds", s / 60L, s % 60L)
            else -> String.format(Locale.US, "%dh %02dm", s / 3600L, (s % 3600L) / 60L)
        }
    }

    fun formatClockWithOffset(epochMs: Long, tzOffsetMinutes: Int): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = epochMs + tzOffsetMinutes * 60_000L
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val mm = cal.get(Calendar.MINUTE)
        return String.format(Locale.US, "%02d:%02d", hh, mm)
    }

    fun formatClockForZone(epochMs: Long, tzId: String?, fallbackOffsetMinutes: Int): String {
        if (!tzId.isNullOrBlank()) {
            val formatted = runCatching {
                Instant.ofEpochMilli(epochMs)
                    .atZone(ZoneId.of(tzId))
                    .format(DateTimeFormatter.ofPattern("HH:mm", Locale.US))
            }.getOrNull()
            if (formatted != null) return formatted
        }
        return formatClockWithOffset(epochMs, fallbackOffsetMinutes)
    }

    /**
     * Astronomical subsolar point (latDeg, lonDeg) for live Day/Night solar terminator rendering.
     * Pure math, zero external data.
     */
    fun subsolarPoint(epochMs: Long): Pair<Double, Double> {
        val julianDay = epochMs / 86_400_000.0 + 2440587.5
        val n = julianDay - 2451545.0
        val meanLon = (280.460 + 0.9856474 * n) % 360.0
        val meanAnomaly = Math.toRadians((357.528 + 0.9856003 * n) % 360.0)
        val eclipticLon = Math.toRadians(
            meanLon + 1.915 * sin(meanAnomaly) + 0.020 * sin(2.0 * meanAnomaly)
        )
        val obliquity = Math.toRadians(23.439 - 0.0000004 * n)
        val declRad = asin(sin(obliquity) * sin(eclipticLon))
        val declDeg = Math.toDegrees(declRad)

        // Subsolar longitude from UTC hour + Equation of Time approximation
        val utcHours = ((epochMs % 86_400_000L) / 3_600_000.0 + 24.0) % 24.0
        val dayOfYear = Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).dayOfYear
        val b = 2.0 * PI * (dayOfYear - 81) / 365.0
        val eotMin = 9.87 * sin(2.0 * b) - 7.53 * cos(b) - 1.5 * sin(b)
        val rawSubLon = (12.0 - utcHours) * 15.0 - eotMin * 0.25
        val subLon = ((((rawSubLon + 180.0) % 360.0) + 360.0) % 360.0) - 180.0
        return declDeg to subLon
    }

    /** Solar terminator latitude for a given longitude given subsolar (declDeg, subLonDeg) */
    fun terminatorLatForLon(lonDeg: Double, declDeg: Double, subLonDeg: Double): Double {
        val declRad = Math.toRadians(declDeg)
        val dLonRad = Math.toRadians(lonDeg - subLonDeg)
        if (abs(declRad) < 1e-4) {
            val sign = if (declRad < 0.0) 1.0 else -1.0
            return if (cos(dLonRad) >= 0.0) 85.0 * sign else -85.0 * sign
        }
        val latRad = atan(-cos(dLonRad) / tan(declRad))
        return Math.toDegrees(latRad).coerceIn(-85.0, 85.0)
    }

    /** Web Mercator Y normalized in [0, 1] (top = +85.0511, bottom = -85.0511) */
    fun latToMercatorY(latDeg: Double): Double {
        if (!latDeg.isFinite()) return 0.5
        val clamped = latDeg.coerceIn(-85.05112878, 85.05112878)
        val rad = Math.toRadians(clamped)
        return ((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0).coerceIn(0.0, 1.0)
    }

    fun mercatorYToLat(y: Double): Double {
        val n = PI - 2.0 * PI * y.coerceIn(0.0, 1.0)
        return Math.toDegrees(atan(sinh(n)))
    }

    fun lonToMercatorX(lonDeg: Double): Double = (lonDeg + 180.0) / 360.0

    fun mercatorXToLon(x: Double): Double = x * 360.0 - 180.0
}
