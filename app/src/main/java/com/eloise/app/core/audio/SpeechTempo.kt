package com.eloise.app.core.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Pitch-preserving PCM tempo for services whose dialogue protocol has no numeric rate parameter. */
@androidx.annotation.OptIn(UnstableApi::class)
class SpeechTempo(speed:Float):java.io.Closeable {
    private val processor=if(kotlin.math.abs(speed-1f)<.001f)null else SonicAudioProcessor().apply {
        setSpeed(speed);setPitch(1f);configure(AudioProcessor.AudioFormat(24000,1,C.ENCODING_PCM_16BIT));flush()
    }
    fun push(bytes:ByteArray):ByteArray {
        val sonic=processor ?: return bytes
        val input=ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).apply{flip()}
        sonic.queueInput(input)
        return drain()
    }
    fun finish():ByteArray {processor?.queueEndOfStream();return drain()}
    private fun drain():ByteArray {
        val buffer=processor?.output ?: return ByteArray(0)
        return ByteArray(buffer.remaining()).also{buffer.get(it)}
    }
    override fun close(){processor?.reset()}
}
