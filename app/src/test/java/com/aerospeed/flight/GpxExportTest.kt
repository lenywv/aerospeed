package com.aerospeed.flight

import com.aerospeed.flight.BuildConfig
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.FlightDatabase
import com.aerospeed.flight.data.FlightRecord
import com.aerospeed.flight.data.GpxParser
import com.aerospeed.flight.data.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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

    @Test
    fun gpxParserRoundTripsBuildGpxXmlWithAllExtensionsAndRoute() {
        val flight = FlightRecord(
            id = 42L,
            startTimeMs = 1_766_100_000_000L,
            endTimeMs = 1_766_101_010_000L,
            depCode = "DEL",
            arrCode = "DXB",
            maxSpeedMs = 245.0,
            maxAltM = 11278.0,
            totalDistM = 20_000.0,
            elapsedSeconds = 10L,
            minG = 0.85f,
            maxG = 1.25f,
            pointCount = 2,
            isSimulated = false
        )
        val fullPoint = TrackPoint(
            lat = 26.500000,
            lon = 66.200000,
            mslAltM = 11278.4,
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
            lat = 26.600000,
            lon = 66.100000,
            mslAltM = 11200.0,
            wgsAltM = 11180.0,
            speedMs = 239.0,
            headingDeg = 278.0,
            pressureHpa = null,
            timestampMs = 1_766_101_010_000L
        )

        val xml = FlightDatabase.buildGpxXml(flight, listOf(fullPoint, legacyPoint))
        val parsed = GpxParser.parse(xml.byteInputStream(Charsets.UTF_8))

        assertNotNull(parsed)
        parsed!!
        assertEquals("DEL", parsed.depCode)
        assertEquals("DXB", parsed.arrCode)
        assertEquals(2, parsed.points.size)
        assertEquals(1_766_101_000_000L, parsed.startTimeMs)
        assertEquals(1_766_101_010_000L, parsed.endTimeMs)
        assertEquals(10L, parsed.elapsedSeconds)
        assertEquals(240.12, parsed.maxSpeedMs, 0.01)
        assertEquals(11278.4, parsed.maxAltM, 0.1)
        val expectedDist = AviationMath.haversineMeters(26.5, 66.2, 26.6, 66.1)
        assertEquals(expectedDist, parsed.totalDistM, 5.0)

        val p0 = parsed.points[0]
        assertEquals(26.5, p0.lat, 1e-6)
        assertEquals(66.2, p0.lon, 1e-6)
        assertEquals(11278.4, p0.mslAltM, 0.1)
        assertEquals(1_766_101_000_000L, p0.timestampMs)
        assertEquals(240.12, p0.speedMs, 0.01)
        assertEquals(278.4, p0.headingDeg, 0.1)
        assertEquals(792.4f, p0.pressureHpa!!, 0.1f)
        assertEquals(6.4f, p0.hAccM!!, 0.1f)
        assertEquals(9.2f, p0.vAccM!!, 0.1f)
        assertEquals(12, p0.satsUsed)
        assertEquals(18, p0.satsInView)
        assertEquals("CRUISE", p0.flightPhase)
        assertEquals("MSL_NATIVE", p0.altSource)

        val p1 = parsed.points[1]
        assertEquals(26.6, p1.lat, 1e-6)
        assertEquals(66.1, p1.lon, 1e-6)
        assertEquals(1_766_101_010_000L, p1.timestampMs)
        assertNull(p1.pressureHpa)
        assertNull(p1.hAccM)
        assertNull(p1.vAccM)
        assertNull(p1.satsUsed)
        assertNull(p1.satsInView)
        assertNull(p1.flightPhase)
        assertNull(p1.altSource)
    }

    @Test
    fun gpxParserComputesSpeedAndHeadingForGenericGpxAndParsesAliases() {
        val genericGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk>
                <name>DEL -> DXB</name>
                <trkseg>
                  <trkpt lat="28.5562" lon="77.1000"><ele>237.0</ele><time>2026-12-19T10:00:00Z</time></trkpt>
                  <trkpt lat="28.5562" lon="77.1200"><ele>250.0</ele><time>2026-12-19T10:00:10Z</time></trkpt>
                  <trkpt lat="28.5662" lon="77.1200"><ele>320.0</ele><time>2026-12-19T10:00:20+00:00</time></trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()

        val parsed = GpxParser.parse(genericGpx.byteInputStream(Charsets.UTF_8))
        assertNotNull(parsed)
        parsed!!
        assertEquals("DEL", parsed.depCode)
        assertEquals("DXB", parsed.arrCode)
        assertEquals(3, parsed.points.size)
        assertEquals(20L, parsed.elapsedSeconds)

        val d01 = AviationMath.haversineMeters(28.5562, 77.1000, 28.5562, 77.1200)
        val d12 = AviationMath.haversineMeters(28.5562, 77.1200, 28.5662, 77.1200)
        val brg01 = AviationMath.bearingDegrees(28.5562, 77.1000, 28.5562, 77.1200)
        val brg12 = AviationMath.bearingDegrees(28.5562, 77.1200, 28.5662, 77.1200)

        assertEquals(d01 + d12, parsed.totalDistM, 1.0)
        assertEquals(d01 / 10.0, parsed.points[1].speedMs, 0.05)
        assertEquals(brg01, parsed.points[0].headingDeg, 0.2)
        assertEquals(brg01, parsed.points[1].headingDeg, 0.2)
        assertEquals(d12 / 10.0, parsed.points[2].speedMs, 0.05)
        assertEquals(brg12, parsed.points[2].headingDeg, 0.2)

        // Fallback aliases (<as:speed_kts>, <as:hdg_deg>) and route extraction from displayName
        val aliasGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1" xmlns:as="${FlightDatabase.GPX_EXT_NS}">
              <trk>
                <name>Recorded Track</name>
                <trkseg>
                  <trkpt lat="19.0896" lon="72.8656">
                    <ele>12.0</ele>
                    <time>2026-12-19T12:00:00Z</time>
                    <extensions>
                      <as:speed_kts>450.0</as:speed_kts>
                      <as:hdg_deg>295.5</as:hdg_deg>
                    </extensions>
                  </trkpt>
                </trkseg>
              </trk>
            </gpx>
        """.trimIndent()

        val aliasParsed = GpxParser.parse(
            aliasGpx.byteInputStream(Charsets.UTF_8),
            displayName = "flight_BOM-LHR_backup.gpx"
        )
        assertNotNull(aliasParsed)
        aliasParsed!!
        assertEquals("BOM", aliasParsed.depCode)
        assertEquals("LHR", aliasParsed.arrCode)
        assertEquals(450.0 / AviationMath.KTS_PER_MS, aliasParsed.points[0].speedMs, 0.05)
        assertEquals(295.5, aliasParsed.points[0].headingDeg, 0.01)

        // Unicode arrow and case-insensitive "to" route delimiters
        val arrowParsed = GpxParser.parse(
            aliasGpx.replace("Recorded Track", "DEL → SIN").byteInputStream(Charsets.UTF_8)
        )
        assertEquals("DEL", arrowParsed?.depCode)
        assertEquals("SIN", arrowParsed?.arrCode)

        val wordToParsed = GpxParser.parse(
            aliasGpx.replace("Recorded Track", "BLR to HND").byteInputStream(Charsets.UTF_8)
        )
        assertEquals("BLR", wordToParsed?.depCode)
        assertEquals("HND", wordToParsed?.arrCode)
    }

    @Test
    fun gpxParserHandlesMalformedEmptyInvalidCoordsAndXxeSafely() {
        // Malformed XML
        assertNull(GpxParser.parse("<gpx><trk><trkseg><trkpt".byteInputStream(Charsets.UTF_8)))

        // Empty track segment
        val emptyGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><name>EMPTY</name><trkseg></trkseg></trk>
            </gpx>
        """.trimIndent()
        assertNull(GpxParser.parse(emptyGpx.byteInputStream(Charsets.UTF_8)))

        // Non-finite and out-of-bounds coordinates skipped; valid point preserved
        val mixedCoords = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <trk><trkseg>
                <trkpt lat="NaN" lon="77.0"><ele>100</ele><time>2026-12-19T10:00:00Z</time></trkpt>
                <trkpt lat="95.0" lon="77.0"><ele>100</ele><time>2026-12-19T10:00:01Z</time></trkpt>
                <trkpt lat="28.0" lon="-185.0"><ele>100</ele><time>2026-12-19T10:00:02Z</time></trkpt>
                <trkpt lat="28.5" lon="77.1"><ele>200</ele><time>2026-12-19T10:00:03Z</time></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
        val mixedParsed = GpxParser.parse(mixedCoords.byteInputStream(Charsets.UTF_8))
        assertNotNull(mixedParsed)
        assertEquals(1, mixedParsed!!.points.size)
        assertEquals(28.5, mixedParsed.points[0].lat, 1e-6)
        assertEquals(77.1, mixedParsed.points[0].lon, 1e-6)

        // XXE external entity defense: must not read external file or crash
        val secretFile = File.createTempFile("aerospeed_xxe_", ".txt")
        val marker = "TOP_SECRET_XXE_MARKER"
        try {
            secretFile.writeText(marker, Charsets.UTF_8)
            val fileUri = secretFile.toURI().toASCIIString()
            val xxePayload = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE gpx [
                  <!ENTITY xxe SYSTEM "$fileUri">
                ]>
                <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1" xmlns:as="${FlightDatabase.GPX_EXT_NS}">
                  <trk>
                    <name>&xxe;</name>
                    <trkseg>
                      <trkpt lat="28.5" lon="77.1">
                        <ele>100.0</ele>
                        <time>2026-12-19T10:00:00Z</time>
                        <extensions><as:phase>&xxe;</as:phase></extensions>
                      </trkpt>
                    </trkseg>
                  </trk>
                </gpx>
            """.trimIndent()
            val result = GpxParser.parse(xxePayload.byteInputStream(Charsets.UTF_8))
            if (result != null) {
                assertFalse(result.points.any { it.flightPhase?.contains(marker) == true })
                assertFalse(result.depCode?.contains(marker) == true)
                assertFalse(result.arrCode?.contains(marker) == true)
            }
        } finally {
            secretFile.delete()
        }
    }
}
