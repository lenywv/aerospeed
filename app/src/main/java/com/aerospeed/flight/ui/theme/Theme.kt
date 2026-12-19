package com.aerospeed.flight.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import com.aerospeed.flight.data.CockpitTheme

@Immutable
data class CockpitColors(
    val bg: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val border: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val green: Color,
    val amber: Color,
    val red: Color,
    val ocean: Color,
    val landFill: Color,
    val landStroke: Color,
    val lakeFill: Color,
    val borderLine: Color
)

val GlassCyanColors = CockpitColors(
    bg = Color(0xFF05080D),
    surface = Color(0xFF0B111B),
    surfaceAlt = Color(0xFF0F1826),
    border = Color(0xFF1A283D),
    textPrimary = Color(0xFFF1F5FA),
    textMuted = Color(0xFF7D90AA),
    accent = Color(0xFF00E5FF),
    accentSoft = Color(0x2200E5FF),
    green = Color(0xFF00E676),
    amber = Color(0xFFFFB700),
    red = Color(0xFFFF3B53),
    ocean = Color(0xFF050C17),
    landFill = Color(0xFF10253F),
    landStroke = Color(0xFF265A8F),
    lakeFill = Color(0xFF071324),
    borderLine = Color(0xFF29486D)
)

val NightRedColors = CockpitColors(
    bg = Color(0xFF000000),
    surface = Color(0xFF0D0405),
    surfaceAlt = Color(0xFF170709),
    border = Color(0xFF331014),
    textPrimary = Color(0xFFFF6E63),
    textMuted = Color(0xFF9E423B),
    accent = Color(0xFFFF3B30),
    accentSoft = Color(0x26FF3B30),
    green = Color(0xFFFF6B57),
    amber = Color(0xFFFF8F40),
    red = Color(0xFFFF2433),
    ocean = Color(0xFF050101),
    landFill = Color(0xFF1E080A),
    landStroke = Color(0xFF5C191F),
    lakeFill = Color(0xFF090203),
    borderLine = Color(0xFF471419)
)

val LocalCockpitColors = staticCompositionLocalOf { GlassCyanColors }

fun monoStyle(
    size: TextUnit,
    weight: FontWeight = FontWeight.Bold,
    color: Color = Color.Unspecified
) = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = size,
    fontWeight = weight,
    color = color,
    fontFeatureSettings = "tnum"
)

@Composable
fun AeroSpeedTheme(
    themeMode: CockpitTheme,
    content: @Composable () -> Unit
) {
    val palette = if (themeMode == CockpitTheme.NIGHT_RED) NightRedColors else GlassCyanColors
    val scheme = remember(palette) {
        darkColorScheme(
            primary = palette.accent,
            secondary = palette.green,
            tertiary = palette.amber,
            background = palette.bg,
            surface = palette.surface,
            surfaceVariant = palette.surfaceAlt,
            onBackground = palette.textPrimary,
            onSurface = palette.textPrimary,
            onPrimary = Color.Black,
            outline = palette.border
        )
    }
    CompositionLocalProvider(LocalCockpitColors provides palette) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
