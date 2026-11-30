package com.eloise.app.core.storage

import java.io.ByteArrayOutputStream
import java.io.InputStream

object LearningBackupFiles {
    const val MAX_BYTES = 10 * 1024 * 1024
    fun read(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while(true) {
            val size = input.read(buffer)
            if(size < 0) break
            require(output.size().toLong() + size <= MAX_BYTES) { "备份超过 10 MB，请选择较小的学习备份" }
            output.write(buffer,0,size)
        }
        return output.toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF")
    }
}
