package com.aerospeed.flight.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.Typeface
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.CockpitTheme
import com.aerospeed.flight.data.Constellation
import com.aerospeed.flight.data.SatelliteInfo
import com.aerospeed.flight.data.TelemetryState
import com.aerospeed.flight.service.FlightTrackingService
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Native Hardware Superpower: Real-time GNSS Skyplot & Signal Strength (C/N0 dB-Hz)
 * across GPS, Galileo, GLONASS, BeiDou, and NavIC (IRNSS).
 */
@Composable
fun SatellitesScreen(
    telemetry: TelemetryState,
    onRequestLocationPermission: () -> Unit = {}
) {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current
    val isNightRed = telemetry.cockpitTheme == CockpitTheme.NIGHT_RED

    val isActivelySearching = telemetry.isTrackingActive &&
        !telemetry.hasFix &&
        !telemetry.isSimulating &&
        telemetry.gpsStatusLabel !in setOf(
            "GPS OFF IN SETTINGS",
            "PRECISE LOCATION NEEDED",
            "NO GPS HARDWARE"
        )

    val lblPaint = remember {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
        }
    }
    val satPaint = remember {
        Paint().apply {
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
            typeface = Typeface.MONOSPACE
            isFakeBoldText = true
        }
    }

    var waitSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isActivelySearching, telemetry.searchStartEpochMs) {
        if (isActivelySearching) {
            while (true) {
                waitSec = ((System.currentTimeMillis() - telemetry.searchStartEpochMs) / 1000L).coerceAtLeast(0L)
                delay(1000L)
            }
        } else {
            waitSec = 0L
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Summary KPI strip
        val safeAcc = telemetry.gpsAccuracyM.takeIf { it.isFinite() && it >= 0f }
        CockpitCard {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                SubMetric("IN FIX", telemetry.satellitesInUse.toString())
                SubMetric("IN VIEW", telemetry.satellitesInView.toString())
                SubMetric(
                    "ACCURACY",
                    when {
                        telemetry.isEstimated -> "EST"
                        telemetry.hasFix && safeAcc != null -> "±${safeAcc.roundToInt()}m"
                        else -> "---"
                    }
                )
                val constCount = telemetry.satellites.filter { it.usedInFix }.map { it.constellation }.distinct().size
                SubMetric("SYSTEMS", constCount.toString())
            }
            if (!telemetry.isSimulating) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = telemetry.gpsStatusLabel,
                        style = monoStyle(
                            10.sp,
                            FontWeight.Bold,
                            if (telemetry.isEstimated || telemetry.gpsStatusLabel.startsWith("SIGNAL STALE")) colors.amber else colors.textMuted
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (telemetry.isTrackingActive) {
                                FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_RESTART_GPS)
                                Toast.makeText(context, "Restarting GPS search...", Toast.LENGTH_SHORT).show()
                            } else {
                                val hasFine = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.ACCESS_FINE_LOCATION
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasFine) {
                                    FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_START_TRACKING)
                                    Toast.makeText(context, "Starting GPS tracking...", Toast.LENGTH_SHORT).show()
                                } else {
                                    onRequestLocationPermission()
                                }
                            }
                        },
                        modifier = Modifier.heightIn(min = 44.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentSoft,
                            contentColor = colors.accent
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            if (telemetry.isTrackingActive) Icons.Default.Refresh else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            if (telemetry.isTrackingActive) "RESTART GPS" else "START GPS",
                            style = monoStyle(10.sp, FontWeight.ExtraBold)
                        )
                    }
                }
            }
        }

        // Polar Skyplot Canvas
        CockpitCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("GNSS SKYPLOT", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 1.sp)
                Text("FILLED = USED IN FIX", style = monoStyle(9.sp, FontWeight.Bold, colors.accent))
            }
            Spacer(modifier = Modifier.height(8.dp))

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(240.dp)) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val r = size.minDimension / 2f - 14.dp.toPx()

                    drawCircle(color = colors.bg, radius = r, center = Offset(cx, cy))
                    // 0°, 30°, 60° elevation rings
                    listOf(1f, 0.667f, 0.333f).forEach { frac ->
                        drawCircle(
                            color = colors.border,
                            radius = r * frac,
                            center = Offset(cx, cy),
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }
                    // Crosshairs
                    drawLine(colors.border.copy(alpha = 0.7f), Offset(cx, cy - r), Offset(cx, cy + r), 1f)
                    drawLine(colors.border.copy(alpha = 0.7f), Offset(cx - r, cy), Offset(cx + r, cy), 1f)

                    lblPaint.textSize = 10.dp.toPx()
                    lblPaint.color = colors.textMuted.toArgb()
                    drawContext.canvas.nativeCanvas.drawText("N", cx, cy - r - 4.dp.toPx(), lblPaint)
                    drawContext.canvas.nativeCanvas.drawText("S", cx, cy + r + 11.dp.toPx(), lblPaint)
                    drawContext.canvas.nativeCanvas.drawText("E", cx + r + 8.dp.toPx(), cy + 3.dp.toPx(), lblPaint)
                    drawContext.canvas.nativeCanvas.drawText("W", cx - r - 8.dp.toPx(), cy + 3.dp.toPx(), lblPaint)

                    satPaint.textSize = 8.dp.toPx()

                    for (sat in telemetry.satellites) {
                        val safeElev = sat.elevationDeg.takeIf { it.isFinite() }?.coerceIn(0f, 90f) ?: 0f
                        val safeAz = sat.azimuthDeg.takeIf { it.isFinite() } ?: 0f
                        val elevNorm = (90f - safeElev) / 90f
                        val rad = Math.toRadians(safeAz - 90.0)
                        val sx = cx + (r * elevNorm * cos(rad)).toFloat()
                        val sy = cy + (r * elevNorm * sin(rad)).toFloat()
                        val c = constellationColor(sat.constellation, isNightRed)

                        if (sat.usedInFix) {
                            drawCircle(color = c, radius = 7.dp.toPx(), center = Offset(sx, sy))
                            satPaint.color = Color.Black.toArgb()
                        } else {
                            drawCircle(color = colors.bg, radius = 6.dp.toPx(), center = Offset(sx, sy))
                            drawCircle(color = c, radius = 6.dp.toPx(), center = Offset(sx, sy), style = Stroke(1.5.dp.toPx()))
                            satPaint.color = c.toArgb()
                        }
                        drawContext.canvas.nativeCanvas.drawText(
                            sat.svid.toString(),
                            sx,
                            sy + 3.dp.toPx(),
                            satPaint
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            // Constellation Legend (2 balanced rows so nothing clips on narrow phones)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                listOf(
                    listOf(Constellation.GPS, Constellation.GALILEO, Constellation.GLONASS, Constellation.BEIDOU),
                    listOf(Constellation.NAVIC, Constellation.QZSS, Constellation.SBAS)
                ).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        rowItems.forEach { c ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(constellationColor(c, isNightRed))
                                )
                                Text(c.shortCode, style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted))
                            }
                        }
                    }
                }
            }
        }

        // Window-Seat Cold-Start Coach
        if (isActivelySearching) {
            CockpitCard {
                Text("IN-FLIGHT GPS ACQUISITION COACH", style = monoStyle(10.sp, FontWeight.ExtraBold, colors.amber))
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Hold your phone flat against the window glass (away from the fuselage wall). Without cellular A-GPS in Airplane Mode, a cold lock can take 60–180 seconds. Watch the C/N0 bars below climb above 25 dB-Hz as satellites lock.",
                    fontSize = 12.sp,
                    color = colors.textMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text("Searching: ${waitSec}s elapsed", style = monoStyle(11.sp, FontWeight.Bold, colors.accent))
            }
        }

        // C/N0 Signal Bars
        CockpitCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "SIGNAL STRENGTH (C/N0 dB-Hz)",
                    style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted),
                    letterSpacing = 1.sp
                )
                if (telemetry.satellites.size > 18) {
                    Text(
                        "TOP 18 OF ${telemetry.satellites.size}",
                        style = monoStyle(9.sp, FontWeight.ExtraBold, colors.accent)
                    )
                }
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                "dB-Hz: ≥25 good • FIX: used • TRK: tracked",
                style = monoStyle(9.sp, FontWeight.Normal, colors.textMuted)
            )
            Spacer(modifier = Modifier.height(8.dp))

            if (telemetry.satellites.isEmpty()) {
                Text(
                    "No GNSS satellites reported yet. Move near a window or run Demo Simulator from Settings & Tools (⚙).",
                    fontSize = 12.sp,
                    color = colors.textMuted
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    telemetry.satellites.take(18).forEach { sat ->
                        SatelliteSignalRow(sat, isNightRed)
                    }
                }
            }
        }
    }
}

@Composable
private fun SatelliteSignalRow(sat: SatelliteInfo, isNightRed: Boolean) {
    val colors = LocalCockpitColors.current
    val c = constellationColor(sat.constellation, isNightRed)
    val safeCn0 = sat.cn0DbHz.takeIf { it.isFinite() && it >= 0f } ?: 0f
    val frac = (safeCn0 / 50f).coerceIn(0f, 1f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "${sat.constellation.shortCode}-${sat.svid.toString().padStart(2, '0')}",
            style = monoStyle(11.sp, FontWeight.Bold, if (sat.usedInFix) c else colors.textMuted),
            modifier = Modifier.width(60.dp)
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(colors.bg)
                .border(1.dp, colors.border, RoundedCornerShape(5.dp))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(frac)
                    .background(if (sat.usedInFix) c else c.copy(alpha = 0.35f))
            )
        }
        Text(
            text = "${safeCn0.roundToInt()} dB",
            style = monoStyle(11.sp, FontWeight.Bold, colors.textPrimary),
            modifier = Modifier.width(44.dp)
        )
        Text(
            text = if (sat.usedInFix) "FIX" else "TRK",
            style = monoStyle(9.sp, FontWeight.ExtraBold, if (sat.usedInFix) colors.green else colors.textMuted),
            modifier = Modifier.width(26.dp)
        )
    }
}

private fun constellationColor(c: Constellation, isNightRed: Boolean): Color =
    if (isNightRed) {
        when (c) {
            Constellation.GPS -> Color(0xFFFF453A)
            Constellation.GALILEO -> Color(0xFFFF7A59)
            Constellation.GLONASS -> Color(0xFFFF9E44)
            Constellation.BEIDOU -> Color(0xFFD9382E)
            Constellation.NAVIC -> Color(0xFFFF5E3A)
            Constellation.QZSS -> Color(0xFFE05248)
            else -> Color(0xFFA8463E)
        }
    } else {
        when (c) {
            Constellation.GPS -> Color(0xFF00E5FF)
            Constellation.GALILEO -> Color(0xFFB388FF)
            Constellation.GLONASS -> Color(0xFFFFB700)
            Constellation.BEIDOU -> Color(0xFF00E676)
            Constellation.NAVIC -> Color(0xFFFF6D00)
            Constellation.QZSS -> Color(0xFFFF4081)
            else -> Color(0xFF90A4AE)
        }
    }
