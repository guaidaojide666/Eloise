package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.storage.*
import com.eloise.app.core.serialization.*
import com.eloise.app.core.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LearningCoreTest {
    @Test fun fsrsInitialGradesAndRelearningUseIndependentSchedules() {
        val plans=(1..4).map{Fsrs5.schedule(0.0,5.0,null,1000,it)}
        assertEquals(60_000L,plans[0].dueAt-1000)
        assertEquals(3*Fsrs5.DAY_MS,plans[2].dueAt-1000)
        assertEquals(16*Fsrs5.DAY_MS,plans[3].dueAt-1000)
        assertEquals(3.173,plans[2].stability,.000001)
        assertTrue(plans.zipWithNext().all{it.first.stability<it.second.stability})
        val recalled=Fsrs5.schedule(plans[2].stability,plans[2].difficulty,1000,1000+10*Fsrs5.DAY_MS,3)
        val forgotten=Fsrs5.schedule(plans[2].stability,plans[2].difficulty,1000,1000+10*Fsrs5.DAY_MS,1)
        assertTrue(recalled.stability>plans[2].stability)
        assertTrue(forgotten.stability<plans[2].stability)
        assertTrue(recalled.difficulty < forgotten.difficulty)
        assertThrows(IllegalArgumentException::class.java){Fsrs5.schedule(1.0,5.0,1,2,0)}
    }
    @Test fun morphologyUsesExceptionsAndRejectsInvalidSuffixRoots() {
        val lemma=EnglishLemmatizer(mapOf("noun" to setOf("child","box","glass"),"verb" to setOf("run","go")),
            mapOf("noun" to mapOf("children" to listOf("child")),"verb" to mapOf("went" to listOf("go"),"running" to listOf("run"))))
        assertEquals(listOf("child"),lemma.candidates("Children"))
        assertEquals(listOf("go"),lemma.candidates("went"))
        assertEquals(listOf("box"),lemma.candidates("boxes"))
        assertEquals(listOf("glass"),lemma.candidates("glass"))
        assertEquals(listOf("unknown"),lemma.candidates("unknown"))
        assertTrue(lemma.candidates("not a word").isEmpty())
    }
    @Test fun schemaOneBackupHashRemainsCompatibleAndSchemaTwoRoundTripsReviews() = runTest {
        var current=LearningBackupPayload()
        val manager=BackupManager(object:TransactionalLearningStore {
            override suspend fun readPayload()=current
            override suspend fun replaceAllAtomically(payload:LearningBackupPayload){current=payload}
        })
        val oldPayload="""{"words":[],"evidenceLogs":[],"favoriteSentences":[],"memories":[]}"""
        val old=buildJsonObject{
            put("format","eloise.learning.backup");put("schemaVersion",1);put("exportedAtEpochMs",1)
            put("payloadSha256",Hashing.sha256Hex(oldPayload));put("payload",Json.parseToJsonElement(oldPayload))
        }.toString()
        assertTrue(manager.validateAndRestore(old).isSuccess)
        current=current.copy(reviews=listOf(WordReviewEntity("r","run",3,10,3.173,5.0,1000)))
        val exported=manager.exportBackupJson()
        current=LearningBackupPayload()
        assertTrue(manager.validateAndRestore(exported).isSuccess)
        assertEquals(1,current.reviews.size)
        val tampered=exported.replace("3.173","9.173")
        assertTrue(manager.validateAndRestore(tampered).isFailure)
        assertEquals(3.173,current.reviews.single().stability,.000001)
    }
    @Test fun coachingDeduplicatesRequestsAndCannotPublishIntoANewSession() = runTest {
        var calls=0
        val reply=CompletableDeferred<String>()
        val service=AsyncCoachingSidecar(backgroundScope,object:ChatProtocol{
            override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String{calls++;return reply.await()}
        },{"model"},{2})
        service.setSession("one");service.request("a","I go yesterday.");service.request("a","Duplicate")
        runCurrent();assertEquals(1,calls);assertTrue(service.state.value.getValue("a").loading)
        service.markReferenceShown();assertTrue(service.consumePromptedSpeech());assertFalse(service.consumePromptedSpeech())
        service.setSession("two");reply.complete("{}");runCurrent();assertTrue(service.state.value.isEmpty())
    }
    @Test fun malformedAiScoresAreRejectedInsteadOfPresented() {
        assertThrows(IllegalArgumentException::class.java){CoachingAssessment(101,80,"Hi",RewriteSuggestion("Hi","reason"),RewriteSuggestion("Hello","reason"),"why").validated()}
    }
    @Test fun coachingTimeoutStopsLoadingAndCanBeRetried() = runTest {
        val service=AsyncCoachingSidecar(backgroundScope,object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String{awaitCancellation()}
        },{"model"},{2})
        service.setSession("one");service.request("a","Hello")
        runCurrent();advanceTimeBy(45_001);runCurrent()
        assertFalse(service.state.value.getValue("a").loading)
        assertTrue(service.state.value.getValue("a").error!!.contains("超时"))
        service.request("a","Hello");runCurrent();assertTrue(service.state.value.getValue("a").loading)
    }
}
