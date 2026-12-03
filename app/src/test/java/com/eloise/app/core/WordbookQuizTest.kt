package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.storage.VocabularyWordEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WordbookQuizTest {
    @get:Rule val temp=TemporaryFolder()
    private val words=listOf(BookWord("apple","苹果"),BookWord("book","书籍"),BookWord("coffee","咖啡"),BookWord("dance","跳舞"),BookWord("early","早的"),BookWord("fair","公平的"))
    private fun run()=MeaningQuizFactory.create("ielts","雅思",words,5,100)
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun repo(dir:File=temp.newFolder())=WordbookRepository(dir,{File(assets,it).readText()})
    @Test fun questionsUseExactSourceDefinitionsWithUniqueChoicesAndMixedAnswerPositions(){
        val positions=mutableSetOf<Int>()
        repeat(12){
            val run=MeaningQuizFactory.create("ielts","雅思",words,5,100,id=UUID.nameUUIDFromBytes(it.toString().toByteArray()).toString());assertEquals(5,run.questions.size);assertEquals(5,run.questions.map{it.word}.distinct().size)
            run.questions.forEach{q->assertEquals(words.single{it.word==q.word}.meaning,q.choices[q.correct]);assertTrue(q.choices.all{choice->words.any{it.meaning==choice}});positions+=q.correct}
        }
        assertEquals(setOf(0,1,2,3),positions)
    }
    @Test fun blanksRepeatedAndOverlappingDefinitionsAreNotFabricatedIntoFourChoices(){
        val identical=(1..1000).map{BookWord("word"+('a'+it/676%26)+('a'+it/26%26)+('a'+it%26),"n. 书籍")}.distinctBy{it.word}
        assertTrue(runCatching{MeaningQuizFactory.create("cet4","四级",identical,10,100)}.isFailure)
        assertTrue(runCatching{MeaningQuizFactory.create("cet4","四级",listOf(BookWord("empty","")),5,100)}.isFailure)
        val near=listOf(BookWord("apple","n. 苹果；水果"),BookWord("fruit","水果"),BookWord("book","书籍"),BookWord("coffee","咖啡"),BookWord("dance","跳舞"))
        val run=MeaningQuizFactory.create("cet4","四级",near,5,100,onlyWords=setOf("apple"))
        assertEquals(1,run.questions.size);assertFalse("水果" in run.questions.single().choices)
        assertTrue(runCatching{MeaningQuizFactory.create("cet4","四级",words,5,100,onlyWords=setOf("missing"))}.isFailure)
    }
    @Test fun realSubmissionIdempotenceFeedbackNextAndUndoNeverDoubleCountMistakes(){
        val original=run();val wrong=(original.questions[0].correct+1)%4
        val answered=original.answer(0,0,wrong,101)
        assertEquals(1,answered.answers.size);assertTrue(answered.awaitingNext);assertEquals(1,answered.wrongWords.size)
        assertEquals(answered,answered.answer(0,0,wrong,102))
        assertTrue(runCatching{answered.answer(0,0,original.questions[0].correct,102)}.isFailure)
        val next=answered.next(answered.revision);assertFalse(next.awaitingNext)
        val undone=next.undo(next.revision);assertTrue(undone.answers.isEmpty());assertTrue(undone.wrongWords.isEmpty())
        assertTrue(runCatching{undone.answer(0,0,wrong,103)}.isFailure)
        val repaired=undone.answer(undone.revision,0,undone.questions[0].correct,104)
        assertEquals(1,repaired.correctCount);assertTrue(repaired.wrongWords.isEmpty())
    }
    @Test fun completionNeedsAllRealAnswersAndCanUndoFromResults(){
        var run=run()
        while(run.answers.size<run.questions.size){
            val index=run.answers.size;run=run.answer(run.revision,index,run.questions[index].correct,101+index.toLong())
            if(index<run.questions.lastIndex){run=run.next(run.revision);assertFalse(run.complete)}
        }
        assertFalse(run.complete);run=run.next(run.revision);assertTrue(run.complete);assertEquals(5,run.correctCount)
        run=run.undo(run.revision);assertFalse(run.complete);assertEquals(4,run.answers.size)
    }
    @Test fun fixedMaterialsAnswersAndOtherBookPlansSurviveRestartAndBackup()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();val id=r.create("测试",words)
        r.setDailyQuota("ielts",5);r.startDaily("ielts",emptyList(),100,java.time.LocalDate.of(2026,12,1))
        val daily=r.state.value.data.daily
        r.startQuiz(id,emptyList(),5,100);val run=r.state.value.data.practice.current.getValue(id)
        r.answerQuiz(id,run.id,0,0,(run.questions[0].correct+1)%4,101)
        val frozen=r.state.value.data.practice.current.getValue(id)
        r.rename(id,"新书名");r.put(id,listOf(BookWord(run.questions[0].word,"后来修改")))
        assertEquals(frozen,r.state.value.data.practice.current.getValue(id));assertEquals(daily,r.state.value.data.daily)
        val loaded=repo(dir);loaded.load();assertEquals(r.state.value.data,loaded.state.value.data)
        val imported=repo();imported.load();imported.restore(r.export());assertEquals(r.state.value.data,imported.state.value.data)
        r.select("ielts");r.startQuiz("ielts",emptyList(),5,200);assertEquals(frozen,r.state.value.data.practice.current.getValue(id))
    }
    @Test fun partialReplacementNeedsConfirmationArchivesOnlyActualAnswersAndOldClicksAreRejected()=runBlocking{
        val r=repo();r.load();val id=r.create("测试",words);r.startQuiz(id,emptyList(),5,100)
        val old=r.state.value.data.practice.current.getValue(id);r.answerQuiz(id,old.id,0,0,(old.questions[0].correct+1)%4,101)
        assertTrue(runCatching{r.startQuiz(id,emptyList(),5,200)}.isFailure)
        r.startQuiz(id,emptyList(),5,200,true)
        assertEquals(1,r.state.value.data.practice.history.single().answers.size)
        assertEquals(1,r.state.value.data.practice.mistakes(id)[old.questions[0].word])
        assertTrue(runCatching{r.answerQuiz(id,old.id,0,0,0,202)}.isFailure)
        val fresh=r.state.value.data.practice.current.getValue(id);assertTrue(fresh.answers.isEmpty())
        assertTrue(runCatching{r.undoQuiz(id,fresh.id,0)}.isFailure)
    }
    @Test fun invalidRestorePreservesGoodBytesAndOldBackupsDefaultToNoPractice()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();r.startQuiz("ielts",emptyList(),5,100)
        val file=File(dir,"wordbooks.json");val before=file.readBytes()
        val run=r.state.value.data.practice.current.getValue("ielts")
        val invalid=listOf(run.copy(answers=List(6){MeaningAnswer(0,100)}),run.copy(revision=-1),run.copy(questions=listOf(run.questions[0],run.questions[0])))
        invalid.forEach{assertTrue(runCatching{it.validated()}.isFailure)}
        assertTrue(runCatching{r.restore(r.export().replace("\"revision\":0","\"revision\":-1"))}.isFailure)
        assertArrayEquals(before,file.readBytes())
        r.restore("""{"version":1,"selectedId":"personal","format":"eloise.wordbooks"}""")
        assertEquals(WordbookPractice(),r.state.value.data.practice)
    }
    @Test fun archiveIsBoundedAndDeletionKeepsSubmittedAnswersWithoutLearningCards()=runBlocking{
        val r=repo();r.load();val id=r.create("测试",words)
        repeat(23){index->
            r.startQuiz(id,emptyList(),5,index.toLong(),true)
            val run=r.state.value.data.practice.current.getValue(id)
            r.answerQuiz(id,run.id,run.revision,0,run.questions[0].correct,index.toLong())
        }
        assertEquals(20,r.state.value.data.practice.history.size)
        r.delete(id);assertFalse(id in r.state.value.data.practice.current);assertEquals(20,r.state.value.data.practice.history.size)
        r.export().let{assertFalse(it.contains("fsrs"));assertFalse(it.contains("highestEvidence"))}
    }
}
