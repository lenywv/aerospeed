package com.aerospeed.flight.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.*
import com.aerospeed.flight.service.FlightTrackingService
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.components.AirportPickerSheet
import com.aerospeed.flight.ui.components.CompassRose
import com.aerospeed.flight.ui.components.ProfileSparkline
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun CockpitScreen(
    telemetry: TelemetryState,
    onOpenSatellites: () -> Unit = {},
    onRequestLocationPermission: () -> Unit = {}
) {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current

    var pickingDeparture by remember { mutableStateOf(false) }
    var pickingArrival by remember { mutableStateOf(false) }
    var confirmStopGps by remember { mutableStateOf(false) }

    val speedKts = telemetry.groundSpeedMs * AviationMath.KTS_PER_MS
    val (sos, oatC) = AviationMath.isaAtmosphere(if (telemetry.hasAltitude) telemetry.activeAltM else 0.0)
    val currentMach = telemetry.groundSpeedMs / sos

    // Compute route metrics
    val hasAnyAirport = telemetry.depAirport != null || telemetry.arrAirport != null
    val hasRoute = telemetry.depAirport != null && telemetry.arrAirport != null
    val totalRouteM = if (hasRoute) {
        AviationMath.haversineMeters(
            telemetry.depAirport!!.lat, telemetry.depAirport.lon,
            telemetry.arrAirport!!.lat, telemetry.arrAirport.lon
        )
    } else 0.0
    val refLat = if (telemetry.hasFix || telemetry.isSimulating) telemetry.lat else telemetry.depAirport?.lat ?: 0.0
    val refLon = if (telemetry.hasFix || telemetry.isSimulating) telemetry.lon else telemetry.depAirport?.lon ?: 0.0
    val remRouteM = if (hasRoute) {
        AviationMath.haversineMeters(refLat, refLon, telemetry.arrAirport!!.lat, telemetry.arrAirport.lon)
    } else 0.0
    val destBearing = if (hasRoute) {
        AviationMath.bearingDegrees(refLat, refLon, telemetry.arrAirport!!.lat, telemetry.arrAirport.lon)
    } else null
    val routePct = if (hasRoute && totalRouteM > 0) {
        ((totalRouteM - remRouteM) / totalRouteM).coerceIn(0.0, 1.0)
    } else 0.0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. "Flying Over" Nearest Place + Position Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surface)
                .border(
                    1.dp,
                    if (telemetry.isEstimated) colors.amber.copy(alpha = 0.65f) else colors.border,
                    RoundedCornerShape(10.dp)
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clickable(enabled = telemetry.hasFix || telemetry.isSimulating) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(
                            ClipData.newPlainText("GPS", String.format(Locale.US, "%.5f, %.5f", telemetry.lat, telemetry.lon))
                        )
                        Toast.makeText(
                            context,
                            if (telemetry.isEstimated) "Estimated coordinates copied" else "Coordinates copied",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.MyLocation,
                    contentDescription = null,
                    tint = if (telemetry.isEstimated) colors.amber else colors.accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (telemetry.isEstimated) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(colors.amber.copy(alpha = 0.2f))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    ) {
                        Text("EST", style = monoStyle(9.sp, FontWeight.ExtraBold, colors.amber), maxLines = 1, softWrap = false)
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                val placeText = telemetry.nearestPlace?.let { p ->
                    val codePart = p.code?.let { " ($it)" } ?: ""
                    if (p.distanceNm < 8.0) "OVER ${p.name.uppercase()}$codePart"
                    else {
                        val distText = AviationMath.formatDistance(
                            p.distanceNm * AviationMath.METERS_PER_NM,
                            telemetry.speedUnit,
                            decimals = 0
                        )
                        "$distText ${p.bearingFromPlace} OF ${p.name.uppercase()}$codePart"
                    }
                } ?: if (telemetry.hasFix) {
                    String.format(
                        Locale.US,
                        "%.3f°%s  %.3f°%s",
                        abs(telemetry.lat), if (telemetry.lat >= 0) "N" else "S",
                        abs(telemetry.lon), if (telemetry.lon >= 0) "E" else "W"
                    )
                } else {
                    "WINDOW SEAT RECOMMENDED • AIRPLANE MODE SAFE"
                }
                Text(
                    text = placeText,
                    style = monoStyle(11.sp, FontWeight.Bold, colors.textPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (telemetry.hasFix || telemetry.isSimulating) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = "Copy coordinates",
                        tint = colors.textMuted,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clickable(onClick = onOpenSatellites)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.bg)
                        .border(
                            1.dp,
                            (if (telemetry.satellitesInUse >= 4) colors.green else colors.amber).copy(alpha = 0.45f),
                            RoundedCornerShape(6.dp)
                        )
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${telemetry.satellitesInUse}/${telemetry.satellitesInView} SAT",
                        style = monoStyle(10.sp, FontWeight.Bold, if (telemetry.satellitesInUse >= 4) colors.green else colors.amber),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // 2. Primary Speed Card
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
                    Text("GROUND SPEED", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 1.sp)
                    if (telemetry.isEstimated) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.amber.copy(alpha = 0.2f))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text("EST", style = monoStyle(9.sp, FontWeight.ExtraBold, colors.amber), maxLines = 1, softWrap = false)
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.bg)
                        .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                        .padding(2.dp)
                ) {
                    SpeedUnit.entries.forEach { u ->
                        val active = telemetry.speedUnit == u
                        Box(
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (active) colors.accent else Color.Transparent)
                                .clickable { TelemetryStore.setSpeedUnit(u) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = u.label,
                                style = monoStyle(10.sp, FontWeight.ExtraBold, if (active) Color.Black else colors.textMuted)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val speedAltM = if (telemetry.hasAltitude) telemetry.activeAltM else 0.0
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = AviationMath.formatSpeed(telemetry.groundSpeedMs, telemetry.speedUnit, speedAltM),
                    style = monoStyle(60.sp, FontWeight.Black, colors.textPrimary),
                    letterSpacing = (-2).sp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = telemetry.speedUnit.label,
                    style = monoStyle(16.sp, FontWeight.Bold, colors.accent),
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }

            // Aviation Speed Tape Bar (0–700 KTS for jet-stream tailwinds)
            val tapeFrac = (speedKts / 700.0).coerceIn(0.0, 1.0).toFloat()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.bg)
                    .border(1.dp, colors.border, RoundedCornerShape(4.dp))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(tapeFrac)
                        .background(Brush.horizontalGradient(listOf(colors.accent, colors.green)))
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = colors.border.copy(alpha = 0.6f))
            Spacer(modifier = Modifier.height(8.dp))

            val avgSpeedMs = if (telemetry.elapsedSeconds >= 5 && telemetry.totalDistanceM > 0) {
                telemetry.totalDistanceM / telemetry.elapsedSeconds
            } else 0.0

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                SubMetric(
                    "MAX",
                    if (telemetry.speedUnit == SpeedUnit.MACH) {
                        String.format(Locale.US, "%.2f", telemetry.maxMach)
                    } else {
                        AviationMath.formatSpeed(telemetry.maxSpeedMs, telemetry.speedUnit, speedAltM)
                    }
                )
                SubMetric(
                    "AVG",
                    AviationMath.formatSpeed(avgSpeedMs, telemetry.speedUnit, speedAltM)
                )
                SubMetric(
                    if (telemetry.speedUnit == SpeedUnit.MACH) "KNOTS" else "GS MACH",
                    if (telemetry.speedUnit == SpeedUnit.MACH) "${speedKts.roundToInt()}" else String.format(Locale.US, "M %.2f", currentMach)
                )
            }
        }

        // 3. Primary Altitude & VSI Card
        CockpitCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (telemetry.useMslCorrection) "ALTITUDE (MSL)" else "ALTITUDE (WGS84)",
                    style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted),
                    letterSpacing = 1.sp
                )

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.bg)
                        .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                        .padding(2.dp)
                ) {
                    AltUnit.entries.forEach { u ->
                        val active = telemetry.altUnit == u
                        Box(
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (active) colors.accent else Color.Transparent)
                                .clickable { TelemetryStore.setAltUnit(u) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = u.label,
                                style = monoStyle(10.sp, FontWeight.ExtraBold, if (active) Color.Black else colors.textMuted)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            val (altVal, altUnitStr) = AviationMath.formatAltitude(
                telemetry.activeAltM, telemetry.altUnit, telemetry.hasAltitude
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = altVal,
                        style = monoStyle(42.sp, FontWeight.Black, colors.textPrimary),
                        letterSpacing = (-1).sp
                    )
                    if (altUnitStr.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = altUnitStr,
                            style = monoStyle(14.sp, FontWeight.Bold, colors.accent),
                            modifier = Modifier.padding(bottom = 7.dp)
                        )
                    }
                }

                // VSI pill
                val vsi = telemetry.vsiFpm.roundToInt()
                val showVsiUnit = telemetry.hasAltitude && abs(vsi) >= 100
                val (vsiColor, vsiPrefix) = when {
                    !telemetry.hasAltitude -> colors.textMuted to "---"
                    abs(vsi) < 100 -> colors.textMuted to "LEVEL"
                    vsi > 0 -> colors.green to "▲ +$vsi"
                    else -> colors.red to "▼ $vsi"
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.bg)
                        .border(1.dp, vsiColor.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(vsiPrefix, style = monoStyle(13.sp, FontWeight.ExtraBold, vsiColor))
                        if (showVsiUnit) {
                            Text("FT / MIN", style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = colors.border.copy(alpha = 0.6f))
            Spacer(modifier = Modifier.height(8.dp))

            val (maxAltVal, maxAltUnit) = AviationMath.formatAltitude(telemetry.maxAltM, telemetry.altUnit, telemetry.hasMaxAlt)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                SubMetric("MAX ALT", if (maxAltUnit.isEmpty()) maxAltVal else "$maxAltVal $maxAltUnit")
                SubMetric("OUTSIDE TEMP", if (telemetry.hasAltitude) "${oatC.roundToInt()}°C" else "---")
                SubMetric(
                    "GEOID CORR",
                    if (telemetry.hasFix) String.format(Locale.US, "%+.0f FT", -telemetry.geoidOffsetM * AviationMath.FT_PER_M) else "---"
                )
            }
        }

        // 4. Primary Control Bar (elevated above the fold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { FlightTrackingService.sendAction(context, FlightTrackingService.ACTION_TOGGLE_RECORD) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (telemetry.isRecording) colors.red.copy(alpha = 0.22f) else colors.accentSoft,
                    contentColor = if (telemetry.isRecording) colors.red else colors.accent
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
                    text = if (telemetry.isRecording) "PAUSE" else "RECORD",
                    style = monoStyle(11.sp, FontWeight.ExtraBold),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Button(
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
                        } else {
                            onRequestLocationPermission()
                        }
                    }
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (telemetry.isTrackingActive) colors.red.copy(alpha = 0.16f) else colors.green.copy(alpha = 0.18f),
                    contentColor = if (telemetry.isTrackingActive) colors.red else colors.green
                ),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Icon(
                    if (telemetry.isTrackingActive) Icons.Default.PowerSettingsNew else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (telemetry.isTrackingActive) "STOP GPS" else "START GPS",
                    style = monoStyle(11.sp, FontWeight.ExtraBold),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Button(
                onClick = { TelemetryStore.setHudOpen(true) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceAlt,
                    contentColor = colors.textPrimary
                ),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Icon(Icons.Default.Flip, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "HUD",
                    style = monoStyle(11.sp, FontWeight.ExtraBold),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 5. Route & Real-Clock Offline ETA Card (elevated above Compass/Barometer)
        CockpitCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("FLIGHT ROUTE & ETA", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 1.sp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (hasRoute) {
                        Text(
                            text = "${(routePct * 100).roundToInt()}% COMPLETE",
                            style = monoStyle(10.sp, FontWeight.ExtraBold, colors.green)
                        )
                    }
                    if (hasAnyAirport) {
                        TextButton(
                            onClick = { TelemetryStore.setRoute(null, null) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.heightIn(min = 28.dp)
                        ) {
                            Text("CLEAR", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted))
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AirportChip(
                    label = "FROM",
                    airport = telemetry.depAirport,
                    modifier = Modifier.weight(1f),
                    onClick = { pickingDeparture = true }
                )
                IconButton(
                    onClick = { TelemetryStore.swapRoute() },
                    enabled = hasAnyAirport,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.bg)
                        .border(1.dp, if (hasAnyAirport) colors.border else colors.border.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                ) {
                    Icon(
                        Icons.Default.SwapHoriz,
                        contentDescription = "Swap airports",
                        tint = if (hasAnyAirport) colors.accent else colors.textMuted.copy(alpha = 0.4f),
                        modifier = Modifier.size(20.dp)
                    )
                }
                AirportChip(
                    label = "TO",
                    airport = telemetry.arrAirport,
                    modifier = Modifier.weight(1f),
                    onClick = { pickingArrival = true }
                )
            }

            if (hasRoute) {
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(colors.bg)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(routePct.toFloat())
                            .background(Brush.horizontalGradient(listOf(colors.accent, colors.green)))
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                val nowMs by produceState(initialValue = System.currentTimeMillis()) {
                    while (true) {
                        delay(15_000L)
                        value = System.currentTimeMillis()
                    }
                }
                val etaSpeed = max(telemetry.smoothedEtaSpeedMs, if (speedKts > 60.0) telemetry.groundSpeedMs else 0.0)
                val remSec = if (etaSpeed > 25.0) (remRouteM / etaSpeed).toLong() else -1L
                val timeLeftStr = if (remSec >= 0) AviationMath.formatRemainingHm(remSec) else "--:--"
                val arrivalClock = if (remSec >= 0) {
                    val etaEpoch = nowMs + remSec * 1000L
                    val arr = telemetry.arrAirport!!
                    "${AviationMath.formatClockForZone(etaEpoch, arr.tzId, arr.tzOffsetMin)} ${arr.code}"
                } else "--:--"

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    SubMetric("REMAINING", AviationMath.formatDistance(remRouteM, telemetry.speedUnit, decimals = 0))
                    SubMetric("TIME LEFT", timeLeftStr)
                    SubMetric("LOCAL ETA", arrivalClock)
                }
            }
        }

        // 6. HSI Compass + Cabin Barometer & G-Force Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Left: HSI Ground Track
            CockpitCard(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("TRACK", style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted))
                    val trkStr = AviationMath.formatHeadingDegrees(telemetry.trackDeg)
                    Text(trkStr, style = monoStyle(14.sp, FontWeight.ExtraBold, colors.accent))
                }
                Spacer(modifier = Modifier.height(6.dp))
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CompassRose(
                        trackDeg = telemetry.trackDeg,
                        destBearingDeg = destBearing,
                        size = 114.dp
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                val footer = if (destBearing != null) {
                    "BRG ${AviationMath.formatHeadingDegrees(destBearing)} → ${telemetry.arrAirport?.code}"
                } else {
                    telemetry.trackDeg?.let { AviationMath.cardinalFull(it) } ?: "AWAITING MOTION"
                }
                Text(
                    text = footer,
                    style = monoStyle(9.sp, FontWeight.Bold, if (destBearing != null) colors.amber else colors.textMuted),
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }

            // Right: Cabin Barometer + G-Force + Session Distance
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CabinBarometerCard(altUnit = telemetry.altUnit)

                // G-Force + Flight Timer/Distance
                CockpitCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GForceMetric()
                        Column(horizontalAlignment = Alignment.End) {
                            Text("SESSION", style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted))
                            Text(
                                text = AviationMath.formatDistance(telemetry.totalDistanceM, telemetry.speedUnit, decimals = 1),
                                style = monoStyle(15.sp, FontWeight.ExtraBold, colors.green)
                            )
                            Text(
                                text = AviationMath.formatDurationHms(telemetry.elapsedSeconds),
                                style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted)
                            )
                            if (!telemetry.isRecording && telemetry.recordedPointCount == 0) {
                                Text(
                                    text = "NOT RECORDING",
                                    style = monoStyle(8.sp, FontWeight.Bold, colors.amber)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 7. Flight Profile Sparkline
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
                    .border(1.dp, colors.border, RoundedCornerShape(8.dp))
            ) {
                ProfileSparkline(
                    samples = telemetry.profileSamples,
                    altUnit = telemetry.altUnit,
                    speedUnit = telemetry.speedUnit
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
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

    if (pickingDeparture) {
        AirportPickerSheet(
            title = "SELECT DEPARTURE AIRPORT",
            onSelect = { apt ->
                TelemetryStore.setRoute(apt, telemetry.arrAirport)
                pickingDeparture = false
            },
            onDismiss = { pickingDeparture = false },
            onClear = if (telemetry.depAirport != null) {
                {
                    TelemetryStore.setRoute(null, telemetry.arrAirport)
                    pickingDeparture = false
                }
            } else null
        )
    }
    if (pickingArrival) {
        AirportPickerSheet(
            title = "SELECT ARRIVAL AIRPORT",
            onSelect = { apt ->
                TelemetryStore.setRoute(telemetry.depAirport, apt)
                pickingArrival = false
            },
            onDismiss = { pickingArrival = false },
            onClear = if (telemetry.arrAirport != null) {
                {
                    TelemetryStore.setRoute(telemetry.depAirport, null)
                    pickingArrival = false
                }
            } else null
        )
    }
}

@Composable
fun CockpitCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalCockpitColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content
    )
}

@Composable
fun SubMetric(label: String, value: String) {
    val colors = LocalCockpitColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = monoStyle(14.sp, FontWeight.Bold, colors.textPrimary))
        Text(label, style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 0.6.sp)
    }
}

@Composable
fun AirportChip(
    label: String,
    airport: Airport?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalCockpitColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.bg)
            .border(1.dp, if (airport != null) colors.accent.copy(alpha = 0.45f) else colors.border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(label, style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted))
        Text(
            text = airport?.code ?: "Select...",
            style = monoStyle(16.sp, FontWeight.ExtraBold, if (airport != null) colors.textPrimary else colors.textMuted)
        )
        Text(
            text = airport?.name ?: "Tap to search",
            fontSize = 11.sp,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CabinBarometerCard(altUnit: AltUnit) {
    val colors = LocalCockpitColors.current
    val sensors by TelemetryStore.sensors.collectAsState()
    CockpitCard {
        Text("CABIN BAROMETER", style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted), letterSpacing = 0.8.sp)
        Spacer(modifier = Modifier.height(4.dp))
        val pressure = sensors.cabinPressureHpa
        val cabAltFt = sensors.cabinAltFt
        if (pressure != null && cabAltFt != null) {
            val cabText = if (altUnit == AltUnit.M) {
                "${String.format(Locale.US, "%,d", (cabAltFt / AviationMath.FT_PER_M).roundToInt())} M"
            } else {
                "${String.format(Locale.US, "%,d", cabAltFt.roundToInt())} FT"
            }
            Text(
                text = cabText,
                style = monoStyle(20.sp, FontWeight.Black, colors.accent)
            )
            val cabVsi = sensors.cabinVsiFpm.roundToInt()
            val cabTrend = when {
                abs(cabVsi) < 60 -> "STABLE"
                cabVsi > 0 -> "+$cabVsi FPM"
                else -> "$cabVsi FPM"
            }
            Text(
                text = String.format(Locale.US, "%.1f hPa • %s", pressure, cabTrend),
                style = monoStyle(10.sp, FontWeight.Bold, colors.textMuted)
            )
        } else {
            Text(
                text = if (sensors.hasBarometer) "READING..." else "NO SENSOR",
                style = monoStyle(15.sp, FontWeight.Bold, colors.textMuted)
            )
            Text(
                text = "Phone barometer",
                style = monoStyle(9.sp, FontWeight.Normal, colors.textMuted)
            )
        }
    }
}

@Composable
private fun GForceMetric() {
    val colors = LocalCockpitColors.current
    val context = LocalContext.current
    val sensors by TelemetryStore.sensors.collectAsState()
    Column(
        modifier = Modifier.clickable {
            TelemetryStore.resetGPeaks()
            Toast.makeText(context, "G-force peaks reset", Toast.LENGTH_SHORT).show()
        }
    ) {
        Text("G-FORCE", style = monoStyle(9.sp, FontWeight.Bold, colors.textMuted))
        Text(
            text = String.format(Locale.US, "%.2f G", sensors.gForce),
            style = monoStyle(
                17.sp,
                FontWeight.ExtraBold,
                if (abs(sensors.gForce - 1f) > 0.35f) colors.amber else colors.textPrimary
            )
        )
        Text(
            text = String.format(Locale.US, "MIN/MAX %.2f/%.2f", sensors.gMin, sensors.gMax),
            style = monoStyle(8.sp, FontWeight.Normal, colors.textMuted),
            maxLines = 1,
            softWrap = false
        )
    }
}
