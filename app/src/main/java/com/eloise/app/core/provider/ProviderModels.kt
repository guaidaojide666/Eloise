package com.eloise.app.core.provider

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ProviderType(val defaultBaseUrl: String) {
    DEEPSEEK("https://api.deepseek.com"),
    OPENAI_COMPATIBLE("https://api.openai.com/v1"),
    LOCAL_ONNX("local://onnx")
}

/**
 * Layer 1: Connection & Credential Reference.
 * Plaintext API keys are NEVER stored in ProviderConnection or serialized to JSON.
 */
@Serializable
data class ProviderConnection(
    val id: String,
    val displayName: String,
    val providerType: ProviderType,
    val baseUrl: String = providerType.defaultBaseUrl,
    val credentialAlias: String,
    val defaultChatModel: String = "deepseek-chat",
    val defaultVoiceId: String = "stella"
) {
    fun normalizedBaseUrl(): String = UrlNormalizer.normalizeBaseUrl(baseUrl, providerType)

    companion object {
        const val DEFAULT_DEEPSEEK_ID = "conn_deepseek_official"
        const val DEFAULT_DEEPSEEK_CREDENTIAL_ALIAS = "cred_deepseek_official"

        fun defaultDeepSeek(): ProviderConnection = ProviderConnection(
            id = DEFAULT_DEEPSEEK_ID,
            displayName = "DeepSeek Official",
            providerType = ProviderType.DEEPSEEK,
            baseUrl = ProviderType.DEEPSEEK.defaultBaseUrl,
            credentialAlias = DEFAULT_DEEPSEEK_CREDENTIAL_ALIAS,
            defaultChatModel = "deepseek-chat",
            defaultVoiceId = "stella"
        )
    }
}

/**
 * Unsaved settings form state passed directly into [ProviderDraftVerifier]
 * so "Test Connection" always validates what the user just typed rather than stale cache.
 */
data class ProviderConnectionDraft(
    val providerType: ProviderType,
    val rawBaseUrl: String,
    val rawApiKey: String,
    val chatModel: String = "deepseek-chat",
    val voiceId: String = "stella"
)

/**
 * Layer 2: Independent capability routing across Chat, ASR, TTS, and Pronunciation.
 */
@Serializable
sealed interface CapabilityBinding {
    @Serializable
    @SerialName("cloud_connection")
    data class Cloud(
        val connectionId: String,
        val modelOrVoiceOverride: String? = null,
        /** Polymorphic collision regression guard: explicit "type" field in payload */
        val type: String = "cloud"
    ) : CapabilityBinding

    @Serializable
    @SerialName("local_model_pack")
    data class LocalPack(
        val packId: String,
        val type: String = "local"
    ) : CapabilityBinding

    @Serializable
    @SerialName("disabled_capability")
    data class Disabled(
        val reason: String = "not_configured",
        val type: String = "disabled"
    ) : CapabilityBinding
}

@Serializable
data class CapabilityRoutingConfig(
    val chat: CapabilityBinding = CapabilityBinding.Cloud(ProviderConnection.DEFAULT_DEEPSEEK_ID, "deepseek-chat"),
    val asr: CapabilityBinding = CapabilityBinding.Cloud(ProviderConnection.DEFAULT_DEEPSEEK_ID),
    val tts: CapabilityBinding = CapabilityBinding.Cloud(ProviderConnection.DEFAULT_DEEPSEEK_ID, "stella"),
    val pronunciation: CapabilityBinding = CapabilityBinding.LocalPack(ModelPackCatalog.PHONEME_WAV2VEC2_GOPT.id)
)

object UrlNormalizer {
    private val KNOWN_ENDPOINT_SUFFIXES = listOf(
        "/v1/chat/completions",
        "/chat/completions",
        "/v1/tools/asr",
        "/tools/asr",
        "/v1/tools/tts",
        "/tools/tts"
    )

    fun normalizeBaseUrl(rawUrl: String?, providerType: ProviderType): String {
        if (providerType == ProviderType.LOCAL_ONNX) return ProviderType.LOCAL_ONNX.defaultBaseUrl
        val candidate = rawUrl?.trim().orEmpty()
        if (candidate.isEmpty()) {
            return providerType.defaultBaseUrl
        }

        val withScheme = when {
            candidate.startsWith("http://", ignoreCase = true) ||
                candidate.startsWith("https://", ignoreCase = true) -> candidate
            candidate.startsWith("ws://", ignoreCase = true) -> "http://" + candidate.substring(5)
            candidate.startsWith("wss://", ignoreCase = true) -> "https://" + candidate.substring(6)
            isLoopbackHost(candidate) -> "http://$candidate"
            else -> "https://$candidate"
        }

        var trimmed = withScheme.trimEnd('/')
        for (suffix in KNOWN_ENDPOINT_SUFFIXES) {
            if (trimmed.endsWith(suffix, ignoreCase = true)) {
                trimmed = trimmed.dropLast(suffix.length).trimEnd('/')
                break
            }
        }
        return trimmed.ifEmpty { providerType.defaultBaseUrl }
    }

    fun resolveChatCompletionsUrl(rawUrl: String?, providerType: ProviderType): String {
        val base = normalizeBaseUrl(rawUrl, providerType)
        return when (providerType) {
            ProviderType.DEEPSEEK -> "$base/chat/completions"
            ProviderType.OPENAI_COMPATIBLE -> {
                if (base.endsWith("/v1", ignoreCase = true)) {
                    "$base/chat/completions"
                } else {
                    "$base/v1/chat/completions"
                }
            }
            ProviderType.LOCAL_ONNX -> error("LOCAL_ONNX does not expose HTTP chat completions")
        }
    }

    fun resolveDeepSeekAsrUrl(rawUrl: String?): String {
        val base = stripTrailingV1(normalizeBaseUrl(rawUrl, ProviderType.DEEPSEEK))
        return "$base/v1/tools/asr"
    }

    fun resolveDeepSeekTtsHttpUrl(rawUrl: String?): String {
        val base = stripTrailingV1(normalizeBaseUrl(rawUrl, ProviderType.DEEPSEEK))
        return "$base/v1/tools/tts"
    }

    fun resolveDeepSeekTtsWsUrl(
        rawUrl: String?,
        voiceId: String = "stella",
        format: String = "pcm",
        filterMarkdown: Boolean = true
    ): String {
        val httpBase = stripTrailingV1(normalizeBaseUrl(rawUrl, ProviderType.DEEPSEEK))
        val wsBase = when {
            httpBase.startsWith("https://", ignoreCase = true) -> "wss://" + httpBase.substring(8)
            httpBase.startsWith("http://", ignoreCase = true) -> "ws://" + httpBase.substring(7)
            else -> "wss://$httpBase"
        }
        val encodedVoice = URLEncoder.encode(voiceId.trim().ifEmpty { "stella" }, StandardCharsets.UTF_8.name())
        val encodedFormat = URLEncoder.encode(format.trim().ifEmpty { "pcm" }, StandardCharsets.UTF_8.name())
        return "$wsBase/v1/tools/tts?voice_id=$encodedVoice&format=$encodedFormat&filter_markdown=$filterMarkdown"
    }

    private fun stripTrailingV1(baseUrl: String): String {
        return if (baseUrl.endsWith("/v1", ignoreCase = true)) {
            baseUrl.dropLast(3).trimEnd('/')
        } else {
            baseUrl
        }
    }

    private fun isLoopbackHost(hostAndPath: String): Boolean {
        val hostPart = hostAndPath.substringBefore('/').substringBefore(':').lowercase()
        return hostPart == "localhost" || hostPart == "127.0.0.1" || hostPart == "10.0.2.2"
    }

    fun isValidHttpUrl(url: String): Boolean = runCatching {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase()
        (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
}
