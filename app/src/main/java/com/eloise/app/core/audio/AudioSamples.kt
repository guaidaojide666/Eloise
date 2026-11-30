package com.eloise.app.core.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioSamples {
    fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        require(bytes.size >= 44 && String(bytes, 0, 4) == "RIFF") { "录音文件格式无效" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val size = buffer.getInt(offset + 4)
            require(size >= 0 && offset.toLong() + 8 + size <= bytes.size) { "录音文件不完整" }
            if (String(bytes, offset, 4) == "data") {
                return FloatArray(size / 2) { buffer.getShort(offset + 8 + it * 2) / 32768f }
            }
            offset += 8 + size + size % 2
        }
        error("录音没有音频数据")
    }
}
