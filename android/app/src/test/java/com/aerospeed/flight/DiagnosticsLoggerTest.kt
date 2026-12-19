package com.aerospeed.flight

import com.aerospeed.flight.service.RollingLogWriter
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
}
