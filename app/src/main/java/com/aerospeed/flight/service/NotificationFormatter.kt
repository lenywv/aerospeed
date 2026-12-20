package com.aerospeed.flight.service

import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.FlightPhase
import com.aerospeed.flight.data.TelemetryState
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Formatted content for the foreground lock-screen flight progress notification.
 * Pure Kotlin data holder with zero Android dependencies for fast JVM unit testing.
 */
data class FlightNotificationContent(
    val title: String,
    val contentText: String,
    val expandedText: String?,
    val progressPercent: Int?
)

object NotificationFormatter {

    private val GROUND_PHASES = setOf(
        FlightPhase.STANDBY,
        FlightPhase.GROUND,
        FlightPhase.TAXI
    )

    fun formatFlightNotification(
        telemetry: TelemetryState,
        nowEpochMs: Long = System.currentTimeMillis()
    ): FlightNotificationContent {
        val simPrefix = if (telemetry.isSimulating) "[SIM] " else ""
        val estPrefix = if (telemetry.isEstimated) "[EST] " else ""
        val prefix = "$simPrefix$estPrefix"
        val recSuffix = if (telemetry.isRecording) " • ● REC" else ""

        val hasLivePos = telemetry.hasFix || telemetry.isSimulating
        val spdStr = AviationMath.formatSpeed(telemetry.groundSpeedMs, telemetry.speedUnit, telemetry.activeAltM)
        val spdDisplay = "$spdStr ${telemetry.speedUnit.label}"
        val (altStr, altU) = AviationMath.formatAltitude(telemetry.activeAltM, telemetry.altUnit, telemetry.hasAltitude)
        val altDisplay = if (altU.isEmpty()) altStr else "$altStr $altU"

        val dep = telemetry.depAirport
        val arr = telemetry.arrAirport

        if (dep != null && arr != null) {
            val totalRouteM = AviationMath.haversineMeters(dep.lat, dep.lon, arr.lat, arr.lon)
            val remRouteM = if (hasLivePos) {
                AviationMath.haversineMeters(telemetry.lat, telemetry.lon, arr.lat, arr.lon)
            } else {
                totalRouteM
            }
            val progressPct = if (hasLivePos && totalRouteM > 1.0 && remRouteM.isFinite()) {
                ((1.0 - remRouteM / totalRouteM).coerceIn(0.0, 1.0) * 100.0).roundToInt()
            } else {
                0
            }

            val isAirborne = telemetry.flightPhase !in GROUND_PHASES
            val showProgress = hasLivePos && (isAirborne || progressPct > 0)

            val title = if (hasLivePos) {
                "${prefix}${dep.code} → ${arr.code} • ${progressPct}%$recSuffix"
            } else {
                "${prefix}${dep.code} → ${arr.code}$recSuffix"
            }

            val contentText = if (hasLivePos) {
                val speedKts = telemetry.groundSpeedMs * AviationMath.KTS_PER_MS
                val etaSpeed = max(
                    telemetry.smoothedEtaSpeedMs,
                    if (speedKts > 60.0) telemetry.groundSpeedMs else 0.0
                )
                val etaClock = if (isAirborne && etaSpeed > 25.0 && remRouteM.isFinite() && remRouteM > 0.0) {
                    val remSec = (remRouteM / etaSpeed).toLong()
                    val etaEpoch = nowEpochMs + remSec * 1000L
                    AviationMath.formatClockForZone(etaEpoch, arr.tzId, arr.tzOffsetMin)
                } else {
                    null
                }
                if (etaClock != null) {
                    "$spdDisplay • $altDisplay • ETA $etaClock"
                } else {
                    "$spdDisplay • $altDisplay • ${telemetry.flightPhase.label}"
                }
            } else {
                formatNoFixText(telemetry)
            }

            val remDistVal = AviationMath.convertDistanceMeters(remRouteM, telemetry.speedUnit)
                .roundToInt()
                .coerceAtLeast(0)
            val distUnit = AviationMath.distanceUnitLabel(telemetry.speedUnit)
            val remDistStr = String.format(Locale.US, "%,d %s left", remDistVal, distUnit)
            val statusTail = when {
                telemetry.isEstimated -> "ESTIMATED (dead reckoning)"
                telemetry.isSimulating -> "SIMULATED"
                telemetry.hasFix -> "GPS ${telemetry.satellitesInUse} sats"
                else -> "GPS ${telemetry.satellitesInUse}/${telemetry.satellitesInView} sats"
            }
            val expandedText = "$contentText\n${telemetry.flightPhase.label} • $remDistStr • $statusTail"

            return FlightNotificationContent(
                title = title,
                contentText = contentText,
                expandedText = expandedText,
                progressPercent = if (showProgress) progressPct.coerceIn(0, 100) else null
            )
        }

        // No route set
        val title = if (hasLivePos) {
            "${prefix}AeroSpeed • ${telemetry.flightPhase.label}$recSuffix"
        } else {
            "${prefix}AeroSpeed$recSuffix"
        }
        val contentText = if (hasLivePos) {
            val hdg = AviationMath.formatHeadingDegrees(telemetry.trackDeg)
            "$spdDisplay • $altDisplay • HDG $hdg"
        } else {
            formatNoFixText(telemetry)
        }
        val expandedText = if (hasLivePos && telemetry.isEstimated) {
            "$contentText\nESTIMATED (dead reckoning)"
        } else {
            null
        }

        return FlightNotificationContent(
            title = title,
            contentText = contentText,
            expandedText = expandedText,
            progressPercent = null
        )
    }

    private fun formatNoFixText(telemetry: TelemetryState): String = when (telemetry.gpsStatusLabel) {
        "GPS OFF IN SETTINGS" -> "GPS off in system settings"
        "PRECISE LOCATION NEEDED" -> "Location permission needed"
        "NO GPS HARDWARE" -> "No GPS hardware"
        else -> if (telemetry.satellitesInView > 0) {
            "Searching for GPS... (${telemetry.satellitesInUse}/${telemetry.satellitesInView} sats)"
        } else {
            "Searching for GPS..."
        }
    }
}
