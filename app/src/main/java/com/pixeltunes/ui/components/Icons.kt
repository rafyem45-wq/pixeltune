package com.pixeltunes.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pixeltunes.ui.theme.Pal

enum class Ic { Play, Pause, Next, Prev, Shuffle, Repeat, RepeatOne, Library, Search, Settings, Close, Note, Download, Check }

/** Small vector icons drawn on a Canvas (no icon-library dependency). */
@Composable
fun GlyphIcon(kind: Ic, modifier: Modifier = Modifier, tint: Color = Pal.Cream, size: Dp = 24.dp) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = w * 0.09f
        fun p(x: Float, y: Float) = Offset(x * w, y * h)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(tint, p(x1, y1), p(x2, y2), strokeWidth = sw, cap = StrokeCap.Square)
        fun tri(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            val path = Path().apply {
                moveTo(x1 * w, y1 * h)
                lineTo(x2 * w, y2 * h)
                lineTo(x3 * w, y3 * h)
                close()
            }
            drawPath(path, tint)
        }
        fun bar(x: Float, y: Float, bw: Float, bh: Float) =
            drawRoundRect(tint, p(x, y), Size(bw * w, bh * h), CornerRadius(bw * w / 2f))

        when (kind) {
            Ic.Play -> tri(0.30f, 0.18f, 0.82f, 0.50f, 0.30f, 0.82f)
            Ic.Pause -> {
                bar(0.24f, 0.18f, 0.18f, 0.64f)
                bar(0.58f, 0.18f, 0.18f, 0.64f)
            }
            Ic.Next -> {
                tri(0.18f, 0.20f, 0.66f, 0.50f, 0.18f, 0.80f)
                bar(0.70f, 0.20f, 0.12f, 0.60f)
            }
            Ic.Prev -> {
                tri(0.82f, 0.20f, 0.34f, 0.50f, 0.82f, 0.80f)
                bar(0.18f, 0.20f, 0.12f, 0.60f)
            }
            Ic.Shuffle -> {
                line(0.15f, 0.30f, 0.85f, 0.70f)
                line(0.15f, 0.70f, 0.85f, 0.30f)
                line(0.85f, 0.30f, 0.68f, 0.30f)
                line(0.85f, 0.30f, 0.85f, 0.47f)
                line(0.85f, 0.70f, 0.68f, 0.70f)
                line(0.85f, 0.70f, 0.85f, 0.53f)
            }
            Ic.Repeat, Ic.RepeatOne -> {
                drawRoundRect(
                    tint, p(0.14f, 0.28f), Size(0.72f * w, 0.44f * h),
                    CornerRadius(0.12f * w), style = Stroke(width = sw)
                )
                line(0.58f, 0.15f, 0.72f, 0.28f)
                line(0.58f, 0.41f, 0.72f, 0.28f)
                if (kind == Ic.RepeatOne) line(0.50f, 0.42f, 0.50f, 0.58f)
            }
            Ic.Library -> {
                line(0.20f, 0.28f, 0.80f, 0.28f)
                line(0.20f, 0.50f, 0.80f, 0.50f)
                line(0.20f, 0.72f, 0.58f, 0.72f)
            }
            Ic.Search -> {
                drawCircle(tint, 0.26f * w, p(0.43f, 0.43f), style = Stroke(width = sw))
                line(0.63f, 0.63f, 0.84f, 0.84f)
            }
            Ic.Settings -> {
                line(0.15f, 0.25f, 0.85f, 0.25f)
                line(0.15f, 0.50f, 0.85f, 0.50f)
                line(0.15f, 0.75f, 0.85f, 0.75f)
                drawCircle(tint, 0.08f * w, p(0.35f, 0.25f))
                drawCircle(tint, 0.08f * w, p(0.65f, 0.50f))
                drawCircle(tint, 0.08f * w, p(0.45f, 0.75f))
            }
            Ic.Close -> {
                line(0.25f, 0.25f, 0.75f, 0.75f)
                line(0.75f, 0.25f, 0.25f, 0.75f)
            }
            Ic.Note -> {
                line(0.62f, 0.22f, 0.62f, 0.68f)
                line(0.62f, 0.22f, 0.82f, 0.30f)
                drawCircle(tint, 0.13f * w, p(0.48f, 0.70f))
            }
            Ic.Download -> {
                line(0.50f, 0.16f, 0.50f, 0.64f)
                line(0.30f, 0.46f, 0.50f, 0.66f)
                line(0.70f, 0.46f, 0.50f, 0.66f)
                line(0.22f, 0.82f, 0.78f, 0.82f)
            }
            Ic.Check -> {
                line(0.20f, 0.52f, 0.42f, 0.74f)
                line(0.42f, 0.74f, 0.82f, 0.28f)
            }
        }
    }
}
