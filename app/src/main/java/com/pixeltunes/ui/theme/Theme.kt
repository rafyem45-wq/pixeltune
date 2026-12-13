package com.pixeltunes.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** PICO-8 palette: the only 16 colors used in the whole app. */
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
}

@Composable
fun PixelTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pal.Red,
            secondary = Pal.Blue,
            background = Pal.Ink,
            surface = Pal.Black,
            onPrimary = Pal.Cream,
            onBackground = Pal.Cream,
            onSurface = Pal.Cream
        ),
        content = content
    )
}
