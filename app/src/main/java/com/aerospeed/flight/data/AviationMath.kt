package com.aerospeed.flight.data

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.*

object AviationMath {
    private const val EARTH_RADIUS_M = 6371000.0
    const val METERS_PER_NM = 1852.0
    const val KTS_PER_MS = 1.94384449
    const val KMH_PER_MS = 3.6
    const val MPH_PER_MS = 2.23693629
    const val FT_PER_M = 3.2808399

    fun shortestAngleDelta(fromDeg: Double, toDeg: Double): Double {
        return ((toDeg - fromDeg + 540.0) % 360.0) - 180.0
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

    fun greatCircleArc(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
        steps: Int = 96
    ): List<Pair<Double, Double>> {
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
        return (0..steps).map { i ->
            val f = i.toDouble() / steps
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
        val clamped = max(0.0, altMeters)
        val tempC = if (clamped <= 11000.0) 15.0 - 0.0065 * clamped else -56.5
        val tempK = max(1.0, tempC + 273.15)
        val speedOfSound = 20.0468 * sqrt(tempK)
        return speedOfSound to tempC
    }

    /** Standard barometric pressure altitude in feet (cabin altitude inside pressurized aircraft) */
    fun pressureToAltitudeFeet(hPa: Float): Double {
        if (hPa <= 10f) return 0.0
        val altM = 44330.77 * (1.0 - (hPa.toDouble() / 1013.25).pow(0.1902632))
        return altM * FT_PER_M
    }

    /** Bilinear interpolation on EGM96 15-deg global geoid undulation grid (meters) */
    fun geoidUndulationMeters(lat: Double, lon: Double, grid: Array<DoubleArray>): Double {
        if (grid.isEmpty() || grid[0].isEmpty()) return 0.0
        val clampedLat = lat.coerceIn(-90.0, 90.0)
        var normLon = lon
        while (normLon < -180.0) normLon += 360.0
        while (normLon > 180.0) normLon -= 360.0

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
        currentPhase: FlightPhase = FlightPhase.STANDBY
    ): FlightPhase {
        if (!hasFix && !isSimulating) return FlightPhase.STANDBY

        // Estimate AGL if near departure or arrival airport
        val refElevFt = when {
            depAirport != null && haversineMeters(lat, lon, depAirport.lat, depAirport.lon) < 25000.0 ->
                depAirport.elevationFt.toDouble()
            arrAirport != null && haversineMeters(lat, lon, arrAirport.lat, arrAirport.lon) < 25000.0 ->
                arrAirport.elevationFt.toDouble()
            else -> null
        }
        val aglFt = if (refElevFt != null) mslAltFt - refElevFt else null

        if (speedKts < 12.0 && abs(vsiFpm) < 250.0) return FlightPhase.GROUND
        if (speedKts < 60.0 && abs(vsiFpm) < 300.0 && (aglFt == null || aglFt < 800.0)) return FlightPhase.TAXI

        // Hysteresis thresholds prevent rapid oscillation when cabin GPS VSI fluctuates by ±200-350 fpm
        val climbingNow = currentPhase == FlightPhase.CLIMB || currentPhase == FlightPhase.TAKEOFF
        val descendingNow = currentPhase == FlightPhase.DESCENT || currentPhase == FlightPhase.APPROACH
        val climbThresh = if (climbingNow) 180.0 else 400.0
        val descentThresh = if (descendingNow) -180.0 else -400.0

        if (speedKts >= 65.0 && vsiFpm > 350.0 && ((aglFt != null && aglFt < 4000.0) || mslAltFt < 6000.0)) {
            return FlightPhase.TAKEOFF
        }
        if (vsiFpm > climbThresh && speedKts > 80.0) return FlightPhase.CLIMB
        if (vsiFpm < descentThresh && speedKts > 80.0) {
            return if (aglFt != null && aglFt < 5000.0) FlightPhase.APPROACH else FlightPhase.DESCENT
        }
        if (speedKts >= 80.0) {
            return if (descendingNow && aglFt != null && aglFt < 4000.0) FlightPhase.APPROACH else FlightPhase.CRUISE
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
        return if (unit == SpeedUnit.MACH) String.format("%.2f", v) else v.roundToInt().toString()
    }

    fun formatAltitude(meters: Double, unit: AltUnit, hasAltitude: Boolean): Pair<String, String> {
        if (!hasAltitude) return "---" to unit.label
        return when (unit) {
            AltUnit.FT -> String.format("%,d", (meters * FT_PER_M).roundToInt()) to "FT"
            AltUnit.M -> String.format("%,d", meters.roundToInt()) to "M"
            AltUnit.FL -> {
                val fl = max(0, ((meters * FT_PER_M) / 100.0).roundToInt())
                "FL${fl.toString().padStart(3, '0')}" to ""
            }
        }
    }

    fun cardinalShort(deg: Double): String {
        val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val norm = ((deg % 360.0) + 360.0) % 360.0
        return dirs[((norm / 45.0).roundToInt()) % 8]
    }

    fun cardinalFull(deg: Double): String {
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
        return String.format("%02d:%02d:%02d", h, m, sec)
    }

    fun formatRemainingHm(remSec: Long): String {
        val s = max(0L, remSec)
        val h = s / 3600
        val m = (s % 3600) / 60
        return "${h}h ${m.toString().padStart(2, '0')}m"
    }

    fun formatClockWithOffset(epochMs: Long, tzOffsetMinutes: Int): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = epochMs + tzOffsetMinutes * 60_000L
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val mm = cal.get(Calendar.MINUTE)
        return String.format("%02d:%02d", hh, mm)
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

        // Subsolar longitude from UTC hour + equation of time approximation
        val utcHours = ((epochMs % 86_400_000L) / 3_600_000.0 + 24.0) % 24.0
        var subLon = (12.0 - utcHours) * 15.0
        while (subLon > 180.0) subLon -= 360.0
        while (subLon < -180.0) subLon += 360.0
        return declDeg to subLon
    }

    /** Solar terminator latitude for a given longitude given subsolar (declDeg, subLonDeg) */
    fun terminatorLatForLon(lonDeg: Double, declDeg: Double, subLonDeg: Double): Double {
        val declRad = Math.toRadians(declDeg)
        if (abs(declRad) < 1e-4) return if (cos(Math.toRadians(lonDeg - subLonDeg)) >= 0) 85.0 else -85.0
        val dLonRad = Math.toRadians(lonDeg - subLonDeg)
        val latRad = atan(-cos(dLonRad) / tan(declRad))
        return Math.toDegrees(latRad).coerceIn(-85.0, 85.0)
    }

    /** Web Mercator Y normalized in [0, 1] (top = +85.0511, bottom = -85.0511) */
    fun latToMercatorY(latDeg: Double): Double {
        val clamped = latDeg.coerceIn(-85.05112878, 85.05112878)
        val rad = Math.toRadians(clamped)
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
    }

    fun mercatorYToLat(y: Double): Double {
        val n = PI - 2.0 * PI * y.coerceIn(0.0, 1.0)
        return Math.toDegrees(atan(sinh(n)))
    }

    fun lonToMercatorX(lonDeg: Double): Double = (lonDeg + 180.0) / 360.0

    fun mercatorXToLon(x: Double): Double = x * 360.0 - 180.0
}
