package com.eloise.app.core.call

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import com.eloise.app.core.audio.*
import com.eloise.app.core.pipeline.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class VoiceCallState(val active: Boolean = false, val connecting: Boolean = false, val ending: Boolean = false,
    val elapsedMs: Long = 0, val reportId: String? = null, val error: String? = null)

class VoiceCallController(private val scope: CoroutineScope, val conversation: VoiceConversationCoordinator,
    val realtime: RealtimeChatController, private val recorder: WavRecorder, private val player: StreamingVoicePlayer,
    val routes: CallAudioRoutes, private val reports: CallReportStore, private val beforeStart: suspend () -> Unit,
    private val allowed: () -> Boolean,private val reportsProvider:()->CallReportStore={reports}) {
    private var activeReports:CallReportStore=reports
    private val mutex = Mutex()
    private val _state = MutableStateFlow(VoiceCallState())
    val state = _state.asStateFlow()
    private var timer: Job? = null
    private var monitor: Job? = null
    private var startedAt = 0L
    private var elapsedStart = 0L
    private var pendingReport: CallReport? = null

    fun start() { scope.launch { mutex.withLock {
        if(_state.value.active || _state.value.ending) return@withLock
        if(pendingReport != null) return@withLock
        if(!allowed()) { _state.value = VoiceCallState(error = "请先完成当前课程，再开始语音通话。"); return@withLock }
        _state.value = VoiceCallState(active = true, connecting = true)
        try {
            activeReports=reportsProvider()
            beforeStart()
            conversation.startNewConversation()
            routes.begin(); player.configureCommunication(true)
            startedAt = System.currentTimeMillis(); elapsedStart = SystemClock.elapsedRealtime()
            realtime.setMuted(false)
            runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 35).let { tone ->
                try { tone.startTone(ToneGenerator.TONE_SUP_RINGTONE, 280); delay(300) } finally { tone.release() }
            } }
            realtime.start()
            timer = scope.launch { while(isActive) { _state.update { it.copy(elapsedMs = SystemClock.elapsedRealtime() - elapsedStart) }; delay(500) } }
            monitor = scope.launch {
                try {
                    withTimeout(15_000) {
                        combine(realtime.state, recorder.isRecording) { rt, recording -> recording || rt.error != null }.first { it }
                    }
                    if(realtime.state.value.error != null) { end("连接未完成"); return@launch }
                    _state.update { it.copy(connecting = false) }
                    realtime.state.first { !it.active && it.error != null }
                    end("网络或语音服务中断")
                } catch(c: CancellationException) { if(c is TimeoutCancellationException) end("麦克风未就绪") else throw c }
            }
        } catch(c: CancellationException) { throw c }
        catch(e: Exception) {
            withContext(NonCancellable) { realtime.stopAndJoin(); player.configureCommunication(false); routes.end() }
            _state.value = VoiceCallState(error = "暂时无法开始通话，请检查麦克风权限、连接和音频占用后重试。")
        }
    } } }

    fun setMuted(value: Boolean) { if(_state.value.active && !_state.value.ending) realtime.setMuted(value) }
    fun hangUp(reason: String = "主动挂断") { scope.launch { end(reason) } }
    private suspend fun end(reason: String) = mutex.withLock {
        if(!_state.value.active || _state.value.ending) return@withLock
        _state.update { it.copy(ending = true) }
        val interruptedIds = conversation.uiState.value.bubbles.filter { it.isStreaming }.map { it.id }.toSet()
        timer?.cancel(); monitor?.cancel(); timer = null; monitor = null
        withContext(NonCancellable) {
            var savedId: String? = null
            var failure: String? = null
            try {
                realtime.stopAndJoin()
                conversation.interruptActiveTurn("phone_end")
                val lines = conversation.uiState.value.bubbles.filter { it.id != "welcome_0" && it.text.isNotBlank() }.map {
                    CallLine(it.id, it.role, it.text, it.id in interruptedIds, it.localUserAudioPath,
                        it.pronunciation as? com.eloise.app.core.provider.PronunciationAssessmentResult.Scored, it.pronunciationReference,
                        (it.pronunciation as? com.eloise.app.core.provider.PronunciationAssessmentResult.Unavailable)?.reason)
                }
                val report = CallReport(conversation.uiState.value.sessionId, startedAt,
                    (SystemClock.elapsedRealtime() - elapsedStart).coerceAtLeast(0), reason.take(300), lines,companionId=activeReports.companionId)
                pendingReport = report
                activeReports.save(report); pendingReport = null
                savedId = report.id
            } catch(e: Exception) {
                failure = "通话已结束，记录保存失败。请重试保存后再开始新通话。"
            } finally {
                try { player.configureCommunication(false) } finally {
                    routes.end(); _state.value = VoiceCallState(reportId = savedId, error = failure)
                }
            }
        }
    }
    fun retrySave() { scope.launch { mutex.withLock {
        pendingReport?.let { report -> runCatching { activeReports.save(report) }.onSuccess {
            pendingReport = null; _state.value = VoiceCallState(reportId = report.id)
        } }
    } } }
    val hasUnsavedReport: Boolean get() = pendingReport != null
}
