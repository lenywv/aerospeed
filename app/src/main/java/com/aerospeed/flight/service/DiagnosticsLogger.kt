package com.aerospeed.flight.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.aerospeed.flight.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Thread-safe rolling log file writer (~200 KB cap) that trims oldest lines on newline
 * boundaries without allocating unbounded memory or dropping recent crash diagnostics.
 */
class RollingLogWriter(
    private val file: File,
    private val maxBytes: Long = 200L * 1024L,
    private val trimTargetBytes: Long = 140L * 1024L
) {
    private val lock = Any()

    fun appendLine(line: String) {
        synchronized(lock) {
            file.parentFile?.mkdirs()
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            FileOutputStream(file, true).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (file.length() > maxBytes) {
                trimOldestLinesLocked()
            }
        }
    }

    fun readText(): String = synchronized(lock) {
        if (!file.exists()) "" else file.readText(Charsets.UTF_8)
    }

    fun sizeBytes(): Long = synchronized(lock) {
        if (file.exists()) file.length() else 0L
    }

    private fun trimOldestLinesLocked() {
        val len = file.length()
        if (len <= trimTargetBytes) return

        val keepBytes = trimTargetBytes.coerceAtMost(len).toInt()
        val startOffset = len - keepBytes
        val tail = ByteArray(keepBytes)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(startOffset)
            raf.readFully(tail)
        }

        var lineStart = 0
        if (startOffset > 0L) {
            val nlIndex = tail.indexOf('\n'.code.toByte())
            if (nlIndex in 0 until tail.size - 1) {
                lineStart = nlIndex + 1
            }
        }

        val tmp = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(tmp, false).use { out ->
            out.write(tail, lineStart, tail.size - lineStart)
            out.flush()
        }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }
}

/**
 * In-app diagnostics & crash logger (rolling ~200 KB diagnostics.log).
 * Records lifecycle, permission, GPS/multipath filter, and flight-resume events
 * without storing raw user coordinates or personal identifiers.
 */
object DiagnosticsLogger {

    @Volatile private var writer: RollingLogWriter? = null
    @Volatile private var crashHandlerInstalled = false

    private val logExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AeroSpeed-Log").apply { isDaemon = true }
    }

    private val throttleLock = Any()
    private val lastLoggedByKey = HashMap<String, Long>()
    private val suppressedByKey = HashMap<String, Int>()

    private val isoFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
    }

    fun init(context: Context) {
        val ctx = context.applicationContext
        synchronized(this) {
            if (writer == null) {
                writer = RollingLogWriter(File(ctx.filesDir, "diagnostics/diagnostics.log"))
            }
            if (!crashHandlerInstalled) {
                val previous = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    try {
                        val stack = throwable.stackTraceToString()
                        log(
                            "CRASH",
                            "Uncaught exception on thread=${thread.name}: ${throwable::class.java.simpleName}: ${throwable.message}\n$stack"
                        )
                        flushSync(1000L)
                    } catch (_: Throwable) {
                    } finally {
                        previous?.uncaughtException(thread, throwable)
                    }
                }
                crashHandlerInstalled = true
                log(
                    "APP",
                    "INIT version=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) sdk=${Build.VERSION.SDK_INT}"
                )
            }
        }
    }

    fun log(category: String, message: String) {
        val w = writer ?: return
        val nowMs = System.currentTimeMillis()
        runCatching {
            logExecutor.execute {
                val ts = isoFormat.get()?.format(Date(nowMs)) ?: ""
                runCatching {
                    w.appendLine("$ts [$category] $message")
                }
            }
        }
    }

    internal fun flushSync(timeoutMs: Long = 2000L) {
        runCatching {
            logExecutor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    fun logThrottled(key: String, minIntervalMs: Long, category: String, message: String) {
        val now = SystemClock.elapsedRealtime()
        var suppressedCount = 0
        synchronized(throttleLock) {
            val prev = lastLoggedByKey[key] ?: 0L
            if (prev > 0L && (now - prev) < minIntervalMs) {
                suppressedByKey[key] = (suppressedByKey[key] ?: 0) + 1
                return
            }
            lastLoggedByKey[key] = now
            suppressedCount = suppressedByKey.remove(key) ?: 0
        }
        val suffix = if (suppressedCount > 0) " (suppressed=$suppressedCount)" else ""
        log(category, "$message$suffix")
    }

    fun getLogSizeBytes(): Long {
        flushSync()
        return writer?.sizeBytes() ?: 0L
    }

    fun exportLogSnapshotUri(context: Context): Uri? {
        flushSync()
        val ctx = context.applicationContext
        init(ctx)

        val fine = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                ctx, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else true
        val gpsEnabled = runCatching {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        }.getOrDefault(false)

        val body = writer?.readText().orEmpty()
        val exportedUtc = isoFormat.get()?.format(Date()) ?: ""
        val snapshot = buildString(body.length + 512) {
            appendLine("AeroSpeed Diagnostics Snapshot")
            appendLine("exported_utc=$exportedUtc")
            appendLine("app_version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("android_sdk=${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})")
            appendLine("perm_fine=$fine perm_coarse=$coarse perm_notif=$notif gps_enabled=$gpsEnabled")
            appendLine("--- diagnostics.log (${writer?.sizeBytes() ?: 0L} bytes) ---")
            append(if (body.isBlank()) "(no events logged yet)\n" else body)
        }

        val exportsDir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        com.aerospeed.flight.data.FlightDatabase.pruneOldExports(exportsDir)
        val fileName = "AeroSpeed_Diagnostics_${System.currentTimeMillis() / 1000}.txt"
        val outFile = File(exportsDir, fileName)
        outFile.writeText(snapshot, Charsets.UTF_8)

        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
    }
}
