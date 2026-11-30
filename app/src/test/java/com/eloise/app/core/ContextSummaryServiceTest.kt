package com.eloise.app.core

import com.eloise.app.core.context.*
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal fun contextSummaryResponse(userPrompt:String):String {
    val input=Json.parseToJsonElement(userPrompt).jsonObject
    val anchors=if(input["sources"]!=null)input.getValue("sources").jsonArray.take(3).map{item->
        val obj=item.jsonObject;ContextAnchor(obj.getValue("messageId").jsonPrimitive.content,obj.getValue("passages").jsonArray.first().jsonPrimitive.content.take(100))
    }else input.getValue("existing_summaries").jsonArray.flatMap{item->item.jsonObject.getValue("anchors").jsonArray}.take(3)
        .map{EloiseJson.instance.decodeFromJsonElement<ContextAnchor>(it)}
    return buildJsonObject{put("summary","Attributed continuity from the supplied sources; open questions remain open.")
        put("anchors",EloiseJson.instance.encodeToJsonElement(anchors.distinct()))}.toString()
}
internal fun contextChat(onSummary:suspend(String)->String={contextSummaryResponse(it)},onChat:(ChatStreamRequest)->Unit={}):ChatProtocol=object:ChatProtocol{
    override fun streamChat(request:ChatStreamRequest)=kotlinx.coroutines.flow.flow{onChat(request);emit(ChatStreamEvent.TextDelta("Take your time."));emit(ChatStreamEvent.Completed("stop"))}
    override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=onSummary(userPrompt)
}

class ContextSummaryServiceTest {
    @Test fun originalBatchHasAttributedSourcesAndStrictVerbatimAnchorsButNoPersonaOrGlobalProfile()=runTest {
        var prompt="";val service=ContextSummaryService(contextChat(onSummary={prompt=it;contextSummaryResponse(it)})){"test"}
        val bubbles=longChatFixture(20);val sources=ContextHistory.sources(bubbles);val archive=ChatContextArchive("eloise","s")
        val op=service.next(archive,sources,bubbles)!!;val note=service.generate(op)
        assertEquals(8,note.count);assertEquals(0,note.level);assertTrue(prompt.contains("\"speaker\":\"USER\""));assertTrue(prompt.contains("ASSISTANT"))
        assertFalse(prompt.contains("characterSetting"));assertFalse(prompt.contains("apiKey"))
        assertEquals(listOf(note),service.apply(archive,op,note).notes)
    }
    @Test fun inventedQuotesAndEmptySummaryAreRejectedWithoutChangingStoredFrontier()=runTest {
        val bubbles=longChatFixture(20);val sources=ContextHistory.sources(bubbles);val archive=ChatContextArchive("eloise","s")
        val broken=listOf("{\"summary\":\"Made up\",\"anchors\":[{\"messageId\":\"u0\",\"quote\":\"Invented quotation\"}]}",
            "{\"summary\":\"\",\"anchors\":[{\"messageId\":\"u0\",\"quote\":\"My brother\"}]}")
        for(raw in broken){val service=ContextSummaryService(contextChat(onSummary={raw})){"test"}
            val bytes=EloiseJson.instance.encodeToString(archive)
            assertTrue(runCatching{service.generate(service.next(archive,sources,bubbles)!!)}.isFailure)
            assertEquals(bytes,EloiseJson.instance.encodeToString(archive))
        }
    }
    @Test fun layeredPromotionKeepsContiguousFingerprintAndRemainsBoundedAcrossOneThousandMessages()=runTest {
        val service=ContextSummaryService(contextChat()){ "test" };val bubbles=longChatFixture(500);val sources=ContextHistory.sources(bubbles)
        var archive=ChatContextArchive("eloise","s");var calls=0;var merges=0
        while(true){val op=service.next(archive,sources,bubbles) ?: break
            if(op.children.isNotEmpty())merges++
            archive=service.apply(archive,op,service.generate(op));calls++
            assertEquals(archive,ContextHistory.normalize(archive,"eloise","s",bubbles,sources));assertTrue(calls<300)
        }
        assertTrue(merges>0);assertTrue(archive.notes.any{it.level>=2});assertTrue(archive.notes.size<32)
        assertTrue(archive.notes.sumOf{it.count} in 980..988);assertEquals(1000,bubbles.size)
    }
    @Test fun failedPromotionLeavesEveryChildIntactAndCannotCommitOverAnEditedChild()=runTest {
        var fail=false;val service=ContextSummaryService(contextChat(onSummary={if(fail)error("Offline")else contextSummaryResponse(it)})){"test"}
        val bubbles=longChatFixture(50);val sources=ContextHistory.sources(bubbles);var archive=ChatContextArchive("eloise","s")
        repeat(7){val op=service.next(archive,sources,bubbles)!!;archive=service.apply(archive,op,service.generate(op))}
        val op=service.next(archive,sources,bubbles)!!;assertEquals(4,op.children.size)
        val before=EloiseJson.instance.encodeToString(archive);fail=true;assertTrue(runCatching{service.generate(op)}.isFailure)
        assertEquals(before,EloiseJson.instance.encodeToString(archive));fail=false;val result=service.generate(op)
        val changed=archive.copy(notes=archive.notes.mapIndexed{i,n->if(i==0)n.copy(summary="User edit",edited=true)else n})
        assertTrue(runCatching{service.apply(changed,op,result)}.isFailure);assertEquals(7,archive.notes.size)
    }
    @Test fun clearBoundaryDoesNotResummarizeOldHistoryAndLongInputsAreExplicitExcerptsWithinRequestLimit()=runTest {
        val service=ContextSummaryService(contextChat()){ "test" };val old=longChatFixture(20)
        val cleared=ChatContextArchive("eloise","s",ignoredThroughId=old.last().id)
        assertNull(service.next(cleared,ContextHistory.sources(old),old))
        val next=old+longChatFixture(12).map{it.copy(id="new-${it.id}")}
        val op=service.next(cleared,ContextHistory.sources(next),next)!!;assertTrue(op.sources.all{it.id.startsWith("new-")})
        val long=old.map{it.copy(text="😀中文".repeat(5000)+it.text)}
        val bounded=service.next(ChatContextArchive("eloise","s"),ContextHistory.sources(long),long)!!
        val input=service.input(bounded);assertTrue(input.toByteArray().size<=16*1024);assertTrue(input.contains("\"completeTextProvided\":false"))
        service.generate(bounded).validate()
    }
}
