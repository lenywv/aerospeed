package com.aerospeed.flight.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.aerospeed.flight.data.*
import com.aerospeed.flight.service.TelemetryStore
import com.aerospeed.flight.ui.theme.monoStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Black OLED Window HUD:
 * - Supports Vertical Flip (phone flat on window ledge), Horizontal Mirror, and Normal modes
 * - Tap anywhere to fade/toggle controls so no bright UI spoils night reflection
 * - Uses immersive system bars and responsive sizing across portrait, landscape, and foldables
 */
@Composable
fun HudOverlay(telemetry: TelemetryState) {
    var controlsVisible by remember { mutableStateOf(true) }
    val view = LocalView.current
    val context = LocalContext.current

    BackHandler { TelemetryStore.setHudOpen(false) }

    DisposableEffect(view) {
        val window = context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previousBehavior = controller?.systemBarsBehavior
        controller?.let {
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller?.let {
                if (previousBehavior != null) {
                    it.systemBarsBehavior = previousBehavior
                }
                it.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    val primaryColor = when (telemetry.hudColor) {
        HudColor.GREEN -> Color(0xFF00FF88)
        HudColor.CYAN -> Color(0xFF00E5FF)
        HudColor.RED -> Color(0xFFFF3B30)
    }
    val subColor = primaryColor.copy(alpha = 0.65f)

    val scaleX = if (telemetry.hudMirrorMode == HudMirrorMode.FLIP_H) -1f else 1f
    val scaleY = if (telemetry.hudMirrorMode == HudMirrorMode.FLIP_V) -1f else 1f

    val speedAltM = if (telemetry.hasAltitude) telemetry.activeAltM else 0.0
    val speedStr = AviationMath.formatSpeed(telemetry.groundSpeedMs, telemetry.speedUnit, speedAltM)
    val (altVal, altUnit) = AviationMath.formatAltitude(telemetry.activeAltM, telemetry.altUnit, telemetry.hasAltitude)
    val altFull = if (altUnit.isEmpty()) altVal else "$altVal $altUnit"
    val trkStr = AviationMath.formatHeadingDegrees(telemetry.trackDeg)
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

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) { controlsVisible = !controlsVisible }
            .displayCutoutPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val isCompactHeight = maxHeight < 430.dp
        val statCount = if (etaStr != null) 4 else 3
        val speedFontDp = min(maxHeight.value * 0.28f, maxWidth.value * 0.24f).coerceIn(48f, 104f)
        val speedFontSp = (speedFontDp / fontScale).sp
        val unitFontSp = ((speedFontDp * 0.23f).coerceIn(14f, 34f) / fontScale).sp
        val statValueDp = min(
            maxWidth.value * (if (statCount == 4) 0.041f else 0.052f),
            maxHeight.value * 0.072f
        ).coerceIn(13f, 30f)
        val statValueSp = (statValueDp / fontScale).sp
        val statLabelSp = ((statValueDp * 0.45f).coerceIn(9f, 13f) / fontScale).sp
        val sectionGap = if (isCompactHeight) 14.dp else 28.dp
        val speedTrackingSp = (-speedFontSp.value * 0.038f).sp

        // Mirrored OLED Telemetry
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer(scaleX = scaleX, scaleY = scaleY),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (telemetry.isEstimated) {
                Text(
                    text = "EST",
                    style = monoStyle(statLabelSp, FontWeight.ExtraBold, Color(0xFFFFB020).copy(alpha = 0.9f)),
                    letterSpacing = 1.6.sp,
                    maxLines = 1,
                    softWrap = false
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = speedStr,
                    style = monoStyle(speedFontSp, FontWeight.Black, primaryColor),
                    letterSpacing = speedTrackingSp,
                    maxLines = 1,
                    softWrap = false
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = telemetry.speedUnit.label,
                    style = monoStyle(unitFontSp, FontWeight.ExtraBold, subColor),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(bottom = (speedFontDp * 0.14f).dp)
                )
            }

            Spacer(modifier = Modifier.height(sectionGap))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                HudStat("ALTITUDE", altFull, primaryColor, subColor, statLabelSp, statValueSp)
                HudStat("TRACK", trkStr, primaryColor, subColor, statLabelSp, statValueSp)
                HudStat("VSI", vsiStr, primaryColor, subColor, statLabelSp, statValueSp)
                if (etaStr != null) {
                    HudStat("TIME LEFT", etaStr, primaryColor, subColor, statLabelSp, statValueSp)
                }
            }
        }

        // Top Controls (tap anywhere to hide for pure reflection)
        if (controlsVisible) {
            val isSignalStale = telemetry.gpsStatusLabel.startsWith("SIGNAL STALE")
            val statusBadgeText = when {
                telemetry.isEstimated -> "EST"
                isSignalStale -> "GPS STALE"
                !telemetry.isTrackingActive && !telemetry.isSimulating -> "GPS OFF"
                else -> null
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(end = 8.dp)
                ) {
                    if (telemetry.isRecording) {
                        Text(
                            text = "● REC",
                            style = monoStyle(10.sp, FontWeight.ExtraBold, Color(0xFFFF3B30).copy(alpha = 0.85f)),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (statusBadgeText != null) {
                        Text(
                            text = statusBadgeText,
                            style = monoStyle(10.sp, FontWeight.Bold, Color(0xFFFFB020).copy(alpha = 0.85f)),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HudPill(telemetry.hudMirrorMode.label, primaryColor) { TelemetryStore.cycleHudMirrorMode() }
                    HudPill(telemetry.hudColor.label, primaryColor) { TelemetryStore.cycleHudColor() }
                    HudPill("EXIT", Color(0xFFFF3B53)) { TelemetryStore.setHudOpen(false) }
                }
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
private fun HudStat(
    label: String,
    value: String,
    color: Color,
    subColor: Color,
    labelSize: TextUnit,
    valueSize: TextUnit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            label,
            style = monoStyle(labelSize, FontWeight.Bold, subColor),
            letterSpacing = 1.sp,
            maxLines = 1,
            softWrap = false
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            value,
            style = monoStyle(valueSize, FontWeight.ExtraBold, color),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun HudPill(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0A0A0A))
            .border(1.dp, color.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = monoStyle(10.sp, FontWeight.ExtraBold, color), maxLines = 1, softWrap = false)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
