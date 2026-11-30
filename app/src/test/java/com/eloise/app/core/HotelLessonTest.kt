package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.*
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HotelLessonTest {
    @Test fun hotelPurposeSelectsNewMaterialAndLegacyTravelStillSelectsCafe() {
        val legacy=EloiseJson.instance.decodeFromString<DailyPreferences>("""{"purpose":"TRAVEL","minutes":5}""")
        val old=DailyPracticePlanner.create(legacy,3,emptyList(),emptyList(),100,LocalDate.of(2026,11,29))
        assertEquals(LessonCatalog.plans(3).single{it.id=="cafe_3"}.words,old.lessonPlan().words)
        for(level in 1..6) {
            val preferences=DailyPreferences(DailyPurpose.HOTEL,10)
            val stored=EloiseJson.instance.decodeFromString<DailyPreferences>(EloiseJson.instance.encodeToString(preferences))
            val daily=DailyPracticePlanner.create(stored,level,emptyList(),emptyList(),100,LocalDate.of(2026,11,29))
            val expected=LessonCatalog.plans(level).single{it.id=="hotel_$level"}
            assertEquals(expected.words,daily.lessonPlan().words);assertEquals(expected.goals,daily.lessonPlan().goals)
            assertTrue(daily.lessonPlan().languageFocus.contains("fictional hotel practice"))
            assertTrue(daily.lessonPlan().languageFocus.contains("never request real passport or payment numbers"))
        }
    }

    @Test fun hotelCheckpointsResumeExactMaterialAndCompletedReportsKeepItInLearningBackup()=runTest {
        val reports=mutableListOf<LessonReportEntity>()
        for(level in 1..6) {
            val root=Files.createTempDirectory("hotel-lesson").toFile()
            try {
                val plan=LessonCatalog.plans(level).single{it.id=="hotel_$level"}
                val word=plan.words.first()
                val saved=ActiveLesson(UUID.randomUUID().toString(),"hotel-$level",plan,1,
                    turns=listOf(LessonTurn("turn",word.example,false,false,setOf(word.word))),checkedGoals=setOf(0))
                val store=LessonCheckpointStore(root.resolve("checkpoint"));store.save(saved)
                val controller=GuidedLessonController(backgroundScope,{targets->{text->
                    val tokens=Regex("[A-Za-z]+").findAll(text).map{it.value.lowercase()}.toSet();targets.intersect(tokens)
                }},{reports+=LessonReportEntity.from(it)},root,now={2},persistenceDispatcher=StandardTestDispatcher(testScheduler),checkpoint=store)
                runCurrent();assertEquals(saved,controller.pending.value)
                LessonCatalog.plans(if(level==6)1 else 6)
                controller.resume{true}
                assertEquals(plan,controller.active.value!!.plan)
                assertTrue(controller.guidance("hotel-$level")!!.prompt.contains(plan.languageFocus))
                controller.finish();runCurrent()
                assertEquals(LessonPhase.FINISHED,controller.active.value!!.phase)
                assertEquals(plan,reports.last().report().plan);assertTrue(reports.last().report().coverage(true).isEmpty())
                controller.clear();controller.flushCheckpoint()
            } finally {root.deleteRecursively()}
        }
        var payload=LearningBackupPayload(lessonReports=reports.toList())
        val manager=BackupManager(object:TransactionalLearningStore {
            override suspend fun readPayload()=payload
            override suspend fun replaceAllAtomically(value:LearningBackupPayload){payload=value}
        })
        val backup=manager.exportBackupJson();payload=LearningBackupPayload()
        manager.validateAndRestore(backup).getOrThrow();assertEquals(reports,payload.lessonReports)
    }
}
