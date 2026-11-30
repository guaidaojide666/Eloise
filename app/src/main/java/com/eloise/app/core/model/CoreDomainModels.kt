package com.eloise.app.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ConversationMode {
    /** 模式一：聊天教学（先学目标词 -> 角色任务简报 -> 脚手架口语实战 -> 课后结算） */
    GUIDED_LESSON,

    /** 模式二：自由对话（开放陪伴、持久交流偏好守卫、三层长期记忆、柔性词汇唤醒） */
    FREE_TALK,

    /** 模式三：真实对话（零字幕纯语音实时电话、智能语调判停、自适应防回声、挂断后复盘） */
    REALTIME_CALL
}

@Serializable
data class PcmAudioFormat(
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitDepth: Int
) {
    init {
        require(sampleRateHz in 8_000..96_000) { "Unsupported sampleRateHz: $sampleRateHz" }
        require(channelCount in 1..2) { "Unsupported channelCount: $channelCount" }
        require(bitDepth == 16) { "Only 16-bit PCM is supported in audio pipeline, got $bitDepth" }
    }

    val bytesPerFrame: Int get() = channelCount * (bitDepth / 8)
    val bytesPerSecond: Int get() = sampleRateHz * bytesPerFrame

    fun bytesToDurationMs(byteCount: Long): Long {
        if (byteCount <= 0L) return 0L
        return (byteCount * 1_000L) / bytesPerSecond.toLong()
    }

    fun durationMsToAlignedBytes(durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        val rawBytes = ((durationMs * bytesPerSecond.toLong()) / 1_000L).toInt()
        val remainder = rawBytes % bytesPerFrame
        return if (remainder == 0) rawBytes else rawBytes + (bytesPerFrame - remainder)
    }

    companion object {
        /** DeepSeek /v1/tools/tts WebSocket & PCM endpoint standard output format */
        val DEEPSEEK_TTS_PCM_24K = PcmAudioFormat(
            sampleRateHz = 24_000,
            channelCount = 1,
            bitDepth = 16
        )

        /** Standard microphone recording format for ASR & on-device ONNX phoneme/VAD models */
        val MIC_RECORD_PCM_16K = PcmAudioFormat(
            sampleRateHz = 16_000,
            channelCount = 1,
            bitDepth = 16
        )
    }
}

@Serializable
enum class WordEvidenceLevel(val rank: Int) {
    /** 仅在词卡预览或 AI 发言中见过/听过 */
    SEEN_HEARD(1),

    /** 看着提示卡朗读，或经“中译英救生圈”示范后跟读发出 */
    PROMPTED_READ(2),

    /** 在聊天教学有目标词引导下自主造句使用 */
    GUIDED_USED(3),

    /** 在自由对话或真实电话中无提示自然脱口而出 */
    INDEPENDENT_USED(4),

    /** 跨天间隔复习会话中再次主动调用 */
    DELAYED_RECALLED(5)
}

@Serializable
enum class AccentStandard {
    US,
    UK
}

@Serializable
data class CommunicationPreferences(
    val noTrailingQuestions: Boolean = false,
    val conciseReplies: Boolean = false,
    val simpleVocabulary: Boolean = false,
    val customInstruction: String = ""
)

/**
 * Immutable audio & persona snapshot locked when a conversation session starts,
 * preventing mid-turn TTS voice/sample-rate mutations from corrupting AudioTrack pitch.
 */
@Serializable
data class SessionConfigSnapshot(
    val sessionId: String,
    val mode: ConversationMode,
    val personaId: String,
    val personaName: String,
    val personaPrompt: String,
    val ttsConnectionId: String,
    val voiceId: String,
    val speechSpeed: Float = 1.0f,
    val ttsAudioFormat: PcmAudioFormat = PcmAudioFormat.DEEPSEEK_TTS_PCM_24K,
    val accentStandard: AccentStandard = AccentStandard.US,
    val userEnglishNickname: String = ""
)
