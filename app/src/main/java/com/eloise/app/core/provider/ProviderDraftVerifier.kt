package com.eloise.app.core.provider

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.telemetry.MonotonicClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class CapabilityProbeResult(
    val capabilityName: String,
    val passed: Boolean,
    val endpointUrl: String,
    val latencyMs: Long,
    val httpCode: Int?,
    val message: String
)

data class DraftVerificationReport(
    val normalizedBaseUrl: String,
    val chat: CapabilityProbeResult,
    val asr: CapabilityProbeResult,
    val tts: CapabilityProbeResult
) {
    val allPassed: Boolean get() = chat.passed && asr.passed && tts.passed
}

/**
 * Verifies an UNSAVED [ProviderConnectionDraft] directly against DeepSeek / OpenAI-compatible
 * endpoints so the user gets honest per-capability feedback before saving.
 */
class ProviderDraftVerifier(
    private val httpClient: OkHttpClient,
    private val clock: MonotonicClock,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun verifyAll(draft: ProviderConnectionDraft): DraftVerificationReport = withContext(ioDispatcher) {
        val cleanKey = draft.rawApiKey.trim()
        val normalizedBase = UrlNormalizer.normalizeBaseUrl(draft.rawBaseUrl, draft.providerType)
        if (cleanKey.isEmpty()) {
            val missing = CapabilityProbeResult(
                capabilityName = "",
                passed = false,
                endpointUrl = normalizedBase,
                latencyMs = 0L,
                httpCode = null,
                message = "API Key 不能为空"
            )
            return@withContext DraftVerificationReport(
                normalizedBaseUrl = normalizedBase,
                chat = missing.copy(capabilityName = "Chat"),
                asr = missing.copy(capabilityName = "ASR"),
                tts = missing.copy(capabilityName = "TTS")
            )
        }

        val chatResult = probeChat(draft, cleanKey)
        val asrResult = probeAsr(draft, cleanKey)
        val ttsResult = probeTts(draft, cleanKey)
        DraftVerificationReport(
            normalizedBaseUrl = normalizedBase,
            chat = chatResult,
            asr = asrResult,
            tts = ttsResult
        )
    }

    suspend fun probeChat(draft: ProviderConnectionDraft, apiKey: String = draft.rawApiKey.trim()): CapabilityProbeResult =
        withContext(ioDispatcher) {
            val url = UrlNormalizer.resolveChatCompletionsUrl(draft.rawBaseUrl, draft.providerType)
            val startNs = clock.elapsedNanos()
            runCatching {
                val payload = buildJsonObject {
                    put("model", draft.chatModel.trim().ifEmpty { "deepseek-chat" })
                    put("stream", false)
                    put("max_tokens", 4)
                    put("messages", buildJsonArray {
                        add(buildJsonObject {
                            put("role", "user")
                            put("content", "Say OK")
                        })
                    })
                }.toString()

                val req = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $apiKey")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val latencyMs = nanosToMs(clock.elapsedNanos() - startNs)
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@withContext CapabilityProbeResult(
                            capabilityName = "Chat",
                            passed = false,
                            endpointUrl = url,
                            latencyMs = latencyMs,
                            httpCode = resp.code,
                            message = "HTTP ${resp.code}: ${bodyStr.take(160)}"
                        )
                    }
                    val hasChoices = EloiseJson.instance.parseToJsonElement(bodyStr)
                        .jsonObject.containsKey("choices")
                    CapabilityProbeResult(
                        capabilityName = "Chat",
                        passed = hasChoices,
                        endpointUrl = url,
                        latencyMs = latencyMs,
                        httpCode = resp.code,
                        message = if (hasChoices) "对话接口正常 (${latencyMs}ms)" else "响应缺少 choices 字段"
                    )
                }
            }.getOrElse { e ->
                CapabilityProbeResult(
                    capabilityName = "Chat",
                    passed = false,
                    endpointUrl = url,
                    latencyMs = nanosToMs(clock.elapsedNanos() - startNs),
                    httpCode = null,
                    message = e.message ?: "网络连接失败"
                )
            }
        }

    suspend fun probeAsr(draft: ProviderConnectionDraft, apiKey: String = draft.rawApiKey.trim()): CapabilityProbeResult =
        withContext(ioDispatcher) {
            if (draft.providerType != ProviderType.DEEPSEEK) {
                return@withContext CapabilityProbeResult(
                    capabilityName = "ASR",
                    passed = false,
                    endpointUrl = draft.rawBaseUrl,
                    latencyMs = 0L,
                    httpCode = null,
                    message = "当前仅内置 DeepSeek /v1/tools/asr 探测"
                )
            }
            val url = UrlNormalizer.resolveDeepSeekAsrUrl(draft.rawBaseUrl)
            val startNs = clock.elapsedNanos()
            runCatching {
                val silentWav = WavCodec.encodePcm16ToWavBytes(
                    pcmBytes = ByteArray(PcmAudioFormat.MIC_RECORD_PCM_16K.durationMsToAlignedBytes(250)),
                    format = PcmAudioFormat.MIC_RECORD_PCM_16K
                )
                val multipart = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file",
                        "probe.wav",
                        silentWav.toRequestBody(WAV_MEDIA_TYPE)
                    )
                    .build()

                val req = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $apiKey")
                    .post(multipart)
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val latencyMs = nanosToMs(clock.elapsedNanos() - startNs)
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        return@withContext CapabilityProbeResult(
                            capabilityName = "ASR",
                            passed = false,
                            endpointUrl = url,
                            latencyMs = latencyMs,
                            httpCode = resp.code,
                            message = "HTTP ${resp.code}: ${bodyStr.take(160)}"
                        )
                    }
                    val jsonObj = EloiseJson.instance.parseToJsonElement(bodyStr).jsonObject
                    val valid = jsonObj.containsKey("text") || jsonObj.containsKey("request_id")
                    CapabilityProbeResult(
                        capabilityName = "ASR",
                        passed = valid,
                        endpointUrl = url,
                        latencyMs = latencyMs,
                        httpCode = resp.code,
                        message = if (valid) "语音识别接口正常 (${latencyMs}ms)" else "响应格式异常"
                    )
                }
            }.getOrElse { e ->
                CapabilityProbeResult(
                    capabilityName = "ASR",
                    passed = false,
                    endpointUrl = url,
                    latencyMs = nanosToMs(clock.elapsedNanos() - startNs),
                    httpCode = null,
                    message = e.message ?: "ASR 连接异常"
                )
            }
        }

    suspend fun probeTts(draft: ProviderConnectionDraft, apiKey: String = draft.rawApiKey.trim()): CapabilityProbeResult =
        withContext(ioDispatcher) {
            if (draft.providerType != ProviderType.DEEPSEEK) {
                return@withContext CapabilityProbeResult(
                    capabilityName = "TTS",
                    passed = false,
                    endpointUrl = draft.rawBaseUrl,
                    latencyMs = 0L,
                    httpCode = null,
                    message = "当前仅内置 DeepSeek /v1/tools/tts 探测"
                )
            }
            val url = UrlNormalizer.resolveDeepSeekTtsHttpUrl(draft.rawBaseUrl)
            val startNs = clock.elapsedNanos()
            runCatching {
                val payload = buildJsonObject {
                    put("text", "Hi.")
                    put("voice_id", draft.voiceId.trim().ifEmpty { "stella" })
                    put("format", "pcm")
                    put("filter_markdown", true)
                }.toString()

                val req = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $apiKey")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    val latencyMs = nanosToMs(clock.elapsedNanos() - startNs)
                    if (!resp.isSuccessful) {
                        val errText = resp.body?.string().orEmpty()
                        return@withContext CapabilityProbeResult(
                            capabilityName = "TTS",
                            passed = false,
                            endpointUrl = url,
                            latencyMs = latencyMs,
                            httpCode = resp.code,
                            message = "HTTP ${resp.code}: ${errText.take(160)}"
                        )
                    }
                    val audioBytes = resp.body?.bytes() ?: ByteArray(0)
                    val ok = audioBytes.size >= 32
                    CapabilityProbeResult(
                        capabilityName = "TTS",
                        passed = ok,
                        endpointUrl = url,
                        latencyMs = latencyMs,
                        httpCode = resp.code,
                        message = if (ok) "语音合成正常 (${audioBytes.size} bytes, ${latencyMs}ms)" else "返回音频为空"
                    )
                }
            }.getOrElse { e ->
                CapabilityProbeResult(
                    capabilityName = "TTS",
                    passed = false,
                    endpointUrl = url,
                    latencyMs = nanosToMs(clock.elapsedNanos() - startNs),
                    httpCode = null,
                    message = e.message ?: "TTS 连接异常"
                )
            }
        }

    private fun nanosToMs(nanos: Long): Long = (nanos.coerceAtLeast(0L)) / 1_000_000L

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()
    }
}
