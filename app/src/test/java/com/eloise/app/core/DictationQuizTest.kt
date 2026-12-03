package com.eloise.app.core

import com.eloise.app.core.learning.*
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DictationQuizTest {
    @get:Rule val temp=TemporaryFolder()
    private val words=listOf(BookWord("apple","苹果"),BookWord("book","书籍"),BookWord("coffee","咖啡"),BookWord("dance","跳舞"),BookWord("early","早的"))
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun repo(dir:File=temp.newFolder())=WordbookRepository(dir,{File(assets,it).readText()})
    private fun run()=DictationQuizFactory.create("ielts","雅思",words,5,100)
    @Test fun dictationSupportsWordsWithoutDefinitionsButStartsWithNoPlaybackOrAnswers(){
        val r=DictationQuizFactory.create("personal","生词本",listOf(BookWord("coffee")),10,100)
        assertEquals(WordQuizMode.DICTATION,r.mode);assertEquals(1,r.questions.size)
        assertEquals("",r.questions.single().choices.single());assertTrue(r.played.isEmpty());assertTrue(r.answers.isEmpty())
        assertTrue(runCatching{DictationQuizFactory.create("ielts","雅思",emptyList(),5,100)}.isFailure)
    }
    @Test fun noSubmissionCanBeCommittedBeforeRecordedPlayback(){
        val r=run();assertTrue(runCatching{r.spell(0,0,r.questions[0].word,101)}.isFailure)
        assertTrue(runCatching{r.copy(answers=listOf(MeaningAnswer(0,101,"apple")),awaitingNext=true).validated()}.isFailure)
        assertTrue(r.answers.isEmpty());assertEquals(0,r.correctCount)
    }
    @Test fun playbackNoteIsIdempotentAndOnlyAppliesToTheCurrentQuestionRevision(){
        val r=run();val played=r.notePlayback(0,0)
        assertEquals(setOf(0),played.played);assertEquals(0,played.revision);assertTrue(played.answers.isEmpty())
        assertEquals(played,played.notePlayback(0,0));assertEquals(r,r.notePlayback(1,0));assertEquals(r,r.notePlayback(0,1))
        val answer=played.spell(0,0,"wrong",101)
        assertEquals(answer,answer.notePlayback(0,0));assertEquals(answer,answer.notePlayback(answer.revision,1))
    }
    @Test fun typedComparisonUndoAndRetriesPreserveOnlyRealAttempts(){
        val r=run().notePlayback(0,0);val answer=r.spell(0,0,"wrong",101)
        assertEquals(answer,answer.spell(0,0,"wrong",102));assertEquals(1,answer.wrongWords.size)
        val undone=answer.undo(answer.revision);assertTrue(undone.wrongWords.isEmpty());assertEquals(setOf(0),undone.played)
        assertTrue(runCatching{undone.spell(0,0,"wrong",103)}.isFailure)
        val raw="  ${r.questions[0].word.uppercase(java.util.Locale.ROOT)}  "
        val corrected=undone.spell(undone.revision,0,raw,104);assertEquals(1,corrected.correctCount);assertEquals(raw,corrected.answers[0].typed)
    }
    @Test fun threeModesRemainIndependentAndPlaybackAndFeedbackSurviveReloadAndBackup()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();val id=r.create("测试",words)
        for(mode in WordQuizMode.entries)r.startQuiz(id,emptyList(),5,100,mode=mode)
        val meaning=r.state.value.data.practice.current.getValue(id);val spelling=r.state.value.data.practice.spelling.getValue(id)
        val d=r.state.value.data.practice.dictation.getValue(id)
        r.noteDictationPlayback(id,d.id,0,0);r.answerDictation(id,d.id,0,0,"wrong",101)
        assertEquals(meaning,r.state.value.data.practice.current.getValue(id));assertEquals(spelling,r.state.value.data.practice.spelling.getValue(id))
        assertTrue(r.state.value.data.practice.mistakes(id).isEmpty());assertTrue(r.state.value.data.practice.mistakes(id,WordQuizMode.SPELLING).isEmpty())
        assertEquals(1,r.state.value.data.practice.mistakes(id,WordQuizMode.DICTATION)[d.questions[0].word])
        val fresh=repo(dir);fresh.load();assertEquals(r.state.value.data,fresh.state.value.data)
        val imported=repo();imported.load();imported.restore(r.export());assertEquals(r.state.value.data,imported.state.value.data)
    }
    @Test fun aLatePlaybackCallbackCannotReviveAnOldRunOrDeletedBook()=runBlocking{
        val r=repo();r.load();val id=r.create("测试",words);r.startQuiz(id,emptyList(),5,100,mode=WordQuizMode.DICTATION)
        val old=r.state.value.data.practice.dictation.getValue(id);r.startQuiz(id,emptyList(),5,101,true,mode=WordQuizMode.DICTATION)
        val current=r.state.value.data;r.noteDictationPlayback(id,old.id,0,0);assertEquals(current,r.state.value.data)
        r.delete(id);val deleted=r.state.value.data;r.noteDictationPlayback(id,old.id,0,0);assertEquals(deleted,r.state.value.data)
    }
    @Test fun invalidPlaybackStateDoesNotOverwriteGoodBytesAndLegacySpellingStillLoads()=runBlocking{
        val dir=temp.newFolder();val r=repo(dir);r.load();r.startQuiz("ielts",emptyList(),5,100,mode=WordQuizMode.SPELLING)
        val old=r.export();assertFalse(old.contains("\"dictation\""));assertFalse(old.contains("\"played\""))
        r.startQuiz("ielts",emptyList(),5,100,mode=WordQuizMode.DICTATION)
        val d=r.state.value.data.practice.dictation.getValue("ielts");r.noteDictationPlayback("ielts",d.id,0,0)
        val file=File(dir,"wordbooks.json");val bytes=file.readBytes()
        assertTrue(runCatching{r.restore(r.export().replace("\"played\":[0]","\"played\":[99]"))}.isFailure);assertArrayEquals(bytes,file.readBytes())
        r.restore(old);assertTrue(r.state.value.data.practice.dictation.isEmpty());assertEquals(WordQuizMode.SPELLING,r.state.value.data.practice.spelling.getValue("ielts").mode)
    }
    @Test fun deletionArchivesAllModesAndPracticeRemainsSeparateFromFsrs()=runBlocking{
        val r=repo();r.load();val id=r.create("测试",words)
        for(mode in WordQuizMode.entries){
            r.startQuiz(id,emptyList(),5,100,mode=mode);val q=r.state.value.data.practice.run(id,mode)!!
            when(mode){
                WordQuizMode.MEANING->r.answerQuiz(id,q.id,0,0,q.questions[0].correct,101)
                WordQuizMode.SPELLING->r.answerSpelling(id,q.id,0,0,q.questions[0].word,101)
                WordQuizMode.DICTATION->{r.noteDictationPlayback(id,q.id,0,0);r.answerDictation(id,q.id,0,0,q.questions[0].word,101)}
            }
        }
        r.delete(id);assertEquals(WordQuizMode.entries.toSet(),r.state.value.data.practice.history.map{it.mode}.toSet())
        assertTrue(r.state.value.data.practice.dictation.isEmpty());assertFalse(r.export().contains("fsrs"))
    }
    @Test fun previewRecordsExposureOnlyAfterSuccessfulPlaybackAndNeverAfterStop()=runBlocking{
        val started=CompletableDeferred<Unit>();val finish=CompletableDeferred<Unit>();var noted=0
        val preview=WordbookAudioPreview(this,{true},{_,_->File("audio.wav")},{_,_->started.complete(Unit);finish.await()},{},onPlayed={noted++})
        preview.start("coffee");started.await();assertEquals(0,noted);preview.stop();finish.complete(Unit)
        coroutineContext.job.children.toList().forEach{it.join()};assertEquals(0,noted)
        val success=WordbookAudioPreview(this,{true},{_,_->File("audio.wav")},{_,_->},{},onPlayed={noted++})
        success.start("coffee");yield();assertEquals(1,noted)
    }
    @Test fun synthesisFailureAndLateCancelledSynthesisCannotRecordExposure()=runBlocking{
        var noted=0
        val fail=WordbookAudioPreview(this,{true},{_,_->error("private response")},{_,_->},{},onPlayed={noted++})
        fail.start("coffee");yield();assertEquals(0,noted);assertNotNull(fail.state.value.error)
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val late=WordbookAudioPreview(this,{true},{_,_->entered.complete(Unit);withContext(NonCancellable){release.await()};File("late.wav")},{_,_->},{},onPlayed={noted++})
        late.start("coffee");entered.await();late.stop();release.complete(Unit);coroutineContext.job.children.toList().forEach{it.join()}
        assertEquals(0,noted)
    }
}
