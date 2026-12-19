package com.aerospeed.flight

import com.aerospeed.flight.BuildConfig
import com.aerospeed.flight.data.FlightDatabase
import com.aerospeed.flight.data.FlightRecord
import com.aerospeed.flight.data.TrackPoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class GpxExportTest {

    @Test
    fun buildGpxXmlIncludesNamespacedRichExtensionsWhenPresent() {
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
        assertTrue(xml.contains("xmlns:as=\"${FlightDatabase.GPX_EXT_NS}\""))
        assertTrue(xml.contains("<as:speed>240.12</as:speed>"))
        assertTrue(xml.contains("<as:course>278.4</as:course>"))
        assertTrue(xml.contains("<as:h_acc>6.4</as:h_acc>"))
        assertTrue(xml.contains("<as:v_acc>9.2</as:v_acc>"))
        assertTrue(xml.contains("<as:sats>12/18</as:sats>"))
        assertTrue(xml.contains("<as:phase>CRUISE</as:phase>"))
        assertTrue(xml.contains("<as:alt_src>MSL_NATIVE</as:alt_src>"))
        assertTrue(xml.contains("<as:cabin_hpa>792.4</as:cabin_hpa>"))

        // Second trkpt (legacy v1 row with null extension fields) should omit optional tags
        val secondTrkpt = xml.substringAfter("26.600000")
        assertFalse(secondTrkpt.contains("<as:h_acc>"))
        assertFalse(secondTrkpt.contains("<as:v_acc>"))
        assertFalse(secondTrkpt.contains("<as:sats>"))
        assertFalse(secondTrkpt.contains("<as:phase>"))
        assertFalse(secondTrkpt.contains("<as:alt_src>"))
    }

    @Test
    fun buildGpxXmlEscapesSpecialCharacters() {
        val flight = FlightRecord(
            id = 7L,
            startTimeMs = 1_766_100_000_000L,
            endTimeMs = 1_766_100_100_000L,
            depCode = "A&<\"",
            arrCode = "B'>",
            maxSpeedMs = 10.0,
            maxAltM = 100.0,
            totalDistM = 100.0,
            elapsedSeconds = 10L,
            minG = 1f,
            maxG = 1f,
            pointCount = 1,
            isSimulated = false
        )
        val pt = TrackPoint(
            lat = 10.0,
            lon = 20.0,
            mslAltM = 100.0,
            wgsAltM = 100.0,
            speedMs = 10.0,
            headingDeg = 90.0,
            pressureHpa = null,
            timestampMs = 1_766_100_001_000L,
            flightPhase = "TEST&<PHASE>",
            altSource = "\"SRC'1\""
        )

        val xml = FlightDatabase.buildGpxXml(flight, listOf(pt))
        assertTrue(xml.contains("A&amp;&lt;&quot;_to_B&apos;&gt;"))
        assertTrue(xml.contains("<as:phase>TEST&amp;&lt;PHASE&gt;</as:phase>"))
        assertTrue(xml.contains("<as:alt_src>&quot;SRC&apos;1&quot;</as:alt_src>"))
    }

    @Test
    fun buildGpxXmlPreservesDecimalDotsUnderGermanLocale() {
        val prev = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            val flight = FlightRecord(
                id = 8L,
                startTimeMs = 1_766_100_000_000L,
                endTimeMs = 1_766_100_100_000L,
                depCode = "FRA",
                arrCode = "MUC",
                maxSpeedMs = 200.0,
                maxAltM = 5000.0,
                totalDistM = 300_000.0,
                elapsedSeconds = 1800L,
                minG = 0.9f,
                maxG = 1.1f,
                pointCount = 1,
                isSimulated = false
            )
            val pt = TrackPoint(
                lat = 50.0379,
                lon = 8.5622,
                mslAltM = 1234.5,
                wgsAltM = 1280.0,
                speedMs = 123.45,
                headingDeg = 112.3,
                pressureHpa = 850.6f,
                timestampMs = 1_766_100_001_000L,
                hAccM = 5.5f,
                vAccM = 7.7f
            )

            val xml = FlightDatabase.buildGpxXml(flight, listOf(pt))
            assertTrue(xml.contains("lat=\"50.037900\" lon=\"8.562200\""))
            assertTrue(xml.contains("<ele>1234.5</ele>"))
            assertTrue(xml.contains("<as:speed>123.45</as:speed>"))
            assertTrue(xml.contains("<as:course>112.3</as:course>"))
            assertTrue(xml.contains("<as:cabin_hpa>850.6</as:cabin_hpa>"))
            assertTrue(xml.contains("<as:h_acc>5.5</as:h_acc>"))
            assertTrue(xml.contains("<as:v_acc>7.7</as:v_acc>"))
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun buildGpxXmlSkipsInvalidCoordsAndOmitsNonFiniteFields() {
        val flight = FlightRecord(
            id = 9L,
            startTimeMs = 1_766_100_000_000L,
            endTimeMs = 1_766_100_100_000L,
            depCode = null,
            arrCode = null,
            maxSpeedMs = 0.0,
            maxAltM = 0.0,
            totalDistM = 0.0,
            elapsedSeconds = 0L,
            minG = 1f,
            maxG = 1f,
            pointCount = 2,
            isSimulated = false
        )
        val badCoord = TrackPoint(
            lat = Double.NaN,
            lon = 10.0,
            mslAltM = 100.0,
            wgsAltM = 100.0,
            speedMs = 10.0,
            headingDeg = 0.0,
            pressureHpa = null,
            timestampMs = 1_766_100_001_000L
        )
        val nonFiniteFields = TrackPoint(
            lat = 12.34,
            lon = 56.78,
            mslAltM = Double.POSITIVE_INFINITY,
            wgsAltM = 0.0,
            speedMs = Double.NaN,
            headingDeg = Double.NEGATIVE_INFINITY,
            pressureHpa = Float.NaN,
            timestampMs = 1_766_100_002_000L,
            hAccM = Float.POSITIVE_INFINITY,
            vAccM = Float.NaN
        )

        val xml = FlightDatabase.buildGpxXml(flight, listOf(badCoord, nonFiniteFields))
        assertFalse(xml.contains("NaN"))
        assertFalse(xml.contains("Infinity"))
        assertTrue(xml.contains("lat=\"12.340000\" lon=\"56.780000\""))
        assertTrue(xml.contains("<ele>0.0</ele>"))
        assertFalse(xml.contains("<as:speed>"))
        assertFalse(xml.contains("<as:course>"))
        assertFalse(xml.contains("<as:cabin_hpa>"))
        assertFalse(xml.contains("<as:h_acc>"))
        assertFalse(xml.contains("<as:v_acc>"))
    }
}
