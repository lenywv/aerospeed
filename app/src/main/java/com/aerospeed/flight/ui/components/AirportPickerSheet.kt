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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.Airport
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirportPickerSheet(
    title: String,
    onSelect: (Airport) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalCockpitColors.current
    var query by remember { mutableStateOf("") }
    val results = remember(query) { TelemetryStore.assets.searchAirports(query, limit = 40) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        contentColor = colors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 380.dp, max = 560.dp)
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
                    letterSpacing = 1.sp
                )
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

            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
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
                        val tzHrs = apt.tzOffsetMin / 60.0
                        val tzStr = if (tzHrs >= 0) {
                            if (apt.tzOffsetMin % 60 == 0) "UTC+${tzHrs.toInt()}" else String.format("UTC+%.1f", tzHrs)
                        } else {
                            if (apt.tzOffsetMin % 60 == 0) "UTC${tzHrs.toInt()}" else String.format("UTC%.1f", tzHrs)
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
