package com.aerospeed.flight.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.ProfileSample
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun ProfileSparkline(
    samples: List<ProfileSample>,
    modifier: Modifier = Modifier
) {
    val colors = LocalCockpitColors.current

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
    ) {
        val w = size.width
        val h = size.height
        val pad = 8.dp.toPx()

        drawRect(color = colors.bg)

        // Subtle horizontal reference grid
        for (i in 1..3) {
            val y = (h / 4f) * i
            drawLine(
                color = colors.border.copy(alpha = 0.55f),
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 1.dp.toPx()
            )
        }

        if (samples.size < 2) {
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                textAlign = android.graphics.Paint.Align.CENTER
                textSize = 11.dp.toPx()
                color = colors.textMuted.toArgb()
                typeface = android.graphics.Typeface.MONOSPACE
            }
            drawContext.canvas.nativeCanvas.drawText(
                "Altitude & speed profile appears once moving",
                w / 2f,
                h / 2f + 4.dp.toPx(),
                paint
            )
            return@Canvas
        }

        var maxAlt = 1000.0
        var maxSpd = 50.0
        for (s in samples) {
            if (s.altM > maxAlt) maxAlt = s.altM
            if (s.speedMs > maxSpd) maxSpd = s.speedMs
        }

        val altPath = Path()
        val altFill = Path()
        val spdPath = Path()

        for (i in samples.indices) {
            val x = pad + (i.toFloat() / (samples.size - 1)) * (w - pad * 2)
            val altY = h - pad - ((max(0.0, samples[i].altM) / maxAlt).toFloat()) * (h - pad * 2)
            val spdY = h - pad - ((max(0.0, samples[i].speedMs) / maxSpd).toFloat()) * (h - pad * 2)
            if (i == 0) {
                altPath.moveTo(x, altY)
                altFill.moveTo(x, h - pad)
                altFill.lineTo(x, altY)
                spdPath.moveTo(x, spdY)
            } else {
                altPath.lineTo(x, altY)
                altFill.lineTo(x, altY)
                spdPath.lineTo(x, spdY)
            }
        }
        altFill.lineTo(w - pad, h - pad)
        altFill.close()

        drawPath(altFill, color = colors.accent.copy(alpha = 0.14f))
        drawPath(altPath, color = colors.accent, style = Stroke(width = 2.dp.toPx()))
        drawPath(spdPath, color = colors.green, style = Stroke(width = 1.6.dp.toPx()))

        // Peak labels
        val lblPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 9.dp.toPx()
            typeface = android.graphics.Typeface.MONOSPACE
            isFakeBoldText = true
        }
        lblPaint.color = colors.accent.toArgb()
        lblPaint.textAlign = android.graphics.Paint.Align.LEFT
        drawContext.canvas.nativeCanvas.drawText(
            "MAX ${(maxAlt * AviationMath.FT_PER_M).roundToInt()} FT",
            pad,
            13.dp.toPx(),
            lblPaint
        )
        lblPaint.color = colors.green.toArgb()
        lblPaint.textAlign = android.graphics.Paint.Align.RIGHT
        drawContext.canvas.nativeCanvas.drawText(
            "MAX ${(maxSpd * AviationMath.KTS_PER_MS).roundToInt()} KTS",
            w - pad,
            13.dp.toPx(),
            lblPaint
        )
    }
}
