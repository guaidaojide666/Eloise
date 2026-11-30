package com.eloise.app.core

import com.eloise.app.core.learning.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WordSteeringTest {
    private fun request(id:String,session:String="s",text:List<String> = listOf("A quiet cafe sounds nice."),
        assistant:Map<String,String> = emptyMap(),current:()->Boolean={true})=SteeringRequest(session,id,text,assistant,current)
    @Test fun twentyPercentBoundaryAndDisabledTurnsDoNotReadTheWordbook()=runTest {
        var chance=.20;var enabled=true;var reads=0
        val engine=WordSteeringEngine({reads++;listOf("coffee")},{enabled},{chance})
        assertNull(engine.prepare(engine.open(request("a"))).word);assertEquals(0,reads)
        enabled=false;chance=0.0
        assertNull(engine.prepare(engine.open(request("b"))).word);assertEquals(0,reads)
        enabled=true;chance=.199
        assertEquals("coffee",engine.prepare(engine.open(request("c"))).word);assertEquals(1,reads)
    }
    @Test fun threeCompleteTurnsCoolDownAndDueWordsRotateBeforeRepeating()=runTest {
        var reads=0
        val engine=WordSteeringEngine({reads++;listOf("coffee","tea","milk")},{true},{0.0})
        assertEquals("coffee",engine.prepare(engine.open(request("1"))).word)
        repeat(3){assertNull(engine.prepare(engine.open(request("cool$it"))).word)}
        assertEquals(1,reads)
        assertEquals("tea",engine.prepare(engine.open(request("5"))).word)
        repeat(3){engine.prepare(engine.open(request("more$it")))}
        assertEquals("milk",engine.prepare(engine.open(request("9"))).word)
    }
    @Test fun emotionalContextInEitherLanguageAndRecentUserTurnsSuppressSuggestions()=runTest {
        var reads=0
        val engine=WordSteeringEngine({reads++;listOf("coffee")},{true},{0.0})
        listOf("My father died yesterday.","我很难过，只想倾诉。","I have anxiety.","Please just listen.").forEachIndexed{i,text->
            assertNull(engine.prepare(engine.open(request("$i",text=listOf(text,"I could use a drink.")))).word)
        }
        assertEquals(0,reads)
        assertFalse(WordSteeringEngine.sensitive("The deadline is tomorrow."))
        assertTrue(WordSteeringEngine.sensitive("I like a sad movie sometimes."))
    }
    @Test fun onlyActualRecentAssistantTextIsCarriedAsPotentialEvidence()=runTest {
        var enabled=true
        val engine=WordSteeringEngine({listOf("plan")},{enabled},{0.0})
        engine.prepare(engine.open(request("first")))
        enabled=false
        val next=engine.open(request("second",assistant=mapOf("first_ai" to "We planned a trip.")))
        assertEquals(mapOf("plan" to "We planned a trip."),next.guidedCues)
        assertNull(engine.prepare(next).word)
        assertTrue(engine.open(request("third",assistant=mapOf("first_ai" to ""))).guidedCues.isEmpty())
        assertFalse(engine.open(request("fourth",assistant=mapOf("first_ai" to "We planned a trip."))).guidedCues.isEmpty())
        assertTrue(engine.open(request("fifth",assistant=mapOf("first_ai" to "We planned a trip."))).guidedCues.isEmpty())
    }
    @Test fun staleWordbookResultCannotChangeANewSessionOrConsumeItsCooldown()=runTest {
        var current=true
        val pending=CompletableDeferred<List<String>>()
        val engine=WordSteeringEngine({pending.await()},{true},{0.0})
        val old=engine.open(request("old",current={current}))
        val result=async{engine.prepare(old)};runCurrent()
        current=false;engine.reset("new");pending.complete(listOf("coffee"))
        assertNull(result.await().word)
        assertEquals("coffee",engine.prepare(engine.open(request("fresh",session="new"))).word)
        assertTrue(engine.open(request("stale",session="s",current={false})).guidedCues.isEmpty())
    }
    @Test fun emptyOrInvalidWordsDoNotStartCooldownAndHintsRemainOptional()=runTest {
        var words=listOf("not a word","sk-1234", "x".repeat(41))
        val engine=WordSteeringEngine({words},{true},{0.0})
        assertNull(engine.prepare(engine.open(request("a"))).word)
        words=listOf("coffee")
        val hint=engine.prepare(engine.open(request("b")))
        assertEquals("coffee",hint.word)
        assertTrue(hint.instructions.contains("ONLY if it fits"))
        assertTrue(hint.instructions.contains("Never change the topic"))
        assertTrue(hint.instructions.contains("no-question rules"))
    }
    @Test fun existingSettingsDefaultToEnabledWithoutLosingMemoryChoice() {
        val config=com.eloise.app.core.serialization.EloiseJson.instance.decodeFromString(
            com.eloise.app.core.storage.AppConfigurationState.serializer(),"""{"memoryEnabled":false,"spokenLevel":4}""")
        assertTrue(config.wordSteeringEnabled);assertFalse(config.memoryEnabled);assertEquals(4,config.spokenLevel)
    }
}
