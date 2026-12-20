package com.aerospeed.flight

import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.data.AssetRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.util.Locale

internal fun resolveAssetFile(assetName: String): File {
    val candidates = listOf(
        File("src/main/assets/$assetName"),
        File("app/src/main/assets/$assetName")
    )
    return candidates.firstOrNull { it.isFile }
        ?: error("Asset file '$assetName' not found from working dir '${File(".").absolutePath}'")
}

/**
 * Minimal strict pure-Kotlin RFC 8259 JSON parser for offline JVM unit tests
 * (avoids Android stubbed org.json.* classes when running with only JUnit 4).
 */
internal object StrictJsonParser {

    fun parse(input: String): Any? {
        val reader = Reader(input)
        val value = reader.parseValue()
        reader.skipWhitespace()
        if (!reader.isEof()) {
            throw IllegalArgumentException("Unexpected trailing content at index ${reader.pos}")
        }
        return value
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(input: String): Map<String, Any?> =
        parse(input) as? Map<String, Any?>
            ?: throw IllegalArgumentException("Expected top-level JSON object")

    @Suppress("UNCHECKED_CAST")
    fun parseArray(input: String): List<Any?> =
        parse(input) as? List<Any?>
            ?: throw IllegalArgumentException("Expected top-level JSON array")

    private class Reader(private val s: String) {
        var pos = 0

        fun isEof(): Boolean = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\r' || s[pos] == '\n')) {
                pos++
            }
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (isEof()) throw IllegalArgumentException("Unexpected end of JSON input at index $pos")
            return when (s[pos]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseStr()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNum()
                else -> throw IllegalArgumentException("Unexpected character '${s[pos]}' at index $pos")
            }
        }

        private fun parseObj(): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!isEof() && s[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (isEof() || s[pos] != '"') {
                    throw IllegalArgumentException("Expected string key at index $pos")
                }
                val key = parseStr()
                skipWhitespace()
                if (isEof() || s[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' after key '$key' at index $pos")
                }
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (isEof()) throw IllegalArgumentException("Unterminated JSON object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos")
                }
            }
        }

        private fun parseArr(): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (!isEof() && s[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                if (isEof()) throw IllegalArgumentException("Unterminated JSON array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos")
                }
            }
        }

        private fun parseStr(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Unterminated escape sequence")
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) {
                                    throw IllegalArgumentException("Incomplete unicode escape at index $pos")
                                }
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid unicode escape '\\u$hex'")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc' at index ${pos - 1}")
                        }
                    }
                    ch.code < 0x20 -> throw IllegalArgumentException("Unescaped control char at index ${pos - 1}")
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseNum(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            if (isEof()) throw IllegalArgumentException("Invalid number at index $start")
            if (s[pos] == '0') {
                pos++
                if (!isEof() && s[pos] in '0'..'9') {
                    throw IllegalArgumentException("Leading zero in number at index $start")
                }
            } else if (s[pos] in '1'..'9') {
                while (!isEof() && s[pos] in '0'..'9') pos++
            } else {
                throw IllegalArgumentException("Invalid number at index $start")
            }

            var isFloating = false
            if (!isEof() && s[pos] == '.') {
                isFloating = true
                pos++
                if (isEof() || s[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Expected digit after decimal point at index $pos")
                }
                while (!isEof() && s[pos] in '0'..'9') pos++
            }
            if (!isEof() && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloating = true
                pos++
                if (!isEof() && (s[pos] == '+' || s[pos] == '-')) pos++
                if (isEof() || s[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Expected digit in exponent at index $pos")
                }
                while (!isEof() && s[pos] in '0'..'9') pos++
            }

            val token = s.substring(start, pos)
            return if (isFloating) {
                val d = token.toDouble()
                if (!d.isFinite()) throw IllegalArgumentException("Non-finite number '$token'")
                d
            } else {
                token.toLongOrNull() ?: token.toDouble().also {
                    if (!it.isFinite()) throw IllegalArgumentException("Non-finite number '$token'")
                }
            }
        }

        private fun expectLiteral(literal: String, value: Any?): Any? {
            if (!s.startsWith(literal, pos)) {
                throw IllegalArgumentException("Expected '$literal' at index $pos")
            }
            pos += literal.length
            return value
        }
    }
}

class AirportsDataTest {

    @Test
    fun strictJsonParserRejectsMalformedInput() {
        val invalidSamples = listOf(
            """{"a": 1,}""",
            """[1, 2,]""",
            """{"a": "unterminated}""",
            """{"a": 1} trailing""",
            """{"a": "\x20"}""",
            """{"a": 01}""",
            """{"a": 1.}""",
            "{\"a\": \"bad\ncontrol\"}",
            """{unquoted: 1}"""
        )
        for (sample in invalidSamples) {
            try {
                StrictJsonParser.parse(sample)
                fail("Expected StrictJsonParser to reject malformed JSON: $sample")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }

        // Valid escapes, nested array of strings, booleans, null, and numbers
        val parsed = StrictJsonParser.parseObject(
            """{"s":"a\nb\u0041\"\\\/","arr":["x","y"],"ok":true,"no":false,"nil":null,"num":-12.5}"""
        )
        assertEquals("a\nbA\"\\/", parsed["s"])
        assertEquals(listOf("x", "y"), parsed["arr"])
        assertEquals(true, parsed["ok"])
        assertEquals(false, parsed["no"])
        assertNull(parsed["nil"])
        assertEquals(-12.5, parsed["num"])
    }

    @Test
    fun airportsAssetHasExpandedValidUniqueEntriesWithValidIanaTimeZones() {
        val airports = loadAirports()
        assertTrue("Expected at least 3,000 bundled airports, got ${airports.size}", airports.size >= 3_000)

        val requiredKeys = setOf("c", "n", "co", "lat", "lon", "el", "tz", "al", "tzId")
        val rawEntries = StrictJsonParser.parseArray(resolveAssetFile("airports.json").readText(Charsets.UTF_8))
        rawEntries.forEachIndexed { idx, entry ->
            @Suppress("UNCHECKED_CAST")
            val obj = entry as Map<String, Any?>
            assertTrue("Entry $idx missing required keys: ${requiredKeys - obj.keys}", obj.keys.containsAll(requiredKeys))
        }

        val availableZones = ZoneId.getAvailableZoneIds()
        val seenCodes = HashSet<String>()
        val iataRegex = Regex("""^[A-Z]{3}$""")

        for (apt in airports) {
            assertTrue("Invalid IATA code '${apt.code}'", iataRegex.matches(apt.code))
            assertTrue("Duplicate airport code '${apt.code}'", seenCodes.add(apt.code))
            assertTrue("Blank name for ${apt.code}", apt.name.isNotBlank())
            assertTrue("Blank country for ${apt.code}", apt.country.isNotBlank())
            assertTrue("Non-finite or invalid lat ${apt.lat} for ${apt.code}", apt.lat.isFinite() && apt.lat in -90.0..90.0)
            assertTrue("Non-finite or invalid lon ${apt.lon} for ${apt.code}", apt.lon.isFinite() && apt.lon in -180.0..180.0)
            assertTrue("Unreasonable elevation ${apt.elevationFt} ft for ${apt.code}", apt.elevationFt in -1500..16000)
            assertTrue("Unreasonable UTC offset ${apt.tzOffsetMin} min for ${apt.code}", apt.tzOffsetMin in -720..840)

            val tzId = apt.tzId
            assertNotNull("Missing tzId for ${apt.code}", tzId)
            assertTrue("Blank tzId for ${apt.code}", tzId!!.isNotBlank())
            assertTrue("tzId '$tzId' for ${apt.code} not in ZoneId.getAvailableZoneIds()", tzId in availableZones)
            assertNotNull("ZoneId.of('$tzId') failed for ${apt.code}", ZoneId.of(tzId))
        }

        // Verify key global hubs + smaller regional commercial airports are present
        val expectedCodes = listOf(
            "DEL", "LHR", "JFK", "SIN", "DXB", "HND", "SYD",
            "ZQN", "INV", "ASP", "KUU"
        )
        for (code in expectedCodes) {
            assertTrue("Expected airport '$code' to be present", code in seenCodes)
        }
    }

    @Test
    fun turkishLocaleAirportSearchAndCodeLookupUseLocaleRootSafely() {
        // Exercises the real AssetRepository pure companion functions directly
        // against all 197 bundled airports under a Turkish default locale.
        val airports = loadAirports()
        val prev = Locale.getDefault()
        Locale.setDefault(Locale("tr", "TR"))
        try {
            // Confirm why Locale.ROOT is essential in Turkish locale
            assertEquals("ıst", "IST".lowercase(Locale.getDefault()))
            assertEquals("ist", "IST".lowercase(Locale.ROOT))

            // Exact code lookup (uppercase Locale.ROOT)
            assertEquals("IST", AssetRepository.findAirportByCode(airports, "ist")?.code)
            assertEquals("IST", AssetRepository.findAirportByCode(airports, " IST ")?.code)
            assertEquals("IXL", AssetRepository.findAirportByCode(airports, "ixl")?.code)
            assertEquals("DEL", AssetRepository.findAirportByCode(airports, "del")?.code)
            assertNull(AssetRepository.findAirportByCode(airports, "   "))
            assertNull(AssetRepository.findAirportByCode(airports, "ZZZ"))

            // Ranked search with Turkish-sensitive 'I'/'i' characters
            val istLower = AssetRepository.searchAirports(airports, "ist")
            val istUpper = AssetRepository.searchAirports(airports, "IST")
            assertEquals("IST", istLower.firstOrNull()?.code)
            assertEquals("IST", istUpper.firstOrNull()?.code)

            val istanbul = AssetRepository.searchAirports(airports, "istanbul")
            val istanbulCodes = istanbul.map { it.code }
            assertTrue("Expected IST in 'istanbul' results: $istanbulCodes", "IST" in istanbulCodes)
            assertTrue("Expected SAW in 'istanbul' results: $istanbulCodes", "SAW" in istanbulCodes)
            assertEquals("IST", istanbul.first().code)

            val india = AssetRepository.searchAirports(airports, "india")
            assertTrue("Expected DEL in 'india' results", india.any { it.code == "DEL" })

            // Multi-word alias prefix scoring ("Indira" in DEL alias "New Delhi Indira Gandhi")
            val indira = AssetRepository.searchAirports(airports, "indira")
            assertEquals("DEL", indira.firstOrNull()?.code)

            val bombay = AssetRepository.searchAirports(airports, "bombay")
            assertEquals("BOM", bombay.firstOrNull()?.code)

            assertEquals("IXL", AssetRepository.searchAirports(airports, "ixl").firstOrNull()?.code)
            assertEquals(30, AssetRepository.searchAirports(airports, "   ", limit = 30).size)
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadAirports(): List<Airport> {
        val raw = resolveAssetFile("airports.json").readText(Charsets.UTF_8)
        val entries = StrictJsonParser.parseArray(raw)
        return entries.map { entry ->
            val o = entry as Map<String, Any?>
            Airport(
                code = o["c"] as String,
                name = o["n"] as String,
                country = o["co"] as String,
                lat = (o["lat"] as Number).toDouble(),
                lon = (o["lon"] as Number).toDouble(),
                elevationFt = (o["el"] as Number).toInt(),
                tzOffsetMin = (o["tz"] as Number).toInt(),
                aliases = (o["al"] as? String).orEmpty(),
                tzId = (o["tzId"] as? String)?.ifBlank { null }
            )
        }
    }
}
