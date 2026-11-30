package com.eloise.app.core

import com.eloise.app.core.audio.VoicePlayback
import com.eloise.app.core.context.*
import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.model.CommunicationPreferences
import com.eloise.app.core.pipeline.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.*
import com.eloise.app.core.telemetry.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LongChatCoordinatorTest {
    private class Store(var saved:SavedChatSession):ChatSessionStorage {
        var writes=0
        override suspend fun load()=saved
        override suspend fun save(session:SavedChatSession){saved=session;writes++}
    }
    private class Fixture(val coordinator:VoiceConversationCoordinator,val store:Store){
        var summaryCalls=0;var learned=0;var scored=0;var owner="eloise";val requests=mutableListOf<ChatStreamRequest>()
    }
    private fun TestScope.fixture(saved:SavedChatSession=SavedChatSession(sessionId="s",companionId="eloise",bubbles=longChatFixture()),
        summary:suspend(String)->String={contextSummaryResponse(it)}):Fixture {
        lateinit var f:Fixture;val store=Store(saved)
        val chat=contextChat(onSummary={f.summaryCalls++;summary(it)},onChat={f.requests+=it})
        val c=VoiceConversationCoordinator(backgroundScope,chat,object:AsrProtocol{
            override suspend fun transcribeWavFile(audioWavFile:File)=error("Unused")
        },object:TtsProtocol{
            override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{textChunks.collect{};emit(TtsStreamChunk.Completed("ok"))}
            override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float)=error("Unused")
        },BoundedAudioQueue(),object:VoicePlayback{
            override fun startPlaybackLoop(generationId:Long,onFirstAudioFramePlayed:()->Unit){}
            override fun interruptAsync(){}
            override fun playLocalWavFile(wavFile:File,generationId:Long){}
        },TurnTelemetryTracker(object:MonotonicClock{override fun elapsedNanos()=testScheduler.currentTime*1_000_000L}),{"test"},{"en-US-AvaNeural"},{CommunicationPreferences()},
            ioDispatcher=StandardTestDispatcher(testScheduler),sessionStore=store,contextSummaryAllowed=true,contextOwnerProvider={f.owner},
            onLearningUtterance={_,_,_,_,_,_,_->f.learned++},assessPronunciation={_,_->f.scored++;PronunciationAssessmentResult.Unavailable("unused")})
        f=Fixture(c,store);return f
    }
    @Test fun startupDoesNotCallModelAndManualWorkIsBoundedPersistedAndIndependentOfLearning()=runTest {
        val f=fixture();runCurrent();assertEquals(0,f.summaryCalls)
        val original=f.coordinator.uiState.value.bubbles
        f.coordinator.refreshContextSummary();runCurrent()
        assertEquals(3,f.summaryCalls);assertFalse(f.coordinator.uiState.value.contextBusy)
        assertEquals(original,f.coordinator.uiState.value.bubbles);assertEquals(0,f.learned);assertEquals(0,f.scored)
        assertEquals(3,f.coordinator.uiState.value.contextArchive!!.notes.size)
        f.coordinator.flushSession();assertEquals(f.coordinator.uiState.value.contextArchive,f.store.saved.contextArchive)
        assertTrue(f.requests.isEmpty())
    }
    @Test fun actualChatRequestContainsOlderEvidenceAndKeepsSystemRulesAndLatestInput()=runTest {
        val f=fixture();runCurrent();f.coordinator.updatePracticeSettings(SessionPracticeSettings(contextTextKiB=24,autoContextSummary=false))
        f.coordinator.submitTextTurn("Which city does my brother Elias live in?");runCurrent()
        assertEquals(1,f.requests.size);val request=f.requests.single()
        assertTrue(request.messages.any{it.content.contains("Kyoto, not Osaka")});assertEquals("Which city does my brother Elias live in?",request.messages.last().content)
        assertTrue(request.messages.first().content.contains("Learner target English level"));assertEquals(0,f.summaryCalls)
        assertTrue(f.coordinator.uiState.value.contextInspection!!.byteCost<=24*1024)
    }
    @Test fun automaticWorkStartsOnlyAfterACompletedReplyAndAUserInputPreemptsIt()=runTest {
        val gate=CompletableDeferred<String>();val entered=CompletableDeferred<String>()
        val f=fixture(summary={entered.complete(it);gate.await()});runCurrent()
        assertEquals(0,f.summaryCalls);f.coordinator.submitTextTurn("Hello again.");runCurrent()
        assertEquals(1,f.requests.size);assertTrue(entered.isCompleted);assertTrue(f.coordinator.uiState.value.contextBusy)
        f.coordinator.updatePracticeSettings(f.coordinator.uiState.value.practiceSettings.copy(autoContextSummary=false))
        f.coordinator.submitTextTurn("A new question.");runCurrent();assertFalse(f.coordinator.uiState.value.contextBusy)
        gate.complete(contextSummaryResponse(entered.await()));runCurrent()
        assertNull(f.coordinator.uiState.value.contextArchive);assertEquals(2,f.requests.size)
    }
    @Test fun lateNonCancellableOldRoleResponseCannotWriteToNewRoleOrRestoredChat()=runTest {
        val gate=CompletableDeferred<Unit>();var input=""
        val f=fixture(summary={input=it;withContext(NonCancellable){gate.await()};contextSummaryResponse(it)});runCurrent()
        f.coordinator.refreshContextSummary();runCurrent();assertTrue(input.isNotEmpty())
        val next=SavedChatSession(sessionId="ursula-session",companionId="ursula",bubbles=listOf(ConversationBubble("u",ChatRole.USER,"Ursula-only topic.")))
        f.coordinator.switchCompanion("ursula",{next}){f.owner="ursula"};runCurrent()
        gate.complete(Unit);runCurrent()
        assertEquals("ursula",f.coordinator.uiState.value.companionId);assertNull(f.coordinator.uiState.value.contextArchive)
        assertEquals(next.bubbles,f.coordinator.uiState.value.bubbles)
        assertEquals("ursula",f.store.saved.companionId)
    }
    @Test fun summaryFailureDoesNotBreakChatOrRetryInAnIdleLoopAndClearStopsOldWork()=runTest {
        val f=fixture(summary={throw java.io.IOException("offline")});runCurrent()
        f.coordinator.refreshContextSummary();runCurrent();assertEquals(1,f.summaryCalls)
        assertNotNull(f.coordinator.uiState.value.contextNotice);assertNull(f.coordinator.uiState.value.errorBanner)
        advanceTimeBy(300_000);runCurrent();assertEquals(1,f.summaryCalls)
        f.coordinator.clearContextSummary("s");f.coordinator.refreshContextSummary();runCurrent()
        assertEquals(1,f.summaryCalls);assertTrue(f.coordinator.uiState.value.contextArchive!!.notes.isEmpty())
        assertEquals(f.coordinator.uiState.value.bubbles.last().id,f.coordinator.uiState.value.contextArchive!!.ignoredThroughId)
    }
    @Test fun editingIsBoundToExactNoteAndSourceCorrectionInvalidatesArchivedMaterialBeforeNextRequest()=runTest {
        val f=fixture();runCurrent();f.coordinator.refreshContextSummary();runCurrent()
        val note=f.coordinator.uiState.value.contextArchive!!.notes.first()
        f.coordinator.editContextSummary("s",note,"User-reviewed continuity note.")
        assertTrue(f.coordinator.uiState.value.contextArchive!!.notes.first().edited)
        assertTrue(runCatching{f.coordinator.editContextSummary("s",note,"Stale edit")}.isFailure)
        assertTrue(runCatching{f.coordinator.editContextSummary("other",f.coordinator.uiState.value.contextArchive!!.notes.first(),"Wrong chat")}.isFailure)
        val source=f.coordinator.uiState.value.bubbles.first{it.role==ChatRole.USER}
        // Give the source a real voice marker through a controlled restore; no file or new score is required.
        val before=f.coordinator.snapshotForBackup()
        f.coordinator.replaceFromBackup(before,before.copy(bubbles=before.bubbles.map{if(it.id==source.id)it.copy(audioUnavailable=true)else it},
            practiceSettings=before.practiceSettings.copy(autoContextSummary=false)))
        f.coordinator.correctVoiceTranscript("s",source.id,source.text,"My brother lives in Sendai.");runCurrent()
        assertFalse(f.requests.last().messages.any{it.content.contains("Kyoto")})
        assertTrue(f.requests.last().messages.any{it.content.contains("Sendai")})
        assertTrue(f.coordinator.uiState.value.contextArchive?.notes.isNullOrEmpty())
    }
}
