package com.pixeltunes.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pixeltunes.ui.theme.Pal
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.isActive

@Composable
fun CavaVisualizer(
    enabled: Boolean,
    isPlaying: Boolean,
    sessionId: Int,
    bars: Int,
    intensity: Float,
    modifier: Modifier = Modifier,
    positionMs: Long = 0L,
    durationMs: Long = 0L,
    refreshKey: Int = 0,
    low: Color = Pal.Lime,
    mid: Color = Pal.Blue,
    high: Color = Pal.Red
) {
    val safeBars = bars.coerceAtLeast(1)
    val current = remember(safeBars) { FloatArray(safeBars) }
    val peaks = remember(safeBars) { FloatArray(safeBars) }
    var tick by remember { mutableIntStateOf(0) }
    val latestPos by rememberUpdatedState(positionMs)
    val latestDur by rememberUpdatedState(durationMs)

    LaunchedEffect(enabled, isPlaying, safeBars, intensity, sessionId, refreshKey) {
        if (!enabled) {
            current.fill(0f)
            peaks.fill(0f)
            tick++
            return@LaunchedEffect
        }
        var lastNanos = 0L
        var lastAnchorPos = latestPos
        var anchorTime = 0.0
        val sessionSeed = ((sessionId.coerceAtLeast(0) % 97) * 0.13)

        while (isActive) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f
                else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now

                val pos = latestPos
                val dur = latestDur
                if (abs(pos - lastAnchorPos) > 900L) {
                    lastAnchorPos = pos
                    anchorTime = pos / 1000.0
                } else {
                    lastAnchorPos = pos
                    anchorTime = if (isPlaying) anchorTime + dt else pos / 1000.0
                }

                val t = if (pos > 0L) (pos / 1000.0) * 0.25 + anchorTime * 0.75 else now / 1_000_000_000.0
                val progress = if (dur > 0L) (pos.toDouble() / dur.toDouble()).coerceIn(0.0, 1.0) else 0.5
                val beatPulse = if (isPlaying) {
                    val pulse = 0.5 + 0.5 * sin(t * 2.0 * PI * 1.9 + sessionSeed)
                    0.72 + 0.28 * pulse * pulse
                } else {
                    0.0
                }
                val progressTilt = 0.85 + 0.25 * sin(progress * PI * 2.0)

                for (i in 0 until safeBars) {
                    val target = if (isPlaying) {
                        val normIdx = i.toDouble() / safeBars
                        val tilt = 1.05 - 0.35 * normIdx
                        val w1 = sin(t * 5.2 + i * 0.65 + sessionSeed)
                        val w2 = sin(t * 2.7 - i * 0.42 + sessionSeed * 0.7)
                        val w3 = cos(t * 9.4 + i * 1.15)
                        val raw = ((w1 * 0.5 + w2 * 0.32 + w3 * 0.18 + 1.0) * 0.5)
                        (raw * tilt * beatPulse * progressTilt * intensity).toFloat().coerceIn(0.04f, 1f)
                    } else {
                        0f
                    }
                    val cur = current[i]
                    val nextLevel = if (target > cur) {
                        cur + (target - cur) * (0.28f + intensity * 0.14f).coerceAtMost(0.75f)
                    } else {
                        (cur - dt * (0.85f + intensity * 0.45f)).coerceAtLeast(0f)
                    }
                    current[i] = nextLevel
                    peaks[i] = if (nextLevel >= peaks[i]) {
                        nextLevel
                    } else {
                        (peaks[i] - dt * 0.32f).coerceAtLeast(nextLevel)
                    }
                }
                tick++
            }
        }
    }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(74.dp)
            .pixelGlass(
                fill = Pal.GlassDark,
                border = Pal.RimBlue,
                rim = Pal.RimLight,
                thickness = 2.dp,
                shadow = true
            )
            .padding(4.dp)
    ) {
        tick
        val gap = 2.dp.toPx()
        val barWidth = ((size.width - gap * (safeBars - 1)) / safeBars).coerceAtLeast(1f)
        val gridRows = 3
        for (row in 1..gridRows) {
            val gy = size.height * (row.toFloat() / (gridRows + 1))
            drawRect(Pal.GridLine, topLeft = Offset(0f, gy), size = Size(size.width, 1.dp.toPx()))
        }
        val peakPx = 2.dp.toPx()
        for (i in 0 until safeBars) {
            val level = current[i].coerceIn(0f, 1f)
            val h = (level * size.height).coerceAtLeast(2.dp.toPx())
            val x = i * (barWidth + gap)
            val lowH = h / 3f
            val midH = h / 3f
            val highH = h - lowH - midH
            drawRect(low.copy(alpha = 0.88f), Offset(x, size.height - lowH), Size(barWidth, lowH))
            drawRect(mid.copy(alpha = 0.90f), Offset(x, size.height - lowH - midH), Size(barWidth, midH))
            drawRect(high.copy(alpha = 0.92f), Offset(x, size.height - h), Size(barWidth, highH))

            val peakLevel = peaks[i].coerceIn(0f, 1f)
            if (peakLevel > 0.05f) {
                val py = (size.height - peakLevel * size.height).coerceIn(0f, size.height - peakPx)
                drawRect(Pal.Cream, Offset(x, py), Size(barWidth, peakPx))
            }
        }
    }
}
