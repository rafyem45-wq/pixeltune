package com.pixeltunes.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val N = 1024

/**
 * Pass-through audio processor: audio goes out unchanged, while a copy of the
 * samples is analysed with an FFT to feed the cava-style visualizer.
 * No microphone / RECORD_AUDIO permission needed.
 */
class SpectrumTap : BaseAudioProcessor() {
    private var channels = 2
    private var sampleRate = 44100
    private val ring = FloatArray(N)
    private var pos = 0
    private var filled = 0
    private var hop = 0
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / (N - 1))).toFloat() }
    private val smooth = FloatArray(Spectrum.BARS)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET // inactive, audio untouched
        }
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        sampleRate = inputAudioFormat.sampleRate
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val tap = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = tap.remaining() / channels
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += tap.get().toFloat()
            ring[pos] = sum / channels / 32768f
            pos = (pos + 1) % N
            if (filled < N) filled++
        }
        hop += frames
        if (hop >= N && filled == N) {
            hop = 0
            compute()
        }

        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    private fun compute() {
        for (i in 0 until N) {
            re[i] = ring[(pos + i) % N] * window[i]
            im[i] = 0f
        }
        fft()
        val out = FloatArray(Spectrum.BARS)
        val binHz = sampleRate.toFloat() / N
        val minF = 50f
        val maxF = min(12000f, sampleRate / 2f - 100f)
        for (b in 0 until Spectrum.BARS) {
            val f0 = minF * (maxF / minF).pow(b.toFloat() / Spectrum.BARS)
            val f1 = minF * (maxF / minF).pow((b + 1f) / Spectrum.BARS)
            val k0 = (f0 / binHz).toInt().coerceIn(1, N / 2 - 1)
            val k1 = max(k0, (f1 / binHz).toInt()).coerceAtMost(N / 2 - 1)
            var peak = 0f
            for (k in k0..k1) {
                val m = sqrt(re[k] * re[k] + im[k] * im[k])
                if (m > peak) peak = m
            }
            val amp = peak / (N / 4f)
            val db = 20f * log10(amp + 1e-6f)
            val lvl = ((db + 70f) / 60f).coerceIn(0f, 1f)
            val prev = smooth[b]
            smooth[b] = if (lvl > prev) lvl else (prev - 0.05f).coerceAtLeast(lvl)
            out[b] = smooth[b]
        }
        Spectrum.bars = out
    }

    private fun fft() {
        var j = 0
        for (i in 1 until N) {
            var bit = N shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= N) {
            val ang = -2.0 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < N) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val xr = (re[b] * cr - im[b] * ci).toFloat()
                    val xi = (re[b] * ci + im[b] * cr).toFloat()
                    re[b] = re[a] - xr
                    im[b] = im[a] - xi
                    re[a] = re[a] + xr
                    im[a] = im[a] + xi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
