package com.eloise.app.core.provider

import com.eloise.app.core.audio.PcmFrameAssembler
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class DeepSeekAsrAdapter(
    private val httpClient: OkHttpClient,
    private val baseUrlProvider: () -> String,
    private val apiKeyProvider: suspend () -> String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val requestTimeoutMs:Long=45_000
) : AsrProtocol {

    override suspend fun transcribeWavFile(audioWavFile: File): AsrTranscription = withContext(ioDispatcher) {
        require(audioWavFile.isFile && audioWavFile.length() > 44L) {
            "录音文件过短或无效，请按住说话后再松开"
        }
        require(audioWavFile.length() <= MAX_ASR_BYTES) {
            "单段语音超过 8MB 上限，请缩短单次发言时长"
        }

        val apiKey = apiKeyProvider().trim()
        require(apiKey.isNotEmpty()) { "尚未配置 DeepSeek API Key" }

        val endpointUrl = UrlNormalizer.resolveDeepSeekAsrUrl(baseUrlProvider())
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                audioWavFile.name,
                audioWavFile.asRequestBody(WAV_MEDIA_TYPE)
            )
            .build()

        val req = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $apiKey")
            .post(multipart)
            .build()

        require(requestTimeoutMs>0)
        try {kotlinx.coroutines.withTimeout(requestTimeoutMs){
            val bodyStr=httpClient.executeAsr(req)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            try {
                val json=EloiseJson.instance.parseToJsonElement(bodyStr).jsonObject
                val text=requireNotNull(json["text"]?.jsonPrimitive?.contentOrNull)
                require(json["text"]?.jsonPrimitive?.isString==true && text.length<=20_000)
                val duration=json["duration_ms"]?.jsonPrimitive?.longOrNull
                require(duration==null || duration>=0)
                val id=json["request_id"]?.jsonPrimitive?.contentOrNull
                require(id==null || id.length<=200)
                AsrTranscription(id,text.trim(),duration)
            }catch(c:CancellationException){throw c}
            catch(_:Exception){throw IOException("语音识别返回格式无效，请重试")}
        }}catch(t:kotlinx.coroutines.TimeoutCancellationException){
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            throw IOException("语音识别超时，请重试")
        }
    }

    companion object {
        private const val MAX_ASR_BYTES = 8L * 1024L * 1024L
        private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
    }
}

class DeepSeekTtsAdapter(
    private val httpClient: OkHttpClient,
    private val baseUrlProvider: () -> String,
    private val apiKeyProvider: suspend () -> String,
    private val cacheDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : TtsProtocol {

    override fun streamDialoguePcm(
        textChunks: Flow<String>,
        voiceId: String,
        speed: Float
    ): Flow<TtsStreamChunk> = callbackFlow {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) {
            close(IllegalStateException("尚未配置 DeepSeek API Key"))
            return@callbackFlow
        }

        val cleanVoice = voiceId.trim().ifEmpty { "stella" }
        val wsUrl = UrlNormalizer.resolveDeepSeekTtsWsUrl(
            rawUrl = baseUrlProvider(),
            voiceId = cleanVoice,
            format = "pcm",
            filterMarkdown = true
        )
        val assembler = PcmFrameAssembler(gainMultiplier = 1.0f)

        val wsRequest = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $apiKey")
            .build()

        var senderJob: kotlinx.coroutines.Job? = null
        val socket = httpClient.newWebSocket(wsRequest, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                senderJob = launch(ioDispatcher) {
                    try {
                        textChunks.collect { sentence ->
                            val cleanSentence = sentence.trim()
                            if (cleanSentence.isNotEmpty()) {
                                val textEvent = buildJsonObject {
                                    put("event", "text")
                                    put("text", cleanSentence)
                                }.toString()
                                webSocket.send(textEvent)
                            }
                        }
                        webSocket.send("""{"event":"finish_text"}""")
                    } catch (ce: CancellationException) {
                        webSocket.cancel()
                        throw ce
                    } catch (t: Throwable) {
                        webSocket.cancel()
                        close(t)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val alignedPcm = assembler.pushChunk(bytes.toByteArray())
                if (alignedPcm.isNotEmpty()) {
                    trySend(
                        TtsStreamChunk.PcmFrame(
                            pcmBytes = alignedPcm,
                            format = PcmAudioFormat.DEEPSEEK_TTS_PCM_24K
                        )
                    )
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val eventObj = runCatching {
                    EloiseJson.instance.parseToJsonElement(text).jsonObject
                }.getOrNull() ?: return

                val eventType = eventObj["event"]?.jsonPrimitive?.contentOrNull
                if (eventType == "finish") {
                    val code = eventObj["code"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                    val msg = eventObj["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    webSocket.close(1000, "done")
                    if (code == "success") {
                        trySend(TtsStreamChunk.Completed(code))
                        close()
                    } else {
                        close(IOException("DeepSeek WS TTS 结束状态异常 ($code): $msg"))
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                senderJob?.cancel()
                val httpHint = response?.let { " (HTTP ${it.code})" }.orEmpty()
                close(IOException("DeepSeek WS TTS 连接中断$httpHint: ${t.message}", t))
            }
        })

        awaitClose {
            senderJob?.cancel()
            socket.cancel()
        }
    }.flowOn(ioDispatcher)

    override suspend fun synthesizeCachedWav(
        text: String,
        voiceId: String,
        speed: Float
    ): File = withContext(ioDispatcher) {
        val normalized = text.trim()
        require(normalized.isNotEmpty()) { "TTS 文本不能为空" }

        val cleanVoice = voiceId.trim().ifEmpty { "stella" }
        val cacheKey = Hashing.sha256Hex("deepseek|$cleanVoice|$speed|wav|$normalized")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val targetFile = File(cacheDir, "$cacheKey.wav")
        if (targetFile.isFile && targetFile.length() > 44L) {
            return@withContext targetFile
        }

        val apiKey = apiKeyProvider().trim()
        require(apiKey.isNotEmpty()) { "尚未配置 DeepSeek API Key" }

        val endpointUrl = UrlNormalizer.resolveDeepSeekTtsHttpUrl(baseUrlProvider())
        val payload = buildJsonObject {
            put("text", normalized)
            put("voice_id", cleanVoice)
            put("format", "wav")
            put("filter_markdown", true)
        }.toString()

        val req = Request.Builder()
            .url(endpointUrl)
            .header("Authorization", "Bearer $apiKey")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val bytes = httpClient.newCall(req).awaitBodyBytes()
        val tempFile = File(cacheDir, "$cacheKey.wav.tmp")
        tempFile.writeBytes(bytes)
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
        targetFile
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private suspend fun Call.awaitBodyBytes(): ByteArray = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCompleted) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty()
                    if (!cont.isCompleted) {
                        cont.resumeWithException(IOException("HTTP ${resp.code}: ${err.take(240)}"))
                    }
                } else {
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    if (!cont.isCompleted) cont.resume(bytes)
                }
            }
        }
    })
}
