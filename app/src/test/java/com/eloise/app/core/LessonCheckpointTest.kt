package com.eloise.app.core

import com.eloise.app.core.learning.*
import java.nio.file.Files
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LessonCheckpointTest {
    private fun lesson()=ActiveLesson(UUID.randomUUID().toString(),"session",LessonCatalog.plans(3).single{it.id=="interview_3"},10,
        turns=listOf(LessonTurn("turn","I prepare an example.",true,true,setOf("prepare","example"),audioRelativePath="utterance_recordings/example.wav",
            pronunciation=com.eloise.app.core.provider.PronunciationAssessmentResult.Scored(78,wordScores=emptyList(),diagnoses=emptyList()))),checkedGoals=setOf(1))
    @Test fun atomicRoundTripRetainsPlanTurnsGoalsAndScoresAndClearRemovesFile() {
        val directory=Files.createTempDirectory("lesson-checkpoint").toFile();val store=LessonCheckpointStore(directory);val saved=lesson()
        store.save(saved);assertEquals(saved,LessonCheckpointStore(directory).load())
        assertEquals(listOf("current.json"),directory.listFiles()!!.map{it.name});store.save(null);assertNull(store.load())
    }
    @Test fun corruptOversizedAndInvalidSemanticDataAreRejectedWithoutDeletingPriorFile() {
        val directory=Files.createTempDirectory("lesson-invalid").toFile();val store=LessonCheckpointStore(directory);val saved=lesson()
        store.save(saved);val original=File(directory,"current.json").readBytes()
        assertTrue(runCatching{store.save(saved.copy(checkedGoals=setOf(90)))}.isFailure)
        assertTrue(original.contentEquals(File(directory,"current.json").readBytes()))
        for(data in listOf("invalid","{}","x".repeat((LessonCheckpointStore.MAX_BYTES+1).toInt()))) {
            File(directory,"current.json").writeText(data);assertTrue(runCatching{store.load()}.isFailure);assertTrue(File(directory,"current.json").exists())
        }
    }
    @Test fun pendingRequiresExplicitResumeAndRebuildsMatcherWithoutReplayingLearning()=runTest {
        val store=LessonCheckpointStore(Files.createTempDirectory("lesson-resume").toFile());val saved=lesson();store.save(saved)
        var persists=0;val controller=GuidedLessonController(backgroundScope,{targets->{text->targets.filter{text.contains(it)}.toSet()}},{persists++},Files.createTempDirectory("root").toFile(),
            persistenceDispatcher=StandardTestDispatcher(testScheduler),checkpoint=store)
        runCurrent();assertNull(controller.active.value);assertEquals(saved,controller.pending.value)
        assertTrue(runCatching{controller.begin(saved.plan,"other")}.isFailure)
        controller.resume{assertEquals("回复被中断，未自动重试",it.turns.single().replyIssue);true}
        assertNull(controller.pending.value);assertEquals(saved.plan,controller.active.value!!.plan);assertEquals(0,persists)
        controller.accept("session","next","I asked for feedback.",false,false,null)
        assertEquals(setOf("feedback"),controller.active.value!!.turns.last().matchedWords)
        controller.flushCheckpoint();assertEquals(2,store.load()!!.turns.size)
    }
    @Test fun failedResumePreservesPendingAndMalformedFileRequiresExplicitDiscard()=runTest {
        val dir=Files.createTempDirectory("lesson-failure").toFile();val store=LessonCheckpointStore(dir);val saved=lesson();store.save(saved)
        fun controller()=GuidedLessonController(backgroundScope,{{emptySet()}},{},dir,persistenceDispatcher=StandardTestDispatcher(testScheduler),checkpoint=store)
        val first=controller();runCurrent();assertTrue(runCatching{first.resume{false}}.isFailure);assertEquals(saved,first.pending.value);assertNull(first.active.value)
        File(dir,"current.json").writeText("broken")
        val broken=controller();runCurrent();assertNotNull(broken.checkpointIssue.value);assertEquals("broken",File(dir,"current.json").readText())
        broken.discardCheckpoint();broken.begin(saved.plan,"new");assertNotNull(broken.active.value)
    }
    @Test fun fifteenthInterruptedTurnFinishesIdempotentlyUsingOriginalRunId()=runTest {
        val dir=Files.createTempDirectory("lesson-final").toFile();val store=LessonCheckpointStore(dir);val saved=lesson().let{it.copy(turns=(1..15).map{n->it.turns.single().copy(id="u$n")},phase=LessonPhase.FINAL_REPLY)};store.save(saved)
        val reports=mutableMapOf<String,LessonReport>()
        val controller=GuidedLessonController(backgroundScope,{{emptySet()}},{reports[it.id]=it},dir,now={30},persistenceDispatcher=StandardTestDispatcher(testScheduler),checkpoint=store)
        runCurrent();controller.resume{true};runCurrent()
        assertEquals(LessonPhase.FINISHED,controller.active.value!!.phase);assertEquals(setOf(saved.id),reports.keys)
        assertEquals(15,reports.values.single().turns.size);assertFalse(reports.values.single().endedEarly)
        controller.flushCheckpoint();assertNull(store.load());controller.finish();runCurrent();assertEquals(1,reports.size)
    }
    @Test fun savingCheckpointResumesOriginalReportRatherThanCreatingAnother()=runTest {
        val dir=Files.createTempDirectory("lesson-report").toFile();val store=LessonCheckpointStore(dir);val original=lesson()
        val report=LessonReport(original.id,original.plan,10,25,original.turns,original.checkedGoals,true)
        store.save(original.copy(report=report,phase=LessonPhase.SAVING))
        var saved:LessonReport?=null
        val controller=GuidedLessonController(backgroundScope,{{emptySet()}},{saved=it},dir,now={99},persistenceDispatcher=StandardTestDispatcher(testScheduler),checkpoint=store)
        runCurrent();controller.resume{true};runCurrent()
        assertEquals(25,saved!!.finishedAt);assertEquals(original.id,saved!!.id);assertEquals(1,saved!!.turns.size)
    }
}
