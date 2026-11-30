package com.eloise.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF444C58),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3E5EA),
    onPrimaryContainer = Color(0xFF262A32),
    secondary = Color(0xFF6C727C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5E6EA),
    onSecondaryContainer = Color(0xFF2D3038),
    background = Color(0xFFF3F3F2),
    surface = Color(0xFFFAFAF9),
    onSurface = Color(0xFF292C33),
    surfaceVariant = Color(0xFFE4E5E8),
    onSurfaceVariant = Color(0xFF60646D),
    outline = Color(0xFF858994),
    outlineVariant = Color(0xFFCDD0D6),
    surfaceContainerLowest = Color(0xFFFDFDFC),
    surfaceContainerLow = Color(0xFFF7F7F6),
    surfaceContainer = Color(0xFFF0F0F0),
    surfaceContainerHigh = Color(0xFFE9EAEC),
    surfaceContainerHighest = Color(0xFFE1E3E7),
    tertiary = Color(0xFF7D6C58),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEEE3CF),
    onTertiaryContainer = Color(0xFF3C3023)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFE0E2E8),
    onPrimary = Color(0xFF282B31),
    primaryContainer = Color(0xFF43464F),
    onPrimaryContainer = Color(0xFFEDEEF2),
    secondary = Color(0xFFC5C8D0),
    onSecondary = Color(0xFF2D3038),
    secondaryContainer = Color(0xFF454850),
    onSecondaryContainer = Color(0xFFF0F1F4),
    background = Color(0xFF17181C),
    surface = Color(0xFF292A2F),
    onSurface = Color(0xFFF4F4F2),
    surfaceVariant = Color(0xFF3A3C42),
    onSurfaceVariant = Color(0xFFC9CACF),
    outline = Color(0xFF91949E),
    outlineVariant = Color(0xFF51545E),
    surfaceContainerLowest = Color(0xFF141519),
    surfaceContainerLow = Color(0xFF202126),
    surfaceContainer = Color(0xFF2A2B31),
    surfaceContainerHigh = Color(0xFF33353C),
    surfaceContainerHighest = Color(0xFF3E4149),
    tertiary = Color(0xFFD5C5AA),
    onTertiary = Color(0xFF3C3023),
    tertiaryContainer = Color(0xFF4F4435),
    onTertiaryContainer = Color(0xFFEEE3CF)
)

@Composable
fun EloiseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = EloiseTypography,
        content = { ProvideTextStyle(EloiseTypography.bodyMedium,content=content) }
    )
}
