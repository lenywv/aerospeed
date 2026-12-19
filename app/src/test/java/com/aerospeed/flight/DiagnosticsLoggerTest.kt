package com.aerospeed.flight

import com.aerospeed.flight.service.DiagnosticsLogger
import com.aerospeed.flight.service.RollingLogWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DiagnosticsLoggerTest {

    @Test
    fun rollingLogWriterTrimsOldestEntriesAtNewlineBoundary() {
        val tempDir = Files.createTempDirectory("aerospeed_log_test").toFile()
        try {
            val logFile = File(tempDir, "diagnostics.log")
            val writer = RollingLogWriter(
                file = logFile,
                maxBytes = 1024L,
                trimTargetBytes = 512L
            )

            for (i in 1..60) {
                writer.appendLine("2026-12-19T12:00:${i.toString().padStart(2, '0')}Z [GPS] event-$i padding-payload-0123456789")
            }

            val size = writer.sizeBytes()
            val text = writer.readText()
            assertTrue("Expected trimmed size <= 1024 bytes, got $size", size <= 1024L)
            assertTrue("Expected non-empty log after trim", text.isNotEmpty())
            assertFalse("Expected earliest lines to be trimmed", text.contains("event-1 "))
            assertTrue("Expected latest line to be preserved", text.contains("event-60 "))

            // Verify clean line boundary (first line starts with ISO year)
            val firstLine = text.lineSequence().first()
            assertTrue("Expected clean line start, got: $firstLine", firstLine.startsWith("2026-"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun rollingLogWriterHandlesMissingFileExactAppendAndOversizedSingleLine() {
        val tempDir = Files.createTempDirectory("aerospeed_log_edge").toFile()
        try {
            val logFile = File(tempDir, "diagnostics.log")
            val writer = RollingLogWriter(
                file = logFile,
                maxBytes = 256L,
                trimTargetBytes = 128L
            )

            assertEquals(0L, writer.sizeBytes())
            assertEquals("", writer.readText())

            writer.appendLine("2026-12-19T12:00:00.000Z [APP] first-line")
            writer.appendLine("2026-12-19T12:00:01.000Z [GPS] second-line")
            val beforeTrim = writer.readText()
            assertTrue(beforeTrim.contains("first-line\n"))
            assertTrue(beforeTrim.contains("second-line\n"))
            assertTrue(writer.sizeBytes() <= 256L)

            // Single oversized line exceeding maxBytes still produces readable UTF-8 content
            val bigPayload = "X".repeat(320)
            writer.appendLine("2026-12-19T12:00:02.000Z [CRASH] $bigPayload")
            assertEquals(128L, writer.sizeBytes())
            assertTrue(writer.readText().endsWith("XXXXXXXX\n"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun diagnosticsLoggerHoldsNoAppContextFieldAndNoOpsBeforeInit() {
        val fields = DiagnosticsLogger::class.java.declaredFields
        assertFalse(
            "DiagnosticsLogger must not retain an appContext field",
            fields.any { it.name == "appContext" }
        )
        assertFalse(
            "DiagnosticsLogger must not retain any android.content.Context field",
            fields.any { it.type.name == "android.content.Context" }
        )

        val writerField = DiagnosticsLogger::class.java.getDeclaredField("writer").apply {
            isAccessible = true
        }
        val prevWriter = writerField.get(DiagnosticsLogger)
        try {
            writerField.set(DiagnosticsLogger, null)
            assertEquals(0L, DiagnosticsLogger.getLogSizeBytes())
            // Calling log() before init() must be a safe no-op
            DiagnosticsLogger.log("APP", "should-not-throw")
            assertEquals(0L, DiagnosticsLogger.getLogSizeBytes())
        } finally {
            writerField.set(DiagnosticsLogger, prevWriter)
        }
    }

    @Test
    fun diagnosticsLoggerFormatsUtcIsoTimestampCategoryAndMetadata() {
        val tempDir = Files.createTempDirectory("aerospeed_logger_fmt").toFile()
        val writerField = DiagnosticsLogger::class.java.getDeclaredField("writer").apply {
            isAccessible = true
        }
        val prevWriter = writerField.get(DiagnosticsLogger)
        try {
            val testWriter = RollingLogWriter(File(tempDir, "diagnostics.log"))
            writerField.set(DiagnosticsLogger, testWriter)

            DiagnosticsLogger.log("GPS", "Started GPS+GNSS listeners gpsEnabled=true gnss=true")
            DiagnosticsLogger.log("FLIGHT", "Auto-started recording (>75 kts) flightId=1 spd=82kts")

            val size = DiagnosticsLogger.getLogSizeBytes()
            val lines = testWriter.readText().trimEnd('\n').lines()
            assertTrue("Expected non-empty log size, got $size", size > 0L)
            assertEquals(2, lines.size)

            val lineRegex = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z \[[A-Z]+\] .+$""")
            assertTrue("Unexpected line format: ${lines[0]}", lineRegex.matches(lines[0]))
            assertTrue("Unexpected line format: ${lines[1]}", lineRegex.matches(lines[1]))
            assertTrue(lines[0].contains("[GPS] Started GPS+GNSS listeners gpsEnabled=true gnss=true"))
            assertTrue(lines[1].contains("[FLIGHT] Auto-started recording (>75 kts) flightId=1 spd=82kts"))
            assertFalse(lines[0].contains("perm_bg"))
            assertFalse(lines[1].contains("perm_bg"))
        } finally {
            writerField.set(DiagnosticsLogger, prevWriter)
            tempDir.deleteRecursively()
        }
    }
}
