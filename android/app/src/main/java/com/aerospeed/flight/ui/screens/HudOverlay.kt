package com.aerospeed.flight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.*
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.monoStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Black OLED Window HUD:
 * - Supports Vertical Flip (phone flat on window ledge), Horizontal Mirror, and Normal modes
 * - Tap anywhere to fade/toggle controls so no bright UI spoils night reflection
 */
@Composable
fun HudOverlay(telemetry: TelemetryState) {
    var controlsVisible by remember { mutableStateOf(true) }

    val primaryColor = when (telemetry.hudColor) {
        HudColor.GREEN -> Color(0xFF00FF88)
        HudColor.CYAN -> Color(0xFF00E5FF)
        HudColor.RED -> Color(0xFFFF3B30)
    }
    val subColor = primaryColor.copy(alpha = 0.65f)

    val scaleX = if (telemetry.hudMirrorMode == HudMirrorMode.FLIP_H) -1f else 1f
    val scaleY = if (telemetry.hudMirrorMode == HudMirrorMode.FLIP_V) -1f else 1f

    val speedStr = AviationMath.formatSpeed(telemetry.groundSpeedMs, telemetry.speedUnit, telemetry.activeAltM)
    val (altVal, altUnit) = AviationMath.formatAltitude(telemetry.activeAltM, telemetry.altUnit, telemetry.hasAltitude)
    val altFull = if (altUnit.isEmpty()) altVal else "$altVal $altUnit"
    val trkStr = telemetry.trackDeg?.let {
        "${(((it % 360) + 360) % 360).roundToInt().toString().padStart(3, '0')}°"
    } ?: "---°"
    val vsi = telemetry.vsiFpm.roundToInt()
    val vsiStr = when {
        !telemetry.hasAltitude || abs(vsi) < 100 -> "0 FPM"
        vsi > 0 -> "+$vsi"
        else -> "$vsi"
    }

    val etaStr = remember(telemetry.arrAirport, telemetry.lat, telemetry.lon, telemetry.smoothedEtaSpeedMs, telemetry.groundSpeedMs) {
        val arr = telemetry.arrAirport
        val spd = max(telemetry.smoothedEtaSpeedMs, if (telemetry.groundSpeedMs * AviationMath.KTS_PER_MS > 60) telemetry.groundSpeedMs else 0.0)
        if (arr != null && spd > 25.0) {
            val remM = AviationMath.haversineMeters(telemetry.lat, telemetry.lon, arr.lat, arr.lon)
            AviationMath.formatRemainingHm((remM / spd).toLong())
        } else null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) { controlsVisible = !controlsVisible }
            .systemBarsPadding()
            .padding(20.dp)
    ) {
        // Mirrored OLED Telemetry
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer(scaleX = scaleX, scaleY = scaleY),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = speedStr,
                    style = monoStyle(104.sp, FontWeight.Black, primaryColor),
                    letterSpacing = (-4).sp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = telemetry.speedUnit.label,
                    style = monoStyle(24.sp, FontWeight.ExtraBold, subColor),
                    modifier = Modifier.padding(bottom = 16.dp)
                )
            }

            Spacer(modifier = Modifier.height(28.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                HudStat("ALTITUDE", altFull, primaryColor, subColor)
                HudStat("TRACK", trkStr, primaryColor, subColor)
                HudStat("VSI", vsiStr, primaryColor, subColor)
                if (etaStr != null) {
                    HudStat("TIME LEFT", etaStr, primaryColor, subColor)
                }
            }
        }

        // Top Controls (tap anywhere to hide for pure reflection)
        if (controlsVisible) {
            Row(
                modifier = Modifier.align(Alignment.TopEnd),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HudPill(telemetry.hudMirrorMode.label, primaryColor) { TelemetryStore.cycleHudMirrorMode() }
                HudPill(telemetry.hudColor.label, primaryColor) { TelemetryStore.cycleHudColor() }
                HudPill("EXIT", Color(0xFFFF3B53)) { TelemetryStore.setHudOpen(false) }
            }
            Text(
                text = "Tap anywhere to hide controls",
                style = monoStyle(10.sp, FontWeight.Normal, Color(0xFF4A5568)),
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

@Composable
private fun HudStat(label: String, value: String, color: Color, subColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = monoStyle(10.sp, FontWeight.Bold, subColor), letterSpacing = 1.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text(value, style = monoStyle(22.sp, FontWeight.ExtraBold, color))
    }
}

@Composable
private fun HudPill(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0A0A0A))
            .border(1.dp, color.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(label, style = monoStyle(10.sp, FontWeight.ExtraBold, color))
    }
}
