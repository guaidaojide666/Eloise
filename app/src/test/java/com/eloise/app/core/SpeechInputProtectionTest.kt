package com.eloise.app.core

import com.eloise.app.core.audio.*
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.provider.InMemoryCredentialStore
import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechInputProtectionTest {
    @get:Rule val temp=TemporaryFolder()
    private val owner=FloatArray(192){if(it==0)1f else 0f}
    private val other=FloatArray(192){if(it==1)1f else 0f}
    private class Backend(var vectors:List<FloatArray>):SpeechProtectionBackend {
        var cleanCalls=0;var voicedCalls=0;var voiceLength:Int?=null
        override suspend fun clean(samples:FloatArray)=samples.map{it*.5f}.toFloatArray().also{cleanCalls++}
        override suspend fun voicedSamples(samples:FloatArray)=samples.copyOf(voiceLength ?: samples.size).also{voicedCalls++}
        override suspend fun embeddings(voiced:FloatArray)=vectors
    }
    private fun audio(dir:File=temp.newFolder(),seconds:Int=8)=File(dir,"sample.wav").apply{
        writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(16000*2*seconds){if(it%2==0)64 else 10},PcmAudioFormat.MIC_RECORD_PCM_16K))
    }
    private suspend fun template(vault:InMemoryCredentialStore){vault.putSecret(UserVoiceTemplate.ALIAS,EloiseJson.instance.encodeToString(
        UserVoiceTemplate(modelSha256=UserVoiceTemplate.SPEAKER_MODEL_SHA,embedding=owner.toList(),createdAt=1)))}
    @Test fun similarityRejectsOtherUncertainAndMixedWindowsInsteadOfSelectingOnlyTheBest() {
        assertEquals(1f,VoiceSimilarity.cosine(owner,owner),.0001f);assertEquals(0f,VoiceSimilarity.cosine(owner,other),.0001f)
        assertTrue(VoiceSimilarity.accepts(listOf(.9f,.8f)))
        for(scores in listOf(emptyList(),listOf(.9f,.1f),listOf(.51f),listOf(.58f,.59f),listOf(Float.NaN)))assertFalse(VoiceSimilarity.accepts(scores))
        assertTrue(runCatching{VoiceSimilarity.normalized(FloatArray(192))}.isFailure)
        assertTrue(runCatching{VoiceSimilarity.cosine(owner,FloatArray(3))}.isFailure)
    }
    @Test fun disabledModeUsesOriginalWithoutInferenceOrTemplateAccess()=runBlocking {
        val backend=Backend(listOf(owner));val file=audio();val filter=SpeechInputProtection(backend,InMemoryCredentialStore(),{false},{false},temp.newFolder(),file.parentFile)
        filter.prepare(file).use{assertEquals(file,it.file)}
        assertTrue(file.exists());assertEquals(0,backend.cleanCalls);assertEquals(0,backend.voicedCalls)
    }
    @Test fun acceptedAudioUsesTemporaryCleanupWhileLeavingOriginalBytesForScoring()=runBlocking {
        val backend=Backend(listOf(owner,owner));val vault=InMemoryCredentialStore();template(vault)
        val file=audio();val original=file.readBytes();val cache=temp.newFolder();val filter=SpeechInputProtection(backend,vault,{true},{true},cache,file.parentFile)
        val prepared=filter.prepare(file);assertNotEquals(file,prepared.file);assertNotEquals(original.toList(),prepared.file.readBytes().toList())
        assertEquals(16000,WavCodec.decodePcm16(prepared.file.readBytes()).format.sampleRateHz)
        filter.pruneAbandoned();assertTrue(prepared.file.exists())
        prepared.close();assertTrue(cache.listFiles()!!.isEmpty());assertArrayEquals(original,file.readBytes())
    }
    @Test fun foreignVoiceIsIgnoredAndOnlyOwnedNewCaptureMayBeDeleted()=runBlocking {
        val backend=Backend(listOf(other));val vault=InMemoryCredentialStore();template(vault);val root=temp.newFolder()
        val filter=SpeechInputProtection(backend,vault,{true},{true},temp.newFolder(),root)
        val managed=audio(root);val outside=audio()
        assertTrue(runCatching{filter.prepare(managed)}.exceptionOrNull() is IgnoredSpeechException);assertFalse(managed.exists())
        assertTrue(runCatching{filter.prepare(outside)}.exceptionOrNull() is IgnoredSpeechException);assertTrue(outside.exists())
    }
    @Test fun noiseOnlyAndTooShortVoiceAreIgnoredWithoutMakingARecognitionFile()=runBlocking {
        val backend=Backend(listOf(owner));val vault=InMemoryCredentialStore();template(vault);val root=temp.newFolder();val cache=temp.newFolder()
        val filter=SpeechInputProtection(backend,vault,{true},{true},cache,root)
        for(count in listOf(1000,4000)){backend.voiceLength=count;val file=audio(root);assertTrue(runCatching{filter.prepare(file)}.exceptionOrNull() is IgnoredSpeechException);assertFalse(file.exists())}
        assertTrue(cache.listFiles().orEmpty().isEmpty())
    }
    @Test fun missingOrCorruptTemplateDoesNotSilentlyAcceptAnyone()=runBlocking {
        val backend=Backend(listOf(owner));val vault=InMemoryCredentialStore();val file=audio()
        val filter=SpeechInputProtection(backend,vault,{true},{true},temp.newFolder(),file.parentFile)
        assertTrue(runCatching{filter.prepare(file)}.isFailure)
        vault.putSecret(UserVoiceTemplate.ALIAS,"bad template");assertTrue(runCatching{filter.prepare(file)}.isFailure);assertTrue(file.exists())
    }
    @Test fun enrollmentChecksDurationSpeechAndConsistencyAndStoresBoundedReferenceInsideVault()=runBlocking {
        val backend=Backend(listOf(owner,owner));val vault=InMemoryCredentialStore();val file=audio()
        val filter=SpeechInputProtection(backend,vault,{true},{true},temp.newFolder(),file.parentFile,{123})
        filter.enroll(file);val saved=EloiseJson.instance.decodeFromString<UserVoiceTemplate>(vault.getSecret(UserVoiceTemplate.ALIAS)!!)
        assertEquals(123L,saved.createdAt);assertEquals(owner.toList(),saved.embedding);assertTrue(filter.hasTemplate());assertTrue(file.exists())
        assertTrue(filter.hasExtractionReference());assertEquals(96000,java.util.Base64.getDecoder().decode(saved.extractionReference).size)
        backend.vectors=listOf(owner,other);assertTrue(runCatching{filter.enroll(file)}.isFailure)
        assertEquals(saved,EloiseJson.instance.decodeFromString<UserVoiceTemplate>(vault.getSecret(UserVoiceTemplate.ALIAS)!!))
        backend.voiceLength=1000;assertTrue(runCatching{filter.enroll(file)}.isFailure)
        assertTrue(runCatching{filter.enroll(audio(seconds=2))}.isFailure)
        filter.clearTemplate();assertFalse(filter.hasTemplate())
        backend.voiceLength=null
        fun variant(score:Float)=FloatArray(192){when(it){0->score;1->kotlin.math.sqrt(1f-score*score);else->0f}}
        backend.vectors=listOf(owner,variant(.55f));filter.enroll(file);assertTrue(filter.hasTemplate())
        val accepted=vault.getSecret(UserVoiceTemplate.ALIAS)
        backend.vectors=listOf(owner,variant(.49f));assertTrue(runCatching{filter.enroll(file)}.isFailure)
        assertEquals(accepted,vault.getSecret(UserVoiceTemplate.ALIAS))
    }
    @Test fun enrollmentDeletionOrReplacementDuringInferenceInvalidatesTheOldOwnerDecision()=runBlocking {
        val vault=InMemoryCredentialStore();template(vault);val gate=CompletableDeferred<Unit>();val entered=CompletableDeferred<Unit>()
        val backend=object:SpeechProtectionBackend {
            override suspend fun clean(samples:FloatArray)=samples
            override suspend fun voicedSamples(samples:FloatArray)=samples
            override suspend fun embeddings(voiced:FloatArray):List<FloatArray>{entered.complete(Unit);gate.await();return listOf(owner,owner)}
        }
        val filter=SpeechInputProtection(backend,vault,{true},{true},temp.newFolder(),temp.newFolder())
        val work=async{runCatching{filter.prepare(audio())}};entered.await();filter.clearTemplate();gate.complete(Unit)
        assertTrue(work.await().isFailure)
    }
    @Test fun cancelledPreparationCannotPublishTemporaryAudio()=runBlocking {
        val gate=CompletableDeferred<Unit>();val entered=CompletableDeferred<Unit>();val base=Backend(listOf(owner))
        val backend=object:SpeechProtectionBackend by base{override suspend fun clean(samples:FloatArray):FloatArray{entered.complete(Unit);gate.await();return samples}}
        val cache=temp.newFolder();val filter=SpeechInputProtection(backend,InMemoryCredentialStore(),{true},{false},cache,temp.newFolder())
        val job=launch{filter.prepare(audio())};entered.await();job.cancelAndJoin();assertTrue(cache.listFiles().orEmpty().isEmpty())
    }
    @Test fun extractionRunsBeforeSpeakerCheckUsesExplicitReferenceAndKeepsOriginal()=runBlocking {
        val vault=InMemoryCredentialStore();var extraction=false;var extracts=0
        val base=Backend(listOf(owner,owner))
        val backend=object:SpeechProtectionBackend by base{
            override suspend fun extract(samples:FloatArray,reference:FloatArray):FloatArray{
                extracts++;assertEquals(48000,reference.size);assertTrue(reference.any{it!=0f})
                return samples.map{it*.25f}.toFloatArray()
            }
        }
        val cache=temp.newFolder();val file=audio();val original=file.readBytes()
        val filter=SpeechInputProtection(backend,vault,{true},{true},cache,temp.newFolder(),extractionEnabled={extraction})
        filter.enroll(file);base.cleanCalls=0;extraction=true
        filter.prepare(file).use{assertTrue(it.file!=file);assertArrayEquals(original,file.readBytes())}
        assertEquals(1,extracts);assertEquals(0,base.cleanCalls);assertTrue(cache.listFiles().orEmpty().isEmpty())
    }
    @Test fun oldTemplateStillVerifiesButCannotAutoEnrollFromMixtureWhenExtractionRequested()=runBlocking {
        val vault=InMemoryCredentialStore();template(vault);var enabled=false
        val backend=Backend(listOf(owner,owner));val file=audio()
        val filter=SpeechInputProtection(backend,vault,{true},{true},temp.newFolder(),temp.newFolder(),extractionEnabled={enabled})
        assertFalse(filter.hasExtractionReference());filter.prepare(file).close();enabled=true
        val failure=runCatching{filter.prepare(file)}.exceptionOrNull();assertTrue(failure!!.message!!.contains("重新录入"))
        assertTrue(file.exists())
    }
    @Test fun extractionFailureCannotFallBackToUnfilteredOrNoiseOnlyAudio()=runBlocking {
        val backend=Backend(listOf(owner,owner));val vault=InMemoryCredentialStore();val cache=temp.newFolder();val file=audio()
        val filter=SpeechInputProtection(backend,vault,{true},{true},cache,temp.newFolder(),extractionEnabled={true})
        filter.enroll(file);backend.cleanCalls=0
        assertTrue(runCatching{filter.prepare(file)}.isFailure);assertEquals(0,backend.cleanCalls)
        assertTrue(file.exists());assertTrue(cache.listFiles().orEmpty().isEmpty())
    }
    @Test fun disablingExtractionDuringInferenceInvalidatesItsOutput()=runBlocking {
        var enabled=true;val gate=CompletableDeferred<Unit>();val entered=CompletableDeferred<Unit>()
        val vault=InMemoryCredentialStore();val base=Backend(listOf(owner,owner))
        val backend=object:SpeechProtectionBackend by base{override suspend fun extract(samples:FloatArray,reference:FloatArray):FloatArray{
            entered.complete(Unit);gate.await();return samples
        }}
        val cache=temp.newFolder();val file=audio();val filter=SpeechInputProtection(backend,vault,{true},{true},cache,temp.newFolder(),extractionEnabled={enabled})
        filter.enroll(file);val result=async{runCatching{filter.prepare(file)}};entered.await();enabled=false;gate.complete(Unit)
        assertTrue(result.await().isFailure);assertTrue(cache.listFiles().orEmpty().isEmpty())
    }
    @Test fun malformedReferenceNeverReachesExtractorAndDeletionRemovesReferenceToo()=runBlocking {
        val vault=InMemoryCredentialStore();template(vault)
        val old=EloiseJson.instance.decodeFromString<UserVoiceTemplate>(vault.getSecret(UserVoiceTemplate.ALIAS)!!)
        vault.putSecret(UserVoiceTemplate.ALIAS,EloiseJson.instance.encodeToString(old.copy(extractionReference="not-pcm")))
        val filter=SpeechInputProtection(Backend(listOf(owner)),vault,{true},{true},temp.newFolder(),temp.newFolder(),extractionEnabled={true})
        assertFalse(filter.hasExtractionReference());assertTrue(runCatching{filter.prepare(audio())}.isFailure)
        filter.clearTemplate();assertFalse(filter.hasTemplate());assertFalse(filter.hasExtractionReference())
    }
}
