package com.eloise.app.core.provider

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.eloise.app.core.audio.AudioSamples
import com.eloise.app.core.model.AccentStandard
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Audio -> Whisper-CTC -> Viterbi -> GOP -> released human-score-trained GBM. No LLM scores. */
class OnnxPronunciationEvaluator(context: Context) : PronunciationEvaluator {
    private val appContext = context.applicationContext
    private val lock = Mutex()
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private var loaded: Model? = null
    private data class Model(val session: OrtSession, val vocab: List<String>, val outputWidth: Int,
                             val lexicon: PronunciationLexicon, val regressor: PronunciationRegressor)

    override suspend fun evaluate(utteranceWavFile: File, referenceEnglishText: String,
                                  accent: AccentStandard): PronunciationAssessmentResult = withContext(Dispatchers.IO) {
        try {
            require(accent == AccentStandard.US) { "当前评分器使用美音词典；英音评分尚未校准" }
            lock.withLock {
                currentCoroutineContext().ensureActive()
                validateWav(utteranceWavFile)
                val samples = AudioSamples.readWav(utteranceWavFile)
                require(samples.size in 4800..480000) { "发音评分支持 0.3–30 秒录音，请缩短后重试" }
                require(sqrt(samples.sumOf { it.toDouble() * it } / samples.size) >= 0.003) { "录音音量过低，无法可靠评分" }
                val model = loaded ?: loadModel().also { loaded = it }
                val words = model.lexicon.words(referenceEnglishText)
                val phones = words.flatMap { it.phones }
                require(phones.size <= 300) { "参考文本过长，请分句评估" }
                val ids = phones.map { phone ->
                    model.vocab.indexOf(phone).also { require(it > 0) { "评分模型不支持音素 $phone" } }
                }.toIntArray()
                val mel = PronunciationMel.extract(samples)
                currentCoroutineContext().ensureActive()
                val logits = OnnxTensor.createTensor(environment, FloatBuffer.wrap(mel), longArrayOf(1, 80, 3000)).use { input ->
                    model.session.run(mapOf("mel" to input)).use { result ->
                        val tensor = result[0] as OnnxTensor
                        val buffer = tensor.floatBuffer
                        require(buffer.remaining() == 1500 * model.outputWidth) { "发音模型输出形状不匹配" }
                        FloatArray(buffer.remaining()).also { buffer.get(it) }
                    }
                }
                currentCoroutineContext().ensureActive()
                val frames = minOf(1500, samples.size / 320)
                val spans = PronunciationMath.align(logits, model.outputWidth, frames, ids)
                var offset = 0
                val phoneScores = mutableListOf<PhonePronunciationScore>()
                val wordScores = words.map { word ->
                    val scores = word.phones.map { phone ->
                        val span = spans[offset++]
                        val score = (model.regressor.predict(span.features) * 50).roundToInt()
                        PhonePronunciationScore(word.text, phone, score, span.startFrame * 20L, span.endFrame * 20L)
                            .also { phoneScores += it }
                    }
                    WordPronunciationScore(word.text, scores.map { it.accuracyScore }.average().roundToInt(),
                        startMs = scores.first().startMs, endMs = scores.last().endMs)
                }
                PronunciationAssessmentResult.Scored(
                    overallAccuracy = phoneScores.map { it.accuracyScore }.average().roundToInt(),
                    wordScores = wordScores, diagnoses = emptyList(), phoneScores = phoneScores
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            PronunciationAssessmentResult.Unavailable(error.message ?: "发音评估暂不可用")
        }
    }

    private fun loadModel(): Model {
        val root = File(appContext.noBackupFilesDir, "pronunciation-v1").apply { mkdirs() }
        val manifest = Json.parseToJsonElement(appContext.assets.open("pronunciation/manifest.json").bufferedReader().use { it.readText() }).jsonObject
        val files = manifest.getValue("files").jsonObject
        files.forEach { (name, info) ->
            require(!name.contains('/') && !name.contains('\\'))
            val expected = info.jsonObject.getValue("sha256").jsonPrimitive.content
            val target = File(root, name)
            if (!target.isFile || hash(target) != expected) {
                val temp = File(root, "$name.tmp")
                appContext.assets.open("pronunciation/$name").use { input -> temp.outputStream().use { input.copyTo(it) } }
                require(hash(temp) == expected) { "发音模型校验失败：$name" }
                check(temp.renameTo(target)) { "无法安装发音模型" }
            }
        }
        val config = Json.parseToJsonElement(File(root, "config.json").readText()).jsonObject
        val vocab = config.getValue("vocab").jsonArray.map { it.jsonPrimitive.content }
        val lexicon = File(root, "cmudict.dict").useLines { PronunciationLexicon(it) }
        val regressor = PronunciationRegressor.parse(File(root, "regressor.json").readText())
        val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            environment.createSession(File(root, "encoder-int8.onnx").path, options)
        }
        return Model(session, vocab, config.getValue("output_dim").jsonPrimitive.int, lexicon, regressor)
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) { val size = input.read(buffer); if (size < 0) break; digest.update(buffer, 0, size) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun validateWav(file: File) {
        val bytes = file.readBytes()
        require(bytes.size >= 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "请提供 WAV 录音" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val size = buffer.getInt(offset + 4)
            require(size >= 0 && offset.toLong() + 8 + size <= bytes.size) { "WAV 文件不完整" }
            if (String(bytes, offset, 4) == "fmt ") {
                require(size >= 16 && buffer.getShort(offset + 8).toInt() == 1 &&
                    buffer.getShort(offset + 10).toInt() == 1 && buffer.getInt(offset + 12) == 16000 &&
                    buffer.getShort(offset + 22).toInt() == 16) { "评分需要 16 kHz 单声道 PCM16 录音" }
                return
            }
            offset += 8 + size + size % 2
        }
        error("WAV 缺少格式信息")
    }
}
