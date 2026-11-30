package com.eloise.app.core.provider

import java.io.File
import kotlinx.serialization.Serializable

@Serializable enum class ConversationAsrMode(val label:String) {
    CLOUD("DeepSeek 云端"), LOCAL("本机离线")
}

/** Explicit choice: downloading a practice dependency must not hijack conversation recognition. */
class ConversationAsr(private val cloud:AsrProtocol,private val local:AsrProtocol,private val mode:()->ConversationAsrMode):AsrProtocol {
    override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription = when(mode()) {
        ConversationAsrMode.CLOUD->cloud.transcribeWavFile(audioWavFile)
        ConversationAsrMode.LOCAL->local.transcribeWavFile(audioWavFile)
    }
}
