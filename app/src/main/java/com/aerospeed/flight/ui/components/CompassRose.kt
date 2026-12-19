package com.aerospeed.flight.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import kotlin.math.cos
import kotlin.math.sin

/**
 * Aviation HSI / Ground Track Compass Rose:
 * - Smooth wrap-safe rotation (359° -> 0° never spins backward)
 * - 360° graduated ticks every 10° / 30°
 * - Optional amber Destination Bearing Bug so you can see alignment with your arrival airport
 */
@Composable
fun CompassRose(
    trackDeg: Double?,
    destBearingDeg: Double?,
    modifier: Modifier = Modifier,
    size: Dp = 128.dp
) {
    val colors = LocalCockpitColors.current
    var continuousDeg by remember { mutableDoubleStateOf(0.0) }
    val textPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.MONOSPACE
            isFakeBoldText = true
        }
    }
    val bugPath = remember { Path() }
    val planePath = remember { Path() }
    val cardinals = remember { listOf(0 to "N", 90 to "E", 180 to "S", 270 to "W") }

    LaunchedEffect(trackDeg) {
        if (trackDeg != null && !trackDeg.isNaN()) {
            val norm = ((trackDeg % 360.0) + 360.0) % 360.0
            continuousDeg += AviationMath.shortestAngleDelta(continuousDeg, norm)
        }
    }

    val animatedDeg by animateFloatAsState(
        targetValue = continuousDeg.toFloat(),
        animationSpec = tween(durationMillis = 320),
        label = "compassRotation"
    )

    Canvas(modifier = modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val r = this.size.minDimension / 2f - 4.dp.toPx()

        // Outer ring & dark instrument face
        drawCircle(color = colors.bg, radius = r, center = Offset(cx, cy))
        drawCircle(color = colors.border, radius = r, center = Offset(cx, cy), style = Stroke(width = 1.5.dp.toPx()))

        // Fixed lubber line at 12 o'clock
        drawLine(
            color = colors.accent,
            start = Offset(cx, cy - r - 2.dp.toPx()),
            end = Offset(cx, cy - r + 8.dp.toPx()),
            strokeWidth = 2.5.dp.toPx(),
            cap = StrokeCap.Round
        )

        // Rotating compass card
        rotate(degrees = -animatedDeg, pivot = Offset(cx, cy)) {
            for (deg in 0 until 360 step 10) {
                val isCardinal = deg % 90 == 0
                val isMajor = deg % 30 == 0
                val rad = Math.toRadians(deg - 90.0)
                val inner = r - when {
                    isCardinal -> 10.dp.toPx()
                    isMajor -> 7.dp.toPx()
                    else -> 4.dp.toPx()
                }
                val start = Offset(cx + (inner * cos(rad)).toFloat(), cy + (inner * sin(rad)).toFloat())
                val end = Offset(cx + ((r - 1.dp.toPx()) * cos(rad)).toFloat(), cy + ((r - 1.dp.toPx()) * sin(rad)).toFloat())
                drawLine(
                    color = if (deg == 0) colors.red else if (isMajor) colors.textPrimary.copy(alpha = 0.7f) else colors.border,
                    start = start,
                    end = end,
                    strokeWidth = if (isMajor) 1.5.dp.toPx() else 1.dp.toPx()
                )
            }

            // Cardinal letters
            textPaint.textSize = 10.dp.toPx()
            val labelR = r - 18.dp.toPx()
            for ((deg, lbl) in cardinals) {
                val rad = Math.toRadians(deg - 90.0)
                val lx = cx + (labelR * cos(rad)).toFloat()
                val ly = cy + (labelR * sin(rad)).toFloat() + 3.5.dp.toPx()
                textPaint.color = if (deg == 0) colors.red.toArgb() else colors.textMuted.toArgb()
                drawContext.canvas.nativeCanvas.drawText(lbl, lx, ly, textPaint)
            }

            // Destination Bearing Bug (amber triangle on rim)
            if (destBearingDeg != null && !destBearingDeg.isNaN()) {
                val bRad = Math.toRadians(destBearingDeg - 90.0)
                val tipX = cx + ((r - 2.dp.toPx()) * cos(bRad)).toFloat()
                val tipY = cy + ((r - 2.dp.toPx()) * sin(bRad)).toFloat()
                val baseR = r - 10.dp.toPx()
                val perp = bRad + Math.PI / 2.0
                val spread = 4.dp.toPx()
                val b1x = cx + (baseR * cos(bRad) + spread * cos(perp)).toFloat()
                val b1y = cy + (baseR * sin(bRad) + spread * sin(perp)).toFloat()
                val b2x = cx + (baseR * cos(bRad) - spread * cos(perp)).toFloat()
                val b2y = cy + (baseR * sin(bRad) - spread * sin(perp)).toFloat()
                bugPath.rewind()
                bugPath.apply {
                    moveTo(tipX, tipY)
                    lineTo(b1x, b1y)
                    lineTo(b2x, b2y)
                    close()
                }
                drawPath(bugPath, color = colors.amber)
            }
        }

        // Fixed aircraft silhouette in center
        val s = 1.05.dp.toPx()
        planePath.rewind()
        planePath.apply {
            moveTo(cx, cy - 11 * s)
            lineTo(cx + 2 * s, cy - 3 * s)
            lineTo(cx + 11 * s, cy + 2 * s)
            lineTo(cx + 11 * s, cy + 5 * s)
            lineTo(cx + 2 * s, cy + 3 * s)
            lineTo(cx + 2 * s, cy + 8 * s)
            lineTo(cx + 5 * s, cy + 11 * s)
            lineTo(cx + 5 * s, cy + 13 * s)
            lineTo(cx, cy + 11.5f * s)
            lineTo(cx - 5 * s, cy + 13 * s)
            lineTo(cx - 5 * s, cy + 11 * s)
            lineTo(cx - 2 * s, cy + 8 * s)
            lineTo(cx - 2 * s, cy + 3 * s)
            lineTo(cx - 11 * s, cy + 5 * s)
            lineTo(cx - 11 * s, cy + 2 * s)
            lineTo(cx - 2 * s, cy - 3 * s)
            close()
        }
        drawPath(planePath, color = colors.accent)
    }
}
