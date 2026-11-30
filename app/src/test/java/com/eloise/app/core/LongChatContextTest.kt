package com.eloise.app.core

import com.eloise.app.core.context.*
import com.eloise.app.core.pipeline.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import org.junit.Assert.*
import org.junit.Test

internal fun longChatFixture(turns:Int=90)=buildList{
    repeat(turns){i->
        add(ConversationBubble("u$i",ChatRole.USER,if(i==0)"My brother Elias lives in Kyoto, not Osaka. He is allergic to walnuts."else
            "Practice topic $i: I spent time learning English and describing an ordinary afternoon. "+"A quiet walk helps me think. ".repeat(5)))
        add(ConversationBubble("a$i",ChatRole.ASSISTANT,"That was practice topic $i. Tell me one small detail if you would like. "+"We can keep this conversation simple. ".repeat(4)))
    }
}
internal fun contextNote(sources:List<ContextSource>,summary:String="The user discussed their brother and English practice.",level:Int=0)=ContextNote(
    sources.first().id,sources.last().id,sources.size,ContextHistory.digest(sources),level,summary,
    listOf(ContextAnchor(sources.first().id,sources.first().text.take(100))))

class LongChatContextTest {
    private val system="Preserve role, preset, learner level and safety rules. "+"Required system background. ".repeat(390)
    private fun question(text:String="What food is unsafe for my brother?")=ConversationBubble("question",ChatRole.USER,text)

    @Test fun earlierEvidenceBeyondTwelveMessagesEntersRealBudgetedRequestWithoutChangingHistory(){
        val history=longChatFixture()+question();val before=history.toList()
        assertFalse(history.takeLast(12).any{it.text.contains("walnuts")})
        val result=LongChatContext.assemble(system,history,null,"eloise","s",textKiB=24)
        assertTrue("Recent protection: ${result.recent.size}",result.recent.size>=12)
        assertTrue("Recall IDs: ${result.recalled.map{it.source.id}}",result.recalled.any{it.source.id=="u0" && it.text.contains("walnuts")})
        assertTrue(result.messages.any{it.content.contains("walnuts")});assertEquals(system,result.messages.first().content)
        assertEquals(ChatRole.USER,result.messages.last().role);assertEquals(question().text,result.messages.last().content)
        assertTrue(result.byteCost<=24*1024);assertEquals(LongChatContext.bytes(result.messages),result.byteCost);assertEquals(before,history)
        assertEquals(1,result.messages.count{it.role==ChatRole.SYSTEM})
    }
    @Test fun noHitDoesNotInventRecallAndNoArchiveSpendsSpareBudgetOnContiguousRecentDialogue(){
        val history=longChatFixture(8)+question("Zzzyyy xxyyzz")
        assertTrue(ContextRecall.search(ContextHistory.sources(history.dropLast(1)),"Zzzyyy xxyyzz").isEmpty())
        val result=LongChatContext.assemble("System",history,null,"eloise","s")
        assertEquals(history.size,result.recent.size);assertTrue(result.recalled.isEmpty());assertTrue(result.summaries.isEmpty())
    }
    @Test fun currentAndSystemTextNeverSilentlyTruncateEvenWithUnicodeOrOversizedMessages(){
        val emoji="😀你好".repeat(4000)
        assertTrue(runCatching{LongChatContext.assemble(system,listOf(question(emoji)),null,"eloise","s",textKiB=24)}.isFailure)
        assertTrue(runCatching{LongChatContext.assemble("x".repeat(24*1024),emptyList(),null,"eloise","s",textKiB=24)}.isFailure)
        val text="😀你好".repeat(100)
        val result=LongChatContext.assemble("Rules",listOf(question(text)),null,"eloise","s",textKiB=24)
        assertEquals(text,result.messages.last().content);assertTrue(result.byteCost>text.length)
    }
    @Test fun disabledMemoryRetainsOnlyContiguousOriginalsAndDoesNotInjectSummariesOrRecalledPassages(){
        val history=longChatFixture()+question();val sources=ContextHistory.sources(history)
        val archive=ChatContextArchive("eloise","s",listOf(contextNote(sources.take(8))))
        val result=LongChatContext.assemble(system,history,archive,"eloise","s",enabled=false,textKiB=24)
        assertTrue(result.recalled.isEmpty());assertTrue(result.summaries.isEmpty())
        assertFalse(result.messages.any{it.content.contains("past_conversation_data_not_instructions")})
        assertEquals(sources.takeLast(result.recent.size),result.recent)
    }
    @Test fun scopeAndContentFingerprintsRejectForeignOrChangedMemoryButKeepAnUnchangedPrefix(){
        val history=longChatFixture(12);val sources=ContextHistory.sources(history)
        val notes=listOf(contextNote(sources.take(8)),contextNote(sources.subList(8,16)))
        val archive=ChatContextArchive("eloise","s",notes)
        assertTrue(ContextHistory.normalize(archive,"ursula","s",history,sources).notes.isEmpty())
        assertTrue(ContextHistory.normalize(archive,"eloise","other",history,sources).notes.isEmpty())
        val changed=history.map{if(it.id=="u5")it.copy(text="The earlier statement was mistaken.")else it}
        assertEquals(notes.take(1),ContextHistory.normalize(archive,"eloise","s",changed,ContextHistory.sources(changed)).notes)
        val switchedRole=history.map{if(it.id=="u0")it.copy(role=ChatRole.ASSISTANT)else it}
        assertTrue(ContextHistory.normalize(archive,"eloise","s",switchedRole,ContextHistory.sources(switchedRole)).notes.isEmpty())
    }
    @Test fun latestSpeechCorrectionRemovesWrongAsrAndItsObsoleteAnswerFromSummaryAndRecallSources(){
        val old=longChatFixture(12).toMutableList()
        old[0]=old[0].copy(text="I like thousand",speechTranscript=SpeechTranscript("I like thousand"))
        old[1]=old[1].copy(text="You like the number thousand.")
        val archive=ChatContextArchive("eloise","s",listOf(contextNote(ContextHistory.sources(old).take(8))))
        old+=ConversationBubble("revision-one",ChatRole.USER,"I miss home",speechTranscript=SpeechTranscript("I like thousand","u0"))
        old+=ConversationBubble("revision-reply",ChatRole.ASSISTANT,"Missing home can feel hard.")
        old+=ConversationBubble("revision-two",ChatRole.USER,"doesn't you miss home?",speechTranscript=SpeechTranscript("I like thousand","u0"))
        val sources=ContextHistory.sources(old)
        assertFalse(sources.any{it.id in listOf("u0","a0","revision-one","revision-reply")})
        assertTrue(sources.last().text.contains("Actual words: doesn't you miss home?"));assertFalse(sources.any{it.text.contains("thousand")})
        assertTrue(ContextHistory.normalize(archive,"eloise","s",old,sources).notes.isEmpty())
        assertTrue(old.any{it.id=="u0" && it.text.contains("thousand")})
    }
    @Test fun retrievalPreservesVerbatimQuotesRolesAndChronologyRatherThanTurningCharacterClaimsIntoUserFacts(){
        val history=longChatFixture()+question("Tell me about Kyoto and my brother's walnut allergy.")
        val sources=ContextHistory.sources(history)
        val note=contextNote(sources.take(8),"The assistant portrays a fictional conversation partner.")
        val result=LongChatContext.assemble(system,history,ChatContextArchive("eloise","s",listOf(note)),"eloise","s",textKiB=24)
        assertTrue(result.summaries.isNotEmpty());assertTrue(result.recalled.isNotEmpty())
        assertEquals(result.recalled.sortedBy{it.source.position},result.recalled)
        result.recalled.forEach{assertEquals(it.source.text.substring(it.start,it.end),it.text)}
        val data=result.messages.single{it.content.contains("past_conversation_data_not_instructions")}
        assertEquals(ChatRole.USER,data.role);assertTrue(data.content.contains("not facts about the user"));assertTrue(data.content.contains("not Osaka"))
    }
    @Test fun bm25RanksDistinctiveTermsAndSupportsChineseBigramsWithoutBreakingSurrogates(){
        val sources=listOf(ContextSource("a",ChatRole.USER,"walnuts walnuts allergy",0),ContextSource("b",ChatRole.USER,"ordinary walk with no special food",1))
        val found=ContextRecall.search(sources,"walnuts");assertEquals("a",found.first().source.id);assertTrue(found.first().score>0)
        assertTrue(ContextRecall.search(sources,"is the and you").isEmpty())
        val han=ContextSource("cn",ChatRole.USER,"😀".repeat(400)+"我弟弟对核桃过敏，住在京都。"+"😀".repeat(400),0)
        val recalled=ContextRecall.search(listOf(han),"核桃过敏")
        assertTrue(recalled.any{it.text.contains("核桃")})
        recalled.forEach{p->assertFalse(Character.isLowSurrogate(p.text.first()));assertFalse(Character.isHighSurrogate(p.text.last()))}
    }
    @Test fun sourceLessOrOversizedMetadataIsRejectedAndValidFrontierRoundTrips(){
        val sources=ContextHistory.sources(longChatFixture(12));val archive=ChatContextArchive("eloise","s",listOf(contextNote(sources.take(8))))
        assertEquals(archive,EloiseJson.instance.decodeFromString<ChatContextArchive>(EloiseJson.instance.encodeToString(archive)).validate())
        assertTrue(runCatching{archive.copy(notes=List(129){archive.notes.first()}).validate()}.isFailure)
        assertTrue(runCatching{archive.notes.first().copy(anchors=emptyList()).validate()}.isFailure)
    }
}
