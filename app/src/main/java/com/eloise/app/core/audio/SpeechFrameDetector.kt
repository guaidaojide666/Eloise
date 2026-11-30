package com.eloise.app.core.audio

interface SpeechFrameDetector : AutoCloseable {
    val engine: String
    val fallbackReason: String? get() = null
    fun accept(samples: FloatArray, endpoint: SpeechEndpoint)
}

class RmsSpeechDetector(override val fallbackReason: String? = null) : SpeechFrameDetector {
    override val engine = "RMS"
    override fun accept(samples: FloatArray, endpoint: SpeechEndpoint) = endpoint.accept(samples)
    override fun close() = Unit
}

/** Buffers arbitrary microphone chunks into the exact 256-sample neural model window. */
class WindowSpeechDetector(private val probability: (FloatArray) -> Float, private val release: () -> Unit,
    private val windowSize: Int = 256) : SpeechFrameDetector {
    private val window = FloatArray(windowSize)
    private var filled = 0
    private var released = false
    private var closed = false
    override var engine = "TEN-VAD"
        private set
    override var fallbackReason: String? = null
        private set
    init { require(windowSize > 0 && windowSize % 16 == 0) }
    override fun accept(samples: FloatArray, endpoint: SpeechEndpoint) {
        check(!closed)
        if(engine == "RMS") { endpoint.accept(samples); return }
        var offset = 0
        while(offset < samples.size) {
            val count = minOf(windowSize - filled, samples.size - offset)
            samples.copyInto(window, filled, offset, offset + count); filled += count; offset += count
            if(filled == windowSize) {
                val value = try { probability(window).also { require(it.isFinite() && it in 0f..1f) } }
                catch(e: Exception) { fallBack(); null }
                catch(e: LinkageError) { fallBack(); null }
                endpoint.accept(window, value?.let { it >= .5f }); filled = 0
                if(engine == "RMS") {
                    if(offset < samples.size) endpoint.accept(samples.copyOfRange(offset, samples.size))
                    break
                }
            }
        }
    }
    private fun releaseOnce() { if(!released) { released = true; runCatching { release() } } }
    private fun fallBack() {
        engine = "RMS"; fallbackReason = "本地人声检测暂不可用，本轮已切换为基础音量检测。"; releaseOnce()
    }
    override fun close() { if(!closed) { closed = true; filled = 0; releaseOnce() } }
}
