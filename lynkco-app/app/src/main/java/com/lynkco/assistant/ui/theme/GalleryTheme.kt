package com.lynkco.assistant.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Apple pure-white gallery palette (4-step neutral + 1 global accent).
 */
object GalleryColors {
    val Background = Color(0xFFFFFFFF)
    val Surface = Color(0xFFF5F5F7)
    val SurfacePressed = Color(0xFFEAEAEF)
    val Border = Color(0x14111113)
    val BorderStrong = Color(0x29111113)
    val Ink = Color(0xFF111113)
    val InkSecondary = Color(0x8C111113)
    val InkTertiary = Color(0x57111113)
    val Accent = Color(0xFFE8521A)
    val AccentPressed = Color(0xFFCC4412)
    val AccentTint = Color(0x17E8521A)
    val Danger = Color(0xFFD93025)
    val DangerTint = Color(0x12D93025)
    val DangerBorder = Color(0x3DD93025)
    val Ok = Color(0xFF18794E)
}

/**
 * Restrained deceleration curve: cubic-bezier(0.22, 1, 0.36, 1).
 */
val RamsEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

val GalleryHorizontalPadding = 24.dp

fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

private val GalleryColorScheme = lightColorScheme(
    primary = GalleryColors.Accent,
    onPrimary = Color.White,
    primaryContainer = GalleryColors.AccentTint,
    onPrimaryContainer = GalleryColors.Accent,
    secondary = GalleryColors.Ink,
    onSecondary = Color.White,
    secondaryContainer = GalleryColors.Surface,
    onSecondaryContainer = GalleryColors.Ink,
    tertiary = GalleryColors.InkSecondary,
    onTertiary = Color.White,
    background = GalleryColors.Background,
    onBackground = GalleryColors.Ink,
    surface = GalleryColors.Background,
    onSurface = GalleryColors.Ink,
    surfaceVariant = GalleryColors.Surface,
    onSurfaceVariant = GalleryColors.InkSecondary,
    surfaceContainerLowest = GalleryColors.Background,
    surfaceContainerLow = GalleryColors.Surface,
    surfaceContainer = GalleryColors.Surface,
    surfaceContainerHigh = GalleryColors.Surface,
    surfaceContainerHighest = GalleryColors.SurfacePressed,
    outline = GalleryColors.BorderStrong,
    outlineVariant = GalleryColors.Border,
    error = GalleryColors.Danger,
    onError = Color.White,
    errorContainer = GalleryColors.DangerTint,
    onErrorContainer = GalleryColors.Danger,
)

private val GalleryTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 56.sp,
        lineHeight = 58.sp,
        letterSpacing = (-1.8).sp,
        fontFeatureSettings = "tnum",
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 48.sp,
        lineHeight = 50.sp,
        letterSpacing = (-1.5).sp,
        fontFeatureSettings = "tnum",
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.6).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.15).sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.5.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
    ),
)

private val GalleryShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun LynkCoGalleryTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GalleryColorScheme,
        typography = GalleryTypography,
        shapes = GalleryShapes,
        content = content,
    )
}
