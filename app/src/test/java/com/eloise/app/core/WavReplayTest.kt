package com.eloise.app.core

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.model.PcmAudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class WavReplayTest {
    @Test fun streamedWavUsesAvailablePcmAtEofForAnUnknownDataLength() {
        val format=PcmAudioFormat(24000,1,16)
        val pcm=ByteArray(4800){(it%73).toByte()}
        val bytes=WavCodec.encodePcm16ToWavBytes(pcm,format)
        val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(4,-1);buffer.putInt(40,-1)
        val decoded=WavCodec.decodePcm16(bytes)
        assertEquals(format,decoded.format);assertArrayEquals(pcm,decoded.pcm)
        assertThrows(IllegalArgumentException::class.java){WavCodec.decodePcm16(bytes.copyOf(bytes.size-1))}
        buffer.putInt(16,-1)
        assertThrows(IllegalArgumentException::class.java){WavCodec.decodePcm16(bytes)}
    }
    @Test fun readsRealSampleRateAndSkipsMetadataChunks() {
        val format=PcmAudioFormat(24000,1,16)
        val pcm=ByteArray(4800){(it%123).toByte()}
        val original=WavCodec.encodePcm16ToWavBytes(pcm,format)
        val metadata=byteArrayOf(76,73,83,84,3,0,0,0,1,2,3,0)
        val extended=original.copyOfRange(0,36)+metadata+original.copyOfRange(36,original.size)
        ByteBuffer.wrap(extended).order(ByteOrder.LITTLE_ENDIAN).putInt(4,extended.size-8)
        val decoded=WavCodec.decodePcm16(extended)
        assertEquals(format,decoded.format);assertArrayEquals(pcm,decoded.pcm)
        assertThrows(IllegalArgumentException::class.java){WavCodec.decodePcm16(original.copyOf(original.size-1))}
        assertThrows(IllegalArgumentException::class.java){WavCodec.decodePcm16(ByteArray(44))}
    }
}
