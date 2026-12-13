package com.pixeltunes.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pixeltunes.ui.theme.Pal
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.isActive

private class SpectrumAnalyzer {
    private var visualizer: Visualizer? = null

    @Volatile
    private var levels = FloatArray(0)

    fun start(sessionId: Int, bars: Int) {
        stop()
        levels = FloatArray(bars)
        if (sessionId <= 0 || bars <= 0) return
        try {
            val v = Visualizer(sessionId)
            val maxSize = Visualizer.getCaptureSizeRange().lastOrNull() ?: 1024
            v.captureSize = maxSize.coerceAtMost(1024)
            val status = v.setDataCaptureListener(
                object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int
                    ) {
                        val data = waveform ?: return
                        val out = levels.copyOf()
                        if (out.isEmpty()) return
                        val step = max(1, data.size / out.size)
                        for (i in out.indices) {
                            val start = i * step
                            val end = min(data.size, start + step)
                            var sum = 0.0
                            for (j in start until end) sum += abs(data[j].toInt())
                            out[i] = ((sum / max(1, end - start)) / 128.0).toFloat().coerceIn(0f, 1f)
                        }
                        levels = out
                    }

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int
                    ) {
                        val data = fft ?: return
                        val bins = data.size / 2
                        if (bins <= 1) return
                        val out = levels.copyOf()
                        if (out.isEmpty()) return
                        for (bar in out.indices) {
                            val frac = bar.toDouble() / out.size
                            val nextFrac = (bar + 1.0) / out.size
                            val lo = (2.0.pow(frac * 8.0)).toInt().coerceIn(1, bins - 1)
                            val hi = (2.0.pow(nextFrac * 8.0)).toInt().coerceIn(lo + 1, bins)
                            var mag = 0.0
                            for (b in lo until hi) {
                                val re = data[b * 2].toInt()
                                val im = data[b * 2 + 1].toInt()
                                mag = max(mag, hypot(re.toDouble(), im.toDouble()))
                            }
                            val db = 20.0 * log10(mag + 1.0)
                            out[bar] = ((db + 40.0) / 80.0).toFloat().coerceIn(0f, 1f)
                        }
                        levels = out
                    }
                },
                Visualizer.getMaxCaptureRate() / 2,
                true,
                true
            )
            if (status == Visualizer.SUCCESS) {
                v.enabled = true
                visualizer = v
            } else {
                try { v.release() } catch (e: Exception) { }
            }
        } catch (e: Exception) {
            stop()
        }
    }

    fun sample(): FloatArray = levels

    fun stop() {
        try {
            visualizer?.enabled = false
            visualizer?.release()
        } catch (e: Exception) {
        }
        visualizer = null
        levels = FloatArray(0)
    }
}

@Composable
fun CavaVisualizer(
    enabled: Boolean,
    isPlaying: Boolean,
    sessionId: Int,
    bars: Int,
    intensity: Float,
    modifier: Modifier = Modifier,
    refreshKey: Int = 0,
    low: Color = Pal.Lime,
    mid: Color = Pal.Blue,
    high: Color = Pal.Red
) {
    val ctx = LocalContext.current
    val hasPermission = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    val analyzer = remember { SpectrumAnalyzer() }
    val current = remember(bars) { FloatArray(bars) }
    val targets = remember(bars) { FloatArray(bars) }
    var tick by remember { mutableIntStateOf(0) }

    DisposableEffect(enabled, sessionId, bars, hasPermission, refreshKey) {
        if (enabled && hasPermission && sessionId > 0) {
            analyzer.start(sessionId, bars)
        } else {
            analyzer.stop()
        }
        onDispose { analyzer.stop() }
    }

    LaunchedEffect(enabled, isPlaying, bars, intensity) {
        if (!enabled) {
            current.fill(0f)
            tick++
            return@LaunchedEffect
        }
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                last = now
                val raw = analyzer.sample()
                val t = now / 1_000_000_000.0
                for (i in 0 until bars) {
                    val synthetic = if (isPlaying) {
                        val a = sin(t * 5.0 + i * 0.7)
                        val b = sin(t * 2.3 + i * 1.9)
                        val c = sin(t * 11.0 + i * 0.31)
                        val wave = (a + b * 0.5 + c * 0.25 + 1.75) / 3.5
                        (wave * (0.65 + 0.35 * sin(i * 0.4))).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    val measured = raw.getOrNull(i) ?: 0f
                    val target = ((if (measured > 0.02f) measured else synthetic * 0.75f) * intensity)
                        .coerceIn(0f, 1f)
                    targets[i] = target
                    val cur = current[i]
                    current[i] = if (target > cur) {
                        cur + (target - cur) * (0.30f + intensity * 0.15f)
                    } else {
                        (cur - dt * (0.7f + intensity * 0.5f)).coerceAtLeast(0f)
                    }
                }
                tick++
            }
        }
    }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(72.dp)
    ) {
        tick
        val gap = 2.dp.toPx()
        val frame = 2.dp.toPx()
        val barWidth = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(1f)
        drawRect(Pal.Black, topLeft = Offset.Zero, size = size)
        for (i in 0 until bars) {
            val level = current[i].coerceIn(0f, 1f)
            val h = (level * (size.height - frame * 2)).coerceAtLeast(2.dp.toPx())
            val x = i * (barWidth + gap)
            val lowH = h / 3f
            val midH = h / 3f
            val highH = h - lowH - midH
            drawRect(low, Offset(x, size.height - lowH), Size(barWidth, lowH))
            drawRect(mid, Offset(x, size.height - lowH - midH), Size(barWidth, midH))
            drawRect(high, Offset(x, size.height - h), Size(barWidth, highH))
        }
    }
}
