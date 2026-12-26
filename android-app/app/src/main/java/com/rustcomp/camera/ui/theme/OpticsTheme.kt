package com.rustcomp.camera.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * Precision Optics design tokens inspired by Leica LUX, Halide Mark II, and Hasselblad X2D.
 * Matte obsidian surfaces, 0.5.dp metallic hairlines, disciplined radii (8–12.dp), and
 * tabular monospaced numeric typography.
 */
object OpticsColors {
    val ObsidianBg = Color(0xFF060607)
    val DeckSurface = Color(0xFF101114)
    val CardSurface = Color(0xFF17191E)
    val ElevatedSurface = Color(0xFF1F2229)

    val HairlineBorder = Color(0x24FFFFFF)
    val HairlineSubtle = Color(0x14FFFFFF)
    val HairlineStrong = Color(0x3DFFFFFF)

    val LeicaRed = Color(0xFFE02E24)
    val TitaniumGold = Color(0xFFD8B26E)
    val OpticsMint = Color(0xFF4CD98C)

    val PorcelainWhite = Color(0xFFF4F5F7)
    val GraphiteText = Color(0xFF8A8F98)
    val DimText = Color(0xFF565B64)
}

fun tabularMonoStyle(
    fontSize: TextUnit = 11.sp,
    color: Color = OpticsColors.PorcelainWhite,
    fontWeight: FontWeight = FontWeight.Medium,
    letterSpacing: TextUnit = 0.2.sp,
): TextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = fontSize,
    color = color,
    fontWeight = fontWeight,
    letterSpacing = letterSpacing,
    fontFeatureSettings = "tnum",
)

val OpticsColorScheme = darkColorScheme(
    primary = OpticsColors.TitaniumGold,
    onPrimary = Color.Black,
    secondary = OpticsColors.OpticsMint,
    onSecondary = Color.Black,
    error = OpticsColors.LeicaRed,
    onError = OpticsColors.PorcelainWhite,
    background = OpticsColors.ObsidianBg,
    onBackground = OpticsColors.PorcelainWhite,
    surface = OpticsColors.DeckSurface,
    onSurface = OpticsColors.PorcelainWhite,
    surfaceVariant = OpticsColors.CardSurface,
    onSurfaceVariant = OpticsColors.GraphiteText,
    outline = OpticsColors.HairlineBorder,
    outlineVariant = OpticsColors.HairlineSubtle,
)
