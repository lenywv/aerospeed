package com.aerospeed.flight.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.CockpitTheme
import com.aerospeed.flight.data.TelemetryState
import com.aerospeed.flight.service.FlightTrackingService
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle

private enum class AeroTab(val label: String, val icon: ImageVector) {
    COCKPIT("Cockpit", Icons.Default.Speed),
    MAP("Map", Icons.Default.Public),
    SATS("Satellites", Icons.Default.SatelliteAlt),
    FLIGHTS("Flights", Icons.Default.FlightTakeoff)
}

@Composable
fun AeroSpeedRoot(
    telemetry: TelemetryState,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit
) {
    val colors = LocalCockpitColors.current
    var activeTab by remember { mutableStateOf(AeroTab.COCKPIT) }

    Box(modifier = Modifier.fillMaxSize().background(colors.bg)) {
        Scaffold(
            containerColor = colors.bg,
            topBar = {
                CockpitTopBar(telemetry = telemetry)
            },
            bottomBar = {
                NavigationBar(
                    containerColor = colors.surface,
                    tonalElevation = 0.dp
                ) {
                    AeroTab.entries.forEach { tab ->
                        val selected = activeTab == tab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { activeTab = tab },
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
                if (!hasLocationPermission && !telemetry.isSimulating) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.amber.copy(alpha = 0.14f))
                            .border(1.dp, colors.amber.copy(alpha = 0.4f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Grant GPS Location to lock satellites in Airplane Mode.",
                            fontSize = 12.sp,
                            color = colors.amber,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onRequestLocationPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = colors.amber, contentColor = Color.Black),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("ALLOW GPS", style = monoStyle(10.sp, FontWeight.ExtraBold))
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    when (activeTab) {
                        AeroTab.COCKPIT -> CockpitScreen(telemetry)
                        AeroTab.MAP -> MapScreen(telemetry)
                        AeroTab.SATS -> SatellitesScreen(telemetry)
                        AeroTab.FLIGHTS -> FlightsScreen(telemetry)
                    }
                }
            }
        }

        // Dedicated OLED Window HUD Fullscreen Overlay
        if (telemetry.hudOpen) {
            HudOverlay(telemetry)
        }
    }
}

@Composable
private fun CockpitTopBar(telemetry: TelemetryState) {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Brand + Flight Phase Pill
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                Icons.Default.Flight,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(20.dp)
            )
            Text("AEROSPEED", style = monoStyle(14.sp, FontWeight.Black, colors.textPrimary), letterSpacing = 1.2.sp)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(colors.accentSoft)
                    .border(1.dp, colors.accent.copy(alpha = 0.4f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = telemetry.flightPhase.label,
                    style = monoStyle(9.sp, FontWeight.ExtraBold, colors.accent)
                )
            }
        }

        // Right Status Pills: GPS + Night Red Toggle
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val dotColor = when {
                telemetry.isSimulating -> colors.accent
                telemetry.hasFix && !telemetry.gpsStatusLabel.startsWith("SIGNAL STALE") -> colors.green
                telemetry.gpsStatusLabel.contains("DENIED") || telemetry.gpsStatusLabel.contains("OFF") -> colors.red
                else -> colors.amber
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.bg)
                    .border(1.dp, dotColor.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .clickable(enabled = !telemetry.isSimulating) {
                        FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_RESTART_GPS)
                        Toast.makeText(context, "Restarting GPS search...", Toast.LENGTH_SHORT).show()
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = if (telemetry.isSimulating) "SIM" else if (telemetry.hasFix) "±${telemetry.gpsAccuracyM.toInt()}m" else "GPS",
                    style = monoStyle(10.sp, FontWeight.Bold, colors.textPrimary)
                )
            }

            // Night-Vision Red Mode quick toggle
            val isRed = telemetry.cockpitTheme == CockpitTheme.NIGHT_RED
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(if (isRed) colors.red.copy(alpha = 0.25f) else colors.bg)
                    .border(1.dp, if (isRed) colors.red else colors.border, CircleShape)
                    .clickable { TelemetryStore.toggleTheme() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.NightsStay,
                    contentDescription = "Night Vision Red Mode",
                    tint = if (isRed) colors.red else colors.textMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
