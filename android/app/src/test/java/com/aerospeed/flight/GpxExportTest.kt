package com.aerospeed.flight

import com.aerospeed.flight.BuildConfig
import com.aerospeed.flight.data.FlightDatabase
import com.aerospeed.flight.data.FlightRecord
import com.aerospeed.flight.data.TrackPoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpxExportTest {

    @Test
    fun buildGpxXmlIncludesRichExtensionsWhenPresent() {
        val flight = FlightRecord(
            id = 42L,
            startTimeMs = 1_766_100_000_000L,
            endTimeMs = 1_766_103_600_000L,
            depCode = "DEL",
            arrCode = "DXB",
            maxSpeedMs = 245.0,
            maxAltM = 11278.0,
            totalDistM = 2_180_000.0,
            elapsedSeconds = 3600L,
            minG = 0.85f,
            maxG = 1.25f,
            pointCount = 2,
            isSimulated = false
        )
        val fullPoint = TrackPoint(
            lat = 26.5,
            lon = 66.2,
            mslAltM = 11278.0,
            wgsAltM = 11250.0,
            speedMs = 240.12,
            headingDeg = 278.4,
            pressureHpa = 792.4f,
            timestampMs = 1_766_101_000_000L,
            hAccM = 6.4f,
            vAccM = 9.2f,
            satsUsed = 12,
            satsInView = 18,
            flightPhase = "CRUISE",
            altSource = "MSL_NATIVE"
        )
        val legacyPoint = TrackPoint(
            lat = 26.6,
            lon = 66.1,
            mslAltM = 11278.0,
            wgsAltM = 11250.0,
            speedMs = 239.0,
            headingDeg = 278.0,
            pressureHpa = null,
            timestampMs = 1_766_101_001_000L
        )

        val xml = FlightDatabase.buildGpxXml(flight, listOf(fullPoint, legacyPoint))

        assertTrue(xml.contains("creator=\"AeroSpeed Android v${BuildConfig.VERSION_NAME}\""))
        assertTrue(xml.contains("<h_acc>6.4</h_acc>"))
        assertTrue(xml.contains("<v_acc>9.2</v_acc>"))
        assertTrue(xml.contains("<sats>12/18</sats>"))
        assertTrue(xml.contains("<phase>CRUISE</phase>"))
        assertTrue(xml.contains("<alt_src>MSL_NATIVE</alt_src>"))
        assertTrue(xml.contains("<cabin_hpa>792.4</cabin_hpa>"))

        // Second trkpt (legacy v1 row with null extension fields) should omit optional tags
        val secondTrkpt = xml.substringAfter("26.600000")
        assertFalse(secondTrkpt.contains("<h_acc>"))
        assertFalse(secondTrkpt.contains("<v_acc>"))
        assertFalse(secondTrkpt.contains("<sats>"))
        assertFalse(secondTrkpt.contains("<phase>"))
        assertFalse(secondTrkpt.contains("<alt_src>"))
    }
}
