package com.eloise.app.core

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TtsServiceSettingsTest {
    @get:Rule val temp=TemporaryFolder()
    private class MemoryDataStore:DataStore<Preferences>{
        val value=MutableStateFlow<Preferences>(emptyPreferences());var fail=false
        override val data:Flow<Preferences> = value
        override suspend fun updateData(transform:suspend(Preferences)->Preferences):Preferences {
            if(fail)throw IOException("fixture settings failure")
            return transform(value.value).also{value.value=it}
        }
    }
    @Test fun legacyConfigDefaultsToEdgeAndDoesNotContainAnyCredentialField() {
        val config=EloiseJson.instance.decodeFromString<AppConfigurationState>("""{"spokenLevel":4}""")
        assertEquals(TtsService.EDGE,config.ttsService);assertEquals(QwenTtsRegion.BEIJING,config.qwenTtsRegion)
        assertFalse(EloiseJson.instance.encodeToString(config).contains("contract-key"))
        assertEquals("wss://dashscope.aliyuncs.com/api-ws/v1/inference",QwenTtsRegion.BEIJING.endpoint)
        assertTrue(ExternalTtsProtocol.ELEVEN_ENDPOINT.contains("model_id=eleven_v4_turbo"));assertTrue(ExternalTtsProtocol.ELEVEN_ENDPOINT.contains("output_format=pcm_24000"))
    }
    @Test fun savingSeparatesProviderKeysAndPreservesTheDeepSeekKeyAndOtherSettings()=runBlocking {
        val ds=MemoryDataStore();val store=ProviderSettingsStore(ds);val vault=InMemoryCredentialStore(mapOf("deepseek" to "deepseek-fixture"))
        store.update{it.copy(spokenLevel=5,selectedCompanionId="ursula")};val original=store.strictSnapshot()
        val settings=TtsServiceSettings(store,vault)
        settings.save(TtsService.QWEN,QwenTtsRegion.BEIJING," qwen-contract-key ")
        settings.save(TtsService.ELEVENLABS,QwenTtsRegion.BEIJING,"eleven-contract-key")
        assertEquals("qwen-contract-key",vault.getSecret(TtsService.QWEN.credentialAlias!!));assertEquals("eleven-contract-key",vault.getSecret(TtsService.ELEVENLABS.credentialAlias!!))
        assertEquals("deepseek-fixture",vault.getSecret("deepseek"))
        assertEquals(original.copy(ttsService=TtsService.ELEVENLABS),store.strictSnapshot())
        assertFalse(ds.value.value.toString().contains("contract-key"))
        settings.save(TtsService.QWEN,QwenTtsRegion.SINGAPORE,"")
        assertEquals("qwen-contract-key",vault.getSecret(TtsService.QWEN.credentialAlias!!))
        assertEquals(QwenTtsRegion.SINGAPORE,store.strictSnapshot().qwenTtsRegion)
    }
    @Test fun missingInvalidOrBusyConfigurationCannotChangeSettingsOrKeys()=runBlocking {
        val store=ProviderSettingsStore(MemoryDataStore());val vault=InMemoryCredentialStore();val settings=TtsServiceSettings(store,vault)
        for(key in listOf("","bad\nkey","x".repeat(4097)))assertTrue(runCatching{settings.save(TtsService.QWEN,QwenTtsRegion.BEIJING,key)}.isFailure)
        assertTrue(runCatching{TtsServiceSettings(store,vault){false}.save(TtsService.QWEN,QwenTtsRegion.BEIJING,"fixture")}.isFailure)
        assertEquals(AppConfigurationState(),store.strictSnapshot());assertFalse(vault.hasSecret(TtsService.QWEN.credentialAlias!!))
    }
    @Test fun failedPreferenceCommitRollsBackBothNewAndExistingKeys()=runBlocking {
        val ds=MemoryDataStore();val store=ProviderSettingsStore(ds);val vault=InMemoryCredentialStore();val settings=TtsServiceSettings(store,vault)
        ds.fail=true;assertTrue(runCatching{settings.save(TtsService.QWEN,QwenTtsRegion.BEIJING,"new-contract-key")}.isFailure)
        assertFalse(vault.hasSecret(TtsService.QWEN.credentialAlias!!))
        vault.putSecret(TtsService.QWEN.credentialAlias!!,"original-contract-key")
        assertTrue(runCatching{settings.save(TtsService.QWEN,QwenTtsRegion.BEIJING,"replacement-contract-key")}.isFailure)
        assertEquals("original-contract-key",vault.getSecret(TtsService.QWEN.credentialAlias!!));assertEquals(AppConfigurationState(),store.strictSnapshot())
    }
    @Test fun removalDisablesOnlyTheActiveServiceAndDoesNotDeleteOtherCredentials()=runBlocking {
        val store=ProviderSettingsStore(MemoryDataStore());val vault=InMemoryCredentialStore();val settings=TtsServiceSettings(store,vault)
        settings.save(TtsService.QWEN,QwenTtsRegion.BEIJING,"qwen-contract-key");settings.save(TtsService.ELEVENLABS,QwenTtsRegion.BEIJING,"eleven-contract-key")
        settings.removeKey(TtsService.QWEN);assertEquals(TtsService.ELEVENLABS,store.strictSnapshot().ttsService);assertFalse(vault.hasSecret(TtsService.QWEN.credentialAlias!!))
        settings.removeKey(TtsService.ELEVENLABS);assertEquals(TtsService.EDGE,store.strictSnapshot().ttsService);assertFalse(vault.hasSecret(TtsService.ELEVENLABS.credentialAlias!!))
    }
    @Test fun leavingTheEditorDuringCommitCannotLeaveSelectionWithoutItsNewKey()=runBlocking {
        val store=ProviderSettingsStore(MemoryDataStore());val base=InMemoryCredentialStore()
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val vault=object:CredentialStore by base {
            override suspend fun putSecret(alias:String,secret:String){base.putSecret(alias,secret);entered.complete(Unit);release.await()}
        }
        val job=launch{TtsServiceSettings(store,vault).save(TtsService.QWEN,QwenTtsRegion.BEIJING,"qwen-contract-key")}
        entered.await();job.cancel();release.complete(Unit);job.join()
        assertEquals(TtsService.QWEN,store.strictSnapshot().ttsService)
        assertEquals("qwen-contract-key",base.getSecret(TtsService.QWEN.credentialAlias!!))
    }
    @Test fun selectedServiceAndRegionSurviveRealDataStoreRestartWithoutStoringKeys()=runBlocking {
        val file=File(temp.newFolder(),"tts.preferences_pb")
        val vault=InMemoryCredentialStore()
        suspend fun open(block:suspend(ProviderSettingsStore)->Unit){val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
            try{block(ProviderSettingsStore(PreferenceDataStoreFactory.create(scope=scope,produceFile={file})))}finally{scope.coroutineContext.job.cancelAndJoin()}}
        open{TtsServiceSettings(it,vault).save(TtsService.QWEN,QwenTtsRegion.SINGAPORE,"qwen-contract-key")}
        open{assertEquals(TtsService.QWEN,it.strictSnapshot().ttsService);assertEquals(QwenTtsRegion.SINGAPORE,it.strictSnapshot().qwenTtsRegion)}
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("qwen-contract-key"))
    }
    private class Stub(private val name:String):TtsProtocol {
        override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{textChunks.collect{};emit(TtsStreamChunk.Completed(name))}
        override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float)=File(name)
    }
    @Test fun routingFreezesAProviderPerPreparedReplyAndUsesTheSelectionForManualPlayback()=runBlocking {
        var config=AppConfigurationState();val vault=InMemoryCredentialStore();val created=mutableListOf<TtsService>()
        val router=RoutedTtsProtocol(Stub("edge"),okhttp3.OkHttpClient(),temp.newFolder(),{config},vault,{service,_->created+=service;Stub(service.name)})
        val prepared=router.prepareReply(this)
        config=config.copy(ttsService=TtsService.QWEN)
        assertEquals("edge",(prepared.protocol.streamDialoguePcm(flowOf("Hello"),"x",1f).single() as TtsStreamChunk.Completed).finishCode)
        assertEquals(File("QWEN"),router.synthesizeCachedWav("Hello","x",1f))
        val qwen=router.prepareReply(this);config=config.copy(ttsService=TtsService.ELEVENLABS)
        assertEquals("QWEN",(qwen.protocol.streamDialoguePcm(flowOf("Hi"),"x",1f).single() as TtsStreamChunk.Completed).finishCode)
        assertEquals(File("ELEVENLABS"),router.synthesizeCachedWav("Hi","x",1f));assertEquals(listOf(TtsService.QWEN,TtsService.ELEVENLABS),created)
    }
    @Test fun missingSelectedKeyFailsBeforeTransportAndAllBuiltinsHaveSupportedDistinctMappings()=runBlocking {
        var config=AppConfigurationState(ttsService=TtsService.QWEN);val vault=InMemoryCredentialStore()
        val router=RoutedTtsProtocol(Stub("edge"),okhttp3.OkHttpClient(),temp.newFolder(),{config},vault)
        assertTrue(runCatching{router.validateSelectedCredential()}.isFailure)
        vault.putSecret(TtsService.QWEN.credentialAlias!!,"fixture");router.validateSelectedCredential()
        config=config.copy(ttsService=TtsService.EDGE);router.validateSelectedCredential()
        val voices=com.eloise.app.core.character.CompanionProfile.entries.map{it.voiceId}
        assertEquals(4,voices.map(ExternalTtsVoices::qwen).distinct().size);assertEquals(4,voices.map(ExternalTtsVoices::eleven).distinct().size)
        assertEquals(ExternalTtsVoices.qwen("unknown"),ExternalTtsVoices.qwen("en-US-AvaNeural"))
    }
}
