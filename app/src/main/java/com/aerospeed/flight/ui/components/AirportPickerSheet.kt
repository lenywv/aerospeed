package com.aerospeed.flight.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirportPickerSheet(
    title: String,
    onSelect: (Airport) -> Unit,
    onDismiss: () -> Unit,
    onClear: (() -> Unit)? = null
) {
    val colors = LocalCockpitColors.current
    val assetsRevision by TelemetryStore.assets.assetsRevision.collectAsState()
    val telemetry by TelemetryStore.telemetry.collectAsState()
    var query by remember { mutableStateOf("") }
    val results = remember(query, assetsRevision) { TelemetryStore.assets.searchAirports(query, limit = 40) }
    val nearestAirport = remember(
        telemetry.hasFix,
        telemetry.isSimulating,
        telemetry.lat,
        telemetry.lon,
        query,
        assetsRevision
    ) {
        if ((telemetry.hasFix || telemetry.isSimulating) && query.isBlank()) {
            TelemetryStore.assets.findNearestAirport(telemetry.lat, telemetry.lon, maxDistMeters = 250_000.0)
        } else null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        contentColor = colors.textPrimary
    ) {
        val maxH = (LocalConfiguration.current.screenHeightDp * 0.85f).dp.coerceAtMost(560.dp)
        val minH = minOf(380.dp, maxH)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minH, max = maxH)
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    style = monoStyle(13.sp, FontWeight.Bold, colors.accent),
                    letterSpacing = 1.sp,
                    modifier = Modifier.weight(1f)
                )
                if (onClear != null) {
                    TextButton(onClick = onClear) {
                        Text("CLEAR", style = monoStyle(11.sp, FontWeight.Bold, colors.red))
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = colors.textMuted)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        "Search IATA, city, or alias (e.g. DEL, Dubai, Bangalore)",
                        fontSize = 13.sp,
                        color = colors.textMuted
                    )
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = colors.accent) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear", tint = colors.textMuted)
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.border,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    cursorColor = colors.accent
                ),
                shape = RoundedCornerShape(10.dp)
            )

            Spacer(modifier = Modifier.height(10.dp))

            if (results.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 24.dp)
                    ) {
                        Icon(
                            Icons.Default.SearchOff,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "No airports match \"$query\"",
                            style = monoStyle(13.sp, FontWeight.Bold, colors.textPrimary),
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Search by 3-letter IATA code, city, or country",
                            fontSize = 12.sp,
                            color = colors.textMuted,
                            textAlign = TextAlign.Center
                        )
                        TextButton(
                            onClick = { query = "" },
                            modifier = Modifier.heightIn(min = 44.dp)
                        ) {
                            Text("CLEAR SEARCH", style = monoStyle(11.sp, FontWeight.ExtraBold, colors.accent))
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (nearestAirport != null) {
                        item(key = "nearest_airport_suggestion") {
                            val distM = AviationMath.haversineMeters(
                                telemetry.lat, telemetry.lon,
                                nearestAirport.lat, nearestAirport.lon
                            )
                            val distLabel = AviationMath.formatDistance(distM, telemetry.speedUnit, decimals = 0)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.accentSoft)
                                    .border(1.dp, colors.accent.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                    .clickable { onSelect(nearestAirport) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.MyLocation,
                                            contentDescription = null,
                                            tint = colors.accent,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "NEAREST AIRPORT",
                                            style = monoStyle(10.sp, FontWeight.ExtraBold, colors.accent),
                                            letterSpacing = 0.8.sp
                                        )
                                    }
                                    Text(
                                        text = distLabel,
                                        style = monoStyle(11.sp, FontWeight.Bold, colors.accent)
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = nearestAirport.code,
                                        style = monoStyle(15.sp, FontWeight.ExtraBold, colors.textPrimary)
                                    )
                                    Text(
                                        text = nearestAirport.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary
                                    )
                                }
                            }
                        }
                    }

                    items(results, key = { it.code }) { apt ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.bg)
                            .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                            .clickable { onSelect(apt) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(52.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.accentSoft)
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = apt.code,
                                style = monoStyle(14.sp, FontWeight.ExtraBold, colors.accent)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = apt.name,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "${apt.country} • Elev ${apt.elevationFt} ft",
                                style = monoStyle(11.sp, FontWeight.Normal, colors.textMuted)
                            )
                        }
                        val offsetMin = remember(apt.code, apt.tzId, apt.tzOffsetMin) {
                            if (!apt.tzId.isNullOrBlank()) {
                                runCatching {
                                    ZoneId.of(apt.tzId).rules.getOffset(Instant.now()).totalSeconds / 60
                                }.getOrDefault(apt.tzOffsetMin)
                            } else apt.tzOffsetMin
                        }
                        val signChar = if (offsetMin >= 0) "+" else "-"
                        val absMin = abs(offsetMin)
                        val hrs = absMin / 60
                        val mins = absMin % 60
                        val tzStr = if (mins == 0) {
                            String.format(Locale.US, "UTC%s%d", signChar, hrs)
                        } else {
                            String.format(Locale.US, "UTC%s%d:%02d", signChar, hrs, mins)
                        }
                        Text(
                            text = tzStr,
                            style = monoStyle(11.sp, FontWeight.Bold, colors.textMuted)
                        )
                    }
                }
                }
            }
        }
    }
}
