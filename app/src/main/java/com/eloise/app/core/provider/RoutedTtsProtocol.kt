package com.eloise.app.core.provider

import com.eloise.app.core.storage.AppConfigurationState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient

/** Freeze provider selection for a complete reply; Edge remains the compatible default. */
class RoutedTtsProtocol(private val edge:TtsProtocol,http:OkHttpClient,private val cache:File,
    private val configuration:()->AppConfigurationState,private val credentials:CredentialStore,
    private val externalFactory:((TtsService,QwenTtsRegion)->TtsProtocol)?=null):TtsProtocol {
    private val http=http.newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private val external=java.util.concurrent.ConcurrentHashMap<Pair<TtsService,QwenTtsRegion>,TtsProtocol>()
    private fun selected():TtsProtocol {
        val config=configuration();if(config.ttsService==TtsService.EDGE)return edge
        return external.getOrPut(config.ttsService to config.qwenTtsRegion){
            externalFactory?.let{return@getOrPut it(config.ttsService,config.qwenTtsRegion)}
            val service=config.ttsService
            ExternalTtsProtocol(service,config.qwenTtsRegion,{credentials.getSecret(checkNotNull(service.credentialAlias))},http,
                File(cache,"${service.name.lowercase()}-${config.qwenTtsRegion.name.lowercase()}"))
        }
    }
    suspend fun validateSelectedCredential(){
        val service=configuration().ttsService
        service.credentialAlias?.let{check(credentials.hasSecret(it)){"请在设置 → 语音合成中填写 ${service.label} API Key"}}
    }
    override val supportsCachedStreamFallback=false
    override fun prepareReply(scope:CoroutineScope)=selected().prepareReply(scope)
    override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow{emitAll(selected().streamDialoguePcm(textChunks,voiceId,speed))}
    override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float)=selected().synthesizeCachedWav(text,voiceId,speed)
}
