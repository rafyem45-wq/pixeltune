package com.pixeltunes.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** App palette (names kept from the first version; values are the glass/modern look). */
object Pal {
    val Black = Color(0xFF000000)
    val Ink = Color(0xFF0A0F24)       // background base
    val Plum = Color(0xFF3A2C73)
    val Green = Color(0xFF1FB57A)
    val Brown = Color(0xFF8A5A44)
    val Gray = Color(0xFF4A4E6E)
    val Silver = Color(0xFFB9BCD6)    // secondary text
    val Cream = Color(0xFFF4F1FF)     // primary text
    val Red = Color(0xFFFF4D8D)       // main accent
    val Orange = Color(0xFFFFA24D)
    val Yellow = Color(0xFFFFD166)
    val Lime = Color(0xFF3DFFA0)
    val Blue = Color(0xFF4DA3FF)
    val Lavender = Color(0xFF8C8FB5)  // hints
    val Pink = Color(0xFFFF8FB8)
    val Peach = Color(0xFFFFC9B0)
    val Violet = Color(0xFF7C5CFF)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pal.Red,
            secondary = Pal.Blue,
            background = Pal.Ink,
            surface = Pal.Ink,
            onPrimary = Pal.Cream,
            onBackground = Pal.Cream,
            onSurface = Pal.Cream
        ),
        content = content
    )
}
