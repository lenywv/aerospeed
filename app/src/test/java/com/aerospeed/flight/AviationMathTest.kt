package com.aerospeed.flight

import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.data.AltUnit
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.FlightPhase
import com.aerospeed.flight.data.SpeedUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Locale
import kotlin.math.PI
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
    fun shortestAngleDeltaHandlesMultiTurnAndBoundaryAndNonFinite() {
        // Multi-turn (> 540 deg) deltas must stay strictly within [-180, 180)
        assertEquals(170.0, AviationMath.shortestAngleDelta(725.0, -185.0), 1e-6)
        assertEquals(-160.0, AviationMath.shortestAngleDelta(-550.0, 10.0), 1e-6)
        assertEquals(160.0, AviationMath.shortestAngleDelta(10.0, -550.0), 1e-6)
        assertEquals(0.0, AviationMath.shortestAngleDelta(-720.0, 720.0), 1e-6)

        // Exact +-180 deg boundary normalizes cleanly to -180.0
        assertEquals(-180.0, AviationMath.shortestAngleDelta(0.0, 180.0), 1e-6)
        assertEquals(-180.0, AviationMath.shortestAngleDelta(0.0, -180.0), 1e-6)
        assertEquals(-180.0, AviationMath.shortestAngleDelta(0.0, 540.0), 1e-6)
        assertEquals(-180.0, AviationMath.shortestAngleDelta(359.0, 179.0), 1e-6)

        // Non-finite inputs guard to 0.0
        assertEquals(0.0, AviationMath.shortestAngleDelta(Double.NaN, 10.0), 0.0)
        assertEquals(0.0, AviationMath.shortestAngleDelta(10.0, Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, AviationMath.shortestAngleDelta(Double.NEGATIVE_INFINITY, 10.0), 0.0)
    }

    @Test
    fun greatCircleArcHandlesAntipodalNearPolarCoincidentAndNonFinite() {
        val antipodalCases = listOf(
            listOf(0.0, 0.0, 0.0, 180.0),
            listOf(30.0, 10.0, -30.0, -170.0),
            listOf(89.0, 0.0, -89.0, 180.0)
        )
        val steps = 96
        val expectedStepM = (PI * 6_371_000.0) / steps

        for ((lat1, lon1, lat2, lon2) in antipodalCases) {
            val arc = AviationMath.greatCircleArc(lat1, lon1, lat2, lon2, steps = steps)
            assertEquals(steps + 1, arc.size)
            arc.forEach { (lat, lon) ->
                assertTrue("Non-finite point ($lat, $lon)", lat.isFinite() && lon.isFinite())
                assertTrue("Latitude out of bounds: $lat", lat in -90.0..90.0)
                assertTrue("Longitude out of bounds: $lon", lon in -180.0..180.0)
            }

            // Endpoints match within tolerance (accounting for antimeridian wrap)
            val startErrM = AviationMath.haversineMeters(lat1, lon1, arc.first().first, arc.first().second)
            val endErrM = AviationMath.haversineMeters(lat2, lon2, arc.last().first, arc.last().second)
            assertTrue("Start endpoint drifted by $startErrM m", startErrM < 50.0)
            assertTrue("End endpoint drifted by $endErrM m", endErrM < 50.0)

            // Adjacent spacing stays smooth and uniform along the half-meridian arc
            for (i in 0 until arc.lastIndex) {
                val segM = AviationMath.haversineMeters(
                    arc[i].first, arc[i].second,
                    arc[i + 1].first, arc[i + 1].second
                )
                assertTrue(
                    "Segment $i length $segM m diverged from expected $expectedStepM m",
                    abs(segM - expectedStepM) < 1_000.0
                )
            }
        }

        // Coincident points return exact endpoints; non-finite returns empty list
        assertEquals(
            listOf(28.5562 to 77.1, 28.5562 to 77.1),
            AviationMath.greatCircleArc(28.5562, 77.1, 28.5562, 77.1)
        )
        assertTrue(AviationMath.greatCircleArc(Double.NaN, 0.0, 10.0, 10.0).isEmpty())
    }

    @Test
    fun geoidUndulationMetersInterpolatesGlobalSpotsAndWrapsInO1() {
        val grid = loadEgm96Grid()
        assertTrue("Expected 13x25 EGM96 grid", grid.size == 13 && grid[0].size == 25)

        // Known major anomalies: Sri Lanka/Indian Ocean negative, Iceland/North Atlantic positive
        val sriLanka = AviationMath.geoidUndulationMeters(6.0, 78.0, grid)
        val iceland = AviationMath.geoidUndulationMeters(65.0, -18.0, grid)
        val equatorPrime = AviationMath.geoidUndulationMeters(0.0, 0.0, grid)
        val northPole = AviationMath.geoidUndulationMeters(90.0, 0.0, grid)
        val southPole = AviationMath.geoidUndulationMeters(-90.0, 0.0, grid)

        assertTrue("Expected strong negative Indian Ocean geoid undulation, got $sriLanka", sriLanka in -110.0..-60.0)
        assertTrue("Expected strong positive North Atlantic geoid undulation, got $iceland", iceland in 30.0..75.0)
        assertTrue("Equator value out of global bounds: $equatorPrime", equatorPrime.isFinite() && equatorPrime in -110.0..90.0)
        assertEquals(13.0, northPole, 1e-6)
        assertEquals(-30.0, southPole, 1e-6)

        // Longitude wrap across -180 / +180 / +540 / -540 must be identical without looping
        val ref = AviationMath.geoidUndulationMeters(28.5, -180.0, grid)
        assertEquals(ref, AviationMath.geoidUndulationMeters(28.5, 180.0, grid), 1e-9)
        assertEquals(ref, AviationMath.geoidUndulationMeters(28.5, 540.0, grid), 1e-9)
        assertEquals(ref, AviationMath.geoidUndulationMeters(28.5, -540.0, grid), 1e-9)

        // Latitude clamping and degenerate/non-finite guards
        assertEquals(northPole, AviationMath.geoidUndulationMeters(120.0, 45.0, grid), 1e-6)
        assertEquals(southPole, AviationMath.geoidUndulationMeters(-120.0, 45.0, grid), 1e-6)
        assertEquals(0.0, AviationMath.geoidUndulationMeters(Double.NaN, 0.0, grid), 0.0)
        assertEquals(0.0, AviationMath.geoidUndulationMeters(0.0, Double.POSITIVE_INFINITY, grid), 0.0)
        assertEquals(0.0, AviationMath.geoidUndulationMeters(0.0, 0.0, emptyArray()), 0.0)
        assertEquals(0.0, AviationMath.geoidUndulationMeters(0.0, 0.0, arrayOf(doubleArrayOf(5.0))), 0.0)
    }

    @Test
    fun cabinBarometerFormulaMatchesStandardAtmosphere() {
        assertEquals(0.0, AviationMath.pressureToAltitudeFeet(1013.25f), 5.0)
        // ~790 hPa corresponds to ~6,750 ft typical Boeing 787/A350 cabin pressure altitude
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
    fun flightPhaseSweepCovers60To80KtContinuityAndTakeoffHysteresis() {
        val speeds = listOf(0.0, 5.0, 12.0, 20.0, 40.0, 55.0, 60.0, 65.0, 70.0, 75.0, 80.0, 85.0, 100.0, 140.0, 200.0)
        val vsis = listOf(1200.0, 0.0, -1200.0)
        val startPhases = listOf(FlightPhase.STANDBY, FlightPhase.GROUND, FlightPhase.TAXI, FlightPhase.CRUISE)

        // Sweep every combination to guarantee valid non-STANDBY phase labels with no unexpected fallthrough
        for (spd in speeds) {
            for (vsi in vsis) {
                for (cur in startPhases) {
                    val phase = AviationMath.detectFlightPhase(
                        hasFix = true, isSimulating = false, speedKts = spd, mslAltFt = 3500.0,
                        vsiFpm = vsi, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                        currentPhase = cur
                    )
                    assertTrue(
                        "Invalid phase $phase for spd=$spd vsi=$vsi cur=$cur",
                        phase != FlightPhase.STANDBY
                    )
                }
            }
        }

        // Low-altitude climb across 65..85 kts must report TAKEOFF (no dead zone dropping to GROUND)
        for (spd in listOf(65.0, 70.0, 75.0, 80.0, 85.0)) {
            assertEquals(
                "Expected TAKEOFF at $spd kt climbing",
                FlightPhase.TAKEOFF,
                AviationMath.detectFlightPhase(
                    hasFix = true, isSimulating = false, speedKts = spd, mslAltFt = 1500.0,
                    vsiFpm = 900.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                    currentPhase = FlightPhase.TAXI
                )
            )
        }

        // Airborne continuity across 60..85 kts when already CRUISE
        for (spd in listOf(60.0, 65.0, 70.0, 75.0, 80.0, 85.0)) {
            assertEquals(
                FlightPhase.CRUISE,
                AviationMath.detectFlightPhase(
                    hasFix = true, isSimulating = false, speedKts = spd, mslAltFt = 4500.0,
                    vsiFpm = 0.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                    currentPhase = FlightPhase.CRUISE
                )
            )
            assertEquals(
                FlightPhase.CLIMB,
                AviationMath.detectFlightPhase(
                    hasFix = true, isSimulating = false, speedKts = spd, mslAltFt = 8000.0,
                    vsiFpm = 700.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                    currentPhase = FlightPhase.CRUISE
                )
            )
            assertEquals(
                FlightPhase.DESCENT,
                AviationMath.detectFlightPhase(
                    hasFix = true, isSimulating = false, speedKts = spd, mslAltFt = 8000.0,
                    vsiFpm = -700.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                    currentPhase = FlightPhase.CRUISE
                )
            )
        }

        // Level roll below 60 kt is TAXI; level airborne at 80 kt transitions out of GROUND to CRUISE
        assertEquals(
            FlightPhase.TAXI,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 55.0, mslAltFt = 500.0,
                vsiFpm = 0.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                currentPhase = FlightPhase.GROUND
            )
        )
        assertEquals(
            FlightPhase.CRUISE,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 80.0, mslAltFt = 500.0,
                vsiFpm = 0.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                currentPhase = FlightPhase.GROUND
            )
        )

        // TAKEOFF hysteresis: +250 fpm keeps TAKEOFF active, does not trigger TAKEOFF from TAXI
        assertEquals(
            FlightPhase.TAKEOFF,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 70.0, mslAltFt = 1200.0,
                vsiFpm = 250.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                currentPhase = FlightPhase.TAKEOFF
            )
        )
        assertEquals(
            FlightPhase.TAXI,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 70.0, mslAltFt = 1200.0,
                vsiFpm = 250.0, depAirport = null, arrAirport = null, lat = 20.0, lon = 78.0,
                currentPhase = FlightPhase.TAXI
            )
        )
    }

    @Test
    fun detectFlightPhaseUsesNearestAirportAglAndFallsBackWhenFar() {
        val den = Airport("DEN", "Denver", "USA", 39.8561, -104.6737, 5431, -420)
        val bom = Airport("BOM", "Mumbai", "India", 19.0896, 72.8656, 39, 330)
        val leh = Airport("IXL", "Leh", "India", 34.1359, 77.5465, 10682, 330)

        // Within 25 km of DEN using nearestAirport only (no route selected)
        assertEquals(
            FlightPhase.GROUND,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 3.0, mslAltFt = 5440.0,
                vsiFpm = 0.0, depAirport = null, arrAirport = null, lat = den.lat, lon = den.lon,
                nearestAirport = den
            )
        )
        assertEquals(
            FlightPhase.TAKEOFF,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 75.0, mslAltFt = 5800.0,
                vsiFpm = 800.0, depAirport = null, arrAirport = null, lat = den.lat, lon = den.lon,
                nearestAirport = den
            )
        )
        // Low AGL near DEN during descent -> APPROACH
        assertEquals(
            FlightPhase.APPROACH,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 110.0, mslAltFt = 7500.0,
                vsiFpm = -700.0, depAirport = null, arrAirport = null, lat = den.lat, lon = den.lon,
                currentPhase = FlightPhase.CRUISE, nearestAirport = den
            )
        )

        // Beyond 25 km (~55 km north of DEN), nearestAirport AGL is unavailable -> falls back to DESCENT
        assertEquals(
            FlightPhase.DESCENT,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 110.0, mslAltFt = 7500.0,
                vsiFpm = -700.0, depAirport = null, arrAirport = null, lat = den.lat + 0.5, lon = den.lon,
                currentPhase = FlightPhase.CRUISE, nearestAirport = den
            )
        )

        // Closest airport wins over distant depAirport (IXL 10,682 ft beats BOM 39 ft)
        assertEquals(
            FlightPhase.APPROACH,
            AviationMath.detectFlightPhase(
                hasFix = true, isSimulating = false, speedKts = 120.0, mslAltFt = 12500.0,
                vsiFpm = -700.0, depAirport = bom, arrAirport = null, lat = leh.lat, lon = leh.lon,
                currentPhase = FlightPhase.CRUISE, nearestAirport = leh
            )
        )
    }

    @Test
    fun solarSubsolarPointReturnsValidLatitudeAndLongitude() {
        val (decl, lon) = AviationMath.subsolarPoint(1733616000000L) // Dec 2024
        assertTrue("Declination should be in [-24, 24], got $decl", abs(decl) <= 24.0)
        assertTrue("Subsolar lon should be in [-180, 180], got $lon", lon in -180.0..180.0)
    }

    @Test
    fun subsolarPointAppliesEquationOfTimeAndSolsticeEquinoxBounds() {
        // At 12:00 UTC, naive UTC-only solar longitude is 0.0 deg; EoT shifts it by -eotMin * 0.25 deg
        val febTrough = AviationMath.subsolarPoint(Instant.parse("2026-02-11T12:00:00Z").toEpochMilli())
        val novPeak = AviationMath.subsolarPoint(Instant.parse("2026-11-03T12:00:00Z").toEpochMilli())
        val vernalEq = AviationMath.subsolarPoint(Instant.parse("2026-03-20T12:00:00Z").toEpochMilli())
        val autumnEq = AviationMath.subsolarPoint(Instant.parse("2026-09-22T12:00:00Z").toEpochMilli())
        val summerSol = AviationMath.subsolarPoint(Instant.parse("2026-06-21T12:00:00Z").toEpochMilli())
        val winterSol = AviationMath.subsolarPoint(Instant.parse("2026-12-21T12:00:00Z").toEpochMilli())

        // February EoT ~ -14 min => subsolar lon shifted east (+2.5..+4.5 deg)
        assertTrue("Expected Feb EoT eastward shift, got ${febTrough.second}", febTrough.second in 2.5..4.5)
        // November EoT ~ +16 min => subsolar lon shifted west (-5.0..-3.0 deg)
        assertTrue("Expected Nov EoT westward shift, got ${novPeak.second}", novPeak.second in -5.0..-3.0)
        // Equinox declinations near 0 deg, with nonzero EoT longitude offsets
        assertTrue("Expected vernal decl near 0, got ${vernalEq.first}", abs(vernalEq.first) < 1.0)
        assertTrue("Expected autumnal decl near 0, got ${autumnEq.first}", abs(autumnEq.first) < 1.0)
        assertTrue("Expected vernal EoT eastward shift, got ${vernalEq.second}", vernalEq.second in 1.0..2.8)
        assertTrue("Expected autumnal EoT westward shift, got ${autumnEq.second}", autumnEq.second in -2.8..-1.0)
        // Solstice declinations near +-23.4 deg
        assertTrue("Expected summer solstice decl ~23.4, got ${summerSol.first}", summerSol.first in 23.0..23.8)
        assertTrue("Expected winter solstice decl ~-23.4, got ${winterSol.first}", winterSol.first in -23.8..-23.0)
    }

    @Test
    fun terminatorLatForLonHandlesVernalEquinoxWithoutBlowupOrSignFlip() {
        val equinoxEpoch = Instant.parse("2026-03-20T14:46:00Z").toEpochMilli()
        val (eqDecl, eqSubLon) = AviationMath.subsolarPoint(equinoxEpoch)
        assertTrue("Expected equinox declination near 0, got $eqDecl", abs(eqDecl) < 0.5)

        val declCases = listOf(eqDecl, 0.0, 1e-6, -1e-6, 0.005, -0.005, 0.01, -0.01)
        for (decl in declCases) {
            for (lon in -180..180 step 15) {
                val lat = AviationMath.terminatorLatForLon(lon.toDouble(), decl, eqSubLon)
                assertTrue("Non-finite terminator lat for decl=$decl lon=$lon", lat.isFinite())
                assertTrue("Terminator lat out of bounds: $lat", lat in -85.0..85.0)
            }
        }

        // Verify sign continuity across the |declRad| = 1e-4 boundary (0.0057 deg)
        assertEquals(
            AviationMath.terminatorLatForLon(eqSubLon, 0.01, eqSubLon),
            AviationMath.terminatorLatForLon(eqSubLon, 0.001, eqSubLon),
            1e-6
        )
        assertEquals(
            AviationMath.terminatorLatForLon(eqSubLon + 180.0, 0.01, eqSubLon),
            AviationMath.terminatorLatForLon(eqSubLon + 180.0, 0.001, eqSubLon),
            1e-6
        )
        assertEquals(
            AviationMath.terminatorLatForLon(eqSubLon, -0.01, eqSubLon),
            AviationMath.terminatorLatForLon(eqSubLon, -0.001, eqSubLon),
            1e-6
        )
        assertEquals(
            AviationMath.terminatorLatForLon(eqSubLon + 180.0, -0.01, eqSubLon),
            AviationMath.terminatorLatForLon(eqSubLon + 180.0, -0.001, eqSubLon),
            1e-6
        )
        // Exact +0.0 near-equinox day/night poles transition cleanly across +-90 deg longitude delta
        assertEquals(-85.0, AviationMath.terminatorLatForLon(10.0, 1e-6, 10.0), 1e-6)
        assertEquals(85.0, AviationMath.terminatorLatForLon(190.0, 1e-6, 10.0), 1e-6)
        assertEquals(85.0, AviationMath.terminatorLatForLon(10.0, -1e-6, 10.0), 1e-6)
        assertEquals(-85.0, AviationMath.terminatorLatForLon(190.0, -1e-6, 10.0), 1e-6)
    }

    @Test
    fun formatHeadingDegreesPadsNormalizesAndGuardsNonFinite() {
        assertEquals("000°", AviationMath.formatHeadingDegrees(0.0))
        assertEquals("005°", AviationMath.formatHeadingDegrees(5.2))
        assertEquals("359°", AviationMath.formatHeadingDegrees(359.4))
        assertEquals("000°", AviationMath.formatHeadingDegrees(359.6))
        assertEquals("359°", AviationMath.formatHeadingDegrees(-1.0))
        assertEquals("000°", AviationMath.formatHeadingDegrees(-0.4))
        assertEquals("000°", AviationMath.formatHeadingDegrees(-360.0))
        assertEquals("000°", AviationMath.formatHeadingDegrees(360.0))
        assertEquals("000°", AviationMath.formatHeadingDegrees(720.0))
        assertEquals("005°", AviationMath.formatHeadingDegrees(725.2))
        assertEquals("---°", AviationMath.formatHeadingDegrees(null))
        assertEquals("---°", AviationMath.formatHeadingDegrees(Double.NaN))
        assertEquals("---°", AviationMath.formatHeadingDegrees(Double.POSITIVE_INFINITY))
        assertEquals("---°", AviationMath.formatHeadingDegrees(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun formatClockForZoneRespectsDstAndFallbackOffsets() {
        val summerEpoch = Instant.parse("2026-07-15T16:30:00Z").toEpochMilli()
        val winterEpoch = Instant.parse("2026-01-15T16:30:00Z").toEpochMilli()

        // America/New_York: EDT (UTC-4) in July, EST (UTC-5) in January
        assertEquals("12:30", AviationMath.formatClockForZone(summerEpoch, "America/New_York", -300))
        assertEquals("11:30", AviationMath.formatClockForZone(winterEpoch, "America/New_York", -300))

        // Europe/London: BST (UTC+1) in July, GMT (UTC+0) in January
        assertEquals("17:30", AviationMath.formatClockForZone(summerEpoch, "Europe/London", 0))
        assertEquals("16:30", AviationMath.formatClockForZone(winterEpoch, "Europe/London", 0))

        // Fixed half-hour and quarter-hour offsets
        assertEquals("22:00", AviationMath.formatClockForZone(summerEpoch, "Asia/Kolkata", 330))
        assertEquals("22:15", AviationMath.formatClockForZone(summerEpoch, "Asia/Kathmandu", 345))

        // Null, blank, or invalid ZoneId falls back to static offset minutes
        assertEquals("22:00", AviationMath.formatClockForZone(summerEpoch, null, 330))
        assertEquals("22:00", AviationMath.formatClockForZone(summerEpoch, "   ", 330))
        assertEquals("11:30", AviationMath.formatClockForZone(winterEpoch, "Not/A_Zone", -300))
    }

    @Test
    fun numericFormattingStaysUsLocaleSafeUnderTurkishAndGermanLocales() {
        val prev = Locale.getDefault()
        val testLocales = listOf(Locale("tr", "TR"), Locale.GERMANY)
        val epoch = Instant.parse("2026-07-15T16:30:00Z").toEpochMilli()
        try {
            for (loc in testLocales) {
                Locale.setDefault(loc)
                val mach = AviationMath.formatSpeed(250.0, SpeedUnit.MACH, 10_668.0)
                assertTrue("Expected dot decimal Mach in $loc, got '$mach'", mach.matches(Regex("""^\d+\.\d{2}$""")))
                assertFalse("Unexpected comma decimal in $loc: '$mach'", mach.contains(','))

                val (altFt, unitFt) = AviationMath.formatAltitude(10_668.0, AltUnit.FT, hasAltitude = true)
                assertEquals("35,000", altFt)
                assertEquals("FT", unitFt)

                val (altM, unitM) = AviationMath.formatAltitude(10_668.0, AltUnit.M, hasAltitude = true)
                assertEquals("10,668", altM)
                assertEquals("M", unitM)

                val (altFl, unitFl) = AviationMath.formatAltitude(10_668.0, AltUnit.FL, hasAltitude = true)
                assertEquals("FL350", altFl)
                assertEquals("", unitFl)

                assertEquals("009°", AviationMath.formatHeadingDegrees(9.2))
                assertEquals("01:01:01", AviationMath.formatDurationHms(3661L))
                assertEquals("12:30", AviationMath.formatClockForZone(epoch, "America/New_York", -300))
            }
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun distanceFormattingMatchesSpeedUnitAndStaysUsLocaleSafe() {
        val prev = Locale.getDefault()
        val testLocales = listOf(Locale("tr", "TR"), Locale.GERMANY)
        try {
            for (loc in testLocales) {
                Locale.setDefault(loc)

                assertEquals("NM", AviationMath.distanceUnitLabel(SpeedUnit.KTS))
                assertEquals("NM", AviationMath.distanceUnitLabel(SpeedUnit.MACH))
                assertEquals("KM", AviationMath.distanceUnitLabel(SpeedUnit.KMH))
                assertEquals("MI", AviationMath.distanceUnitLabel(SpeedUnit.MPH))

                assertEquals(1.0, AviationMath.convertDistanceMeters(AviationMath.METERS_PER_NM, SpeedUnit.KTS), 1e-9)
                assertEquals(1.0, AviationMath.convertDistanceMeters(AviationMath.METERS_PER_NM, SpeedUnit.MACH), 1e-9)
                assertEquals(1.0, AviationMath.convertDistanceMeters(AviationMath.METERS_PER_KM, SpeedUnit.KMH), 1e-9)
                assertEquals(1.0, AviationMath.convertDistanceMeters(AviationMath.METERS_PER_MI, SpeedUnit.MPH), 1e-9)
                assertEquals(0.0, AviationMath.convertDistanceMeters(Double.NaN, SpeedUnit.KTS), 0.0)
                assertEquals(0.0, AviationMath.convertDistanceMeters(Double.POSITIVE_INFINITY, SpeedUnit.KMH), 0.0)

                assertEquals("125 NM", AviationMath.formatDistance(AviationMath.METERS_PER_NM * 125.4, SpeedUnit.KTS, decimals = 0))
                assertEquals("125 NM", AviationMath.formatDistance(AviationMath.METERS_PER_NM * 125.4, SpeedUnit.MACH, decimals = 0))
                assertEquals("233 KM", AviationMath.formatDistance(AviationMath.METERS_PER_KM * 232.6, SpeedUnit.KMH, decimals = 0))
                assertEquals("144 MI", AviationMath.formatDistance(AviationMath.METERS_PER_MI * 144.2, SpeedUnit.MPH, decimals = 0))

                val nmDec = AviationMath.formatDistance(AviationMath.METERS_PER_NM * 12.34, SpeedUnit.KTS, decimals = 1)
                val machDec = AviationMath.formatDistance(AviationMath.METERS_PER_NM * 12.34, SpeedUnit.MACH, decimals = 1)
                val kmDec = AviationMath.formatDistance(AviationMath.METERS_PER_KM * 45.67, SpeedUnit.KMH, decimals = 1)
                val miDec = AviationMath.formatDistance(AviationMath.METERS_PER_MI * 89.12, SpeedUnit.MPH, decimals = 1)
                assertEquals("12.3 NM", nmDec)
                assertEquals("12.3 NM", machDec)
                assertEquals("45.7 KM", kmDec)
                assertEquals("89.1 MI", miDec)
                assertFalse("Unexpected comma in $loc: $nmDec", nmDec.contains(','))
                assertFalse("Unexpected comma in $loc: $kmDec", kmDec.contains(','))
                assertFalse("Unexpected comma in $loc: $miDec", miDec.contains(','))

                assertEquals("--- NM", AviationMath.formatDistance(Double.NaN, SpeedUnit.KTS))
                assertEquals("--- KM", AviationMath.formatDistance(Double.POSITIVE_INFINITY, SpeedUnit.KMH))
                assertEquals("--- MI", AviationMath.formatDistance(Double.NEGATIVE_INFINITY, SpeedUnit.MPH))
            }
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun destinationPointRoundTripsAndGuardsEdgeCases() {
        val startLat = 28.5562
        val startLon = 77.1000
        val distM = 250_000.0
        for (brng in listOf(0.0, 90.0, 180.0, 270.0, 317.5)) {
            val (lat2, lon2) = AviationMath.destinationPoint(startLat, startLon, brng, distM)
            assertEquals("dist for brng=$brng", distM, AviationMath.haversineMeters(startLat, startLon, lat2, lon2), 2.0)
            val gotBrng = AviationMath.bearingDegrees(startLat, startLon, lat2, lon2)
            assertEquals("brng=$brng", 0.0, AviationMath.shortestAngleDelta(brng, gotBrng), 0.05)
        }

        // Antimeridian crossing stays normalized in [-180.0, 180.0)
        val (wrapLat, wrapLon) = AviationMath.destinationPoint(0.0, 179.5, 90.0, 200_000.0)
        assertEquals(0.0, wrapLat, 1e-6)
        assertTrue("Expected negative lon after crossing east past 180°, got $wrapLon", wrapLon in -180.0..-170.0)

        val (_, wrapWestLon) = AviationMath.destinationPoint(0.0, -179.5, 270.0, 200_000.0)
        assertTrue("Expected positive lon after crossing west past -180°, got $wrapWestLon", wrapWestLon in 170.0..<180.0)

        // Pole clamping stays finite and inside [-90, 90]
        val (poleLat, poleLon) = AviationMath.destinationPoint(89.0, 10.0, 0.0, 500_000.0)
        assertTrue(poleLat.isFinite() && poleLat in -90.0..90.0)
        assertTrue(poleLon.isFinite() && poleLon >= -180.0 && poleLon < 180.0)

        // Zero, negative, and NaN guards return safe values
        assertEquals(startLat to startLon, AviationMath.destinationPoint(startLat, startLon, 90.0, 0.0))
        assertEquals(startLat to startLon, AviationMath.destinationPoint(startLat, startLon, 90.0, -500.0))
        assertEquals(startLat to startLon, AviationMath.destinationPoint(startLat, startLon, Double.NaN, 1000.0))
        assertEquals(0.0 to 0.0, AviationMath.destinationPoint(Double.NaN, startLon, 90.0, 1000.0))
        assertEquals(0.0 to 0.0, AviationMath.destinationPoint(startLat, Double.POSITIVE_INFINITY, 90.0, 1000.0))
    }

    @Test
    fun projectDeadReckoningHandlesRouteClampingOffRouteAndGuards() {
        val depLat = 28.5562
        val depLon = 77.1000
        val arrLat = 25.2532
        val arrLon = 55.3657
        val totalDist = AviationMath.haversineMeters(depLat, depLon, arrLat, arrLon)
        val brngToArr = AviationMath.bearingDegrees(depLat, depLon, arrLat, arrLon)

        // Route-aligned coasting advances toward destination without clamping
        val mid = AviationMath.projectDeadReckoning(
            anchorLat = depLat,
            anchorLon = depLon,
            anchorTrackDeg = brngToArr + 12.0,
            speedMs = 250.0,
            elapsedSec = 600.0,
            destLat = arrLat,
            destLon = arrLon
        )
        assertFalse(mid.clampedToDestination)
        assertEquals(150_000.0, AviationMath.haversineMeters(depLat, depLon, mid.lat, mid.lon), 25.0)
        assertTrue(AviationMath.haversineMeters(mid.lat, mid.lon, arrLat, arrLon) < totalDist)

        // Long coast clamps 5 km before destination
        val clamped = AviationMath.projectDeadReckoning(
            anchorLat = depLat,
            anchorLon = depLon,
            anchorTrackDeg = brngToArr,
            speedMs = 250.0,
            elapsedSec = 20_000.0,
            destLat = arrLat,
            destLon = arrLon,
            destStopBufferM = 5_000.0
        )
        assertTrue(clamped.clampedToDestination)
        assertEquals(5_000.0, AviationMath.haversineMeters(clamped.lat, clamped.lon, arrLat, arrLon), 5.0)

        // Already inside stop buffer holds anchor
        val (nearLat, nearLon) = AviationMath.destinationPoint(arrLat, arrLon, (brngToArr + 180.0) % 360.0, 2_000.0)
        val held = AviationMath.projectDeadReckoning(
            anchorLat = nearLat,
            anchorLon = nearLon,
            anchorTrackDeg = brngToArr,
            speedMs = 200.0,
            elapsedSec = 30.0,
            destLat = arrLat,
            destLon = arrLon,
            destStopBufferM = 5_000.0
        )
        assertTrue(held.clampedToDestination)
        assertEquals(nearLat, held.lat, 1e-9)
        assertEquals(nearLon, held.lon, 1e-9)

        // Off-route (> 45°) ignores destination and coasts on anchor track
        val offTrack = (brngToArr + 90.0) % 360.0
        val offRoute = AviationMath.projectDeadReckoning(
            anchorLat = depLat,
            anchorLon = depLon,
            anchorTrackDeg = offTrack,
            speedMs = 200.0,
            elapsedSec = 100.0,
            destLat = arrLat,
            destLon = arrLon
        )
        assertFalse(offRoute.clampedToDestination)
        val gotOffBrng = AviationMath.bearingDegrees(depLat, depLon, offRoute.lat, offRoute.lon)
        assertEquals(0.0, AviationMath.shortestAngleDelta(offTrack, gotOffBrng), 0.1)

        // No route coasts straight ahead
        val noRoute = AviationMath.projectDeadReckoning(0.0, 10.0, 90.0, 200.0, 50.0)
        assertFalse(noRoute.clampedToDestination)
        assertEquals(10_000.0, AviationMath.haversineMeters(0.0, 10.0, noRoute.lat, noRoute.lon), 2.0)

        // Negative elapsed, zero speed, and NaN return anchor cleanly
        val neg = AviationMath.projectDeadReckoning(depLat, depLon, 90.0, 200.0, -10.0)
        assertEquals(depLat, neg.lat, 1e-9)
        assertEquals(depLon, neg.lon, 1e-9)
        assertFalse(neg.clampedToDestination)

        val zeroSpd = AviationMath.projectDeadReckoning(depLat, depLon, 90.0, 0.0, 60.0)
        assertEquals(depLat, zeroSpd.lat, 1e-9)
        assertEquals(depLon, zeroSpd.lon, 1e-9)

        val nanInput = AviationMath.projectDeadReckoning(Double.NaN, depLon, 90.0, 200.0, 60.0)
        assertTrue(nanInput.lat.isFinite() && nanInput.lon.isFinite())
    }

    @Test
    fun formatCompactAgeIsUsLocaleSafe() {
        val prev = Locale.getDefault()
        try {
            for (loc in listOf(Locale("tr", "TR"), Locale.GERMANY)) {
                Locale.setDefault(loc)
                assertEquals("0s", AviationMath.formatCompactAge(-5L))
                assertEquals("42s", AviationMath.formatCompactAge(42L))
                assertEquals("2m 15s", AviationMath.formatCompactAge(135L))
                assertEquals("1h 05m", AviationMath.formatCompactAge(3900L))
            }
        } finally {
            Locale.setDefault(prev)
        }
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

    @Suppress("UNCHECKED_CAST")
    private fun loadEgm96Grid(): Array<DoubleArray> {
        val raw = resolveAssetFile("egm96_grid.json").readText(Charsets.UTF_8)
        val root = StrictJsonParser.parseObject(raw)
        val rows = root["values"] as List<Any?>
        return Array(rows.size) { r ->
            val row = rows[r] as List<Any?>
            DoubleArray(row.size) { c -> (row[c] as Number).toDouble() }
        }
    }
}
