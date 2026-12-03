package com.eloise.app.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.pipeline.BoundedAudioQueue
import com.eloise.app.core.pipeline.PcmQueueItem
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CompletableDeferred

/**
 * Low-latency streaming PCM16 player that:
 * 1. Reuses a single [AudioTrack] instance across chunks of matching [PcmAudioFormat] (e.g. 24kHz mono).
 * 2. Computes visual avatar/waveform amplitude from [AudioTrack.getPlaybackHeadPosition] rather than
 *    network arrival time so lip-sync matches physical speaker output.
 * 3. Executes an ~80ms smooth volume fade-out on a dedicated audio thread when interrupted,
 *    preventing clicks/pops and never blocking the Main UI thread.
 */
class StreamingVoicePlayer(
    private val queue: BoundedAudioQueue
) : VoicePlayback {
    private val audioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Eloise-VoicePlayer").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
        }
    }

    private val trackLock = Any()
    private val playbackStartLock = Any()
    private var audioTrack: AudioTrack? = null
    private var trackFormat: PcmAudioFormat? = null
    @Volatile var communicationMode: Boolean = false
        private set
    val currentAudioUsage: Int? get() = synchronized(trackLock) { if(android.os.Build.VERSION.SDK_INT>=29) audioTrack?.audioAttributes?.usage else null }

    /** Change routing attributes only between sessions; discard any old media AudioTrack. */
    suspend fun configureCommunication(enabled: Boolean) {
        interruptAsync()
        val finished = CompletableDeferred<Unit>()
        audioExecutor.execute {
            synchronized(trackLock) {
                runCatching { audioTrack?.stop() }; runCatching { audioTrack?.release() }
                audioTrack = null; trackFormat = null
                communicationMode = enabled
                _speakingAmplitude.value = 0f; _isSpeaking.value = false
            }
            finished.complete(Unit)
        }
        finished.await()
    }
    private val activePlaybackGen = AtomicLong(0L)

    // Ring buffer of 20ms RMS windows indexed by frame block for playbackHeadPosition lookup
    private val envelopeRing = FloatArray(ENVELOPE_RING_SLOTS)
    private var writtenFramesTotal: Long = 0L

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()
    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _speakingAmplitude = MutableStateFlow(0f)
    val speakingAmplitude: StateFlow<Float> = _speakingAmplitude.asStateFlow()

    override fun startPlaybackLoop(
        generationId: Long,
        onFirstAudioFramePlayed: () -> Unit
    ) {
        _isBusy.value = true
        activePlaybackGen.set(generationId)
        audioExecutor.execute {
            runPlaybackForGeneration(generationId, onFirstAudioFramePlayed)
        }
    }

    override fun interruptAsync() {
        synchronized(playbackStartLock) {
            _isBusy.value = false
            activePlaybackGen.incrementAndGet()
            queue.clearAll()
            audioExecutor.execute {
                fadeOutAndFlushTrack()
            }
        }
    }

    override fun playLocalWavFile(wavFile: File, generationId: Long) {
        playLocalWavFile(wavFile,generationId){true}
    }

    override fun playLocalWavFile(wavFile: File, generationId: Long, stillCurrent: () -> Boolean) =
        playLocalWavFileObserved(wavFile,generationId,stillCurrent){}

    override fun playLocalWavFileObserved(wavFile:File,generationId:Long,stillCurrent:()->Boolean,onFirstFrame:()->Unit) {
        require(wavFile.isFile && wavFile.length()>44L){"录音文件为空或不可用"}
        val decoded=WavCodec.decodePcm16(wavFile.readBytes())
        val pcmPayload=decoded.pcm
        synchronized(playbackStartLock) {
            // Decoding can overlap a stop or a new conversation; never restart stale audio.
            if(!stillCurrent())return
            queue.resetForGeneration(generationId)
            startPlaybackLoop(generationId,onFirstFrame)
        }
        val chunkBytes=decoded.format.durationMsToAlignedBytes(100)
        for(offset in pcmPayload.indices step chunkBytes) {
            if(activePlaybackGen.get()!=generationId)return
            queue.offerBlocking(PcmQueueItem(generationId,pcmPayload.copyOfRange(offset,minOf(offset+chunkBytes,pcmPayload.size)),decoded.format,false))
        }
        queue.offerBlocking(
            PcmQueueItem(
                generationId = generationId,
                pcmBytes = ByteArray(0),
                format = decoded.format,
                isEndOfStream = true
            )
        )
    }

    fun release() {
        activePlaybackGen.incrementAndGet()
        queue.shutdown()
        audioExecutor.execute {
            synchronized(trackLock) {
                runCatching { audioTrack?.stop() }
                runCatching { audioTrack?.release() }
                audioTrack = null
                trackFormat = null
            }
        }
        audioExecutor.shutdown()
    }

    private fun runPlaybackForGeneration(
        generationId: Long,
        onFirstAudioFramePlayed: () -> Unit
    ) {
        var notifiedFirstAudio = false
        try {
            while (activePlaybackGen.get() == generationId) {
                val item = queue.pollBlocking(generationId, timeoutMs = 40L)
                if (item == null) {
                    updateAmplitudeFromPlaybackHead()
                    continue
                }
                if (item.isEndOfStream) {
                    drainHardwareBufferUntilFinished(generationId)
                    break
                }
                if (item.pcmBytes.isEmpty()) continue

                val track = ensureTrackForFormat(item.format)
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    track.setVolume(1.0f)
                    track.play()
                }

                recordEnvelopeWindows(item.pcmBytes, item.format)

                var offset = 0
                while (offset < item.pcmBytes.size && activePlaybackGen.get() == generationId) {
                    val step = minOf(4800, item.pcmBytes.size - offset)
                    val written = track.write(item.pcmBytes, offset, step, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    if (!notifiedFirstAudio) {
                        notifiedFirstAudio = true
                        _isSpeaking.value = true
                        onFirstAudioFramePlayed()
                    }
                    offset += written
                    updateAmplitudeFromPlaybackHead()
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (activePlaybackGen.get() == generationId) {
                _isBusy.value = false
                _speakingAmplitude.value = 0f
                _isSpeaking.value = false
            }
        }
    }

    private fun drainHardwareBufferUntilFinished(generationId: Long) {
        val track = synchronized(trackLock) { audioTrack } ?: return
        val targetFrames = writtenFramesTotal
        var guardLoops = 0
        while (activePlaybackGen.get() == generationId && guardLoops < 150) {
            val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
            updateAmplitudeFromPlaybackHead()
            if (head >= targetFrames) break
            Thread.sleep(20L)
            guardLoops++
        }
        synchronized(trackLock) {
            if (activePlaybackGen.get() == generationId) {
                runCatching { track.pause() }
                runCatching { track.flush() }
                writtenFramesTotal = 0L
            }
        }
    }

    private fun fadeOutAndFlushTrack() {
        val track = synchronized(trackLock) { audioTrack } ?: return
        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
            val steps = floatArrayOf(0.65f, 0.35f, 0.12f, 0.0f)
            for (vol in steps) {
                runCatching { track.setVolume(vol) }
                runCatching { Thread.sleep(18L) }
            }
        }
        synchronized(trackLock) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.setVolume(1.0f) }
            writtenFramesTotal = 0L
            envelopeRing.fill(0f)
        }
        _speakingAmplitude.value = 0f
        _isSpeaking.value = false
    }

    private fun ensureTrackForFormat(format: PcmAudioFormat): AudioTrack = synchronized(trackLock) {
        val existing = audioTrack
        if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED && trackFormat == format) {
            return existing
        }

        runCatching { existing?.stop() }
        runCatching { existing?.release() }

        val channelMask = if (format.channelCount == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val minBuf = AudioTrack.getMinBufferSize(
            format.sampleRateHz,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4800)

        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if(communicationMode) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(format.sampleRateHz)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack = created
        trackFormat = format
        writtenFramesTotal = 0L
        envelopeRing.fill(0f)
        created
    }

    private fun recordEnvelopeWindows(pcmBytes: ByteArray, format: PcmAudioFormat) {
        val framesPerWindow = (format.sampleRateHz / 50).coerceAtLeast(160) // 20ms window
        val bytesPerWindow = framesPerWindow * format.bytesPerFrame
        var offset = 0
        while (offset < pcmBytes.size) {
            val len = minOf(bytesPerWindow, pcmBytes.size - offset)
            val rms = computeRms(pcmBytes, offset, len)
            val windowIndex = ((writtenFramesTotal / framesPerWindow) % ENVELOPE_RING_SLOTS).toInt()
            envelopeRing[windowIndex] = rms
            writtenFramesTotal += (len / format.bytesPerFrame)
            offset += len
        }
    }

    private fun updateAmplitudeFromPlaybackHead() {
        val track = synchronized(trackLock) { audioTrack } ?: return
        val format = trackFormat ?: return
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
            _speakingAmplitude.value = 0f
            return
        }
        val headFrames = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
        val framesPerWindow = (format.sampleRateHz / 50).coerceAtLeast(160)
        val slot = ((headFrames / framesPerWindow) % ENVELOPE_RING_SLOTS).toInt()
        _speakingAmplitude.value = envelopeRing[slot]
    }

    private fun computeRms(bytes: ByteArray, offset: Int, length: Int): Float {
        val samples = length / 2
        if (samples <= 0) return 0f
        var sumSq = 0.0
        var idx = offset
        val end = offset + length
        while (idx + 1 < end) {
            val lo = bytes[idx].toInt() and 0xFF
            val hi = bytes[idx + 1].toInt()
            val v = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSq += v * v
            idx += 2
        }
        return (sqrt(sumSq / samples).toFloat() * 3.4f).coerceIn(0f, 1f)
    }

    companion object {
        private const val ENVELOPE_RING_SLOTS = 2048
    }
}
