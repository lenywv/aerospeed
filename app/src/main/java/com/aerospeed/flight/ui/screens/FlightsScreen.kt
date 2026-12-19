package com.aerospeed.flight.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.core.content.ContextCompat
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
fun FlightsScreen(
    telemetry: TelemetryState,
    onRequestLocationPermission: () -> Unit = {}
) {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current
    val savedFlights by TelemetryStore.savedFlights.collectAsState()
    val scope = rememberCoroutineScope()

    var confirmReset by remember { mutableStateOf(false) }
    var confirmStopGps by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<FlightRecord?>(null) }
    var exportingFlightId by remember { mutableStateOf<Long?>(null) }

    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy • HH:mm", Locale.getDefault()) }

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
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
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
                        Text(if (telemetry.isRecording) "PAUSE" else "RECORD", style = monoStyle(11.sp, FontWeight.ExtraBold))
                    }

                    OutlinedButton(
                        onClick = {
                            if (telemetry.recordedPointCount > 0) confirmReset = true
                            else FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_RESET)
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("NEW FLIGHT", style = monoStyle(11.sp, FontWeight.Bold, colors.textPrimary))
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        if (telemetry.isTrackingActive) {
                            if (telemetry.isRecording) {
                                confirmStopGps = true
                            } else {
                                FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_STOP_SERVICE)
                                Toast.makeText(context, "GPS tracking stopped", Toast.LENGTH_SHORT).show()
                            }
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
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(
                        if (telemetry.isTrackingActive) Icons.Default.PowerSettingsNew else Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = if (telemetry.isTrackingActive) colors.red else colors.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (telemetry.isTrackingActive) "STOP GPS" else "START GPS",
                        style = monoStyle(11.sp, FontWeight.Bold, if (telemetry.isTrackingActive) colors.red else colors.accent)
                    )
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
                        "No recorded flights yet. Flights auto-record on takeoff (> 75 kts), or tap RECORD. Use Settings & Tools (⚙) to run the Demo Simulator.",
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

    if (confirmStopGps) {
        AlertDialog(
            onDismissRequest = { confirmStopGps = false },
            containerColor = colors.surface,
            title = { Text("Stop GPS & save active flight?", color = colors.textPrimary) },
            text = {
                Text(
                    "Your recorded track points will be saved to the Flight Logbook before GPS tracking stops.",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStopGps = false
                    FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_STOP_SERVICE)
                    Toast.makeText(context, "GPS tracking stopped", Toast.LENGTH_SHORT).show()
                }) { Text("STOP GPS", color = colors.red) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopGps = false }) { Text("CANCEL", color = colors.textMuted) }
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
