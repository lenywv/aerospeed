package com.aerospeed.flight.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.FlightRecord
import com.aerospeed.flight.data.ProfileSample
import com.aerospeed.flight.data.TelemetryState
import com.aerospeed.flight.data.TrackPoint
import com.aerospeed.flight.service.FlightTrackingService
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.components.AirportPickerSheet
import com.aerospeed.flight.ui.components.ProfileSparkline
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun downsampleProfileSamples(points: List<TrackPoint>, maxSamples: Int = 240): List<ProfileSample> {
    if (points.isEmpty()) return emptyList()
    if (points.size <= maxSamples) {
        return points.map { ProfileSample(it.timestampMs, it.mslAltM, it.speedMs) }
    }
    val out = ArrayList<ProfileSample>(maxSamples)
    val lastIdx = points.size - 1
    for (i in 0 until maxSamples) {
        val srcIdx = ((i.toLong() * lastIdx) / (maxSamples - 1)).toInt()
        val p = points[srcIdx]
        out.add(ProfileSample(p.timestampMs, p.mslAltM, p.speedMs))
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlightsScreen(
    telemetry: TelemetryState,
    onRequestLocationPermission: () -> Unit = {},
    onOpenMap: () -> Unit = {}
) {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current
    val savedFlights by TelemetryStore.savedFlights.collectAsState()
    val scope = rememberCoroutineScope()

    var confirmReset by remember { mutableStateOf(false) }
    var confirmStopGps by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<FlightRecord?>(null) }
    var exportingFlightId by remember { mutableStateOf<Long?>(null) }
    var isImportingGpx by remember { mutableStateOf(false) }

    var detailFlightId by remember { mutableStateOf<Long?>(null) }
    var detailSamples by remember { mutableStateOf<List<ProfileSample>>(emptyList()) }
    var detailLoading by remember { mutableStateOf(false) }
    var routeEditFlightId by remember { mutableStateOf<Long?>(null) }
    var routeEditStep by remember { mutableStateOf<String?>(null) }
    var routeEditDepCode by remember { mutableStateOf<String?>(null) }

    val dateFmt = remember { SimpleDateFormat("dd MMM yyyy • HH:mm", Locale.getDefault()) }

    val visibleFlights = remember(savedFlights, telemetry.activeFlightId) {
        savedFlights.filter { !(it.pointCount == 0 && it.id != telemetry.activeFlightId) }
    }
    val detailFlight = remember(detailFlightId, savedFlights) {
        detailFlightId?.let { id -> savedFlights.firstOrNull { it.id == id } }
    }
    val routeEditFlight = remember(routeEditFlightId, savedFlights) {
        routeEditFlightId?.let { id -> savedFlights.firstOrNull { it.id == id } }
    }
    val showActiveCard = telemetry.isRecording || telemetry.recordedPointCount > 0

    LaunchedEffect(detailFlight?.id, detailFlight?.pointCount) {
        val target = detailFlight
        if (target == null) {
            detailSamples = emptyList()
            detailLoading = false
            return@LaunchedEffect
        }
        detailLoading = true
        val samples = withContext(Dispatchers.IO) {
            if (target.id == telemetry.activeFlightId) {
                TelemetryStore.flushPendingPointsBlocking()
            }
            val pts = runCatching { TelemetryStore.db.getTrackPoints(target.id) }.getOrDefault(emptyList())
            downsampleProfileSamples(pts, maxSamples = 240)
        }
        detailSamples = samples
        detailLoading = false
    }

    val gpxImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        isImportingGpx = true
        TelemetryStore.importGpxUri(context, uri) { imported ->
            isImportingGpx = false
            if (imported != null) {
                val routePart = if (!imported.depCode.isNullOrBlank() && !imported.arrCode.isNullOrBlank()) {
                    " (${imported.depCode} → ${imported.arrCode})"
                } else ""
                Toast.makeText(
                    context,
                    "Imported ${imported.pointCount} points$routePart",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    context,
                    "Could not import GPX file — check format.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun triggerStartOrStopGps() {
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

    fun beginEditRoute(flight: FlightRecord) {
        routeEditFlightId = flight.id
        routeEditDepCode = flight.depCode
        routeEditStep = "DEP"
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Active Session Card (only shown when actively recording or points exist, keeping Logbook above the fold when idle)
        if (showActiveCard) {
            item(key = "active_recorder") {
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                "ACTIVE FLIGHT",
                                style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted),
                                letterSpacing = 1.sp
                            )
                            if (telemetry.isRecording) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(colors.red.copy(alpha = 0.2f))
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                ) {
                                    Text("LIVE", style = monoStyle(9.sp, FontWeight.ExtraBold, colors.red))
                                }
                            }
                        }
                        Text(
                            text = "${telemetry.recordedPointCount} PTS • ${AviationMath.formatDurationHms(telemetry.elapsedSeconds)}",
                            style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_TOGGLE_RECORD) },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (telemetry.isRecording) colors.red.copy(alpha = 0.22f) else colors.accent,
                                contentColor = if (telemetry.isRecording) colors.red else Color.Black
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(
                                if (telemetry.isRecording) Icons.Default.Pause else Icons.Default.FiberManualRecord,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                if (telemetry.isRecording) "PAUSE" else "RECORD",
                                style = monoStyle(11.sp, FontWeight.ExtraBold),
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                if (telemetry.recordedPointCount > 0) confirmReset = true
                                else FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_RESET)
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                "NEW FLIGHT",
                                style = monoStyle(11.sp, FontWeight.Bold, colors.textPrimary),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { triggerStartOrStopGps() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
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
        }

        // Saved Flight Logbook Header + Import GPX button
        item(key = "logbook_header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "SAVED FLIGHT LOGBOOK (${visibleFlights.size})",
                        style = monoStyle(11.sp, FontWeight.ExtraBold, colors.accent),
                        letterSpacing = 1.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "SQLITE • OFFLINE",
                        style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted)
                    )
                }
                OutlinedButton(
                    onClick = { gpxImportLauncher.launch(arrayOf("*/*")) },
                    enabled = !isImportingGpx,
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    if (isImportingGpx) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = colors.accent
                        )
                    } else {
                        Icon(
                            Icons.Default.FileOpen,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        "IMPORT GPX",
                        style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        if (visibleFlights.isEmpty()) {
            item(key = "empty_logbook") {
                CockpitCard {
                    Text(
                        "No recorded flights yet. Flights auto-record on takeoff (> 75 kts), tap RECORD, or import a GPX file above. Use Settings & Tools (⚙) to run the Demo Simulator.",
                        fontSize = 12.sp,
                        color = colors.textMuted
                    )
                }
            }
        } else {
            items(visibleFlights, key = { it.id }) { flight ->
                val isLive = flight.id == telemetry.activeFlightId && telemetry.isRecording
                val routeTitle = if (!flight.depCode.isNullOrBlank() && !flight.arrCode.isNullOrBlank()) {
                    "${flight.depCode} → ${flight.arrCode}"
                } else {
                    "Flight #${flight.id}"
                }
                CockpitCard(
                    modifier = Modifier.clickable { detailFlightId = flight.id }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    routeTitle,
                                    style = monoStyle(15.sp, FontWeight.ExtraBold, colors.textPrimary),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (isLive) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(colors.red.copy(alpha = 0.2f))
                                            .padding(horizontal = 5.dp, vertical = 1.dp)
                                    ) {
                                        Text("LIVE", style = monoStyle(9.sp, FontWeight.ExtraBold, colors.red))
                                    }
                                }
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    TelemetryStore.openSavedFlightOnMap(flight) { onOpenMap() }
                                },
                                enabled = flight.pointCount > 0,
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    Icons.Default.Map,
                                    contentDescription = "View on Map",
                                    tint = if (flight.pointCount > 0) colors.green else colors.textMuted.copy(alpha = 0.35f)
                                )
                            }
                            IconButton(
                                onClick = { shareFlightGpx(flight) },
                                enabled = (exportingFlightId == null),
                                modifier = Modifier.size(44.dp)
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
                            IconButton(
                                onClick = { deleteCandidate = flight },
                                enabled = !isLive,
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "Delete",
                                    tint = if (isLive) colors.textMuted.copy(alpha = 0.3f) else colors.red
                                )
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
                        SubMetric("DIST", AviationMath.formatDistance(flight.totalDistM, telemetry.speedUnit, 0))
                        SubMetric("MAX SPD", "$maxSpdVal ${telemetry.speedUnit.label}")
                        SubMetric("MAX ALT", maxAltStr)
                        SubMetric("TIME", AviationMath.formatDurationHms(flight.elapsedSeconds))
                    }
                }
            }
        }

        // Compact idle recorder / GPS status strip kept accessible without burying the Logbook
        if (!showActiveCard) {
            item(key = "idle_gps_strip") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surface)
                        .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (telemetry.isTrackingActive) "GPS ACTIVE • STANDBY" else "GPS STOPPED",
                        style = monoStyle(
                            10.sp,
                            FontWeight.Bold,
                            if (telemetry.isTrackingActive) colors.green else colors.textMuted
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_TOGGLE_RECORD) },
                            modifier = Modifier.heightIn(min = 44.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("RECORD", style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent))
                        }
                        TextButton(
                            onClick = { triggerStartOrStopGps() },
                            modifier = Modifier.heightIn(min = 44.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text(
                                if (telemetry.isTrackingActive) "STOP GPS" else "START GPS",
                                style = monoStyle(
                                    10.sp,
                                    FontWeight.ExtraBold,
                                    if (telemetry.isTrackingActive) colors.red else colors.green
                                )
                            )
                        }
                    }
                }
            }
        }

        item(key = "bottom_spacer") { Spacer(modifier = Modifier.height(12.dp)) }
    }

    // Flight Detail Sheet
    if (detailFlight != null) {
        val isLive = detailFlight.id == telemetry.activeFlightId && telemetry.isRecording
        val routeTitle = if (!detailFlight.depCode.isNullOrBlank() && !detailFlight.arrCode.isNullOrBlank()) {
            "${detailFlight.depCode} → ${detailFlight.arrCode}"
        } else {
            "Flight #${detailFlight.id}"
        }
        val maxSpdVal = AviationMath.formatSpeed(detailFlight.maxSpeedMs, telemetry.speedUnit, detailFlight.maxAltM)
        val (maxAltVal, maxAltUnit) = AviationMath.formatAltitude(
            detailFlight.maxAltM,
            telemetry.altUnit,
            detailFlight.pointCount > 0 || detailFlight.maxAltM > 0.0
        )
        val maxAltStr = if (maxAltUnit.isEmpty()) maxAltVal else "$maxAltVal $maxAltUnit"

        ModalBottomSheet(
            onDismissRequest = { detailFlightId = null },
            containerColor = colors.surface,
            contentColor = colors.textPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(routeTitle, style = monoStyle(18.sp, FontWeight.Black, colors.textPrimary))
                            if (isLive) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(colors.red.copy(alpha = 0.2f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("LIVE", style = monoStyle(9.sp, FontWeight.ExtraBold, colors.red))
                                }
                            }
                            if (detailFlight.isSimulated) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(colors.amber.copy(alpha = 0.2f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("SIM", style = monoStyle(9.sp, FontWeight.Bold, colors.amber))
                                }
                            }
                        }
                        Text(
                            dateFmt.format(Date(detailFlight.startTimeMs)),
                            style = monoStyle(11.sp, FontWeight.Normal, colors.textMuted)
                        )
                    }
                    IconButton(onClick = { detailFlightId = null }, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = colors.textMuted)
                    }
                }

                // Full stats grid
                CockpitCard {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        SubMetric("DIST", AviationMath.formatDistance(detailFlight.totalDistM, telemetry.speedUnit, 1))
                        SubMetric("MAX SPD", "$maxSpdVal ${telemetry.speedUnit.label}")
                        SubMetric("MAX ALT", maxAltStr)
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = colors.border.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        SubMetric("DURATION", AviationMath.formatDurationHms(detailFlight.elapsedSeconds))
                        SubMetric("G MIN/MAX", String.format(Locale.US, "%.2f/%.2f", detailFlight.minG, detailFlight.maxG))
                        SubMetric("POINTS", detailFlight.pointCount.toString())
                    }
                }

                // Altitude & speed profile sparkline
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("FLIGHT PROFILE", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 1.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("━ ALT", style = monoStyle(10.sp, FontWeight.Bold, colors.accent))
                            Text("━ SPD", style = monoStyle(10.sp, FontWeight.Bold, colors.green))
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, colors.border, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        ProfileSparkline(
                            samples = detailSamples,
                            altUnit = telemetry.altUnit,
                            speedUnit = telemetry.speedUnit,
                            emptyMessage = if (detailLoading) "Loading track profile..." else "Not enough track samples to plot profile"
                        )
                    }
                }

                // Actions
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val target = detailFlight
                            detailFlightId = null
                            TelemetryStore.openSavedFlightOnMap(target) { onOpenMap() }
                        },
                        enabled = detailFlight.pointCount > 0,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.Black)
                    ) {
                        Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("VIEW ON MAP", style = monoStyle(10.sp, FontWeight.ExtraBold), maxLines = 1, softWrap = false)
                    }

                    OutlinedButton(
                        onClick = { beginEditRoute(detailFlight) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("EDIT ROUTE", style = monoStyle(10.sp, FontWeight.ExtraBold, colors.textPrimary), maxLines = 1, softWrap = false)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { shareFlightGpx(detailFlight) },
                        enabled = exportingFlightId == null,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("EXPORT GPX", style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent), maxLines = 1, softWrap = false)
                    }

                    OutlinedButton(
                        onClick = {
                            detailFlightId = null
                            deleteCandidate = detailFlight
                        },
                        enabled = !isLive,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = null,
                            tint = if (isLive) colors.textMuted.copy(alpha = 0.4f) else colors.red,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "DELETE",
                            style = monoStyle(10.sp, FontWeight.ExtraBold, if (isLive) colors.textMuted.copy(alpha = 0.4f) else colors.red),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }

    // Route Edit Picker Flow (DEP -> ARR)
    if (routeEditFlight != null && routeEditStep == "DEP") {
        AirportPickerSheet(
            title = "EDIT DEPARTURE AIRPORT",
            onSelect = { apt: Airport ->
                routeEditDepCode = apt.code
                routeEditStep = "ARR"
            },
            onDismiss = {
                routeEditStep = null
                routeEditFlightId = null
            },
            onClear = if (!routeEditDepCode.isNullOrBlank()) {
                {
                    routeEditDepCode = null
                    routeEditStep = "ARR"
                }
            } else null
        )
    } else if (routeEditFlight != null && routeEditStep == "ARR") {
        AirportPickerSheet(
            title = "EDIT ARRIVAL AIRPORT",
            onSelect = { apt: Airport ->
                TelemetryStore.updateSavedFlightRoute(routeEditFlight.id, routeEditDepCode, apt.code)
                Toast.makeText(
                    context,
                    if (!routeEditDepCode.isNullOrBlank()) "Route updated: $routeEditDepCode → ${apt.code}" else "Arrival updated: ${apt.code}",
                    Toast.LENGTH_SHORT
                ).show()
                routeEditStep = null
                routeEditFlightId = null
            },
            onDismiss = {
                routeEditStep = null
                routeEditFlightId = null
            },
            onClear = {
                TelemetryStore.updateSavedFlightRoute(routeEditFlight.id, routeEditDepCode, null)
                Toast.makeText(context, "Route updated", Toast.LENGTH_SHORT).show()
                routeEditStep = null
                routeEditFlightId = null
            }
        )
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
