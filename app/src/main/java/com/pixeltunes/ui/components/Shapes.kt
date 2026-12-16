package com.pixeltunes.ui.components

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Rectangle whose corners are cut in two pixel-art steps. */
class PixelShape(private val step: Dp = 3.dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val s = with(density) { step.toPx() }
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(2 * s, 0f)
            lineTo(w - 2 * s, 0f)
            lineTo(w - 2 * s, s)
            lineTo(w - s, s)
            lineTo(w - s, 2 * s)
            lineTo(w, 2 * s)
            lineTo(w, h - 2 * s)
            lineTo(w - s, h - 2 * s)
            lineTo(w - s, h - s)
            lineTo(w - 2 * s, h - s)
            lineTo(w - 2 * s, h)
            lineTo(2 * s, h)
            lineTo(2 * s, h - s)
            lineTo(s, h - s)
            lineTo(s, h - 2 * s)
            lineTo(0f, h - 2 * s)
            lineTo(0f, 2 * s)
            lineTo(s, 2 * s)
            lineTo(s, s)
            lineTo(2 * s, s)
            close()
        }
        return Outline.Generic(path)
    }
}
