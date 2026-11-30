package com.eloise.app.core.provider

import com.eloise.app.core.model.AccentStandard
import com.eloise.app.core.model.PcmAudioFormat
import java.io.File
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class ChatRole {
    SYSTEM,
    USER,
    ASSISTANT
}

@Serializable
data class ChatMessage(
    val role: ChatRole,
    val content: String
)

data class ChatStreamRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.7,
    val maxTokens: Int = 512,
    val streaming: Boolean = true
)

sealed interface ChatStreamEvent {
    data class TextDelta(val delta: String) : ChatStreamEvent
    data class Completed(val finishReason: String?) : ChatStreamEvent
}

interface ChatProtocol {
    fun streamChat(request: ChatStreamRequest): Flow<ChatStreamEvent>
    suspend fun completeJson(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double = 0.2,
        maxTokens: Int = 1024
    ): String
}

data class AsrTranscription(
    val requestId: String?,
    val text: String,
    val durationMs: Long?
)

interface AsrProtocol {
    suspend fun transcribeWavFile(audioWavFile: File): AsrTranscription
}

sealed interface TtsStreamChunk {
    data class PcmFrame(
        val pcmBytes: ByteArray,
        val format: PcmAudioFormat,
        val firstNetworkAudioMs: Long? = null,
        val connectionWaitMs: Long? = null,
        val submittedFirstAudioMs: Long? = null,
        val usedPreconnection: Boolean = false,
        val preconnectionLeadMs: Long? = null
    ) : TtsStreamChunk

    data class Completed(val finishCode: String) : TtsStreamChunk
}

interface TtsProtocol {
    /** Per-turn optional transport preparation; cancellation and normal completion close the returned handle. */
    fun prepareReply(scope:CoroutineScope):PreparedTtsReply = PreparedTtsReply(this)
    /** False when cached synthesis would repeat the same failed transport rather than use a fallback. */
    val supportsCachedStreamFallback: Boolean get() = true
    fun streamDialoguePcm(
        textChunks: Flow<String>,
        voiceId: String,
        speed: Float = 1.0f
    ): Flow<TtsStreamChunk>

    suspend fun synthesizeCachedWav(
        text: String,
        voiceId: String,
        speed: Float = 1.0f
    ): File
}

class PreparedTtsReply(val protocol:TtsProtocol,private val cleanup:()->Unit={}):Closeable {
    private val closed=AtomicBoolean(false)
    override fun close(){if(closed.compareAndSet(false,true))cleanup()}
}

@Serializable
enum class PhonemeErrorKind {
    SUBSTITUTION,
    DELETION,
    INSERTION
}

@Serializable
data class PhonemeDiagnosis(
    val word: String,
    val expectedIpa: String,
    val actualIpa: String,
    val errorKind: PhonemeErrorKind,
    val minimalPairExample: String? = null
)

@Serializable
data class WordPronunciationScore(
    val word: String,
    val accuracyScore: Int,
    val stressCorrect: Boolean? = null,
    val startMs: Long = 0L,
    val endMs: Long = 0L
)

@Serializable
sealed interface PronunciationAssessmentResult {
    @Serializable
    data class Scored(
        val overallAccuracy: Int,
        val fluencyScore: Int? = null,
        val prosodyScore: Int? = null,
        val wordScores: List<WordPronunciationScore>,
        val diagnoses: List<PhonemeDiagnosis>,
        val phoneScores: List<PhonePronunciationScore> = emptyList(),
        val modelName: String = "Whisper-CTC + SpeechOcean762 GBM"
    ) : PronunciationAssessmentResult

    /**
     * Unsupported audio/reference, insufficient signal, or model failure has no numeric score.
     */
    @Serializable
    data class Unavailable(
        val reason: String
    ) : PronunciationAssessmentResult
}

@Serializable
data class PhonePronunciationScore(
    val word: String,
    val phone: String,
    val accuracyScore: Int,
    val startMs: Long,
    val endMs: Long
)

interface PronunciationEvaluator {
    suspend fun evaluate(
        utteranceWavFile: File,
        referenceEnglishText: String,
        accent: AccentStandard = AccentStandard.US
    ): PronunciationAssessmentResult
}
