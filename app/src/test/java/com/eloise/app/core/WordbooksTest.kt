package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.model.WordEvidenceLevel
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WordbooksTest {
    @get:Rule val temp=TemporaryFolder()
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun repo(dir:File=temp.newFolder())=WordbookRepository(dir,{File(assets,it).readText()})
    @Test fun presetBooksContainThousandsOfValidatedWordsAndSixIncludesFour()=runBlocking {
        val r=repo();r.load();assertTrue(r.state.value.ready)
        val counts=mapOf("cet4" to 3846,"cet6" to 5802,"ielts" to 5038,"toefl" to 6970,"graduate" to 4801)
        counts.forEach{(id,count)->assertEquals(count,r.entries(id).size);r.entries(id).forEach{it.validated()}}
        assertTrue(r.entries("cet6").map{it.word}.containsAll(r.entries("cet4").map{it.word}))
        assertEquals("personal",r.state.value.data.selectedId)
    }
    @Test fun selectingBooksIsIndependentOfSpeakingLevelAndExistingReviewCards()=runBlocking {
        val r=repo();r.load();val card=VocabularyWordEntity("abandon","abandon","v.","保留的自定义释义",WordEvidenceLevel.INDEPENDENT_USED,8.2,4.1,123,4)
        val initial=card.copy();val config=AppConfigurationState(spokenLevel=1)
        r.select("ielts");assertEquals(1,config.spokenLevel);assertEquals(initial,card)
        assertTrue(r.selected().size>1000);r.select("personal");assertEquals(listOf(BookWord("abandon","保留的自定义释义")),r.selected(listOf(card)))
    }
    @Test fun presetEditsSurviveRestartCanBeRestoredAndNeverMutateSource()=runBlocking {
        val dir=temp.newFolder();val r=repo(dir);r.load();val original=r.entries("cet4");val item=original.first()
        r.remove("cet4",item.word);r.put("cet4",listOf(BookWord("eloise","自定义添加")));r.select("cet4")
        val next=repo(dir);next.load();assertEquals("cet4",next.state.value.data.selectedId)
        assertFalse(next.entries("cet4").any{it.word==item.word});assertEquals("自定义添加",next.entries("cet4").single{it.word=="eloise"}.meaning)
        next.reset("cet4");assertEquals(original,next.entries("cet4"));assertEquals(original,r.entries("cet6").filter{it.word in original.map{it.word}.toSet()}.map{it.copy(meaning=original.first{w->w.word==it.word}.meaning)})
    }
    @Test fun customBooksCanBeCreatedRenamedExportedRestoredAndDeletedWithoutReviewStorage()=runBlocking {
        val r=repo();r.load();val id=r.create("旅行",listOf(BookWord("travel","旅行"),BookWord("ticket","车票")))
        r.rename(id,"出差");r.put(id,listOf(BookWord("ticket","票据"),BookWord("station","车站")))
        assertEquals(3,r.entries(id).size);assertEquals("票据",r.entries(id).single{it.word=="ticket"}.meaning)
        val exported=r.export();assertFalse(exported.contains("spokenLevel"));assertFalse(exported.contains("fsrs"));assertFalse(exported.contains("credential"))
        val restored=repo();restored.load();restored.restore(exported);assertEquals(r.state.value.data,restored.state.value.data)
        restored.remove(id,"travel");assertEquals(2,restored.entries(id).size);restored.delete(id)
        assertEquals("personal",restored.state.value.data.selectedId);assertTrue(restored.state.value.data.books.isEmpty())
    }
    @Test fun invalidRestoreAndOversizedOrDuplicateDataLeaveOriginalBytesUntouched()=runBlocking {
        val dir=temp.newFolder();val r=repo(dir);r.load();r.select("cet6");val file=File(dir,"wordbooks.json");val before=file.readBytes()
        for(text in listOf("broken","{}","{\"version\":1}",r.export().replace("eloise.wordbooks","other.backup"),r.export().replace("\"version\":1","\"version\":99"),r.export().replace("cet6","unknown"))){assertTrue(runCatching{r.restore(text)}.isFailure);assertArrayEquals(before,file.readBytes())}
        assertTrue(runCatching{r.create(" ")}.isFailure)
        assertTrue(runCatching{r.put("cet4",listOf(BookWord("hello"),BookWord("hello")))}.isFailure)
        assertTrue(runCatching{r.delete("cet4")}.isFailure);assertArrayEquals(before,file.readBytes())
    }
    @Test fun corruptedStorageBlocksWritesAndKeepsFileForRecovery()=runBlocking {
        val dir=temp.newFolder();val file=File(dir,"wordbooks.json");file.writeText("broken")
        val r=repo(dir);r.load();assertFalse(r.state.value.ready);assertNotNull(r.state.value.issue)
        assertTrue(runCatching{r.select("cet4")}.isFailure);assertEquals("broken",file.readText())
    }
    @Test fun textImportNormalizesDeduplicatesAndRoundTripsWithMeanings() {
        val words=WordbookText.parse("\uFEFFApple\t苹果\nbook\t书\napple\t果实\n\ncan't\t不能")
        assertEquals(listOf("apple","book","can't"),words.map{it.word});assertEquals("果实",words.first().meaning)
        assertEquals(words,WordbookText.parse(WordbookText.export(words)))
        for(invalid in listOf("", "hello world", "word,meaning", "../word", "123"))assertTrue(invalid,runCatching{WordbookText.parse(invalid)}.isFailure)
        assertTrue(runCatching{WordbookText.parse("a".repeat(2*1024*1024+1))}.isFailure)
    }
    @Test fun autoSelectionPrioritizesDueThenNewAndCanRotateWithoutChangingInputCards() {
        val entries=listOf("apple","book","carry","dance","early","fair","green","home").map{BookWord(it)}
        val cards=listOf(VocabularyWordEntity("book","book","","",nextReviewEpochMs=10),VocabularyWordEntity("apple","apple","","",nextReviewEpochMs=500))
        val first=WordbookCourseSelection.pick(entries,cards,100)
        assertEquals("book",first.first().word);assertFalse(first.any{it.word=="apple"});assertEquals(6,first.size)
        assertNotEquals(first,WordbookCourseSelection.pick(entries,cards,100,6));assertEquals(500L,cards.first{it.wordLower=="apple"}.nextReviewEpochMs)
        assertEquals(entries.take(3),WordbookCourseSelection.pick(entries.take(3),emptyList(),0))
    }
    @Test fun advancedVocabularyStillGeneratesAnA1SpeakingLessonAndStrictlyMatchesWords()=runBlocking {
        val targets=listOf("assumption","constraint","evidence","negotiate","perspective","provisional").map{BookWord(it,"练习释义")}
        var prompt="";var input=""
        val result=buildJsonObject{
            put("title","用简单英语说明想法");put("scene","A fictional planning discussion");put("aiRole","a patient friend");put("learnerRole","a learner")
            put("goals",JsonArray(listOf("说出需要","简单解释","确认选择").map{JsonPrimitive(it)}))
            put("words",JsonArray(targets.map{w->buildJsonObject{put("word",w.word);put("meaning",w.meaning);put("partOfSpeech","n.");put("example","Let's practise the word ${w.word}.")}}))
        }.toString()
        val chat=object:ChatProtocol{
            override fun streamChat(request:ChatStreamRequest):Flow<ChatStreamEvent> = emptyFlow()
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String{prompt=systemPrompt;input=userPrompt;return result}
        }
        val plan=LessonGenerator(chat){"fixture"}.generate(targets.map{it.target()},1)
        assertEquals(1,plan.level);assertEquals(targets.map{it.word}.toSet(),plan.words.map{it.word}.toSet())
        assertTrue(prompt.contains("SPEAKING level"));assertTrue(prompt.contains("Never raise the CEFR"));assertTrue(prompt.contains("A1"));assertTrue(input.contains("constraint"))
    }
}
