package com.aerospeed.flight.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerospeed.flight.data.AltUnit
import com.aerospeed.flight.data.AviationMath
import com.aerospeed.flight.data.ProfileSample
import com.aerospeed.flight.data.SpeedUnit
import com.aerospeed.flight.ui.theme.LocalCockpitColors
import com.aerospeed.flight.ui.theme.monoStyle
import kotlin.math.max

@Composable
fun ProfileSparkline(
    samples: List<ProfileSample>,
    modifier: Modifier = Modifier,
    altUnit: AltUnit = AltUnit.FT,
    speedUnit: SpeedUnit = SpeedUnit.KTS,
    emptyMessage: String = "Altitude & speed profile appears once GPS locks"
) {
    val colors = LocalCockpitColors.current
    val lblPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            typeface = android.graphics.Typeface.MONOSPACE
            isFakeBoldText = true
        }
    }
    val altPath = remember { Path() }
    val altFill = remember { Path() }
    val spdPath = remember { Path() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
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
                return@Canvas
            }

        var actualMaxAltM = 0.0
        var actualMaxSpdMs = 0.0
        for (s in samples) {
            if (s.altM.isFinite() && s.altM > actualMaxAltM) actualMaxAltM = s.altM
            if (s.speedMs.isFinite() && s.speedMs > actualMaxSpdMs) actualMaxSpdMs = s.speedMs
        }
        val axisMaxAlt = max(300.0, actualMaxAltM)
        val axisMaxSpd = max(25.0, actualMaxSpdMs)

        altPath.rewind()
        altFill.rewind()
        spdPath.rewind()

        for (i in samples.indices) {
            val x = pad + (i.toFloat() / (samples.size - 1)) * (w - pad * 2)
            val altSample = if (samples[i].altM.isFinite()) samples[i].altM else 0.0
            val spdSample = if (samples[i].speedMs.isFinite()) samples[i].speedMs else 0.0
            val altY = h - pad - ((max(0.0, altSample) / axisMaxAlt).toFloat()) * (h - pad * 2)
            val spdY = h - pad - ((max(0.0, spdSample) / axisMaxSpd).toFloat()) * (h - pad * 2)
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

        // Peak labels reflect true recorded peaks, never the axis minimum floor
        val (peakAltVal, peakAltUnit) = AviationMath.formatAltitude(actualMaxAltM, altUnit, hasAltitude = true)
        val peakAltLabel = if (peakAltUnit.isEmpty()) "MAX $peakAltVal" else "MAX $peakAltVal $peakAltUnit"
        val peakSpdVal = AviationMath.formatSpeed(actualMaxSpdMs, speedUnit, actualMaxAltM)
        val peakSpdLabel = "MAX $peakSpdVal ${speedUnit.label}"

        lblPaint.textSize = 9.dp.toPx()
        lblPaint.color = colors.accent.toArgb()
        lblPaint.textAlign = android.graphics.Paint.Align.LEFT
        drawContext.canvas.nativeCanvas.drawText(
            peakAltLabel,
            pad,
            13.dp.toPx(),
            lblPaint
        )
        lblPaint.color = colors.green.toArgb()
        lblPaint.textAlign = android.graphics.Paint.Align.RIGHT
        drawContext.canvas.nativeCanvas.drawText(
            peakSpdLabel,
            w - pad,
            13.dp.toPx(),
            lblPaint
        )
        }
        if (samples.size < 2) {
            Text(
                text = emptyMessage,
                style = monoStyle(11.sp, FontWeight.Normal, colors.textMuted),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
    }
}
