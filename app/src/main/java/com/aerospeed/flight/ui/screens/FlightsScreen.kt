package com.aerospeed.flight.ui.screens

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.FlightRecord
import com.aerospeed.flight.data.TelemetryState
import com.aerospeed.flight.service.DiagnosticsLogger
import com.aerospeed.flight.service.FlightTrackingService
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun FlightsScreen(telemetry: TelemetryState) {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current
    val savedFlights by TelemetryStore.savedFlights.collectAsState()
    val scope = rememberCoroutineScope()

    var confirmReset by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<FlightRecord?>(null) }
    var debugLogBytes by remember { mutableLongStateOf(0L) }
    var exportingFlightId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        debugLogBytes = withContext(Dispatchers.IO) { DiagnosticsLogger.getLogSizeBytes() }
    }

    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy • HH:mm", Locale.getDefault()) }

    fun shareDebugLog() {
        scope.launch {
            val (uri, sizeBytes) = withContext(Dispatchers.IO) {
                val exported = runCatching { DiagnosticsLogger.exportLogSnapshotUri(context) }.getOrNull()
                exported to DiagnosticsLogger.getLogSizeBytes()
            }
            debugLogBytes = sizeBytes
            if (uri == null) {
                Toast.makeText(context, "Unable to export debug log.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "AeroSpeed Debug Log")
                clipData = ClipData.newRawUri("AeroSpeed Debug Log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                context.startActivity(Intent.createChooser(intent, "Share Debug Log (.txt)"))
            }.onFailure {
                Toast.makeText(context, "Unable to open share sheet.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun shareFlightGpx(record: FlightRecord) {
        if (exportingFlightId != null) return
        exportingFlightId = record.id
        scope.launch {
            try {
                val uri = withContext(Dispatchers.IO) {
                    TelemetryStore.flushPendingPointsBlocking()
                    runCatching { TelemetryStore.db.exportFlightToGpxUri(record, null) }.getOrNull()
                }
                if (uri == null) {
                    Toast.makeText(context, "No GPS points recorded in this flight yet.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "*/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "AeroSpeed Flight Track GPX")
                    clipData = ClipData.newRawUri("AeroSpeed Flight Track GPX", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(intent, "Share GPX Flight Track"))
                }.onFailure {
                    Toast.makeText(context, "Unable to open share sheet.", Toast.LENGTH_SHORT).show()
                }
            } finally {
                exportingFlightId = null
            }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Active Session Controls
        item {
            CockpitCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ACTIVE FLIGHT RECORDER", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 1.sp)
                    Text(
                        text = "${telemetry.recordedPointCount} PTS",
                        style = monoStyle(11.sp, FontWeight.ExtraBold, colors.accent)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Background Foreground Service keeps logging 1 Hz GPS even when you lock your screen.",
                    fontSize = 12.sp,
                    color = colors.textMuted
                )
                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_TOGGLE_RECORD) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (telemetry.isRecording) colors.red.copy(alpha = 0.22f) else colors.accent,
                            contentColor = if (telemetry.isRecording) colors.red else Color.Black
                        )
                    ) {
                        Icon(
                            if (telemetry.isRecording) Icons.Default.Pause else Icons.Default.FiberManualRecord,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (telemetry.isRecording) "PAUSE LOG" else "START LOG", style = monoStyle(11.sp, FontWeight.ExtraBold))
                    }

                    OutlinedButton(
                        onClick = {
                            if (telemetry.recordedPointCount > 0) confirmReset = true
                            else FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_RESET)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("NEW FLIGHT", style = monoStyle(11.sp, FontWeight.Bold, colors.textPrimary))
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_STOP_SERVICE)
                        Toast.makeText(context, "Background GPS tracking stopped", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null, tint = colors.red, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("STOP BACKGROUND TRACKING", style = monoStyle(11.sp, FontWeight.Bold, colors.textMuted))
                }
            }
        }

        // Settings & Battery Options
        item {
            CockpitCard {
                Text("COCKPIT & BATTERY PREFERENCES", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 1.sp)
                Spacer(modifier = Modifier.height(8.dp))

                PrefToggleRow(
                    title = "Keep Screen Awake",
                    subtitle = "Prevent sleep while app is open in window seat",
                    checked = telemetry.keepScreenOn,
                    onToggle = { TelemetryStore.toggleKeepScreenOn() }
                )
                HorizontalDivider(color = colors.border.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 6.dp))
                PrefToggleRow(
                    title = "Night-Vision Red Cockpit",
                    subtitle = "Pure OLED black + red gauges for dark cabin flights",
                    checked = telemetry.cockpitTheme == com.aerospeed.flight.data.CockpitTheme.NIGHT_RED,
                    onToggle = { TelemetryStore.toggleTheme() }
                )
                HorizontalDivider(color = colors.border.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 6.dp))
                PrefToggleRow(
                    title = "OLED Dimmed Battery Saver",
                    subtitle = "Dims screen brightness while keeping GPS active",
                    checked = telemetry.batterySaverDim,
                    onToggle = { TelemetryStore.toggleBatterySaverDim() }
                )
            }
        }

        // Diagnostics & Crash Log Export
        item {
            CockpitCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("DIAGNOSTICS & CRASH LOG", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 1.sp)
                    Text(
                        text = "${(debugLogBytes / 1024L).coerceAtLeast(if (debugLogBytes > 0L) 1L else 0L)} KB / 200 KB",
                        style = monoStyle(10.sp, FontWeight.Bold, colors.accent)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Rolling local log of service lifecycle, permissions, GPS restarts, multipath rejections, and crashes (no coordinates stored).",
                    fontSize = 11.sp,
                    color = colors.textMuted
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { shareDebugLog() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.BugReport, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("SHARE DEBUG LOG (.TXT)", style = monoStyle(11.sp, FontWeight.Bold, colors.textPrimary))
                }
            }
        }

        // Saved Flight Logbook Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "SAVED FLIGHT LOGBOOK (${savedFlights.size})",
                    style = monoStyle(11.sp, FontWeight.ExtraBold, colors.accent),
                    letterSpacing = 1.sp
                )
                Text("SQLITE • OFFLINE", style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted))
            }
        }

        if (savedFlights.isEmpty()) {
            item {
                CockpitCard {
                    Text(
                        "No recorded flights yet. Flights auto-record on takeoff (> 75 kts), or tap START LOG / DEMO SIM to test GPX export.",
                        fontSize = 12.sp,
                        color = colors.textMuted
                    )
                }
            }
        } else {
            items(savedFlights, key = { it.id }) { flight ->
                val routeTitle = if (!flight.depCode.isNullOrBlank() && !flight.arrCode.isNullOrBlank()) {
                    "${flight.depCode} → ${flight.arrCode}"
                } else {
                    "Flight #${flight.id}"
                }
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(routeTitle, style = monoStyle(15.sp, FontWeight.ExtraBold, colors.textPrimary))
                                if (flight.isSimulated) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(colors.amber.copy(alpha = 0.2f))
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text("SIM", style = monoStyle(9.sp, FontWeight.Bold, colors.amber))
                                    }
                                }
                            }
                            Text(
                                dateFmt.format(Date(flight.startTimeMs)),
                                style = monoStyle(10.sp, FontWeight.Normal, colors.textMuted)
                            )
                        }
                        Row {
                            IconButton(
                                onClick = { shareFlightGpx(flight) },
                                enabled = (exportingFlightId == null)
                            ) {
                                if (exportingFlightId == flight.id) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = colors.accent
                                    )
                                } else {
                                    Icon(Icons.Default.Share, contentDescription = "Export GPX", tint = colors.accent)
                                }
                            }
                            IconButton(onClick = { deleteCandidate = flight }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = colors.red)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val maxSpdVal = AviationMath.formatSpeed(flight.maxSpeedMs, telemetry.speedUnit, flight.maxAltM)
                    val (maxAltVal, maxAltUnit) = AviationMath.formatAltitude(
                        flight.maxAltM,
                        telemetry.altUnit,
                        flight.pointCount > 0 || flight.maxAltM > 0.0
                    )
                    val maxAltStr = if (maxAltUnit.isEmpty()) maxAltVal else "$maxAltVal $maxAltUnit"
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SubMetric("DIST", "${(flight.totalDistM / AviationMath.METERS_PER_NM).roundToInt()} NM")
                        SubMetric("MAX SPD", "$maxSpdVal ${telemetry.speedUnit.label}")
                        SubMetric("MAX ALT", maxAltStr)
                        SubMetric("TIME", AviationMath.formatDurationHms(flight.elapsedSeconds))
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            containerColor = colors.surface,
            title = { Text("Start New Flight?", color = colors.textPrimary) },
            text = {
                Text(
                    "Your current recorded flight is already safely saved in the Flight Logbook below. This resets live counters for a fresh flight.",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_RESET)
                }) { Text("RESET", color = colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("CANCEL", color = colors.textMuted) }
            }
        )
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            containerColor = colors.surface,
            title = { Text("Delete Flight Log?", color = colors.textPrimary) },
            text = { Text("Permanently remove this flight and its GPX track points?", color = colors.textMuted) },
            confirmButton = {
                TextButton(onClick = {
                    TelemetryStore.deleteSavedFlight(target.id)
                    deleteCandidate = null
                }) { Text("DELETE", color = colors.red) }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) { Text("CANCEL", color = colors.textMuted) }
            }
        )
    }
}

@Composable
private fun PrefToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    val colors = LocalCockpitColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Text(subtitle, fontSize = 11.sp, color = colors.textMuted)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = colors.accent
            )
        )
    }
}
