package com.frozen12.transcriber.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Тёмные поверхности, сиреневый акцент и отдельный цвет микрофона. */
object Palette {
    val bg = Color(0xFF0D0E14)
    val nav = Color(0xFF14151E)
    val panel = Color(0xFF1B1C27)
    val panel2 = Color(0xFF262837)
    val panel3 = Color(0xFF393354)
    val border = Color(0xFF333542)
    val field = Color(0xFF888BA2)
    val fg = Color(0xFFF6F5FF)
    val muted = Color(0xFFAFB1C5)
    val accent = Color(0xFFB4A3FF)
    val accent2 = Color(0xFFC6BBFF)
    val accentStrong = Color(0xFF7051D6)
    val onAccent = Color(0xFF211643)
    val green = Color(0xFF76E1C1)
    val red = Color(0xFFFF9198)
    val record = Color(0xFFC6314E)
    val micTop = Color(0xFFFF927F)
    val micBottom = Color(0xFFFF526F)
    val micInk = Color(0xFF370F20)
    val yellow = Color(0xFFFFCD86)
}

private val scheme = darkColorScheme(
    primary = Palette.accent,
    onPrimary = Palette.onAccent,
    primaryContainer = Palette.panel3,
    onPrimaryContainer = Palette.fg,
    secondary = Palette.green,
    onSecondary = Palette.bg,
    tertiary = Palette.accent2,
    onTertiary = Palette.bg,
    background = Palette.bg,
    onBackground = Palette.fg,
    surface = Palette.panel,
    onSurface = Palette.fg,
    surfaceVariant = Palette.panel2,
    onSurfaceVariant = Palette.muted,
    surfaceContainer = Palette.panel2,
    surfaceContainerHigh = Palette.panel2,
    surfaceContainerHighest = Palette.panel3,
    outline = Palette.field,
    outlineVariant = Palette.border,
    error = Palette.red,
    onError = Palette.micInk,
)

private val appTypography = Typography(
    displayLarge = TextStyle(fontSize = 56.sp, fontWeight = FontWeight.Medium, lineHeight = 64.sp, letterSpacing = (-1).sp, fontFeatureSettings = "tnum"),
    headlineLarge = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 36.sp, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontSize = 25.sp, fontWeight = FontWeight.Bold, lineHeight = 31.sp, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 21.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Normal, lineHeight = 27.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal, lineHeight = 19.sp),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp),
    labelSmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
)

private val appShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun TranscriberTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        typography = appTypography,
        shapes = appShapes,
        content = content,
    )
}
