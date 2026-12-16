package com.pixeltunes.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** PICO-8 palette + calibrated pixel-glass translucent surface and rim tokens. */
object Pal {
    val Black = Color(0xFF000000)
    val Ink = Color(0xFF1D2B53)
    val Plum = Color(0xFF7E2553)
    val Green = Color(0xFF008751)
    val Brown = Color(0xFFAB5236)
    val Gray = Color(0xFF5F574F)
    val Silver = Color(0xFFC2C3C7)
    val Cream = Color(0xFFFFF1E8)
    val Red = Color(0xFFFF004D)
    val Orange = Color(0xFFFFA300)
    val Yellow = Color(0xFFFFEC27)
    val Lime = Color(0xFF00E436)
    val Blue = Color(0xFF29ADFF)
    val Lavender = Color(0xFF83769C)
    val Pink = Color(0xFFFF77A8)
    val Peach = Color(0xFFFFCCAA)

    // Pixel-glass depth, translucent layers, crisp 1dp rims, and high-contrast text
    val Void = Color(0xFF090E1D)
    val InkDeep = Color(0xFF121B36)
    val GlassDark = Color(0xD40D1428)
    val GlassMid = Color(0xB8172242)
    val GlassTint = Color(0x9E21315B)
    val GlassPlum = Color(0x993E173B)
    val RimLight = Color(0x47FFF1E8)
    val RimStrong = Color(0x8FFFF1E8)
    val RimBlue = Color(0x7A29ADFF)
    val RimYellow = Color(0x8AFFEC27)
    val RimGreen = Color(0x7A00E436)
    val RimRed = Color(0x8AFF004D)
    val ShadowDepth = Color(0x78000000)
    val GridLine = Color(0x16FFF1E8)
    val TextDim = Color(0xFFD7D7E0)
}

@Composable
fun PixelTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pal.Red,
            secondary = Pal.Blue,
            background = Pal.Void,
            surface = Pal.GlassDark,
            onPrimary = Pal.Cream,
            onBackground = Pal.Cream,
            onSurface = Pal.Cream
        ),
        content = content
    )
}
