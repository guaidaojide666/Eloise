package com.eloise.app.core.pipeline

import com.eloise.app.core.audio.SpeechEndpoint
import com.eloise.app.core.audio.StreamingVoicePlayer
import com.eloise.app.core.audio.WavRecorder
import com.eloise.app.core.audio.SpeechFrameDetector
import com.eloise.app.core.audio.RmsSpeechDetector
import kotlinx.coroutines.Dispatchers
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.TimeoutCancellationException

data class RealtimeChatState(val active: Boolean = false, val status: String = "", val error: String? = null, val muted: Boolean = false)
data class SpeechDetectionState(val engine: String = "未启动", val fallbackReason: String? = null, val speechDetected: Boolean = false)

class RealtimeChatController(
    private val scope: CoroutineScope,
    private val recorder: com.eloise.app.core.audio.VoiceInputRecorder,
    private val conversation: VoiceConversationCoordinator,
    private val player: StreamingVoicePlayer,
    private val validate: suspend () -> Unit,
    private val turnComplete: suspend (FloatArray) -> Boolean,
    private val createSpeechDetector: suspend () -> SpeechFrameDetector = { RmsSpeechDetector() },
    private val patienceProvider: () -> com.eloise.app.core.audio.TurnPatience = { com.eloise.app.core.audio.TurnPatience.NATURAL }
) {
    private val _state = MutableStateFlow(RealtimeChatState())
    val state = _state.asStateFlow()
    private val _detection = MutableStateFlow(SpeechDetectionState())
    val detection = _detection.asStateFlow()
    private var job: Job? = null
    private val muted = MutableStateFlow(false)
    fun setMuted(value: Boolean) { muted.value = value; _state.value = _state.value.copy(muted = value) }
    suspend fun stopAndJoin() { job?.cancelAndJoin() }

    fun stop() { job?.cancel() }

    fun start() {
        if (job?.isActive == true) return
        val previous = job
        job = scope.launch {
            previous?.join()
            var detector: SpeechFrameDetector? = null
            _state.value = RealtimeChatState(active = true, status = "正在准备…", muted = muted.value)
            try {
                validate()
                conversation.interruptActiveTurn("realtime_start")
                while (isActive) {
                    if(muted.value) {
                        _state.value = RealtimeChatState(true, "麦克风已关闭", muted = true)
                        muted.first { !it }
                    }
                    _state.value = RealtimeChatState(true, "正在听，说完后会自动发送")
                    val endpoint = SpeechEndpoint(patienceProvider())
                    val frameDetector = withContext(Dispatchers.IO) { createSpeechDetector().also { detector = it } }
                    _detection.value = SpeechDetectionState(frameDetector.engine, frameDetector.fallbackReason)
                    val ring = FloatArray(8 * 16000)
                    var written = 0
                    val lock = Any()
                    recorder.startRecording(conversation.uiState.value.sessionId, UUID.randomUUID().toString()) { samples ->
                        synchronized(lock) {
                            frameDetector.accept(samples, endpoint)
                            _detection.value = SpeechDetectionState(frameDetector.engine, frameDetector.fallbackReason,
                                endpoint.speechMs > 0 && endpoint.silenceMs < 300)
                            for (sample in samples) ring[written++ % ring.size] = sample
                        }
                    }.getOrThrow()
                    var submit = false
                    while (isActive) {
                        delay(150)
                        if(muted.value) break
                        check(recorder.isRecording.value) { recorder.captureError.value ?: "麦克风已停止，请重试" }
                        val check = synchronized(lock) { endpoint.shouldCheck() }
                        val force = synchronized(lock) { endpoint.mustSubmit() }
                        if (check || force) {
                            val tail = synchronized(lock) {
                                val count = minOf(written, ring.size)
                                FloatArray(count) { ring[(written - count + it) % ring.size] }
                            }
                            if (force || turnComplete(tail)) {
                                if (synchronized(lock) { endpoint.canCommit() }) {
                                    submit = true
                                    break
                                }
                            }
                        }
                        if (synchronized(lock) { endpoint.elapsedMs >= 45000 }) break
                    }
                    if (!submit) {
                        recorder.cancelRecording()
                        withContext(Dispatchers.IO) { detector?.close() }; detector = null
                        continue
                    }
                    val recording = recorder.stopRecording().getOrThrow()
                    withContext(Dispatchers.IO) { detector?.close() }; detector = null
                    _state.value = RealtimeChatState(true, "正在回复…", muted = muted.value)
                    val before = conversation.uiState.value.bubbles.size
                    val ignoredBefore=conversation.uiState.value.discardedRecordingRevision
                    conversation.submitRecordedTurn(recording.wavFile)
                    if(!awaitVoiceReply(conversation.uiState,before,ignoredBefore){
                        _state.value=RealtimeChatState(true,"等待确认识别文字",muted=muted.value)
                    })continue
                    withTimeout(120000){player.isBusy.first{!it}}
                    delay(200)
                }
            } catch (timeout: TimeoutCancellationException) {
                _state.value = RealtimeChatState(error = "语音回复超时，请重新开始。")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.value = RealtimeChatState(error = error.message ?: "实时聊天中断")
            } finally {
                withContext(NonCancellable) {
                    recorder.cancelRecording()
                    withContext(Dispatchers.IO) { detector?.close() }; detector = null
                    conversation.interruptActiveTurn("realtime_stop")
                    _detection.value = _detection.value.copy(speechDetected = false)
                    _state.value = _state.value.copy(active = false, status = "")
                }
            }
        }
    }
}
