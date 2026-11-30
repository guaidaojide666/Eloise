package com.eloise.app.core.audio

import android.content.res.AssetManager
import com.eloise.app.core.serialization.Hashing
import com.k2fsa.sherpa.onnx.TenVadModelConfig
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.k2fsa.sherpa.onnx.Vad

object TenVadFactory {
    const val MODEL_SHA256 = "718cb7eef47e3cf5ddbe7e967a7503f46b8b469c0706872f494dfa921b486206"
    fun create(assets: AssetManager, enabled: Boolean): SpeechFrameDetector {
        if(!enabled) return RmsSpeechDetector()
        return try {
            val bytes = assets.open("vad/ten-vad.onnx").use { it.readBytes() }
            check(Hashing.sha256Hex(bytes) == MODEL_SHA256) { "Unexpected TEN-VAD model" }
            val model = Vad(assets, VadModelConfig(tenVadModelConfig = TenVadModelConfig(
                model = "vad/ten-vad.onnx", windowSize = 256, threshold = .5f), sampleRate = 16000, numThreads = 1))
            WindowSpeechDetector(model::compute, model::release)
        } catch(e: Exception) { RmsSpeechDetector("本地人声检测加载失败，本轮使用基础音量检测。") }
        catch(e: LinkageError) { RmsSpeechDetector("当前设备无法加载本地人声检测，本轮使用基础音量检测。") }
    }
}
