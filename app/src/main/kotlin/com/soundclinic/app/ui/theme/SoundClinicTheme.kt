package com.soundclinic.app.ui.theme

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
 * Strict Swiss International Typographic Style color palette.
 * Pure white & neutral surfaces, high-contrast ink, 1px cool hairlines,
 * and Swiss Red (#E4002B) as the sole chromatic accent.
 */
object SwissColors {
    val White = Color(0xFFFFFFFF)
    val NeutralSurface = Color(0xFFF7F7F8)
    val Hairline = Color(0xFFD8D8DE)
    val Ink = Color(0xFF111111)
    val InkSecondary = Color(0xFF5A5A60)
    val InkMuted = Color(0xFF8E8E95)
    val SwissRed = Color(0xFFE4002B)
    val SwissRedTint = Color(0x14E4002B)
}

/**
 * Applies tabular numerals (`tnum`) to any TextStyle so indices, timings,
 * cent deviations, and BPM values stay strictly column-aligned.
 */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

private val SwissFontFamily = FontFamily.SansSerif

val SwissTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.6).sp,
        color = SwissColors.Ink
    ),
    headlineSmall = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.3).sp,
        color = SwissColors.Ink
    ),
    titleMedium = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.1).sp,
        color = SwissColors.Ink
    ),
    titleSmall = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
        color = SwissColors.Ink
    ),
    bodyMedium = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = SwissColors.Ink
    ),
    bodySmall = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        color = SwissColors.InkSecondary
    ),
    labelLarge = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp,
        color = SwissColors.Ink
    ),
    labelMedium = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
        color = SwissColors.InkSecondary
    ),
    labelSmall = TextStyle(
        fontFamily = SwissFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.3.sp,
        color = SwissColors.InkMuted
    )
)

private val SwissSharpShapes = Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp),
    extraLarge = RoundedCornerShape(0.dp)
)

private val SwissLightColorScheme = lightColorScheme(
    primary = SwissColors.SwissRed,
    onPrimary = SwissColors.White,
    primaryContainer = SwissColors.SwissRedTint,
    onPrimaryContainer = SwissColors.SwissRed,
    secondary = SwissColors.Ink,
    onSecondary = SwissColors.White,
    secondaryContainer = SwissColors.NeutralSurface,
    onSecondaryContainer = SwissColors.Ink,
    background = SwissColors.White,
    onBackground = SwissColors.Ink,
    surface = SwissColors.White,
    onSurface = SwissColors.Ink,
    surfaceVariant = SwissColors.NeutralSurface,
    onSurfaceVariant = SwissColors.InkSecondary,
    outline = SwissColors.Hairline,
    outlineVariant = SwissColors.Hairline,
    error = SwissColors.SwissRed,
    onError = SwissColors.White
)

@Composable
fun SoundClinicTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SwissLightColorScheme,
        typography = SwissTypography,
        shapes = SwissSharpShapes,
        content = content
    )
}
