package com.frozen12.transcriber.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Цвета как в настольной версии (тёмная OLED-тема). */
object Palette {
    val bg = Color(0xFF0F1524)
    val panel = Color(0xFF171F31)
    val panel2 = Color(0xFF212B40)
    val panel3 = Color(0xFF2A3550)
    val border = Color(0xFF2B3852)
    val field = Color(0xFF5A6B8C)
    val fg = Color(0xFFEDF2FA)
    val muted = Color(0xFF93A1BC)
    val accent = Color(0xFF4C8DFF)
    val accent2 = Color(0xFF7FABFF)
    val green = Color(0xFF2FBF62)
    val red = Color(0xFFEA6860)
    val yellow = Color(0xFFDFA233)
    val onGreen = Color(0xFF07180B)
}

private val scheme = darkColorScheme(
    primary = Palette.accent,
    onPrimary = Color.White,
    primaryContainer = Palette.panel2,
    onPrimaryContainer = Palette.fg,
    secondary = Palette.green,
    onSecondary = Palette.onGreen,
    background = Palette.bg,
    onBackground = Palette.fg,
    surface = Palette.panel,
    onSurface = Palette.fg,
    surfaceVariant = Palette.panel2,
    onSurfaceVariant = Palette.muted,
    outline = Palette.border,
    error = Palette.red,
    onError = Color.White,
)

@Composable
fun TranscriberTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
