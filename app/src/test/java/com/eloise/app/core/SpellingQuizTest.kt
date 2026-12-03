package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpellingQuizTest {
    @get:Rule val temp=TemporaryFolder()
    private val words=listOf(BookWord("apple","苹果"),BookWord("book","书籍"),BookWord("coffee","咖啡"),BookWord("can't","不能"),BookWord("well-being","身心健康"),BookWord("fair","公平的"))
    private val assets get()=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.isDirectory}
    private fun repo(dir:File=temp.newFolder())=WordbookRepository(dir,{File(assets,it).readText()})
    private fun run()=SpellingQuizFactory.create("ielts","雅思",words,5,100)
    @Test fun compareIgnoresOnlyCaseOuterWhitespaceAndTypographicVariants(){
        assertTrue(SpellingRules.matches("book","  BOOK\t"))
        assertTrue(SpellingRules.matches("can't"," CAN’T "))
        assertTrue(SpellingRules.matches("well-being","Well‑being"))
        for(text in listOf("bok","books","bo ok","book.","书籍",""))assertFalse(text,SpellingRules.matches("book",text))
        assertFalse(SpellingRules.matches("colour","color"))
    }
    @Test fun hintsDoNotExposeTheTargetAndSparseBooksNeedNoDistractors(){
        assertEquals("c _ _ ' _",SpellingRules.hint("can't"));assertEquals(4,SpellingRules.letters("can't"))
        assertEquals("_",SpellingRules.hint("a"))
        assertTrue(SpellingRules.revealsWord("APPLE 苹果","apple"));assertFalse(SpellingRules.revealsWord("pineapple","apple"))
        assertTrue(runCatching{SpellingQuizFactory.create("ielts","雅思",listOf(BookWord("apple","apple 苹果")),5,100)}.isFailure)
        val run=SpellingQuizFactory.create("personal","生词本",listOf(BookWord("a","不定冠词")),10,100)
        assertEquals(1,run.questions.size);assertEquals(WordQuizMode.SPELLING,run.mode)
        assertEquals(listOf("不定冠词"),run.questions.single().choices)
        assertTrue(runCatching{SpellingQuizFactory.create("ielts","雅思",listOf(BookWord("empty","n.")),5,100)}.isFailure)
    }
    @Test fun actualTypedTextIsPreservedAndRetriesUndoAndLateSubmissionsAreSafe(){
        val original=run();val answered=original.spell(0,0,"zzzz",101)
        assertEquals("zzzz",answered.answers.single().typed);assertEquals(0,answered.correctCount)
        assertEquals(answered,answered.spell(0,0,"zzzz",102))
        assertTrue(runCatching{answered.spell(0,0,"other",102)}.isFailure)
        val undone=answered.undo(answered.revision);assertTrue(undone.answers.isEmpty());assertTrue(undone.wrongWords.isEmpty())
        assertTrue(runCatching{undone.spell(0,0,"zzzz",103)}.isFailure)
        val raw="  ${original.questions[0].word.uppercase(java.util.Locale.ROOT)}  "
        val corrected=undone.spell(undone.revision,0,raw,104)
        assertEquals(raw,corrected.answers.single().typed);assertEquals(1,corrected.correctCount)
    }
    @Test fun blankOverlongAndWrongModeAnswersDoNotBecomeAttempts(){
        val run=run()
        for(text in listOf(""," \t ","x".repeat(81)))assertTrue(runCatching{run.spell(0,0,text,101)}.isFailure)
        assertTrue(runCatching{run.answer(0,0,0,101)}.isFailure)
        val meaning=MeaningQuizFactory.create("ielts","雅思",words,5,100)
        assertTrue(runCatching{meaning.spell(0,0,"apple",101)}.isFailure)
        assertTrue(run.answers.isEmpty());assertEquals(0,run.correctCount)
    }
    @Test fun modeAndBookProgressAreIndependentAndMistakesNeverMix()=runBlocking {
        val r=repo();r.load();val id=r.create("测试",words)
        r.startQuiz(id,emptyList(),5,100);val meaning=r.state.value.data.practice.current.getValue(id)
        r.startQuiz(id,emptyList(),5,100,mode=WordQuizMode.SPELLING)
        val spelling=r.state.value.data.practice.spelling.getValue(id)
        r.answerSpelling(id,spelling.id,0,0,"zzzz",101)
        assertEquals(meaning,r.state.value.data.practice.current.getValue(id))
        assertTrue(r.state.value.data.practice.mistakes(id).isEmpty())
        assertEquals(1,r.state.value.data.practice.mistakes(id,WordQuizMode.SPELLING)[spelling.questions[0].word])
        assertTrue(runCatching{r.answerQuiz(id,spelling.id,0,0,0,102)}.isFailure)
        r.startQuiz("ielts",emptyList(),5,102,mode=WordQuizMode.SPELLING)
        assertEquals("zzzz",r.state.value.data.practice.spelling.getValue(id).answers[0].typed)
    }
    @Test fun rawAnswersFrozenDefinitionsAndHistorySurviveRestartAndBackup()=runBlocking {
        val dir=temp.newFolder();val r=repo(dir);r.load();val id=r.create("测试",words)
        r.startQuiz(id,emptyList(),5,100,mode=WordQuizMode.SPELLING)
        val initial=r.state.value.data.practice.spelling.getValue(id)
        r.answerSpelling(id,initial.id,0,0,"zzzz",101);val frozen=r.state.value.data.practice.spelling.getValue(id)
        r.rename(id,"后来更名");r.put(id,listOf(BookWord(initial.questions[0].word,"后来修改")))
        assertEquals(frozen,r.state.value.data.practice.spelling.getValue(id))
        val restored=repo(dir);restored.load();assertEquals(r.state.value.data,restored.state.value.data)
        val imported=repo();imported.load();imported.restore(r.export());assertEquals(r.state.value.data,imported.state.value.data)
        r.startQuiz(id,emptyList(),5,102,true,mode=WordQuizMode.SPELLING)
        assertEquals("zzzz",r.state.value.data.practice.history.single().answers.single().typed)
        assertFalse(r.export().contains("fsrs"))
    }
    @Test fun legacyMeaningJsonNeedsNoNewFieldsAndMalformedModesPreserveGoodFile()=runBlocking {
        val dir=temp.newFolder();val r=repo(dir);r.load();r.startQuiz("ielts",emptyList(),5,100)
        val old=r.export();assertFalse(old.contains("\"mode\""));assertFalse(old.contains("\"typed\""));assertFalse(old.contains("\"spelling\""))
        assertEquals(WordQuizMode.MEANING,WordbookBackup.decode(old).practice.current.getValue("ielts").mode)
        r.startQuiz("ielts",emptyList(),5,101,mode=WordQuizMode.SPELLING)
        val file=File(dir,"wordbooks.json");val before=file.readBytes()
        assertTrue(runCatching{r.restore(r.export().replace("\"SPELLING\"","\"MEANING\""))}.isFailure)
        assertArrayEquals(before,file.readBytes())
        assertTrue(runCatching{r.state.value.data.practice.copy(current=r.state.value.data.practice.spelling).validated(setOf("ielts"))}.isFailure)
        r.restore(old);assertTrue(r.state.value.data.practice.spelling.isEmpty())
    }
    @Test fun deletionArchivesBothModesWithinTheSharedHistoryLimit()=runBlocking {
        val r=repo();r.load();val id=r.create("测试",words)
        r.startQuiz(id,emptyList(),5,100);val meaning=r.state.value.data.practice.current.getValue(id)
        r.answerQuiz(id,meaning.id,0,0,meaning.questions[0].correct,101)
        r.startQuiz(id,emptyList(),5,102,mode=WordQuizMode.SPELLING);val spelling=r.state.value.data.practice.spelling.getValue(id)
        r.answerSpelling(id,spelling.id,0,0,spelling.questions[0].word,103)
        r.delete(id);assertTrue(r.state.value.data.practice.current.isEmpty());assertTrue(r.state.value.data.practice.spelling.isEmpty())
        assertEquals(setOf(WordQuizMode.MEANING,WordQuizMode.SPELLING),r.state.value.data.practice.history.map{it.mode}.toSet())
        assertEquals(2,r.state.value.data.practice.history.sumOf{it.answers.size})
    }
}
