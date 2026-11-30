package com.eloise.app.core.audio

import com.eloise.app.core.model.PcmAudioFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Pure-JVM RIFF/WAVE helper for 16-bit PCM audio files.
 */
object WavCodec {
    private const val WAV_HEADER_SIZE = 44
    data class Decoded(val format:PcmAudioFormat,val pcm:ByteArray)
    fun decodePcm16(bytes:ByteArray):Decoded {
        require(bytes.size>=44 && String(bytes,0,4)=="RIFF" && String(bytes,8,4)=="WAVE"){"不是有效的 WAV 录音"}
        val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset=12
        var format:PcmAudioFormat?=null
        var data:ByteArray?=null
        while(offset+8<=bytes.size) {
            val id=String(bytes,offset,4)
            val declared=buffer.getInt(offset+4).toLong() and 0xFFFF_FFFFL
            // Streamed WAV responses can leave the final data chunk length unknown until EOF.
            val length=if(id=="data" && declared==0xFFFF_FFFFL)bytes.size-offset-8 else {
                require(declared<=Int.MAX_VALUE && offset.toLong()+8+declared<=bytes.size){"WAV 数据不完整"}
                declared.toInt()
            }
            when(id) {
                "fmt " -> {
                    require(length>=16 && buffer.getShort(offset+8).toInt()==1){"仅支持 PCM WAV"}
                    format=PcmAudioFormat(buffer.getInt(offset+12),buffer.getShort(offset+10).toInt(),buffer.getShort(offset+22).toInt())
                }
                "data" -> if(data==null)data=bytes.copyOfRange(offset+8,offset+8+length)
            }
            offset+=8+length+(length%2)
        }
        val validFormat=requireNotNull(format){"WAV 缺少采样格式"}
        val pcm=requireNotNull(data){"WAV 缺少音频数据"}
        require(pcm.isNotEmpty() && pcm.size%validFormat.bytesPerFrame==0){"WAV 音频帧不完整"}
        return Decoded(validFormat,pcm)
    }

    fun encodePcm16ToWavBytes(pcmBytes: ByteArray, format: PcmAudioFormat): ByteArray {
        val alignedLen = pcmBytes.size - (pcmBytes.size % format.bytesPerFrame)
        val out = ByteArrayOutputStream(WAV_HEADER_SIZE + alignedLen)
        out.write(buildWavHeader(alignedLen.toLong(), format))
        if (alignedLen > 0) {
            out.write(pcmBytes, 0, alignedLen)
        }
        return out.toByteArray()
    }

    fun buildWavHeader(pcmDataByteLength: Long, format: PcmAudioFormat): ByteArray {
        val safeDataLen = pcmDataByteLength.coerceAtLeast(0L)
        val totalRiffChunkLen = (36L + safeDataLen).coerceAtMost(0xFFFF_FFFFL).toInt()
        val byteRate = format.bytesPerSecond
        val blockAlign = format.bytesPerFrame.toShort()

        return ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalRiffChunkLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // AudioFormat = 1 (Linear PCM)
            putShort(format.channelCount.toShort())
            putInt(format.sampleRateHz)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(format.bitDepth.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(safeDataLen.coerceAtMost(0xFFFF_FFFFL).toInt())
        }.array()
    }

    fun patchWavHeaderLengths(wavFile: File, format: PcmAudioFormat) {
        if (!wavFile.exists() || wavFile.length() < WAV_HEADER_SIZE) return
        val pcmDataBytes = wavFile.length() - WAV_HEADER_SIZE
        val header = buildWavHeader(pcmDataBytes, format)
        RandomAccessFile(wavFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header)
        }
    }
}

/**
 * Stitches arbitrary-length network WebSocket binary frames into sample-aligned
 * 16-bit Little-Endian PCM chunks and applies overflow-safe gain clamping.
 *
 * Prevents the classic odd-byte misalignment bug that turns speech into white noise.
 */
class PcmFrameAssembler(
    private val gainMultiplier: Float = 1.0f
) {
    private var hasCarryByte: Boolean = false
    private var carryByte: Byte = 0

    fun pushChunk(incoming: ByteArray): ByteArray {
        if (incoming.isEmpty()) return ByteArray(0)

        val totalAvailable = incoming.size + if (hasCarryByte) 1 else 0
        if (totalAvailable < 2) {
            carryByte = incoming[0]
            hasCarryByte = true
            return ByteArray(0)
        }

        val alignedBytesCount = totalAvailable and 1.inv()
        val output = ByteArray(alignedBytesCount)

        var inIndex = 0
        var outIndex = 0

        if (hasCarryByte) {
            val lo = carryByte.toInt() and 0xFF
            val hi = incoming[0].toInt()
            val sample = applyGainAndClamp((hi shl 8) or lo)
            output[0] = (sample and 0xFF).toByte()
            output[1] = ((sample ushr 8) and 0xFF).toByte()
            inIndex = 1
            outIndex = 2
            hasCarryByte = false
        }

        while (outIndex < alignedBytesCount) {
            val lo = incoming[inIndex].toInt() and 0xFF
            val hi = incoming[inIndex + 1].toInt()
            val sample = applyGainAndClamp((hi shl 8) or lo)
            output[outIndex] = (sample and 0xFF).toByte()
            output[outIndex + 1] = ((sample ushr 8) and 0xFF).toByte()
            inIndex += 2
            outIndex += 2
        }

        if (inIndex < incoming.size) {
            carryByte = incoming[inIndex]
            hasCarryByte = true
        }

        return output
    }

    fun reset() {
        hasCarryByte = false
        carryByte = 0
    }

    private fun applyGainAndClamp(rawShortSigned: Int): Int {
        val shortVal = rawShortSigned.toShort().toInt()
        if (gainMultiplier == 1.0f) return shortVal
        val scaled = (shortVal * gainMultiplier).roundToInt()
        return scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
    }
}
