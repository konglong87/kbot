package com.konglong.kbot.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// 暖纸色打底，珊瑚红做主色，深青做辅色：不是常见的蓝紫，看着像一本手账。
private val LightColors = lightColorScheme(
    primary = Color(0xFFD9502F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBD0),
    onPrimaryContainer = Color(0xFF3B0A00),
    secondary = Color(0xFF2F6F73),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCDEBEC),
    onSecondaryContainer = Color(0xFF00262A),
    tertiary = Color(0xFF8A6A00),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE9A8),
    onTertiaryContainer = Color(0xFF2A1F00),
    background = Color(0xFFFBF6EF),
    onBackground = Color(0xFF211B16),
    surface = Color(0xFFFBF6EF),
    onSurface = Color(0xFF211B16),
    surfaceVariant = Color(0xFFF0E4D8),
    onSurfaceVariant = Color(0xFF51453B),
    outline = Color(0xFF84756A),
    outlineVariant = Color(0xFFD6C7BB),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6EEE4),
    surfaceContainer = Color(0xFFF1E8DC),
    surfaceContainerHigh = Color(0xFFEBE1D4),
    surfaceContainerHighest = Color(0xFFE5DACD),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF8F70),
    onPrimary = Color(0xFF4A1300),
    primaryContainer = Color(0xFF7A2A12),
    onPrimaryContainer = Color(0xFFFFDBD0),
    secondary = Color(0xFF86D3D8),
    onSecondary = Color(0xFF00363A),
    secondaryContainer = Color(0xFF1B4F53),
    onSecondaryContainer = Color(0xFFCDEBEC),
    tertiary = Color(0xFFE9C349),
    onTertiary = Color(0xFF3F2E00),
    tertiaryContainer = Color(0xFF5E4A00),
    onTertiaryContainer = Color(0xFFFFE9A8),
    background = Color(0xFF16130F),
    onBackground = Color(0xFFEBE1D9),
    surface = Color(0xFF16130F),
    onSurface = Color(0xFFEBE1D9),
    surfaceVariant = Color(0xFF3A322B),
    onSurfaceVariant = Color(0xFFD6C7BB),
    outline = Color(0xFF9E8F83),
    outlineVariant = Color(0xFF51453B),
    surfaceContainerLowest = Color(0xFF110E0B),
    surfaceContainerLow = Color(0xFF1E1A16),
    surfaceContainer = Color(0xFF231F1A),
    surfaceContainerHigh = Color(0xFF2D2822),
    surfaceContainerHighest = Color(0xFF38332D),
)

private val KbotShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** 全局主题：亮/暗两套，跟随系统。 */
@Composable
fun KbotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        shapes = KbotShapes,
        content = content,
    )
}
