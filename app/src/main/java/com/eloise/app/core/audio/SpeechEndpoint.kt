package com.eloise.app.core.audio

import kotlin.math.sqrt

/** Operates on 100 ms microphone frames. Time advances only when audio arrives. */
@kotlinx.serialization.Serializable
enum class TurnPatience(val label: String, val checkAfterMs: Int, val submitAfterMs: Int) {
    QUICK("敏捷", 600, 1500),
    NATURAL("自然", 900, 2500),
    PATIENT("耐心", 1800, 5000)
}

class SpeechEndpoint(val patience: TurnPatience = TurnPatience.NATURAL) {
    var speechMs = 0
        private set
    var silenceMs = 0
        private set
    var elapsedMs = 0
        private set
    private var noise = 0.0015

    fun accept(samples: FloatArray, speechDetected: Boolean? = null) {
        val duration = samples.size * 1000 / 16000
        elapsedMs += duration
        val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size.coerceAtLeast(1))
        val voiced = speechDetected ?: (rms > maxOf(0.007, noise * 3.0))
        if (voiced) {
            speechMs += duration
            silenceMs = 0
        } else {
            if (speechMs == 0) noise = noise * 0.95 + rms * 0.05
            silenceMs += duration
        }
    }

    fun shouldCheck() = speechMs >= 300 && silenceMs >= patience.checkAfterMs
    fun mustSubmit() = speechMs >= 300 && (silenceMs >= patience.submitAfterMs || elapsedMs >= 45000)
    // Smart Turn inference may finish after the speaker has resumed.
    fun canCommit() = shouldCheck() || mustSubmit()
}
