package com.eloise.app.core.provider

import kotlin.math.*

/** Whisper Tiny log-mel frontend: 16 kHz, 400-point Hann STFT, hop 160, 80 Slaney bands. */
object WhisperFeatures {
    private const val FFT = 400
    private val hann = DoubleArray(FFT) { 0.5 - 0.5 * cos(2 * PI * it / FFT) }
    private val cosine = Array(201) { f -> DoubleArray(FFT) { cos(2 * PI * f * it / FFT) } }
    private val sine = Array(201) { f -> DoubleArray(FFT) { sin(2 * PI * f * it / FFT) } }
    private fun mel(hz: Double) = if (hz < 1000) hz / (200.0 / 3) else 15 + ln(hz / 1000) / (ln(6.4) / 27)
    private fun hz(mel: Double) = if (mel < 15) mel * (200.0 / 3) else 1000 * exp((mel - 15) * ln(6.4) / 27)
    private val edges = DoubleArray(82) { hz(it * mel(8000.0) / 81) }
    private val filters = Array(80) { band -> DoubleArray(201) { bin ->
        val f = bin * 40.0
        max(0.0, min((f - edges[band]) / (edges[band + 1] - edges[band]),
            (edges[band + 2] - f) / (edges[band + 2] - edges[band + 1]))) * 2 / (edges[band + 2] - edges[band])
    } }

    fun extract(samples: FloatArray): FloatArray {
        val audio = DoubleArray(128000)
        val count = minOf(samples.size, audio.size)
        for (i in 0 until count) audio[audio.size - count + i] = samples[samples.size - count + i].toDouble()
        val mean = audio.average()
        val scale = sqrt(audio.sumOf { (it - mean).pow(2) } / audio.size + 1e-7)
        for (i in audio.indices) audio[i] = (audio[i] - mean) / scale
        val output = FloatArray(80 * 800)
        val window = DoubleArray(FFT)
        val power = DoubleArray(201)
        var peak = -10f
        for (frame in 0 until 800) {
            for (i in 0 until FFT) {
                var pos = frame * 160 + i - 200
                if (pos < 0) pos = -pos
                if (pos >= audio.size) pos = 2 * audio.size - pos - 2
                window[i] = audio[pos] * hann[i]
            }
            for (bin in 0..200) {
                var real = 0.0
                var imaginary = 0.0
                for (i in 0 until FFT) {
                    real += window[i] * cosine[bin][i]
                    imaginary += window[i] * sine[bin][i]
                }
                power[bin] = real * real + imaginary * imaginary
            }
            for (band in 0 until 80) {
                var value = 0.0
                for (bin in 0..200) value += power[bin] * filters[band][bin]
                val logged = log10(max(value, 1e-10)).toFloat()
                output[band * 800 + frame] = logged
                peak = max(peak, logged)
            }
        }
        for (i in output.indices) output[i] = (max(output[i], peak - 8) + 4) / 4
        return output
    }
}
