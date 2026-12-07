package com.flashdrop.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One set of colour tokens; [FdColors] serves the dark or the light one. */
class FdPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val elevated: Color,
    val border: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
)

/** Blueprint tokens: charcoal surfaces with a restrained violet accent. */
val DarkPalette = FdPalette(
    isDark = true,
    background = Color(0xFF101216),
    surface = Color(0xFF191D24),
    elevated = Color(0xFF232936),
    border = Color(0xFF2B3240),
    accent = Color(0xFFA78BFA),
    onAccent = Color(0xFF17112B),
    accentSoft = Color(0x29A78BFA),
    textPrimary = Color(0xFFF1F3F8),
    textSecondary = Color(0xFF969EAD),
    success = Color(0xFF4ADE80),
    warning = Color(0xFFFBBF24),
    error = Color(0xFFF87171),
)

/** The same roles on paper: darker accents and status colours keep text contrast at 4.5:1. */
val LightPalette = FdPalette(
    isDark = false,
    background = Color(0xFFF5F6FA),
    surface = Color(0xFFFFFFFF),
    elevated = Color(0xFFEDEFF5),
    border = Color(0xFFDCE0E8),
    accent = Color(0xFF6D28D9),
    onAccent = Color(0xFFFFFFFF),
    accentSoft = Color(0x1F6D28D9),
    textPrimary = Color(0xFF15171C),
    textSecondary = Color(0xFF596274),
    success = Color(0xFF15803D),
    warning = Color(0xFFB45309),
    error = Color(0xFFDC2626),
)

/**
 * Colour tokens of the current theme. Reads go through snapshot state, so every composable that
 * uses a token is redrawn when the theme changes.
 */
object FdColors {
    internal var palette by mutableStateOf(DarkPalette)

    val isDark: Boolean get() = palette.isDark
    val Background: Color get() = palette.background
    val Surface: Color get() = palette.surface
    val Elevated: Color get() = palette.elevated
    val Border: Color get() = palette.border
    val Accent: Color get() = palette.accent
    val OnAccent: Color get() = palette.onAccent
    val AccentSoft: Color get() = palette.accentSoft
    val TextPrimary: Color get() = palette.textPrimary
    val TextSecondary: Color get() = palette.textSecondary
    val Success: Color get() = palette.success
    val Warning: Color get() = palette.warning
    val Error: Color get() = palette.error
}

private fun schemeOf(p: FdPalette) = (if (p.isDark) darkColorScheme() else lightColorScheme()).copy(
    primary = p.accent,
    onPrimary = p.onAccent,
    primaryContainer = p.accentSoft,
    onPrimaryContainer = p.accent,
    secondary = p.accent,
    onSecondary = p.onAccent,
    background = p.background,
    onBackground = p.textPrimary,
    surface = p.surface,
    onSurface = p.textPrimary,
    surfaceVariant = p.elevated,
    onSurfaceVariant = p.textSecondary,
    surfaceContainer = p.surface,
    surfaceContainerHigh = p.elevated,
    surfaceContainerHighest = p.elevated,
    surfaceContainerLow = p.surface,
    surfaceContainerLowest = p.surface,
    outline = p.border,
    outlineVariant = p.border,
    error = p.error,
    onError = if (p.isDark) Color(0xFF2B0B0B) else Color.White,
)

private val darkScheme = schemeOf(DarkPalette)
private val lightScheme = schemeOf(LightPalette)

private val typography = Typography().let { base ->
    base.copy(
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyMedium = base.bodyMedium.copy(lineHeight = 20.sp),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.8.sp),
    )
}

private val shapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** FlashDrop was dark-first; the light palette uses the same roles. */
@Composable
fun FlashDropTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    // Set during composition so that this very pass already reads the right tokens.
    if (FdColors.palette !== palette) FdColors.palette = palette
    MaterialTheme(colorScheme = if (darkTheme) darkScheme else lightScheme, typography = typography, shapes = shapes, content = content)
}
