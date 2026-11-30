package com.eloise.app.core.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.eloise.app.core.model.PcmAudioFormat
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class RecordedUtterance(
    val wavFile: File,
    val durationMs: Long,
    val pcmBytesCount: Long
)

interface VoiceInputRecorder {
    val isRecording:StateFlow<Boolean>
    val captureError:StateFlow<String?>
    suspend fun startRecording(sessionId:String,turnHintId:String,onAudio:(FloatArray)->Unit={}):Result<File>
    suspend fun stopRecording():Result<RecordedUtterance>
    suspend fun cancelRecording()
}

/**
 * Captures 16kHz / 16-bit / Mono microphone audio into a standard RIFF WAV file
 * for both DeepSeek ASR upload and local "My Original Voice vs AI Standard" A/B replay.
 */
class WavRecorder(
    private val recordingsDir: File,
    private val scope: CoroutineScope,
    private val noiseSuppressionEnabled:()->Boolean={true}
) : VoiceInputRecorder {
    private val mutex = Mutex()
    private var recordingJob: Job? = null
    private var activeFile: File? = null
    private var totalPcmBytesWritten: Long = 0L

    private val _isRecording = MutableStateFlow(false)
    override val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _micAmplitude = MutableStateFlow(0f)
    val micAmplitude: StateFlow<Float> = _micAmplitude.asStateFlow()
    private val _captureError = MutableStateFlow<String?>(null)
    override val captureError: StateFlow<String?> = _captureError.asStateFlow()

    @SuppressLint("MissingPermission")
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    override suspend fun startRecording(
        sessionId: String,
        turnHintId: String,
        onAudio: (FloatArray) -> Unit
    ): Result<File> = mutex.withLock {
        runCatching {
            stopRecordingInternal(discard = true)
            _captureError.value = null

            val format = PcmAudioFormat.MIC_RECORD_PCM_16K
            val minBuf = AudioRecord.getMinBufferSize(
                format.sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            require(minBuf > 0) { "设备不支持 16kHz 单声道 PCM16 录音 (code=$minBuf)" }

            val bufferSizeBytes = maxOf(minBuf * 2, 6400)
            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                format.sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSizeBytes
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                error("麦克风初始化失败，请检查录音权限")
            }

            val sessionDir = File(recordingsDir, sessionId)
            if (!sessionDir.exists()) sessionDir.mkdirs()
            val outWavFile = File(sessionDir, "$turnHintId.wav")

            totalPcmBytesWritten = 0L
            activeFile = outWavFile
            val noiseEffect=CaptureNoiseReduction.attach(audioRecord.audioSessionId,noiseSuppressionEnabled())
            try { audioRecord.startRecording() } catch(error: Exception) {
                runCatching{noiseEffect?.release()};audioRecord.release(); activeFile = null; outWavFile.delete(); throw error
            }
            _isRecording.value = true
            // AudioRecord is already acquired. Enter its finally even if cancellation wins before dispatch.
            recordingJob = scope.launch(Dispatchers.IO,start=CoroutineStart.ATOMIC) {
                try {
                    FileOutputStream(outWavFile).use { fos ->
                        fos.write(WavCodec.buildWavHeader(0L, format))
                        val readBuf = ByteArray(3200) // 100ms @ 16kHz 16-bit mono
                        while (isActive) {
                            // Blocking AudioRecord.read does not observe coroutine cancellation.
                            val read = audioRecord.read(readBuf, 0, readBuf.size, AudioRecord.READ_NON_BLOCKING)
                            check(read >= 0) { "麦克风读取中断" }
                            if(read==0)delay(10)
                            if (read > 0) {
                                val aligned = read - (read % 2)
                                if (aligned > 0) {
                                    fos.write(readBuf, 0, aligned)
                                    totalPcmBytesWritten += aligned
                                    _micAmplitude.value = computeNormalizedRms(readBuf, aligned)
                                    onAudio(FloatArray(aligned / 2) { index ->
                                        val lo = readBuf[index * 2].toInt() and 255
                                        val hi = readBuf[index * 2 + 1].toInt()
                                        ((hi shl 8) or lo).toShort() / 32768f
                                    })
                                }
                            }
                        }
                        fos.fd.sync()
                    }
                } catch(cancelled: CancellationException) { throw cancelled }
                catch(error: Exception) { _captureError.value = "录音中断，请重新开始。" }
                finally {
                    withContext(NonCancellable) {
                        runCatching { audioRecord.stop() }
                        runCatching { noiseEffect?.release() }
                        runCatching { audioRecord.release() }
                        _micAmplitude.value = 0f
                        _isRecording.value = false
                        runCatching { WavCodec.patchWavHeaderLengths(outWavFile, format) }
                            .onFailure { _captureError.value = "录音文件未能保存，请重试。" }
                    }
                }
            }
            outWavFile
        }
    }

    override suspend fun stopRecording(): Result<RecordedUtterance> = mutex.withLock {
        runCatching {
            val file = activeFile ?: error("当前没有正在进行的录音")
            stopRecordingInternal(discard = false)
            check(_captureError.value == null) { _captureError.value.orEmpty() }
            val durationMs = PcmAudioFormat.MIC_RECORD_PCM_16K.bytesToDurationMs(totalPcmBytesWritten)
            if (durationMs < MIN_VALID_UTTERANCE_MS || !file.isFile) {
                file.delete()
                error(if(durationMs==0L)"未录到音频，请重新开始录音" else "录音太短，请说完一句再发送")
            }
            RecordedUtterance(
                wavFile = file,
                durationMs = durationMs,
                pcmBytesCount = totalPcmBytesWritten
            )
        }
    }

    override suspend fun cancelRecording() = mutex.withLock {
        stopRecordingInternal(discard = true)
    }
    suspend fun cancelRecordingIfOwned(file:File)=mutex.withLock {
        if(activeFile?.canonicalFile==file.canonicalFile)stopRecordingInternal(discard=true)
    }

    private suspend fun stopRecordingInternal(discard: Boolean) {
        val job = recordingJob
        recordingJob = null
        if (job != null) {
            job.cancel()
            job.join()
        }
        if (discard) {
            activeFile?.delete()
        }
        activeFile = null
    }

    private fun computeNormalizedRms(pcm16Le: ByteArray, length: Int): Float {
        val sampleCount = length / 2
        if (sampleCount <= 0) return 0f
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm16Le[i].toInt() and 0xFF
            val hi = pcm16Le[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSq += sample * sample
            i += 2
        }
        val rms = sqrt(sumSq / sampleCount).toFloat()
        return (rms * 3.2f).coerceIn(0f, 1f)
    }

    companion object {
        private const val MIN_VALID_UTTERANCE_MS = 350L
    }
}
