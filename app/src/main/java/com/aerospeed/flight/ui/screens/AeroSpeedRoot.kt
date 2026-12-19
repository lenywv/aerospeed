package com.aerospeed.flight.ui.screens

import android.content.ClipData
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.CockpitTheme
import com.aerospeed.flight.data.TelemetryState
import com.aerospeed.flight.service.DiagnosticsLogger
import com.aerospeed.flight.service.FlightTrackingService
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class AeroTab(val label: String, val icon: ImageVector) {
    COCKPIT("Cockpit", Icons.Default.Speed),
    MAP("Map", Icons.Default.Public),
    SATS("Satellites", Icons.Default.SatelliteAlt),
    FLIGHTS("Flights", Icons.Default.FlightTakeoff)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AeroSpeedRoot(
    telemetry: TelemetryState,
    hasLocationPermission: Boolean,
    locationPermanentlyDenied: Boolean = false,
    showNotificationSettingsBanner: Boolean = false,
    onRequestLocationPermission: () -> Unit,
    onOpenAppSettings: () -> Unit = {},
    onDismissNotificationBanner: () -> Unit = {}
) {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeTabName by rememberSaveable { mutableStateOf(AeroTab.COCKPIT.name) }
    val activeTab = remember(activeTabName) {
        AeroTab.entries.firstOrNull { it.name == activeTabName } ?: AeroTab.COCKPIT
    }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var confirmStartSim by remember { mutableStateOf(false) }
    var debugLogBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(showSettingsSheet) {
        if (showSettingsSheet) {
            debugLogBytes = withContext(Dispatchers.IO) { DiagnosticsLogger.getLogSizeBytes() }
        }
    }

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

    Box(modifier = Modifier.fillMaxSize().background(colors.bg)) {
        Scaffold(
            containerColor = colors.bg,
            contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
            topBar = {
                CockpitTopBar(
                    telemetry = telemetry,
                    onOpenSatellites = { activeTabName = AeroTab.SATS.name },
                    onOpenFlights = { activeTabName = AeroTab.FLIGHTS.name },
                    onOpenSettings = { showSettingsSheet = true }
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = colors.surface,
                    tonalElevation = 0.dp,
                    windowInsets = WindowInsets.navigationBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                ) {
                    AeroTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { activeTabName = tab.name },
                            icon = {
                                Icon(
                                    tab.icon,
                                    contentDescription = tab.label,
                                    tint = if (selected) colors.accent else colors.textMuted
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    style = monoStyle(
                                        10.sp,
                                        if (selected) FontWeight.ExtraBold else FontWeight.Medium,
                                        if (selected) colors.accent else colors.textMuted
                                    )
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = colors.accentSoft
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                when {
                    telemetry.isSimulating -> {
                        GlobalBanner(
                            message = "DEMO SIMULATOR ACTIVE",
                            actionLabel = "EXIT SIM",
                            accentColor = colors.amber,
                            textColor = colors.amber,
                            buttonContainerColor = colors.amber,
                            buttonContentColor = Color.Black,
                            onAction = {
                                FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_STOP_SIM)
                            }
                        )
                    }
                    !hasLocationPermission -> {
                        GlobalBanner(
                            message = "Grant Precise GPS Location to lock satellites in Airplane Mode.",
                            actionLabel = if (locationPermanentlyDenied) "SETTINGS" else "ALLOW GPS",
                            accentColor = colors.amber,
                            textColor = colors.amber,
                            buttonContainerColor = colors.amber,
                            buttonContentColor = Color.Black,
                            onAction = onRequestLocationPermission
                        )
                    }
                    !telemetry.isTrackingActive && telemetry.gpsStatusLabel == "TRACKING STOPPED" -> {
                        GlobalBanner(
                            message = "GPS tracking is stopped",
                            actionLabel = "START GPS",
                            accentColor = colors.red,
                            textColor = colors.textPrimary,
                            buttonContainerColor = colors.accent,
                            buttonContentColor = Color.Black,
                            onAction = {
                                FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_START_TRACKING)
                            }
                        )
                    }
                    telemetry.gpsStatusLabel == "GPS OFF IN SETTINGS" -> {
                        GlobalBanner(
                            message = "GPS is turned off in system settings",
                            actionLabel = "LOCATION",
                            accentColor = colors.red,
                            textColor = colors.red,
                            buttonContainerColor = colors.red,
                            buttonContentColor = Color.Black,
                            onAction = {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                                }.onFailure {
                                    Toast.makeText(context, "Unable to open location settings.", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                    telemetry.isEstimated -> {
                        GlobalBanner(
                            message = "ESTIMATED (Dead Reckoning • ${AviationMath.formatCompactAge(telemetry.estimatedAgeSec)}) — Waiting for GPS",
                            actionLabel = "SATELLITES",
                            accentColor = colors.amber,
                            textColor = colors.amber,
                            buttonContainerColor = colors.amber,
                            buttonContentColor = Color.Black,
                            onAction = { activeTabName = AeroTab.SATS.name }
                        )
                    }
                    telemetry.gpsStatusLabel.startsWith("SIGNAL STALE") -> {
                        GlobalBanner(
                            message = "${telemetry.gpsStatusLabel} — Move phone closer to window",
                            actionLabel = "SATELLITES",
                            accentColor = colors.amber,
                            textColor = colors.amber,
                            buttonContainerColor = colors.amber,
                            buttonContentColor = Color.Black,
                            onAction = { activeTabName = AeroTab.SATS.name }
                        )
                    }
                    showNotificationSettingsBanner -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(colors.surfaceAlt)
                                .border(1.dp, colors.border)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Notifications are disabled for background flight status.",
                                fontSize = 11.sp,
                                color = colors.textMuted,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onOpenAppSettings,
                                modifier = Modifier.heightIn(min = 44.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("SETTINGS", style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent))
                            }
                            IconButton(
                                onClick = onDismissNotificationBanner,
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Dismiss notification banner",
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    when (activeTab) {
                        AeroTab.COCKPIT -> CockpitScreen(
                            telemetry = telemetry,
                            onOpenSatellites = { activeTabName = AeroTab.SATS.name },
                            onRequestLocationPermission = onRequestLocationPermission
                        )
                        AeroTab.MAP -> MapScreen(telemetry)
                        AeroTab.SATS -> SatellitesScreen(
                            telemetry = telemetry,
                            onRequestLocationPermission = onRequestLocationPermission
                        )
                        AeroTab.FLIGHTS -> FlightsScreen(
                            telemetry = telemetry,
                            onRequestLocationPermission = onRequestLocationPermission,
                            onOpenMap = { activeTabName = AeroTab.MAP.name }
                        )
                    }
                }
            }
        }

        // Dedicated OLED Window HUD Fullscreen Overlay
        if (telemetry.hudOpen) {
            HudOverlay(telemetry)
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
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
                Text(
                    text = "SETTINGS & TOOLS",
                    style = monoStyle(12.sp, FontWeight.ExtraBold, colors.accent),
                    letterSpacing = 1.sp
                )

                // 1. Cockpit & Battery Preferences
                CockpitCard {
                    Text(
                        "COCKPIT & BATTERY PREFERENCES",
                        style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted),
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    PrefToggleRow(
                        title = "Keep Screen Awake",
                        subtitle = "Prevent sleep while app is open in window seat",
                        checked = telemetry.keepScreenOn,
                        onToggle = { TelemetryStore.toggleKeepScreenOn() }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 4.dp))
                    PrefToggleRow(
                        title = "Night-Vision Red Cockpit",
                        subtitle = "Pure OLED black + red gauges for dark cabin flights",
                        checked = telemetry.cockpitTheme == CockpitTheme.NIGHT_RED,
                        onToggle = { TelemetryStore.toggleTheme() }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 4.dp))
                    PrefToggleRow(
                        title = "OLED Dimmed Battery Saver",
                        subtitle = "Dims screen brightness while keeping GPS active",
                        checked = telemetry.batterySaverDim,
                        onToggle = { TelemetryStore.toggleBatterySaverDim() }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 4.dp))
                    val mslSubtitle = if (telemetry.hasFix) {
                        "${telemetry.altSourceLabel} • offset ${String.format(Locale.US, "%+.0f ft", -telemetry.geoidOffsetM * AviationMath.FT_PER_M)}"
                    } else {
                        "${telemetry.altSourceLabel} sea-level altitude correction"
                    }
                    PrefToggleRow(
                        title = "MSL Geoid Correction",
                        subtitle = mslSubtitle,
                        checked = telemetry.useMslCorrection,
                        onToggle = { TelemetryStore.toggleMslCorrection() }
                    )
                    HorizontalDivider(color = colors.border.copy(alpha = 0.5f), modifier = Modifier.padding(vertical = 4.dp))
                    PrefToggleRow(
                        title = "Dead Reckoning on Signal Loss",
                        subtitle = "Estimate position from last heading & speed when cabin GPS drops (not saved to GPX)",
                        checked = telemetry.deadReckoningEnabled,
                        onToggle = { TelemetryStore.toggleDeadReckoning() }
                    )
                }

                // 2. Demo Flight Simulator
                CockpitCard {
                    Text(
                        "DEMO FLIGHT SIMULATOR",
                        style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted),
                        letterSpacing = 1.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Simulate a jet flight to test Cockpit gauges, Moving Map, Skyplot, Window HUD, and GPX export.",
                        fontSize = 11.sp,
                        color = colors.textMuted
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            if (telemetry.isSimulating) {
                                showSettingsSheet = false
                                FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_STOP_SIM)
                            } else if (telemetry.isRecording || telemetry.recordedPointCount > 0) {
                                confirmStartSim = true
                            } else {
                                showSettingsSheet = false
                                FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_START_SIM)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (telemetry.isSimulating) colors.red.copy(alpha = 0.22f) else colors.amber.copy(alpha = 0.18f),
                            contentColor = if (telemetry.isSimulating) colors.red else colors.amber
                        )
                    ) {
                        Icon(
                            if (telemetry.isSimulating) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (telemetry.isSimulating) "STOP DEMO SIMULATOR" else "START DEMO SIMULATOR",
                            style = monoStyle(11.sp, FontWeight.ExtraBold)
                        )
                    }
                }

                // 3. Diagnostics & Crash Log
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "DIAGNOSTICS & CRASH LOG",
                            style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted),
                            letterSpacing = 1.sp
                        )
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
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.BugReport, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("SHARE DEBUG LOG (.TXT)", style = monoStyle(11.sp, FontWeight.Bold, colors.textPrimary))
                    }
                }
            }
        }
    }

    if (confirmStartSim) {
        AlertDialog(
            onDismissRequest = { confirmStartSim = false },
            containerColor = colors.surface,
            title = { Text("Start Demo Simulator?", color = colors.textPrimary) },
            text = {
                Text(
                    "Starting the demo simulator will save and reset your active live session.",
                    color = colors.textMuted
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStartSim = false
                    showSettingsSheet = false
                    FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_START_SIM)
                }) { Text("START SIM", color = colors.amber) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStartSim = false }) { Text("CANCEL", color = colors.textMuted) }
            }
        )
    }
}

@Composable
private fun GlobalBanner(
    message: String,
    actionLabel: String,
    accentColor: Color,
    textColor: Color,
    buttonContainerColor: Color,
    buttonContentColor: Color,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.4f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = message,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Button(
            onClick = onAction,
            modifier = Modifier.heightIn(min = 44.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = buttonContainerColor,
                contentColor = buttonContentColor
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                actionLabel,
                style = monoStyle(10.sp, FontWeight.ExtraBold),
                maxLines = 1,
                softWrap = false
            )
        }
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
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onToggle)
            .padding(vertical = 4.dp),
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

@Composable
private fun CockpitTopBar(
    telemetry: TelemetryState,
    onOpenSatellites: () -> Unit,
    onOpenFlights: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = LocalCockpitColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .windowInsetsPadding(
                WindowInsets.statusBars
                    .union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            )
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Brand + Flight Phase Pill
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                Icons.Default.Flight,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "AEROSPEED",
                style = monoStyle(13.sp, FontWeight.Black, colors.textPrimary),
                letterSpacing = 1.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(colors.accentSoft)
                    .border(1.dp, colors.accent.copy(alpha = 0.4f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = telemetry.flightPhase.label,
                    style = monoStyle(9.sp, FontWeight.ExtraBold, colors.accent),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Right Status Pills: REC + GPS + Settings & Tools
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (telemetry.isRecording) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clickable(onClick = onOpenFlights),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.red.copy(alpha = 0.16f))
                            .border(1.dp, colors.red.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(colors.red))
                        Text(
                            text = "REC",
                            style = monoStyle(9.sp, FontWeight.ExtraBold, colors.red),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            val isStopped = !telemetry.isTrackingActive && !telemetry.isSimulating
            val dotColor = when {
                telemetry.isSimulating -> colors.accent
                isStopped -> colors.red
                telemetry.isEstimated -> colors.amber
                telemetry.hasFix && !telemetry.gpsStatusLabel.startsWith("SIGNAL STALE") -> colors.green
                telemetry.gpsStatusLabel.contains("DENIED") ||
                    telemetry.gpsStatusLabel.contains("OFF") ||
                    telemetry.gpsStatusLabel.contains("NO GPS") ||
                    telemetry.gpsStatusLabel.contains("PRECISE") -> colors.red
                else -> colors.amber
            }
            val gpsText = when {
                telemetry.isSimulating -> "SIM"
                isStopped -> "OFF"
                telemetry.isEstimated -> "EST"
                telemetry.hasFix -> "±${telemetry.gpsAccuracyM.toInt()}m"
                else -> "GPS"
            }
            val gpsTextColor = when {
                isStopped -> colors.red
                telemetry.isEstimated -> colors.amber
                else -> colors.textPrimary
            }

            Box(
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clickable(onClick = onOpenSatellites),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.bg)
                        .border(1.dp, dotColor.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                    Text(
                        text = gpsText,
                        style = monoStyle(10.sp, FontWeight.Bold, gpsTextColor),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Settings & Tools button (44dp minimum touch target)
            val isRed = telemetry.cockpitTheme == CockpitTheme.NIGHT_RED
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (isRed) colors.red.copy(alpha = 0.22f) else colors.bg)
                        .border(1.dp, if (isRed) colors.red else colors.border, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = "Settings and Tools",
                        tint = if (isRed) colors.red else colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
