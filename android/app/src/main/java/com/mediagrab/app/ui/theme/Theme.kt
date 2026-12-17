package com.mediagrab.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val BrandBlue = Color(0xFF0B5FFF)
private val BrandBlueDark = Color(0xFF4C8DFF)

private val LightColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    secondary = BrandBlue,
    tertiary = Color(0xFF00696D),
    error = Color(0xFFBA1A1A),
    surface = Color(0xFFFBFDFF),
    background = Color(0xFFF6F8FC),
)

private val DarkColors = darkColorScheme(
    primary = BrandBlueDark,
    onPrimary = Color(0xFF001A43),
    primaryContainer = Color(0xFF0040A6),
    secondary = BrandBlueDark,
    tertiary = Color(0xFF4CDADF),
    error = Color(0xFFFFB4A8),
    surface = Color(0xFF10141B),
    background = Color(0xFF0B0F16),
)

@Composable
fun MediaGrabTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = Typography(),
        content = content,
    )
}
