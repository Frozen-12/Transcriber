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

/** Тёмная палитра в стиле настольной версии: глубокий синий фон, синий акцент, красная запись. */
object Palette {
    val bg = Color(0xFF0B1120)
    val bgTop = Color(0xFF111A2E)
    val panel = Color(0xFF141D30)
    val panel2 = Color(0xFF1C2740)
    val panel3 = Color(0xFF26334F)
    val border = Color(0xFF2A3854)
    val field = Color(0xFF6B7C9E)
    val fg = Color(0xFFF1F5FB)
    val muted = Color(0xFF9AA8C2)

    /** Акцент для иконок, ссылок и обводок на тёмном фоне. */
    val accent = Color(0xFF5B95FF)
    val accent2 = Color(0xFF8AB4FF)

    /** Заливка основных синих кнопок/чипов (белый текст даёт контраст ≥ 4.5:1). */
    val accentStrong = Color(0xFF2563EB)

    val green = Color(0xFF3DD68C)
    val onGreen = Color(0xFF05210F)
    val red = Color(0xFFF26A6E)

    /** Кнопка записи: белый текст на этом фоне даёт контраст ≥ 4.5:1. */
    val record = Color(0xFFD23A3F)
    val recordDark = Color(0xFFB22E33)
    val yellow = Color(0xFFF0B23E)
}

private val scheme = darkColorScheme(
    primary = Palette.accentStrong,
    onPrimary = Color.White,
    primaryContainer = Palette.panel3,
    onPrimaryContainer = Palette.fg,
    secondary = Palette.green,
    onSecondary = Palette.onGreen,
    tertiary = Palette.accent2,
    onTertiary = Palette.bg,
    background = Palette.bg,
    onBackground = Palette.fg,
    surface = Palette.panel,
    onSurface = Palette.fg,
    surfaceVariant = Palette.panel2,
    onSurfaceVariant = Palette.muted,
    outline = Palette.border,
    outlineVariant = Palette.border,
    error = Palette.red,
    onError = Color.White,
)

private val appTypography = Typography(
    displayLarge = TextStyle(fontSize = 54.sp, fontWeight = FontWeight.Bold, lineHeight = 60.sp, letterSpacing = (-0.5).sp),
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
