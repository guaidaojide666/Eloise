package com.eloise.app.core.provider

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.eloise.app.core.audio.AudioSamples
import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.model.PcmAudioFormat
import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.nio.FloatBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import kotlin.math.sqrt

class LocalVoiceServices(private val packs: ModelPackManager, private val cacheDir: File,
    private val kokoroVoice: () -> Int = { 3 }) {
    private val ortLock = Mutex()
    private val environment by lazy { OrtEnvironment.getEnvironment() }

    fun asr(cloud: AsrProtocol,allowCloudFallback:Boolean=true) = object : AsrProtocol {
        override suspend fun transcribeWavFile(audioWavFile: File): AsrTranscription = withContext(Dispatchers.IO) {
            val dir = packs.installedDirectory(ModelPackCatalog.ZIPFORMER_STREAMING_ASR)
                ?: if(allowCloudFallback)return@withContext cloud.transcribeWavFile(audioWavFile)
                    else error("离线识别包未就绪，请下载后重试，或在设置中选择云端识别")
            val recognizer = OnlineRecognizer(config = OnlineRecognizerConfig(
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = File(dir, "encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx").path,
                        decoder = File(dir, "decoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx").path,
                        joiner = File(dir, "joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx").path
                    ), tokens = File(dir, "tokens.txt").path, numThreads = 2, modelType = "zipformer2"
                ), enableEndpoint = false
            ))
            val stream = recognizer.createStream()
            try {
                val samples = AudioSamples.readWav(audioWavFile)
                for (offset in samples.indices step 1600) {
                    currentCoroutineContext().ensureActive()
                    stream.acceptWaveform(samples.copyOfRange(offset, minOf(offset + 1600, samples.size)), 16000)
                    while (recognizer.isReady(stream)) recognizer.decode(stream)
                }
                stream.acceptWaveform(FloatArray(4800), 16000)
                stream.inputFinished()
                while (recognizer.isReady(stream)) recognizer.decode(stream)
                AsrTranscription(null, recognizer.getResult(stream).text, samples.size * 1000L / 16000)
            } finally { stream.release(); recognizer.release() }
        }
    }

    private fun kokoro(dir: File, voice: Int) = OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(
        kokoro = OfflineTtsKokoroModelConfig(
            model = File(dir, "model.int8.onnx").path,
            voices = File(dir, "voices.bin").path,
            tokens = File(dir, "tokens.txt").path,
            lexicon = File(dir, if (voice in 20..27) "lexicon-gb-en.txt" else "lexicon-us-en.txt").path,
            lang = if (voice in 20..27) "en-gb" else "en-us"
        ), numThreads = 2
    )))

    fun tts(cloud: TtsProtocol, voiceOverride: Int? = null) = object : TtsProtocol {
        override fun streamDialoguePcm(textChunks: Flow<String>, voiceId: String, speed: Float): Flow<TtsStreamChunk> = flow {
            val dir = packs.installedDirectory(ModelPackCatalog.KOKORO_MULTIVOICE_TTS)
            if (dir == null) {
                cloud.streamDialoguePcm(textChunks, voiceId, speed).collect { emit(it) }
                return@flow
            }
            val voice = (voiceOverride ?: kokoroVoice()).takeIf { it in listOf(3, 16, 21, 26) } ?: 3
            val engine = kokoro(dir, voice)
            try {
                textChunks.collect { text ->
                    currentCoroutineContext().ensureActive()
                    val audio = engine.generate(text, sid = voice, speed = speed)
                    val pcm = pcmBytes(audio.samples)
                    for (offset in pcm.indices step 4800) {
                        currentCoroutineContext().ensureActive()
                        emit(TtsStreamChunk.PcmFrame(pcm.copyOfRange(offset, minOf(offset + 4800, pcm.size)),
                            PcmAudioFormat(audio.sampleRate, 1, 16)))
                    }
                }
                emit(TtsStreamChunk.Completed("local_kokoro"))
            } finally { engine.release() }
        }.flowOn(Dispatchers.IO)

        override suspend fun synthesizeCachedWav(text: String, voiceId: String, speed: Float): File =
            withContext(Dispatchers.IO) {
                val dir = packs.installedDirectory(ModelPackCatalog.KOKORO_MULTIVOICE_TTS)
                    ?: return@withContext cloud.synthesizeCachedWav(text, voiceId, speed)
                val voice = (voiceOverride ?: kokoroVoice()).takeIf { it in listOf(3, 16, 21, 26) } ?: 3
                val engine = kokoro(dir, voice)
                try {
                    val audio = engine.generate(text, voice, speed)
                    cacheDir.mkdirs()
                    File.createTempFile("kokoro-", ".wav", cacheDir).apply {
                        writeBytes(WavCodec.encodePcm16ToWavBytes(pcmBytes(audio.samples), PcmAudioFormat(audio.sampleRate, 1, 16)))
                    }
                } finally { engine.release() }
            }
    }

    suspend fun isTurnComplete(samples: FloatArray): Boolean = withContext(Dispatchers.IO) {
        val dir = packs.installedDirectory(ModelPackCatalog.SMART_TURN_V3) ?: return@withContext true
        ortLock.withLock {
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                environment.createSession(File(dir, "smart-turn-v3.2-cpu.onnx").path, options).use { session ->
                    OnnxTensor.createTensor(environment, FloatBuffer.wrap(WhisperFeatures.extract(samples)), longArrayOf(1, 80, 800)).use { tensor ->
                        session.run(mapOf("input_features" to tensor)).use { result ->
                            (result[0] as OnnxTensor).floatBuffer.get(0) > 0.5f
                        }
                    }
                }
            }
        }
    }

    suspend fun phonemes(wav: File): String? = withContext(Dispatchers.IO) {
        val dir = packs.installedDirectory(ModelPackCatalog.PHONEME_WAV2VEC2_GOPT) ?: return@withContext null
        ortLock.withLock {
            val source = AudioSamples.readWav(wav).takeLast(8 * 16000).toFloatArray()
            if (source.isEmpty()) return@withLock null
            val mean = source.average()
            val scale = sqrt(source.sumOf { (it - mean) * (it - mean) } / source.size + 1e-7)
            for (i in source.indices) source[i] = ((source[i] - mean) / scale).toFloat()
            val vocab = Json.parseToJsonElement(File(dir, "vocab.json").readText()).jsonObject
            val byId = vocab.entries.associate { it.value.jsonPrimitive.int to it.key }
            val blank = vocab.getValue("<pad>").jsonPrimitive.int
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                environment.createSession(File(dir, "phonemes.onnx").path, options).use { session ->
                    OnnxTensor.createTensor(environment, FloatBuffer.wrap(source), longArrayOf(1, source.size.toLong())).use { tensor ->
                        session.run(mapOf("input_values" to tensor)).use { result ->
                            val output = result[0] as OnnxTensor
                            val values = output.floatBuffer
                            val width = byId.size
                            var previous = -1
                            val phones = mutableListOf<String>()
                            repeat(values.remaining() / width) {
                                var best = 0
                                var score = Float.NEGATIVE_INFINITY
                                repeat(width) { id ->
                                    val value = values.get()
                                    if (value > score) { score = value; best = id }
                                }
                                if (best != blank && best != previous) byId[best]?.let { if (!it.startsWith("<")) phones += it }
                                previous = best
                            }
                            phones.joinToString(" ")
                        }
                    }
                }
            }
        }
    }

    private fun pcmBytes(samples: FloatArray): ByteArray = ByteArray(samples.size * 2).also { bytes ->
        samples.forEachIndexed { i, sample ->
            val value = (sample * 32767).toInt().coerceIn(-32768, 32767)
            bytes[i * 2] = value.toByte()
            bytes[i * 2 + 1] = (value shr 8).toByte()
        }
    }
}
