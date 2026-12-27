package com.rudra.radio.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import com.rudra.radio.R

object RudraColors {
    val Obsidian = Color(0xFF060A12)
    val ObsidianDeep = Color(0xFF04070D)
    val GlassSurface = Color(0xCC0E1626)
    val GlassSurfaceStrong = Color(0xEB111C2F)
    val GlassHairline = Color(0x26FFFFFF)
    val GlassFocusFill = Color(0xFF1A283D)

    val CyanMint = Color(0xFF48F0C8)
    val CyanMintSoft = Color(0x2E48F0C8)
    val AmberLive = Color(0xFFF59E0B)
    val AmberSoft = Color(0x2BF59E0B)
    val SkyAccent = Color(0xFF38BDF8)

    val Ink = Color(0xFFF4F9FF)
    val InkMuted = Color(0xFF9EB3C9)
    val InkDim = Color(0xFF6A8099)
    val Danger = Color(0xFFFF6B81)
}

object RudraMotion {
    // Shared custom ease-out curves for TV D-pad & sheet polish.
    val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val EaseDrawer = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    const val FOCUS_MS = 130
    const val SHEET_MS = 260
    const val BACKDROP_MS = 380
}

val OutfitFamily = FontFamily(
    Font(R.font.outfit_regular, FontWeight.Normal),
    Font(R.font.outfit_regular, FontWeight.Medium),
)

val JakartaFamily = FontFamily(
    Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans_semibold, FontWeight.Bold),
)

val JetBrainsMonoFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
)

@OptIn(ExperimentalTvMaterial3Api::class)
private val RudraTvColorScheme = darkColorScheme(
    primary = RudraColors.CyanMint,
    onPrimary = Color(0xFF04151C),
    primaryContainer = RudraColors.CyanMintSoft,
    onPrimaryContainer = RudraColors.Ink,
    secondary = RudraColors.AmberLive,
    onSecondary = Color(0xFF1F1200),
    background = RudraColors.Obsidian,
    onBackground = RudraColors.Ink,
    surface = RudraColors.GlassSurface,
    onSurface = RudraColors.Ink,
    surfaceVariant = RudraColors.GlassFocusFill,
    onSurfaceVariant = RudraColors.InkMuted,
    error = RudraColors.Danger,
    border = RudraColors.GlassHairline,
)

@OptIn(ExperimentalTvMaterial3Api::class)
private val RudraTvTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = JakartaFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.025).em,
    ),
    headlineMedium = TextStyle(
        fontFamily = JakartaFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.02).em,
    ),
    titleMedium = TextStyle(
        fontFamily = JakartaFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = OutfitFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = JetBrainsMonoFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
    ),
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun RudraRadioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RudraTvColorScheme,
        typography = RudraTvTypography,
        content = content,
    )
}
