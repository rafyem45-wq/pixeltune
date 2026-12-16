package com.pixeltunes.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.pixeltunes.player.Spectrum
import com.pixeltunes.ui.theme.Pal

/**
 * cava-style visualizer in a glass panel: bass in the middle, mirrored left/right and
 * top/bottom, bar heights snapped to pixel blocks.
 */
@Composable
fun CavaVisualizer(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    barsPerSide: Int = 24,
    color: Color = Pal.Pink
) {
    val shown = remember { FloatArray(Spectrum.BARS) }
    var tick by remember { mutableLongStateOf(0L) }
    val playing by rememberUpdatedState(isPlaying)

    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { tick = it }
            val src = Spectrum.bars
            for (i in shown.indices) {
                val target = if (playing) src[i] else 0f
                shown[i] = if (target > shown[i]) target else (shown[i] - 0.04f).coerceAtLeast(0f)
            }
        }
    }

    Box(
        modifier
            .glass(PixelShape(3.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Canvas(Modifier.fillMaxSize()) {
            @Suppress("UNUSED_VARIABLE")
            val redraw = tick // reading state makes the canvas redraw every frame
            val block = 4.dp.toPx()
            val n = barsPerSide
            val total = n * 2
            val gap = 2.dp.toPx()
            val bw = ((size.width - gap * (total - 1)) / total).coerceAtLeast(1f)
            val half = size.height / 2f
            val maxBlocks = (half / block).toInt().coerceAtLeast(1)
            for (side in 0..1) {
                for (i in 0 until n) {
                    val v = shown[(i * Spectrum.BARS / n).coerceAtMost(Spectrum.BARS - 1)]
                    val blocks = (v * maxBlocks).toInt().coerceIn(1, maxBlocks)
                    val x = (if (side == 0) (n - 1 - i) else (n + i)) * (bw + gap)
                    val h = blocks * block
                    val c = lerp(color, Pal.Blue, i.toFloat() / n)
                    drawRect(c, Offset(x, half - h), Size(bw, h * 2f))
                    drawRect(Pal.Peach, Offset(x, half - h), Size(bw, block))
                    drawRect(Pal.Peach, Offset(x, half + h - block), Size(bw, block))
                }
            }
        }
    }
}
