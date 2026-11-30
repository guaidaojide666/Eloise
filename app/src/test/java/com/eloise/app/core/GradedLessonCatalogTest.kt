package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.*
import com.eloise.app.core.serialization.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GradedLessonCatalogTest {
    private val all=(1..6).flatMap(LessonCatalog::plans)

    @Test fun everyBandOffersTwentyFourCompletePlansWithExamplesUsingTheirOwnTargetWords() {
        assertEquals(144,all.size)
        assertEquals(144,all.map{it.id}.distinct().size)
        for(level in 1..6) {
            val plans=LessonCatalog.plans(level)
            assertEquals(24,plans.size)
            assertEquals(24,plans.map{it.title}.distinct().size)
            plans.forEach{plan->
                assertEquals(1,(LessonTopic.entries.map{it.id}+ExpandedLessonMaterials.topics.map{it.first}).count{plan.id=="${it}_$level"})
                assertEquals(level,plan.validated().level)
                assertEquals(6,plan.words.size)
                assertTrue(plan.languageFocus.isNotBlank())
                plan.words.forEach{word->
                    val tokens=Regex("[A-Za-z]+").findAll(word.example).map{it.value.lowercase()}.toSet()
                    assertTrue("Missing target ${word.word} in ${plan.id}",word.word in tokens)
                }
            }
        }
    }
    @Test fun expandedTopicsHaveDistinctSpeakingTasksAndFocusAcrossAllSixBands() {
        for((id,_)in ExpandedLessonMaterials.topics){
            val plans=(1..6).map{level->LessonCatalog.plans(level).single{it.id=="${id}_$level"}}
            assertEquals(6,plans.map{it.scene}.distinct().size);assertEquals(6,plans.map{it.goals}.distinct().size)
            assertEquals(6,plans.map{it.languageFocus}.distinct().size)
            assertTrue(plans.first().languageFocus.contains("one short clause"));assertTrue(plans.last().languageFocus.contains("ambiguity"))
        }
    }

    @Test fun changingBandChangesActualMaterialRatherThanOnlyLevelAndId() {
        for(theme in LessonTopic.entries.indices) {
            val plans=(1..6).map{LessonCatalog.plans(it)[theme]}
            assertEquals(6,plans.map{it.scene}.distinct().size)
            assertEquals(6,plans.map{it.goals}.distinct().size)
            assertEquals(6,plans.map{it.words.map{w->w.word}}.distinct().size)
            assertEquals(6,plans.map{it.words.map{w->w.example}}.distinct().size)
            assertEquals(6,plans.map{it.languageFocus}.distinct().size)
            // Beginner prompts remain concrete; advanced plans contain connected examples to discuss.
            assertTrue(plans.first().words.all{Regex("[A-Za-z]+").findAll(it.example).count()<=8})
            assertTrue(plans.last().words.all{Regex("[A-Za-z]+").findAll(it.example).count()>=10})
        }
    }

    @Test fun invalidLevelsAreRejectedAndCatalogSnapshotsDoNotDriftAfterAnotherSelection() {
        for(level in listOf(Int.MIN_VALUE,0,7,Int.MAX_VALUE))assertTrue(runCatching{LessonCatalog.plans(level)}.isFailure)
        val selected=LessonCatalog.plans(1).first()
        val before=EloiseJson.instance.encodeToString(LessonPlan.serializer(),selected)
        LessonCatalog.plans(6)
        assertEquals(before,EloiseJson.instance.encodeToString(LessonPlan.serializer(),selected))
        assertEquals(selected,EloiseJson.instance.decodeFromString<LessonPlan>(before))
    }

    @Test fun guidanceUsesSelectedBandFocusEvenWhenAnotherBandWasOpened()=runTest {
        val root=Files.createTempDirectory("graded-guidance").toFile()
        val controller=GuidedLessonController(backgroundScope,{targets->{text->text.lowercase().split(Regex("\\W+")).filter{it in targets}.toSet()}},{},root,
            persistenceDispatcher=StandardTestDispatcher(testScheduler))
        try {
            val plan=LessonCatalog.plans(1).first();controller.begin(plan,"s")
            LessonCatalog.plans(6)
            val guidance=controller.guidance("s")!!
            assertEquals(1,guidance.level)
            assertTrue(guidance.prompt.contains(plan.languageFocus))
            assertTrue(guidance.prompt.contains(plan.scene))
            assertFalse(guidance.prompt.contains(LessonCatalog.plans(6).first().languageFocus))
            controller.accept("s","turn","Tea and water, please.",false,false,null)
            assertEquals(setOf("tea","water","please"),controller.active.value!!.turns.single().matchedWords)
            assertFalse(controller.unusedWords().contains("tea"))
        }finally{root.deleteRecursively()}
    }

    @Test fun legacyReportsWithoutFocusStillReadAndNewReportsKeepTheirExactMaterialThroughBackup()=runTest {
        val legacy="""{"id":"old-report","plan":{"id":"cafe","title":"旧版咖啡店课","scene":"A cafe","aiRole":"barista","learnerRole":"customer","goals":["点单","选大小","确认"],"words":[{"word":"coffee","meaning":"咖啡","partOfSpeech":"n.","example":"A coffee, please."},{"word":"menu","meaning":"菜单","partOfSpeech":"n.","example":"The menu, please."},{"word":"milk","meaning":"牛奶","partOfSpeech":"n.","example":"Some milk, please."},{"word":"sugar","meaning":"糖","partOfSpeech":"n.","example":"No sugar, please."},{"word":"small","meaning":"小的","partOfSpeech":"adj.","example":"A small cup."}],"level":2},"startedAt":1,"finishedAt":2,"turns":[],"checkedGoals":[],"endedEarly":true}"""
        val old=LessonReportEntity("old-report","旧版咖啡店课",2,legacy)
        assertEquals("",old.report().plan.languageFocus)
        assertEquals("cafe",old.report().plan.validated().id)
        val reports=all.mapIndexed{index,plan->LessonReportEntity.from(LessonReport("report-$index",plan,1,2,emptyList(),emptySet(),true))}+old
        var current=LearningBackupPayload(lessonReports=reports)
        val manager=BackupManager(object:TransactionalLearningStore{
            override suspend fun readPayload()=current
            override suspend fun replaceAllAtomically(payload:LearningBackupPayload){current=payload}
        })
        val backup=manager.exportBackupJson();current=LearningBackupPayload()
        assertTrue(manager.validateAndRestore(backup).isSuccess)
        assertEquals(reports,current.lessonReports)
        assertEquals(all,current.lessonReports.dropLast(1).map{it.report().plan})
        assertEquals(legacy,current.lessonReports.last().reportJson)
    }
}
