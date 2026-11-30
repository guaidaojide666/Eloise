package com.eloise.app.core.telemetry

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

fun interface MonotonicClock {
    fun elapsedNanos(): Long
}

object AndroidElapsedRealtimeClock : MonotonicClock {
    override fun elapsedNanos(): Long = SystemClock.elapsedRealtimeNanos()
}

@Serializable
data class TurnTelemetrySnapshot(
    val turnId: String,
    val generationId: Long,
    val asrLatencyMs: Long? = null,
    val llmFirstTokenMs: Long? = null,
    val firstSentenceReadyMs: Long? = null,
    val ttsFirstAudioFrameMs: Long? = null,
    val endToEndFirstVoiceMs: Long? = null,
    val asyncCoachingMs: Long? = null,
    val cancelledReason: String? = null,
    val ttsNetworkFirstAudioMs: Long? = null,
    val ttsFirstPcmMs: Long? = null,
    val ttsConnectionWaitMs:Long?=null,
    val ttsSubmittedFirstAudioMs:Long?=null,
    val ttsPreconnected:Boolean=false,
    val ttsPreconnectionLeadMs:Long?=null
)

/**
 * Tracks per-stage monotonic latencies using [MonotonicClock] (never wall-clock System.currentTimeMillis)
 * so NTP jumps never produce negative durations.
 */
class TurnTelemetryTracker(
    private val clock: MonotonicClock,
    private val maxHistoryTurns: Int = 30
) {
    private val _recentTurns = MutableStateFlow<List<TurnTelemetrySnapshot>>(emptyList())
    val recentTurns: StateFlow<List<TurnTelemetrySnapshot>> = _recentTurns.asStateFlow()

    fun startTurn(turnId: String, generationId: Long): ActiveTurnSpan {
        return ActiveTurnSpan(
            turnId = turnId,
            generationId = generationId,
            turnStartNanos = clock.elapsedNanos(),
            clock = clock,
            onUpdate = ::upsertSnapshot
        )
    }

    private fun upsertSnapshot(snapshot: TurnTelemetrySnapshot) {
        _recentTurns.update { current ->
            val filtered = current.filterNot { it.turnId == snapshot.turnId && it.generationId == snapshot.generationId }
            (listOf(snapshot) + filtered).take(maxHistoryTurns)
        }
    }
}

class ActiveTurnSpan internal constructor(
    private val turnId: String,
    private val generationId: Long,
    private val turnStartNanos: Long,
    private val clock: MonotonicClock,
    private val onUpdate: (TurnTelemetrySnapshot) -> Unit
) {
    private val lock = Any()
    private var asrStartNs: Long? = null
    private var llmStartNs: Long? = null
    private var ttsStartNs: Long? = null
    private var coachingStartNs: Long? = null
    private var snapshot = TurnTelemetrySnapshot(turnId = turnId, generationId = generationId)

    fun markAsrStarted() = synchronized(lock) {
        asrStartNs = clock.elapsedNanos()
    }

    fun markAsrFinished() = synchronized(lock) {
        val base = asrStartNs ?: turnStartNanos
        snapshot = snapshot.copy(asrLatencyMs = deltaMs(base))
        onUpdate(snapshot)
    }

    fun markLlmStarted() = synchronized(lock) {
        llmStartNs = clock.elapsedNanos()
    }

    fun markLlmFirstToken() = synchronized(lock) {
        if (snapshot.llmFirstTokenMs == null) {
            val base = llmStartNs ?: turnStartNanos
            snapshot = snapshot.copy(llmFirstTokenMs = deltaMs(base))
            onUpdate(snapshot)
        }
    }

    fun markFirstSentenceChunkReady() = synchronized(lock) {
        if (snapshot.firstSentenceReadyMs == null) {
            val base = llmStartNs ?: turnStartNanos
            snapshot = snapshot.copy(firstSentenceReadyMs = deltaMs(base))
            onUpdate(snapshot)
        }
    }

    fun markTtsStarted() = synchronized(lock) {
        if (ttsStartNs == null) {
            ttsStartNs = clock.elapsedNanos()
        }
    }

    fun markFirstAudioPlaybackStarted() = synchronized(lock) {
        if (snapshot.endToEndFirstVoiceMs == null) {
            val ttsBase = ttsStartNs ?: turnStartNanos
            snapshot = snapshot.copy(
                ttsFirstAudioFrameMs = deltaMs(ttsBase),
                endToEndFirstVoiceMs = deltaMs(turnStartNanos)
            )
            onUpdate(snapshot)
        }
    }

    fun markFirstPcmReady(networkFirstAudioMs:Long?=null,connectionWaitMs:Long?=null,submittedFirstAudioMs:Long?=null,
        preconnected:Boolean=false,preconnectionLeadMs:Long?=null) = synchronized(lock) {
        if(snapshot.ttsFirstPcmMs==null) {
            snapshot=snapshot.copy(ttsFirstPcmMs=deltaMs(ttsStartNs ?: turnStartNanos),
                ttsNetworkFirstAudioMs=networkFirstAudioMs?.takeIf{it>=0},ttsConnectionWaitMs=connectionWaitMs?.takeIf{it>=0},
                ttsSubmittedFirstAudioMs=submittedFirstAudioMs?.takeIf{it>=0},ttsPreconnected=preconnected,
                ttsPreconnectionLeadMs=preconnectionLeadMs?.takeIf{it>=0})
            onUpdate(snapshot)
        }
    }

    fun markAsyncCoachingStarted() = synchronized(lock) {
        coachingStartNs = clock.elapsedNanos()
    }

    fun markAsyncCoachingFinished() = synchronized(lock) {
        val base = coachingStartNs ?: turnStartNanos
        snapshot = snapshot.copy(asyncCoachingMs = deltaMs(base))
        onUpdate(snapshot)
    }

    fun markCancelled(reason: String) = synchronized(lock) {
        snapshot = snapshot.copy(cancelledReason = reason)
        onUpdate(snapshot)
    }

    fun currentSnapshot(): TurnTelemetrySnapshot = synchronized(lock) { snapshot }

    private fun deltaMs(startNanos: Long): Long {
        return ((clock.elapsedNanos() - startNanos).coerceAtLeast(0L)) / 1_000_000L
    }
}
