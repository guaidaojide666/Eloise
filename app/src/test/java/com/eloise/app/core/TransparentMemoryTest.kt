package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.MemoryEntryEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TransparentMemoryTest {
    @Test fun promptBalancesTiersBoundsDataAndKeepsGuessesTentative() {
        val entries=MemoryTier.entries.flatMap{tier->(1..9).map{i->MemoryEntryEntity("${tier.name}$i",tier.name,"${tier.name} content $i",1f,i.toLong())}}
        val result=MemoryPolicy.context(entries,true)
        assertEquals(12,result.count)
        assertTrue(result.instructions.contains("HYPOTHESIS is a tentative guess"))
        assertTrue(result.instructions.contains("current words take priority"))
        assertTrue(result.instructions.contains("content 9"));assertFalse(result.instructions.contains("content 1\""))
        assertEquals(MemoryContext(),MemoryPolicy.context(entries,false))
        assertEquals(MemoryContext(),MemoryPolicy.context(emptyList(),true))
    }
    @Test fun malformedImportedMemoryAndCredentialsNeverEnterThePrompt() {
        val entries=listOf(
            MemoryEntryEntity("a","UNKNOWN","Unknown text",1f,1),
            MemoryEntryEntity("b","VERIFIED_FACT","Bad confidence",Float.NaN,1),
            MemoryEntryEntity("c","HYPOTHESIS","sk-"+"x".repeat(24),.5f,1),
            MemoryEntryEntity("d","EPISODE_SUMMARY"," ",1f,1),
            MemoryEntryEntity("e","VERIFIED_FACT","x".repeat(501),1f,1),
            MemoryEntryEntity("f","VERIFIED_FACT","Valid fact",1f,1),
            MemoryEntryEntity("g","HYPOTHESIS"," valid   fact ",.5f,2))
        val result=MemoryPolicy.context(entries,true)
        assertEquals(1,result.count)
        assertTrue(result.instructions.contains("Valid fact"));assertFalse(result.instructions.contains("Bad confidence"))
        assertThrows(IllegalArgumentException::class.java){MemoryPolicy.content("sk-"+"x".repeat(24))}
    }
    @Test fun extractionRequiresUserQuotesAndDowngradesProposedFacts()=runTest {
        var response="""{"memories":[{"content":"喜欢周末徒步","sourceQuote":"I enjoy hiking on weekends.","tier":"VERIFIED_FACT"}]}"""
        var request=""
        val service=MemoryExtractor(chat{prompt->request=prompt;response},{"test"})
        val messages=listOf(ChatMessage(ChatRole.ASSISTANT,"You are a doctor."),ChatMessage(ChatRole.USER,"I enjoy hiking on weekends."))
        val result=service.suggest(messages)
        assertEquals(MemoryTier.HYPOTHESIS,result.single().tier)
        assertFalse(request.contains("You are a doctor"))
        response="""{"memories":[{"content":"是一名医生","sourceQuote":"You are a doctor.","tier":"HYPOTHESIS"}]}"""
        assertTrue(runCatching{service.suggest(messages)}.isFailure)
        assertTrue(runCatching{service.suggest(listOf(messages.first()))}.isFailure)
    }
    @Test fun extractionFiltersCredentialMessagesAndTimesOutWithoutAWritePath()=runTest {
        var request=""
        val secretMessage="My token is sk-"+"x".repeat(24)
        val normal=ChatMessage(ChatRole.USER,"I enjoy quiet places.")
        val service=MemoryExtractor(chat{prompt->request=prompt;"""{"memories":[]}"""},{"test"})
        assertTrue(service.suggest(listOf(ChatMessage(ChatRole.USER,secretMessage),normal)).isEmpty())
        assertFalse(request.contains("sk-"));assertTrue(request.contains(normal.content))
        val slow=MemoryExtractor(chat{awaitCancellation()},{"test"})
        assertTrue(runCatching{slow.suggest(listOf(normal))}.exceptionOrNull()!!.message!!.contains("超时"))
    }
    @Test fun duplicateCandidatesCollapseAndWrongSourceQuoteIsRejected()=runTest {
        var response="""{"memories":[{"content":"喜欢散步","sourceQuote":"I enjoy walking.","tier":"HYPOTHESIS"},{"content":" 喜欢散步 ","sourceQuote":"I enjoy walking.","tier":"HYPOTHESIS"}]}"""
        val service=MemoryExtractor(chat{response},{"test"})
        val messages=listOf(ChatMessage(ChatRole.USER,"I enjoy walking."))
        assertEquals(1,service.suggest(messages).size)
        response=response.replace("I enjoy walking.","I dislike walking.")
        assertTrue(runCatching{service.suggest(messages)}.isFailure)
    }
    @Test fun olderConfigurationKeepsItsEnglishLevelAndDefaultsMemoryToEnabled() {
        val config=com.eloise.app.core.serialization.EloiseJson.instance.decodeFromString(
            com.eloise.app.core.storage.AppConfigurationState.serializer(),"""{"spokenLevel":4}""")
        assertEquals(4,config.spokenLevel);assertTrue(config.memoryEnabled)
    }
    private fun chat(answer:suspend(String)->String)=object:ChatProtocol {
        override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
        override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=answer(userPrompt)
    }
}
