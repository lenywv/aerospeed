package com.aerospeed.flight

import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.FlightPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AviationMathTest {

    @Test
    fun haversineDelToDxbIsAccurate() {
        val distNm = AviationMath.haversineMeters(28.5562, 77.1000, 25.2532, 55.3657) / AviationMath.METERS_PER_NM
        assertTrue("Expected ~1180 NM, got $distNm", distNm in 1160.0..1205.0)
    }

    @Test
    fun shortestAngleDeltaWrapsCleanlyAcrossNorth() {
        assertEquals(2.0, AviationMath.shortestAngleDelta(359.0, 1.0), 0.001)
        assertEquals(-2.0, AviationMath.shortestAngleDelta(1.0, 359.0), 0.001)
    }

    @Test
    fun cabinBarometerFormulaMatchesStandardAtmosphere() {
        assertEquals(0.0, AviationMath.pressureToAltitudeFeet(1013.25f), 5.0)
        // ~790 hPa corresponds to ~6,700-6,800 ft typical Boeing 787/A350 cabin pressure altitude
        val cabinFt = AviationMath.pressureToAltitudeFeet(790f)
        assertTrue("Expected ~6750 ft, got $cabinFt", cabinFt in 6500.0..7000.0)
    }

    @Test
    fun highElevationAirportStaysGroundWhenParked() {
        val leh = Airport("IXL", "Leh", "India", 34.1359, 77.5465, 10682, 330)
        val blr = Airport("BLR", "Bengaluru", "India", 13.1986, 77.7066, 3000, 330)

        val phaseLeh = AviationMath.detectFlightPhase(
            hasFix = true, isSimulating = false, speedKts = 2.0, mslAltFt = 10690.0,
            vsiFpm = 0.0, depAirport = leh, arrAirport = blr, lat = leh.lat, lon = leh.lon
        )
        assertEquals(FlightPhase.GROUND, phaseLeh)

        val phaseTaxiBlr = AviationMath.detectFlightPhase(
            hasFix = true, isSimulating = false, speedKts = 18.0, mslAltFt = 3010.0,
            vsiFpm = 10.0, depAirport = blr, arrAirport = leh, lat = blr.lat, lon = blr.lon
        )
        assertEquals(FlightPhase.TAXI, phaseTaxiBlr)
    }

    @Test
    fun solarSubsolarPointReturnsValidLatitudeAndLongitude() {
        val (decl, lon) = AviationMath.subsolarPoint(1733616000000L) // Dec 2024
        assertTrue("Declination should be in [-24, 24], got $decl", abs(decl) <= 24.0)
        assertTrue("Subsolar lon should be in [-180, 180], got $lon", lon in -180.0..180.0)
    }

    @Test
    fun mercatorRoundTripIsExact() {
        val lat = 28.5562
        val y = AviationMath.latToMercatorY(lat)
        assertEquals(lat, AviationMath.mercatorYToLat(y), 1e-6)
    }

    @Test
    fun flightPhaseHysteresisPreventsCruiseFlickerAndFalseGround() {
        // Moderate VSI noise (+320 fpm) while cruising should stay CRUISE
        val stayCruise = AviationMath.detectFlightPhase(
            hasFix = true, isSimulating = false, speedKts = 420.0, mslAltFt = 34000.0,
            vsiFpm = 320.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
            currentPhase = FlightPhase.CRUISE
        )
        assertEquals(FlightPhase.CRUISE, stayCruise)

        // Level airborne flight at 105 kts should NOT report GROUND
        val slowAirborne = AviationMath.detectFlightPhase(
            hasFix = true, isSimulating = false, speedKts = 105.0, mslAltFt = 4500.0,
            vsiFpm = 20.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
            currentPhase = FlightPhase.CRUISE
        )
        assertEquals(FlightPhase.CRUISE, slowAirborne)
    }
}
