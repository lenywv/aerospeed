package com.aerospeed.flight

import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.data.AltUnit
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.FlightPhase
import com.aerospeed.flight.data.SpeedUnit
import com.aerospeed.flight.data.TelemetryState
import com.aerospeed.flight.service.NotificationFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFormatterTest {

    private val del = Airport(
        code = "DEL",
        name = "Delhi",
        country = "India",
        lat = 28.5562,
        lon = 77.1,
        elevationFt = 777,
        tzOffsetMin = 330,
        tzId = "Asia/Kolkata"
    )

    private val lhr = Airport(
        code = "LHR",
        name = "London Heathrow",
        country = "UK",
        lat = 51.47,
        lon = -0.4543,
        elevationFt = 83,
        tzOffsetMin = 0,
        tzId = "Europe/London"
    )

    @Test
    fun activeRouteWithLiveGps_formatsProgressTitleSpeedAltCalmEta() {
        // Pick a point ~64% along the great circle from DEL to LHR
        val arc = AviationMath.greatCircleArc(del.lat, del.lon, lhr.lat, lhr.lon, steps = 100)
        val (midLat, midLon) = arc[64]

        val state = TelemetryState(
            hasFix = true,
            hasAltitude = true,
            lat = midLat,
            lon = midLon,
            groundSpeedMs = 249.5, // ~485 KTS
            smoothedEtaSpeedMs = 249.5,
            mslAltM = 10_972.8, // 36,000 FT / FL360
            flightPhase = FlightPhase.CRUISE,
            satellitesInUse = 14,
            satellitesInView = 18,
            depAirport = del,
            arrAirport = lhr,
            speedUnit = SpeedUnit.KTS,
            altUnit = AltUnit.FL
        )

        // 2026-01-15T12:00:00Z (winter, Europe/London == UTC+0)
        val nowMs = 1_768_478_400_000L
        val notif = NotificationFormatter.formatFlightNotification(state, nowEpochMs = nowMs)

        assertEquals(64, notif.progressPercent)
        assertEquals("DEL → LHR • 64%", notif.title)
        assertTrue("Expected speed in body: ${notif.contentText}", notif.contentText.contains("485 KTS"))
        assertTrue("Expected FL360 in body: ${notif.contentText}", notif.contentText.contains("FL360"))
        assertTrue("Expected calm ETA HH:mm in body: ${notif.contentText}", Regex("""ETA \d{2}:\d{2}""").containsMatchIn(notif.contentText))
        assertFalse("Must not contain ticking countdown", notif.contentText.contains("countdown", ignoreCase = true))

        assertNotNull(notif.expandedText)
        assertTrue(notif.expandedText!!.contains("CRUISE"))
        assertTrue(notif.expandedText!!.contains("NM left"))
        assertTrue(notif.expandedText!!.contains("GPS 14 sats"))
    }

    @Test
    fun activeRouteWithDeadReckoning_prefixesEstAndNotesEstimatedInExpanded() {
        val arc = AviationMath.greatCircleArc(del.lat, del.lon, lhr.lat, lhr.lon, steps = 100)
        val (midLat, midLon) = arc[50]

        val state = TelemetryState(
            hasFix = true,
            hasAltitude = true,
            isEstimated = true,
            lat = midLat,
            lon = midLon,
            groundSpeedMs = 240.0,
            smoothedEtaSpeedMs = 240.0,
            mslAltM = 10_000.0,
            flightPhase = FlightPhase.CRUISE,
            depAirport = del,
            arrAirport = lhr,
            speedUnit = SpeedUnit.KMH,
            altUnit = AltUnit.M
        )

        val notif = NotificationFormatter.formatFlightNotification(state, nowEpochMs = 1_768_478_400_000L)

        assertTrue("Expected [EST] prefix: ${notif.title}", notif.title.startsWith("[EST] DEL → LHR • 50%"))
        assertEquals(50, notif.progressPercent)
        assertTrue("Expected KM/H unit: ${notif.contentText}", notif.contentText.contains("KM/H"))
        assertTrue("Expected KM left in expanded: ${notif.expandedText}", notif.expandedText!!.contains("KM left"))
        assertTrue("Expected ESTIMATED in expanded: ${notif.expandedText}", notif.expandedText!!.contains("ESTIMATED (dead reckoning)"))
    }

    @Test
    fun noRouteSet_disablesProgressAndFormatsCleanTelemetry() {
        val state = TelemetryState(
            hasFix = true,
            hasAltitude = true,
            groundSpeedMs = 249.5, // 485 KTS
            mslAltM = 10_972.8, // 36,000 FT
            trackDeg = 274.0,
            flightPhase = FlightPhase.CRUISE,
            speedUnit = SpeedUnit.KTS,
            altUnit = AltUnit.FT
        )

        val notif = NotificationFormatter.formatFlightNotification(state, nowEpochMs = 1_768_478_400_000L)

        assertNull(notif.progressPercent)
        assertEquals("AeroSpeed • CRUISE", notif.title)
        assertEquals("485 KTS • 36,000 FT • HDG 274°", notif.contentText)
        assertNull(notif.expandedText)

        // Searching GPS with no fix
        val searching = TelemetryState(hasFix = false, isSimulating = false)
        val searchNotif = NotificationFormatter.formatFlightNotification(searching)
        assertNull(searchNotif.progressPercent)
        assertEquals("AeroSpeed", searchNotif.title)
        assertEquals("Searching for GPS...", searchNotif.contentText)
    }

    @Test
    fun recordingActive_appendsRecIndicatorToTitle() {
        val state = TelemetryState(
            hasFix = true,
            hasAltitude = true,
            isRecording = true,
            groundSpeedMs = 230.0,
            smoothedEtaSpeedMs = 230.0,
            mslAltM = 9_500.0,
            trackDeg = 90.0,
            flightPhase = FlightPhase.CLIMB,
            speedUnit = SpeedUnit.KTS,
            altUnit = AltUnit.FT
        )

        val noRouteNotif = NotificationFormatter.formatFlightNotification(state)
        assertEquals("AeroSpeed • CLIMB • ● REC", noRouteNotif.title)
        assertNull(noRouteNotif.progressPercent)

        val arc = AviationMath.greatCircleArc(del.lat, del.lon, lhr.lat, lhr.lon, steps = 100)
        val (pLat, pLon) = arc[25]
        val routeState = state.copy(lat = pLat, lon = pLon, depAirport = del, arrAirport = lhr)
        val routeNotif = NotificationFormatter.formatFlightNotification(routeState, nowEpochMs = 1_768_478_400_000L)
        assertEquals("DEL → LHR • 25% • ● REC", routeNotif.title)
        assertEquals(25, routeNotif.progressPercent)
    }
}
