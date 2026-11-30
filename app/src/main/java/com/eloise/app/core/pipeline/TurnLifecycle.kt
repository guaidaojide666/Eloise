package com.eloise.app.core.pipeline

import com.eloise.app.core.model.PcmAudioFormat
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PcmQueueItem(
    val generationId: Long,
    val pcmBytes: ByteArray,
    val format: PcmAudioFormat,
    val isEndOfStream: Boolean = false
) {
    val durationMs: Long
        get() = format.bytesToDurationMs(pcmBytes.size.toLong())
}

/**
 * Bounded producer-consumer PCM buffer constrained by total queued audio duration
 * (default 20 seconds), replacing unsafe Channel.UNLIMITED so runaway synthesis never OOMs
 * and turn cancellation clears queued audio in O(1).
 */
class BoundedAudioQueue(
    private val maxBufferedDurationMs: Long = 20_000L
) {
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private val queue = ArrayDeque<PcmQueueItem>()
    private var bufferedDurationMs: Long = 0L
    private var activeGenerationId: Long = 0L
    private var closed: Boolean = false

    fun resetForGeneration(newGenerationId: Long) {
        synchronized(lock) {
            queue.clear()
            bufferedDurationMs = 0L
            activeGenerationId = newGenerationId
            closed = false
            lock.notifyAll()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            queue.clear()
            bufferedDurationMs = 0L
            lock.notifyAll()
        }
    }

    fun shutdown() {
        synchronized(lock) {
            closed = true
            queue.clear()
            bufferedDurationMs = 0L
            lock.notifyAll()
        }
    }

    /**
     * Enqueues a PCM frame for [item.generationId], blocking the IO producer thread if the queue
     * is temporarily full, and silently dropping stale frames from cancelled generations.
     */
    @Throws(InterruptedException::class)
    fun offerBlocking(item: PcmQueueItem): Boolean {
        synchronized(lock) {
            while (!closed &&
                item.generationId == activeGenerationId &&
                !item.isEndOfStream &&
                queue.isNotEmpty() &&
                bufferedDurationMs + item.durationMs > maxBufferedDurationMs
            ) {
                lock.wait(50L)
            }
            if (closed || item.generationId != activeGenerationId) {
                return false
            }
            queue.addLast(item)
            bufferedDurationMs += item.durationMs
            lock.notifyAll()
            return true
        }
    }

    @Throws(InterruptedException::class)
    fun pollBlocking(expectedGenerationId: Long, timeoutMs: Long = 100L): PcmQueueItem? {
        synchronized(lock) {
            if (!closed && expectedGenerationId == activeGenerationId && queue.isEmpty()) {
                lock.wait(timeoutMs)
            }
            if (closed || expectedGenerationId != activeGenerationId || queue.isEmpty()) {
                return null
            }
            val item = queue.removeFirst()
            bufferedDurationMs = (bufferedDurationMs - item.durationMs).coerceAtLeast(0L)
            lock.notifyAll()
            return item
        }
    }

    fun currentBufferedDurationMs(): Long = synchronized(lock) { bufferedDurationMs }
}

class TurnHandle internal constructor(
    val turnId: String,
    val generationId: Long,
    val scope: CoroutineScope,
    private val currentGenerationReader: () -> Long
) {
    fun isCurrent(): Boolean = currentGenerationReader() == generationId
}

/**
 * Single source of truth for active voice turn generation & cancellation.
 * Bumping the generation atomically invalidates late ASR/LLM/TTS callbacks, cancels
 * active network coroutines, drains [BoundedAudioQueue], and triggers audio fade-out.
 */
class TurnLifecycle(
    private val parentScope: CoroutineScope,
    private val audioQueue: BoundedAudioQueue,
    private val onInterruptAudio: (reason: String) -> Unit = {}
) {
    private val generationCounter = AtomicLong(0L)
    private val mutex = Mutex()
    private var activeTurnScope: CoroutineScope? = null

    val currentGenerationId: Long
        get() = generationCounter.get()

    suspend fun startNewTurn(reason: String = "new_user_turn"): TurnHandle = mutex.withLock {
        val nextGen = generationCounter.incrementAndGet()
        activeTurnScope?.cancel("Superseded by turn gen=$nextGen ($reason)")
        audioQueue.resetForGeneration(nextGen)
        onInterruptAudio(reason)

        val childJob = Job(parentScope.coroutineContext[Job])
        val turnScope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(childJob))
        activeTurnScope = turnScope

        TurnHandle(
            turnId = "turn_${nextGen}_${UUID.randomUUID().toString().take(8)}",
            generationId = nextGen,
            scope = turnScope,
            currentGenerationReader = generationCounter::get
        )
    }

    suspend fun cancelCurrentTurn(reason: String = "user_cancelled") = mutex.withLock {
        generationCounter.incrementAndGet()
        activeTurnScope?.cancel("Cancelled: $reason")
        activeTurnScope = null
        audioQueue.clearAll()
        onInterruptAudio(reason)
    }
}
