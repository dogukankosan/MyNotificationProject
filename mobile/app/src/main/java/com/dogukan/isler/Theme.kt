package com.dogukan.isler

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF3949D6), onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E3FF), onPrimaryContainer = Color(0xFF0B1470),
    secondaryContainer = Color(0xFFE4E6F5), onSecondaryContainer = Color(0xFF262B47),
    background = Color(0xFFF5F6FB), onBackground = Color(0xFF191B24),
    surface = Color(0xFFF5F6FB), onSurface = Color(0xFF191B24),
    surfaceVariant = Color(0xFFE6E8F2), onSurfaceVariant = Color(0xFF555A6E),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFECEEF7), surfaceContainerHighest = Color(0xFFE4E6F2),
    outline = Color(0xFF7A7F95), outlineVariant = Color(0xFFD5D8E6),
    error = Color(0xFFC4283A), onError = Color.White, errorContainer = Color(0xFFFFE0E2), onErrorContainer = Color(0xFF6B0714),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFAEB8FF), onPrimary = Color(0xFF101C8C),
    primaryContainer = Color(0xFF2B379F), onPrimaryContainer = Color(0xFFE0E3FF),
    secondaryContainer = Color(0xFF33384F), onSecondaryContainer = Color(0xFFDFE2F6),
    background = Color(0xFF101118), onBackground = Color(0xFFE6E7F0),
    surface = Color(0xFF101118), onSurface = Color(0xFFE6E7F0),
    surfaceVariant = Color(0xFF2B2E3B), onSurfaceVariant = Color(0xFFB4B8CB),
    surfaceContainerLowest = Color(0xFF0B0C12), surfaceContainerLow = Color(0xFF181A23), surfaceContainer = Color(0xFF1C1E28),
    surfaceContainerHigh = Color(0xFF252834), surfaceContainerHighest = Color(0xFF2F3240),
    outline = Color(0xFF8C91A6), outlineVariant = Color(0xFF3A3E4F),
    error = Color(0xFFFFB3B6), onError = Color(0xFF680013), errorContainer = Color(0xFF7D1523), onErrorContainer = Color(0xFFFFDADB),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(if (isSystemInDarkTheme()) Dark else Light, content = content)
