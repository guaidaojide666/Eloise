package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.*
import com.eloise.app.core.serialization.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GuidedLessonsTest {
    private val plan=LessonCatalog.plans(2).first()
    @Test fun capsAtFifteenAcceptedTurnsWaitsForFinalReplyAndSavesOnce()=runTest {
        val saved=mutableListOf<LessonReport>()
        val root=Files.createTempDirectory("lesson-test").toFile()
        val controller=GuidedLessonController(backgroundScope,{targets->{text->text.lowercase().split(Regex("\\W+")).filter{it in targets}.toSet()}},
            {saved+=it},root,persistenceDispatcher=StandardTestDispatcher(testScheduler))
        try {
            controller.begin(plan,"session")
            controller.accept("stale","ignored","coffee",true,false,null)
            assertTrue(controller.active.value!!.turns.isEmpty())
            controller.toggleGoal(1);controller.toggleGoal(50)
            repeat(15){i->
                val guidance=controller.guidance("session")!!
                assertTrue(guidance.canAccept)
                if(i==14)assertTrue(guidance.prompt.contains("final turn"))
                controller.accept("session","turn$i",if(i==0)"coffee milk" else "please",i!=0,i==2,null)
                if(i<14)controller.replyFinished("turn$i","Reply $i")
            }
            controller.accept("session","turn14","duplicate",true,false,null)
            assertEquals(LessonPhase.FINAL_REPLY,controller.active.value!!.phase)
            assertFalse(controller.guidance("session")!!.canAccept)
            assertThrows(IllegalStateException::class.java){controller.accept("session","extra","Hello",true,false,null)}
            controller.replyFinished("turn1","Late stale callback")
            assertTrue(saved.isEmpty());assertEquals(LessonPhase.FINAL_REPLY,controller.active.value!!.phase)
            controller.replyFinished("turn14","Goodbye")
            runCurrent()
            val report=saved.single()
            assertEquals(LessonPhase.FINISHED,controller.active.value!!.phase)
            assertFalse(report.endedEarly);assertEquals(15,report.turns.size)
            assertEquals(setOf("coffee","milk","please"),report.coverage())
            assertEquals(setOf("please"),report.coverage(true))
            assertEquals(setOf(1),report.checkedGoals)
            controller.finish();runCurrent();assertEquals(1,saved.size)
            controller.clear();assertNull(controller.active.value)
        }finally{root.delete()}
    }
    @Test fun failedSaveKeepsReportForRetryAndRecordingPathsStayInsideRecordingFolders()=runTest {
        val root=Files.createTempDirectory("lesson-test").toFile()
        val recording=root.resolve("utterance_recordings/test.wav").apply{checkNotNull(parentFile).mkdirs();writeBytes(byteArrayOf(1))}
        var fail=true
        val controller=GuidedLessonController(backgroundScope,{{emptySet()}},{if(fail)error("disk full")},root,
            now={42},persistenceDispatcher=StandardTestDispatcher(testScheduler))
        try {
            controller.begin(plan,"s")
            controller.accept("s","a","Hello",true,false,recording.path)
            controller.accept("s","b","Hello",false,false,root.resolve("secrets.txt").path)
            controller.finish();runCurrent()
            assertEquals(LessonPhase.SAVE_FAILED,controller.active.value!!.phase)
            val report=controller.active.value!!.report!!
            assertEquals("utterance_recordings/test.wav",report.turns.first().audioRelativePath!!.replace('\\','/'))
            assertNull(report.turns.last().audioRelativePath)
            assertNotNull(report.turns.last().replyIssue)
            assertNotNull(controller.recording(report.turns.first().audioRelativePath))
            assertNull(controller.recording("utterance_recordings/../../outside.wav"))
            assertNull(controller.recording("secrets.txt"))
            assertThrows(IllegalStateException::class.java){controller.clear()}
            fail=false;controller.finish();runCurrent()
            assertEquals(LessonPhase.FINISHED,controller.active.value!!.phase)
            assertEquals(report,controller.active.value!!.report)
            assertEquals(report,LessonReportEntity.from(report).report())
        }finally{recording.delete();checkNotNull(recording.parentFile).delete();root.delete()}
    }
    @Test fun customGeneratorValidatesExactWordsAndHasDeadline()=runTest {
        val words=plan.words.map{VocabularyWordEntity(it.word,it.word,it.partOfSpeech,it.meaning)}
        var response=EloiseJson.instance.encodeToJsonElement(LessonPlan.serializer(),plan).toString()
        var waiting=false
        val generator=LessonGenerator(object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String{
                if(waiting)awaitCancellation();return response
            }
        },{"test"})
        assertEquals(words.map{it.wordLower},generator.generate(words,3).words.map{it.word})
        response=response.replace("coffee","tea")
        assertTrue(runCatching{generator.generate(words,2)}.isFailure)
        waiting=true
        assertTrue(runCatching{generator.generate(words,2)}.exceptionOrNull()!!.message!!.contains("超时"))
    }
    @Test fun lateFeedbackCannotBeOverwrittenByAnEarlierSave()=runTest {
        val root=Files.createTempDirectory("lesson-late").toFile()
        val firstWrite=CompletableDeferred<Unit>()
        val saved=mutableListOf<LessonReport>()
        val controller=GuidedLessonController(backgroundScope,{{emptySet()}},{report->
            if(saved.isEmpty())firstWrite.await();saved+=report
        },root,persistenceDispatcher=StandardTestDispatcher(testScheduler))
        try {
            controller.begin(plan,"s");controller.accept("s","a","Coffee",true,false,null)
            controller.replyFinished("a","Welcome.");controller.finish();runCurrent()
            controller.pronunciationReady("a",com.eloise.app.core.provider.PronunciationAssessmentResult.Scored(82,wordScores=emptyList(),diagnoses=emptyList()),"Coffee")
            controller.coachingReady("a",CoachingAssessment(90,80,"Coffee",RewriteSuggestion("Coffee, please.","更礼貌"),RewriteSuggestion("I'd like a coffee.","补全请求"),"可以用礼貌请求。"))
            firstWrite.complete(Unit);runCurrent()
            assertEquals(LessonPhase.FINISHED,controller.active.value!!.phase)
            assertEquals(82,saved.last().turns.single().pronunciation!!.overallAccuracy)
            assertEquals(90,saved.last().turns.single().expression!!.grammarScore)
            assertTrue(controller.closeIfSaved())
            controller.pronunciationReady("a",com.eloise.app.core.provider.PronunciationAssessmentResult.Unavailable("late"),"Coffee")
            runCurrent();assertNull(controller.active.value)
        }finally{root.delete()}
    }
    @Test fun versionTwoBackupHashIsAcceptedAndVersionThreePreservesReports()=runTest {
        var current=LearningBackupPayload()
        val manager=BackupManager(object:TransactionalLearningStore{
            override suspend fun readPayload()=current
            override suspend fun replaceAllAtomically(payload:LearningBackupPayload){current=payload}
        })
        val payload="""{"words":[],"evidenceLogs":[],"favoriteSentences":[],"memories":[],"reviews":[]}"""
        val old=buildJsonObject{put("format","eloise.learning.backup");put("schemaVersion",2);put("exportedAtEpochMs",1)
            put("payloadSha256",Hashing.sha256Hex(payload));put("payload",Json.parseToJsonElement(payload))}.toString()
        assertTrue(manager.validateAndRestore(old).isSuccess)
        current=current.copy(lessonReports=listOf(LessonReportEntity.from(LessonReport("report",plan,1,2,emptyList(),emptySet(),true))))
        val exported=manager.exportBackupJson();current=LearningBackupPayload()
        assertTrue(manager.validateAndRestore(exported).isSuccess)
        assertEquals("report",current.lessonReports.single().report().id)
        assertFalse(manager.validateAndRestore(exported.replace("课程","被修改的课程").replace("咖啡店","餐厅")).isSuccess)
        val tampered=Json.parseToJsonElement(exported).jsonObject.toMutableMap().apply{put("schemaVersion",JsonPrimitive(2))}
        assertTrue(runCatching{manager.validate(JsonObject(tampered).toString())}.isFailure)
    }
}
