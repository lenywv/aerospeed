package com.aerospeed.flight.data

import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory
import kotlin.math.max
import kotlin.math.min

data class ParsedGpxFlight(
    val depCode: String?,
    val arrCode: String?,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val maxSpeedMs: Double,
    val maxAltM: Double,
    val totalDistM: Double,
    val elapsedSeconds: Long,
    val points: List<TrackPoint>
)

/**
 * Memory-safe streaming GPX 1.1 parser supporting AeroSpeed namespaced extensions
 * and standard third-party GPX files with XXE hardening and bounded reads.
 */
object GpxParser {
    const val MAX_INPUT_BYTES = 20L * 1024L * 1024L
    const val MAX_POINTS = 100_000

    private val ROUTE_REGEX = Regex(
        """(?<![A-Z])([A-Z]{3})\s*(?:->|→|(?i:_to_)|-|(?i:\bto\b))\s*([A-Z]{3})(?![A-Z])"""
    )

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long
    ) : InputStream() {
        private var bytesRead = 0L

        override fun read(): Int {
            val b = delegate.read()
            if (b != -1) {
                bytesRead++
                if (bytesRead > maxBytes) {
                    throw IOException("GPX input exceeds $maxBytes byte limit")
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val maxRead = min(len.toLong(), (maxBytes - bytesRead) + 1L).toInt()
            val n = delegate.read(b, off, maxRead)
            if (n > 0) {
                bytesRead += n.toLong()
                if (bytesRead > maxBytes) {
                    throw IOException("GPX input exceeds $maxBytes byte limit")
                }
            }
            return n
        }
    }

    private data class RawTrackPoint(
        val lat: Double,
        val lon: Double,
        val eleM: Double,
        val timestampMs: Long?,
        val speedMs: Double?,
        val headingDeg: Double?,
        val pressureHpa: Float?,
        val hAccM: Float?,
        val vAccM: Float?,
        val satsUsed: Int?,
        val satsInView: Int?,
        val flightPhase: String?,
        val altSource: String?
    )

    fun parse(inputStream: InputStream, displayName: String? = null): ParsedGpxFlight? {
        return try {
            val factory = SAXParserFactory.newInstance()
            runCatching { factory.isNamespaceAware = true }
            runCatching { factory.isXIncludeAware = false }
            runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }

            val parser = factory.newSAXParser()
            val xmlReader = parser.xmlReader
            runCatching { xmlReader.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { xmlReader.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { xmlReader.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { xmlReader.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }

            val emptyResolver = EntityResolver { _, _ -> InputSource(StringReader("")) }
            xmlReader.entityResolver = emptyResolver

            val handler = GpxHandler()
            xmlReader.contentHandler = handler
            xmlReader.errorHandler = handler
            xmlReader.parse(InputSource(BoundedInputStream(inputStream, MAX_INPUT_BYTES)))

            buildParsedFlight(
                rawPoints = handler.rawPoints,
                metadataTimeMs = handler.metadataTimeMs,
                trackName = handler.trackName,
                metadataName = handler.metadataName,
                displayName = displayName
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildParsedFlight(
        rawPoints: List<RawTrackPoint>,
        metadataTimeMs: Long?,
        trackName: String?,
        metadataName: String?,
        displayName: String?
    ): ParsedGpxFlight? {
        if (rawPoints.isEmpty()) return null

        val fallbackStartMs = metadataTimeMs ?: System.currentTimeMillis()
        val resolvedTimestamps = LongArray(rawPoints.size)
        var lastValidTs = fallbackStartMs
        for (i in rawPoints.indices) {
            val ts = rawPoints[i].timestampMs
            if (ts != null) {
                lastValidTs = ts
                resolvedTimestamps[i] = ts
            } else {
                resolvedTimestamps[i] = lastValidTs
            }
        }

        val points = ArrayList<TrackPoint>(rawPoints.size)
        var totalDistM = 0.0
        var maxSpeedMs = 0.0
        var maxAltM = Double.NEGATIVE_INFINITY
        var startTimeMs = resolvedTimestamps[0]
        var endTimeMs = resolvedTimestamps[0]
        var prevHeadingDeg = 0.0

        for (i in rawPoints.indices) {
            val r = rawPoints[i]
            val ts = resolvedTimestamps[i]
            if (ts < startTimeMs) startTimeMs = ts
            if (ts > endTimeMs) endTimeMs = ts

            val segDistM = if (i > 0) {
                val prev = rawPoints[i - 1]
                val d = AviationMath.haversineMeters(prev.lat, prev.lon, r.lat, r.lon)
                if (d.isFinite() && d >= 0.0) d else 0.0
            } else 0.0
            totalDistM += segDistM

            val speedMs = r.speedMs ?: if (i > 0) {
                val dtSec = (ts - resolvedTimestamps[i - 1]) / 1000.0
                if (dtSec > 0.0 && segDistM.isFinite()) segDistM / dtSec else 0.0
            } else 0.0

            val headingDeg = r.headingDeg ?: if (i > 0) {
                if (segDistM > 0.5) {
                    val prev = rawPoints[i - 1]
                    val brg = AviationMath.bearingDegrees(prev.lat, prev.lon, r.lat, r.lon)
                    if (brg.isFinite()) brg else prevHeadingDeg
                } else {
                    prevHeadingDeg
                }
            } else if (rawPoints.size >= 2) {
                val next = rawPoints[1]
                val d01 = AviationMath.haversineMeters(r.lat, r.lon, next.lat, next.lon)
                if (d01.isFinite() && d01 > 0.5) {
                    val brg = AviationMath.bearingDegrees(r.lat, r.lon, next.lat, next.lon)
                    if (brg.isFinite()) brg else 0.0
                } else 0.0
            } else 0.0

            prevHeadingDeg = headingDeg

            val safeSpeed = if (speedMs.isFinite() && speedMs >= 0.0) speedMs else 0.0
            val safeAlt = if (r.eleM.isFinite()) r.eleM else 0.0
            if (safeSpeed > maxSpeedMs) maxSpeedMs = safeSpeed
            if (safeAlt > maxAltM) maxAltM = safeAlt

            points.add(
                TrackPoint(
                    lat = r.lat,
                    lon = r.lon,
                    mslAltM = safeAlt,
                    wgsAltM = safeAlt,
                    speedMs = safeSpeed,
                    headingDeg = headingDeg,
                    pressureHpa = r.pressureHpa,
                    timestampMs = ts,
                    hAccM = r.hAccM,
                    vAccM = r.vAccM,
                    satsUsed = r.satsUsed,
                    satsInView = r.satsInView,
                    flightPhase = r.flightPhase,
                    altSource = r.altSource
                )
            )
        }

        val (depCode, arrCode) = parseRouteCodes(trackName, metadataName, displayName)
        val elapsedSec = max(0L, (endTimeMs - startTimeMs) / 1000L)

        return ParsedGpxFlight(
            depCode = depCode,
            arrCode = arrCode,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            maxSpeedMs = maxSpeedMs,
            maxAltM = if (maxAltM.isFinite()) maxAltM else 0.0,
            totalDistM = totalDistM,
            elapsedSeconds = elapsedSec,
            points = points
        )
    }

    private fun parseRouteCodes(vararg candidates: String?): Pair<String?, String?> {
        for (raw in candidates) {
            if (raw.isNullOrBlank()) continue
            val m = ROUTE_REGEX.find(raw)
            if (m != null) {
                return m.groupValues[1] to m.groupValues[2]
            }
        }
        return null to null
    }

    private fun parseIsoTimestampMs(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
    }

    private class GpxHandler : DefaultHandler() {
        val rawPoints = ArrayList<RawTrackPoint>()
        var trackName: String? = null
        var metadataName: String? = null
        var metadataTimeMs: Long? = null

        private val tagStack = ArrayDeque<String>()
        private val textBuf = StringBuilder(64)

        private var inValidTrkpt = false
        private var skippingTrkpt = false
        private var inExtensions = false
        private var curLat = 0.0
        private var curLon = 0.0
        private var curEle = 0.0
        private var curTimeMs: Long? = null
        private var curSpeedMs: Double? = null
        private var curHeadingDeg: Double? = null
        private var curPressureHpa: Float? = null
        private var curHAccM: Float? = null
        private var curVAccM: Float? = null
        private var curSatsUsed: Int? = null
        private var curSatsInView: Int? = null
        private var curPhase: String? = null
        private var curAltSource: String? = null

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            InputSource(StringReader(""))

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val rawLocal = localName.orEmpty()
            val rawQ = qName.orEmpty()
            val tag = (if (rawLocal.isNotEmpty()) rawLocal else rawQ.substringAfter(':')).lowercase(Locale.ROOT)
            val parent = tagStack.lastOrNull()
            tagStack.addLast(tag)
            textBuf.setLength(0)

            if (tag == "trkpt") {
                if (rawPoints.size >= MAX_POINTS) {
                    skippingTrkpt = true
                    inValidTrkpt = false
                    return
                }
                val lat = attributes?.getValue("lat")?.trim()?.toDoubleOrNull()
                val lon = attributes?.getValue("lon")?.trim()?.toDoubleOrNull()
                if (lat != null && lon != null && lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                    inValidTrkpt = true
                    skippingTrkpt = false
                    inExtensions = false
                    curLat = lat
                    curLon = lon
                    curEle = 0.0
                    curTimeMs = null
                    curSpeedMs = null
                    curHeadingDeg = null
                    curPressureHpa = null
                    curHAccM = null
                    curVAccM = null
                    curSatsUsed = null
                    curSatsInView = null
                    curPhase = null
                    curAltSource = null
                } else {
                    inValidTrkpt = false
                    skippingTrkpt = true
                }
            } else if (tag == "extensions" && inValidTrkpt && parent == "trkpt") {
                inExtensions = true
            }
        }

        override fun characters(ch: CharArray?, start: Int, length: Int) {
            if (ch != null && length > 0 && !skippingTrkpt) {
                textBuf.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val rawLocal = localName.orEmpty()
            val rawQ = qName.orEmpty()
            val tag = (if (rawLocal.isNotEmpty()) rawLocal else rawQ.substringAfter(':')).lowercase(Locale.ROOT)
            val popped = if (tagStack.isNotEmpty()) tagStack.removeLast() else null
            val parent = tagStack.lastOrNull()
            val text = textBuf.toString().trim()
            textBuf.setLength(0)

            if (tag == "trkpt") {
                if (inValidTrkpt) {
                    rawPoints.add(
                        RawTrackPoint(
                            lat = curLat,
                            lon = curLon,
                            eleM = curEle,
                            timestampMs = curTimeMs,
                            speedMs = curSpeedMs,
                            headingDeg = curHeadingDeg,
                            pressureHpa = curPressureHpa,
                            hAccM = curHAccM,
                            vAccM = curVAccM,
                            satsUsed = curSatsUsed,
                            satsInView = curSatsInView,
                            flightPhase = curPhase,
                            altSource = curAltSource
                        )
                    )
                }
                inValidTrkpt = false
                skippingTrkpt = false
                inExtensions = false
                return
            }

            if (skippingTrkpt || popped == null) return

            if (inValidTrkpt) {
                if (inExtensions) {
                    if (tag == "extensions" && parent == "trkpt") {
                        inExtensions = false
                        return
                    }
                    val isAeroSpeedExt = uri == FlightDatabase.GPX_EXT_NS ||
                        rawQ.startsWith("as:", ignoreCase = true)
                    if (isAeroSpeedExt && text.isNotEmpty()) {
                        when (tag) {
                            "speed" -> {
                                text.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                                    curSpeedMs = it
                                }
                            }
                            "speed_kts" -> {
                                if (curSpeedMs == null) {
                                    text.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                                        curSpeedMs = it / AviationMath.KTS_PER_MS
                                    }
                                }
                            }
                            "course" -> {
                                text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let {
                                    curHeadingDeg = ((it % 360.0) + 360.0) % 360.0
                                }
                            }
                            "hdg_deg" -> {
                                if (curHeadingDeg == null) {
                                    text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let {
                                        curHeadingDeg = ((it % 360.0) + 360.0) % 360.0
                                    }
                                }
                            }
                            "cabin_hpa" -> {
                                text.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }?.let {
                                    curPressureHpa = it
                                }
                            }
                            "h_acc" -> {
                                text.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let {
                                    curHAccM = it
                                }
                            }
                            "v_acc" -> {
                                text.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }?.let {
                                    curVAccM = it
                                }
                            }
                            "sats" -> {
                                val parts = text.split('/')
                                if (parts.size == 2) {
                                    val used = parts[0].trim().toIntOrNull()
                                    val view = parts[1].trim().toIntOrNull()
                                    if (used != null && view != null && used >= 0 && view >= 0) {
                                        curSatsUsed = used
                                        curSatsInView = view
                                    }
                                }
                            }
                            "phase" -> curPhase = text.ifBlank { null }
                            "alt_src" -> curAltSource = text.ifBlank { null }
                        }
                    }
                } else if (parent == "trkpt") {
                    when (tag) {
                        "ele" -> text.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { curEle = it }
                        "time" -> parseIsoTimestampMs(text)?.let { curTimeMs = it }
                    }
                }
            } else {
                when {
                    tag == "name" && parent == "trk" && trackName == null && text.isNotEmpty() -> {
                        trackName = text
                    }
                    tag == "name" && parent == "metadata" && metadataName == null && text.isNotEmpty() -> {
                        metadataName = text
                    }
                    tag == "time" && parent == "metadata" && metadataTimeMs == null && text.isNotEmpty() -> {
                        metadataTimeMs = parseIsoTimestampMs(text)
                    }
                }
            }
        }
    }
}
