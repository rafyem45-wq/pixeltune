package com.pixeltunes.player

/** Latest spectrum levels (0..1), low frequencies first. Written by SpectrumTap, read by the UI. */
object Spectrum {
    const val BARS = 24

    @Volatile
    var bars: FloatArray = FloatArray(BARS)
}
