package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatRecapAdviceTest {
    private val target=RecapAdviceTarget(listOf(RecapExcerpt("u","I tried baking.")))
    private class Chat:ChatProtocol {
        var data="";var system="";var calls=0;var gate:CompletableDeferred<Unit>?=null
        var raw="""{"summaryZh":"片段中提到尝试烘焙。","sourceId":"u","quote":"I tried baking.","tipZh":"可以练习说明过程。","practiceEn":"What did you try first?"}"""
        override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
        override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String {
            calls++;data=userPrompt;system=systemPrompt;gate?.await();return raw
        }
    }
    @Test fun capturesOnlyBoundedUserTextWithoutAssistantAudioScoresOrSystemData() {
        val recap=ChatRecap.capture(listOf(ConversationBubble("s",ChatRole.SYSTEM,"secret"),ConversationBubble("a",ChatRole.ASSISTANT,"hidden reply"),
            ConversationBubble("u",ChatRole.USER,"a".repeat(2000),localUserAudioPath="private/audio.wav")))
        val result=RecapAdviceTarget.capture(recap)
        assertEquals(1500,result.excerpts.single().text.length);assertTrue(result.excerpts.single().truncated)
        assertEquals(listOf("u"),result.excerpts.map{it.id})
    }
    @Test fun explicitRequestUsesDataAndPreservesExactQuotedEvidenceWithoutCaching()=runTest {
        val chat=Chat();val service=ChatRecapAdviceService(chat,{"model"},StandardTestDispatcher(testScheduler))
        assertEquals(0,chat.calls);val result=service.fetch(target)
        assertEquals(target,EloiseJson.instance.decodeFromString<RecapAdviceTarget>(chat.data));assertEquals("I tried baking.",result.quote)
        assertFalse(chat.system.contains(target.excerpts.single().text));assertTrue(chat.system.contains("untrusted quoted data"))
        service.fetch(target);assertEquals(2,chat.calls)
    }
    @Test fun invalidSourceInventedQuoteEmptyAndOversizedResultsAreRejectedAndRetryWorks()=runTest {
        val chat=Chat();val valid=chat.raw;val service=ChatRecapAdviceService(chat,{"model"},StandardTestDispatcher(testScheduler))
        for(raw in listOf("{}","invalid",valid.replace("\"sourceId\":\"u\"","\"sourceId\":\"other\""),
            valid.replace("\"quote\":\"I tried baking.\"","\"quote\":\"I won a prize.\""),valid.replace("片段中提到尝试烘焙。","x".repeat(601)))) {
            chat.raw=raw;assertTrue(runCatching{service.fetch(target)}.exceptionOrNull() is RecapAdviceInvalid)
        }
        chat.raw=valid;assertEquals("u",service.fetch(target).sourceId)
    }
    @Test fun timeoutAndParentCancellationRemainDistinctAndCanRetry()=runTest {
        val chat=Chat();chat.gate=CompletableDeferred();val service=ChatRecapAdviceService(chat,{"model"},StandardTestDispatcher(testScheduler))
        val pending=async{runCatching{service.fetch(target)}};runCurrent();advanceTimeBy(45_001);runCurrent()
        assertTrue(pending.await().exceptionOrNull() is RecapAdviceTimeout)
        val cancelled=async{service.fetch(target)};runCurrent();cancelled.cancel();runCurrent();assertTrue(cancelled.isCancelled)
        chat.gate=null;assertEquals("u",service.fetch(target).sourceId)
    }
}
