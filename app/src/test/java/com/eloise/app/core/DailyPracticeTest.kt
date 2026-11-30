package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.storage.*
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DailyPracticeTest {
    @get:Rule val temp=TemporaryFolder()
    private val day=LocalDate.of(2026,11,27)
    private fun word(name:String,due:Long=0,updated:Long=0)=VocabularyWordEntity(name,name,"n.","meaning",nextReviewEpochMs=due,updatedAtEpochMs=updated)
    private fun plan(words:List<VocabularyWordEntity> = listOf(word("tea")),now:Long=100)=DailyPracticePlanner.create(DailyPreferences(),2,words,emptyList(),now,day)
    private fun review(id:String="review",time:Long=101)=WordReviewEntity(id,"tea",3,time,1.0,5.0,200)

    @Test fun purposeAndBudgetSelectRealGradedMaterialsAndBoundReviewCount() {
        val words=listOf("tea","coffee","milk","sugar","water","menu").map{word(it)}
        for(level in 1..6)for(purpose in DailyPurpose.entries)for(minutes in listOf(5,10,15,20)) {
            val plan=DailyPracticePlanner.create(DailyPreferences(purpose,minutes),level,words,emptyList(),100,day)
            assertEquals(minOf(5,minutes/3),plan.words.size)
            assertEquals(minutes,plan.words.size+plan.lessonMinutes)
            val expected=LessonCatalog.plans(level).single{it.id=="${purpose.theme}_$level"}
            assertEquals(expected.words,plan.lessonPlan().words);assertEquals(expected.goals,plan.lessonPlan().goals)
            assertEquals(expected.level,plan.lessonPlan().level);assertTrue(plan.lessonPlan().languageFocus.contains("rough ${plan.lessonMinutes}-minute"))
        }
    }
    @Test fun dueSelectionExcludesFutureAndIsStableAcrossInputOrder() {
        val words=listOf(word("future",101),word("tea",0,3),word("water",0,1),word("coffee",0,1),word("milk",5))
        val a=plan(words);val b=plan(words.reversed())
        assertEquals(listOf("coffee","water","tea"),a.words.map{it.word});assertEquals(a.words,b.words)
        assertTrue(a.words.all{it.dueAt<=a.createdAt})
    }
    @Test fun emptyOrNotYetDueWordbookAllocatesWholeBudgetToCourse() {
        for(words in listOf(emptyList(),listOf(word("tea",101)))) {
            val plan=plan(words);assertTrue(plan.words.isEmpty());assertEquals(10,plan.lessonMinutes)
            assertEquals("weekend_2",LessonCatalog.plans(plan.level).single{it.title==plan.lessonPlan().title}.id)
        }
    }
    @Test fun completionRequiresNewCommittedReviewAndCannotBeInferredFromScheduleChangeOrDeletion() {
        val plan=plan();val target=plan.words.single()
        assertEquals(DailyWordStatus.READY,plan.wordStatus(target,word("tea"),emptyList(),100))
        assertEquals(DailyWordStatus.UNAVAILABLE,plan.wordStatus(target,word("tea",999),emptyList(),100))
        assertEquals(DailyWordStatus.UNAVAILABLE,plan.wordStatus(target,null,emptyList(),100))
        assertEquals(DailyWordStatus.UNAVAILABLE,plan.wordStatus(target,null,listOf(review(time=99)),100))
        assertEquals(DailyWordStatus.REVIEWED,plan.wordStatus(target,word("tea",999),listOf(review()),102))
    }
    @Test fun existingReviewAtSameTimestampIsNotNewWorkAndSkipRemainsDistinct() {
        val plan=DailyPracticePlanner.create(DailyPreferences(),2,listOf(word("tea")),listOf(review("old",100)),100,day)
        val target=plan.words.single();val skipped=plan.copy(skippedWords=setOf("tea"))
        assertEquals(DailyWordStatus.READY,plan.wordStatus(target,word("tea"),listOf(review("old",100)),100))
        assertEquals(DailyWordStatus.SKIPPED,skipped.wordStatus(target,word("tea"),emptyList(),100))
        assertEquals(DailyWordStatus.REVIEWED,skipped.wordStatus(target,word("tea"),listOf(review("new",100)),100))
        assertEquals(DailyWordStatus.READY,skipped.copy(skippedWords=emptySet()).wordStatus(target,word("tea"),emptyList(),100))
    }
    @Test fun courseProgressRequiresExactBoundSavedReportIncludingValidPlanAndStartTime() {
        val initial=plan();val run=UUID.randomUUID().toString();val plan=initial.copy(courseRunId=run)
        val report=LessonReport(run,plan.lessonPlan(),101,120,emptyList(),emptySet(),true)
        assertNull(initial.savedCourse(listOf(LessonReportEntity.from(report))))
        assertNotNull(plan.savedCourse(listOf(LessonReportEntity.from(report))))
        assertNull(plan.savedCourse(listOf(LessonReportEntity.from(report.copy(plan=LessonCatalog.plans(2).first())))))
        assertNull(plan.savedCourse(listOf(LessonReportEntity.from(report.copy(startedAt=99)))))
        assertNull(plan.savedCourse(listOf(LessonReportEntity.from(report.copy(plan=report.plan.copy(level=3))))))
        assertNull(plan.savedCourse(listOf(LessonReportEntity(run,"broken",120,"invalid json"))))
        assertTrue(plan.savedCourse(listOf(LessonReportEntity.from(report)))!!.turns.isEmpty())
    }
    @Test fun checkpointRoundTripKeepsPurposeFrozenLevelAndDistinctPlanIdentity()=runTest {
        val dir=temp.newFolder();val dispatcher=StandardTestDispatcher(testScheduler)
        val store=DailyPracticeStore(dir,dispatcher);store.load();assertTrue(store.state.value.loaded)
        assertNull(store.state.value.checkpoint.plan)
        store.generate(DailyPreferences(DailyPurpose.WORK,15),5,listOf(word("tea")),emptyList(),100,day)
        val first=store.state.value.checkpoint.plan!!
        store.skipWord(first.id,"tea",true);store.skipCourse(first.id,true)
        val restored=DailyPracticeStore(dir,dispatcher);restored.load()
        assertEquals(store.state.value,restored.state.value)
        assertEquals(5,restored.state.value.checkpoint.plan!!.lessonPlan().level)
        restored.generate(DailyPreferences(DailyPurpose.TRAVEL,5),1,emptyList(),emptyList(),200,day.plusDays(1))
        val next=restored.state.value.checkpoint.plan!!
        assertNotEquals(first.id,next.id);assertNotEquals(first.lessonPlan().id,next.lessonPlan().id)
        assertEquals(day.plusDays(1).toString(),next.date);assertTrue(next.skippedWords.isEmpty());assertFalse(next.courseSkipped)
    }
    @Test fun lateMutationCannotChangeRegeneratedPlanAndWrongCourseCannotBeBound()=runTest {
        val store=DailyPracticeStore(temp.newFolder(),StandardTestDispatcher(testScheduler))
        store.generate(DailyPreferences(),2,listOf(word("tea")),emptyList(),100,day)
        val first=store.state.value.checkpoint.plan!!
        store.generate(DailyPreferences(),2,listOf(word("tea")),emptyList(),101,day)
        val second=store.state.value.checkpoint.plan!!
        assertTrue(runCatching{store.skipWord(first.id,"tea",true)}.isFailure)
        assertTrue(runCatching{store.attachCourse(second.id,ActiveLesson(UUID.randomUUID().toString(),"session",first.lessonPlan(),102))}.isFailure)
        assertEquals(second,store.state.value.checkpoint.plan)
        val lesson=ActiveLesson(UUID.randomUUID().toString(),"session",second.lessonPlan(),102)
        store.attachCourse(second.id,lesson);assertEquals(lesson.id,store.state.value.checkpoint.plan!!.courseRunId)
    }
    @Test fun invalidInputsAndCorruptCheckpointFailWithoutReplacingStoredBytes()=runTest {
        assertTrue(runCatching{DailyPreferences(minutes=6).validate()}.isFailure)
        assertTrue(runCatching{DailyPracticePlanner.create(DailyPreferences(),0,emptyList(),emptyList(),100,day)}.isFailure)
        assertTrue(runCatching{plan().copy(skippedWords=setOf("unknown")).validate()}.isFailure)
        val dir=temp.newFolder();val file=File(dir,"current.json").apply{writeText("corrupt")}
        val store=DailyPracticeStore(dir,StandardTestDispatcher(testScheduler))
        assertTrue(runCatching{store.load()}.isFailure);assertFalse(store.state.value.loaded);assertEquals("corrupt",file.readText())
        store.generate(DailyPreferences(),2,emptyList(),emptyList(),100,day);assertTrue(store.state.value.loaded)
        assertTrue(dir.listFiles()!!.none{it.name.endsWith("pending")})
    }
    @Test fun localDateRolloverKeepsPreferencesButNeverCarriesYesterdayProgressIntoToday() {
        val plan=plan().copy(skippedWords=setOf("tea"),courseSkipped=true)
        val checkpoint=DailyPracticeCheckpoint(preferences=DailyPreferences(DailyPurpose.WORK,20),plan=plan)
        assertEquals(plan,checkpoint.forDate(day));assertNull(checkpoint.forDate(day.plusDays(1)))
        assertNull(checkpoint.forDate(day.minusDays(1)));assertEquals(20,checkpoint.preferences.minutes)
    }
    @Test fun frozenBookAndCourseSurviveRestartAndDoNotDependOnLaterCatalogSelection()=runTest {
        val dir=temp.newFolder();val dispatcher=StandardTestDispatcher(testScheduler);val store=DailyPracticeStore(dir,dispatcher)
        val book=DailyBookSnapshot("ielts","雅思词汇");val chosen=LessonCatalog.plans(1).single{it.id=="directions_1"}
        store.generate(DailyPreferences(),1,listOf(word("tea")),emptyList(),100,day,book,chosen)
        val frozen=store.state.value.checkpoint.plan!!
        assertEquals(book,frozen.wordbook);assertEquals(chosen.words,frozen.lessonPlan().words);assertEquals(1,frozen.lessonPlan().level)
        val restored=DailyPracticeStore(dir,dispatcher);restored.load();assertEquals(frozen,restored.state.value.checkpoint.plan)
        assertEquals(chosen.title,restored.state.value.checkpoint.plan!!.lessonPlan().title)
    }
    @Test fun automaticCourseSelectionRotatesAcrossUnpractisedThemesAndIgnoresEmptyReports() {
        for(level in 1..6)for(purpose in DailyPurpose.entries){
            val candidates=DailyCourseSelection.candidates(level,purpose);assertTrue(candidates.size>=5)
            val first=DailyCourseSelection.pick(level,purpose,emptyList(),day)
            assertTrue(first in candidates);assertEquals(level,first.level)
            val run=LessonReport(UUID.randomUUID().toString(),first,1,90,listOf(LessonTurn("t","Hello",false,false,emptySet())),emptySet(),true)
            assertNotEquals(first,DailyCourseSelection.pick(level,purpose,listOf(LessonReportEntity.from(run)),day))
            assertEquals(first,DailyCourseSelection.pick(level,purpose,listOf(LessonReportEntity.from(run.copy(turns=emptyList()))),day))
            assertNotEquals(first,DailyCourseSelection.pick(level,purpose,emptyList(),day.plusDays(1)))
        }
        assertEquals(24,DailyCourseSelection.candidates(2,DailyPurpose.EVERYDAY).size)
    }
    @Test fun changingCoursePreservesWordReviewsAndBookButRefusesStartedOrStalePlans()=runTest {
        val store=DailyPracticeStore(temp.newFolder(),StandardTestDispatcher(testScheduler));val book=DailyBookSnapshot("cet4","四级词汇")
        store.generate(DailyPreferences(),2,listOf(word("tea")),emptyList(),100,day,book,LessonCatalog.plans(2).first())
        val old=store.state.value.checkpoint.plan!!;store.skipWord(old.id,"tea",true)
        val chosen=LessonCatalog.plans(2).single{it.id=="culture_2"};store.changeCourse(old.id,chosen)
        val changed=store.state.value.checkpoint.plan!!;assertEquals(old.id,changed.id);assertEquals(old.words,changed.words)
        assertEquals(book,changed.wordbook);assertEquals(setOf("tea"),changed.skippedWords);assertEquals(chosen.words,changed.lessonPlan().words)
        assertTrue(runCatching{store.changeCourse("stale",chosen)}.isFailure)
        assertTrue(runCatching{store.changeCourse(old.id,LessonCatalog.plans(3).first())}.isFailure)
        store.attachCourse(old.id,ActiveLesson(UUID.randomUUID().toString(),"session",changed.lessonPlan(),101))
        assertTrue(runCatching{store.changeCourse(old.id,LessonCatalog.plans(2).first())}.isFailure)
    }
    @Test fun legacyDailyCheckpointKeepsOriginalSixThemeMaterialAndNoInventedBook()=runTest {
        val original=plan();val serialized=com.eloise.app.core.serialization.EloiseJson.instance.encodeToString(DailyPracticeCheckpoint(plan=original))
        assertFalse(serialized.contains("wordbook"));assertFalse(serialized.contains("\"course\""))
        val dir=temp.newFolder();File(dir,"current.json").writeText(serialized)
        val store=DailyPracticeStore(dir,StandardTestDispatcher(testScheduler));store.load()
        assertEquals(original,store.state.value.checkpoint.plan);assertNull(original.wordbook)
        assertEquals(LessonCatalog.plans(2).single{it.id=="weekend_2"}.words,original.lessonPlan().words)
    }
}
