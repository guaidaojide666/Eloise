package com.eloise.app.core.provider

import com.eloise.app.core.storage.ProviderSettingsStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable enum class TtsService(val label:String,val credentialAlias:String?) {
    EDGE("Edge TTS",null), QWEN("Qwen","tts_qwen_api_key"), ELEVENLABS("ElevenLabs","tts_elevenlabs_api_key")
}
@Serializable enum class QwenTtsRegion(val label:String,val endpoint:String) {
    BEIJING("北京","wss://dashscope.aliyuncs.com/api-ws/v1/inference"),
    SINGAPORE("新加坡","wss://dashscope-intl.aliyuncs.com/api-ws/v1/inference")
}

/** Service keys remain in the encrypted vault; only the selection is stored in settings. */
class TtsServiceSettings(private val settings:ProviderSettingsStore,private val credentials:CredentialStore,
    private val canChange:()->Boolean={true}) {
    private val mutex=Mutex()
    suspend fun save(service:TtsService,region:QwenTtsRegion,keyDraft:String)=mutex.withLock {
        check(canChange()){"请先结束当前语音"}
        val alias=service.credentialAlias;val clean=keyDraft.trim()
        require(clean.length<=4096 && clean.none{it.isISOControl()}){"API Key 格式无效"}
        val previous=alias?.let{credentials.getSecret(it)}
        if(alias!=null)require(clean.isNotEmpty() || !previous.isNullOrBlank()){"请填写 ${service.label} API Key"}
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
            try {
                if(alias!=null && clean.isNotEmpty())credentials.putSecret(alias,clean)
                settings.update{check(canChange()){"请先结束当前语音"};it.copy(ttsService=service,qwenTtsRegion=region)}
            }catch(t:Throwable){
                if(alias!=null && clean.isNotEmpty()){
                    if(previous==null)credentials.deleteSecret(alias)else credentials.putSecret(alias,previous)
                }
                throw t
            }
        }
    }
    suspend fun removeKey(service:TtsService)=mutex.withLock {
        check(canChange()){"请先结束当前语音"}
        val alias=service.credentialAlias ?: return@withLock
        // Disable the service before removing its credential; never silently switch mid-reply.
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
            settings.update{check(canChange()){"请先结束当前语音"};if(it.ttsService==service)it.copy(ttsService=TtsService.EDGE)else it}
            credentials.deleteSecret(alias)
        }
    }
}

internal object ExternalTtsVoices {
    fun qwen(edgeVoice:String)=when(edgeVoice){
        "zh-CN-XiaoyiNeural"->"Annie_v3.1"
        "zh-TW-HsiaoChenNeural"->"Ava_v3.1"
        "en-IE-EmilyNeural"->"Emily_v3.1"
        else->"Abby_v3.1"
    }
    // Official Infinity voices; avoid Default voices that expire in December 2026.
    fun eleven(edgeVoice:String)=when(edgeVoice){
        "zh-CN-XiaoyiNeural"->"g7LVvkPWALzPxOQbF6OE"
        "zh-TW-HsiaoChenNeural"->"QtY3JBOUKEB5xzrRfOKc"
        "en-IE-EmilyNeural"->"22N9cF8z0o7y23njdyaY"
        else->"OZ0L6eISlOejga3XjDFt"
    }
}
