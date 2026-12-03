package com.eloise.app.core

import com.eloise.app.core.audio.VoicePlayback
import com.eloise.app.core.learning.*
import com.eloise.app.core.model.CommunicationPreferences
import com.eloise.app.core.pipeline.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.*
import com.eloise.app.core.telemetry.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechTranscriptTest {
    @get:Rule val temp=TemporaryFolder()
    private class Fixture(val coordinator:VoiceConversationCoordinator) {
        var asrCalls=0;var ttsPreparations=0;var learningCalls=0;var validations=0
        var transcript = "No no I mean thousand you miss home"
        var holdReply = false
        var failValidation=false
        val requests=mutableListOf<ChatStreamRequest>();val scores=mutableListOf<Pair<File,String>>();val discarded=mutableListOf<File>()
    }
    private fun TestScope.fixture(allowed:Boolean=true,assisted:Boolean=false,saved:SavedChatSession?=null):Fixture {
        lateinit var f:Fixture
        val dispatcher=StandardTestDispatcher(testScheduler)
        val tts=object:TtsProtocol{
            override fun prepareReply(scope:CoroutineScope):PreparedTtsReply{f.ttsPreparations++;return PreparedTtsReply(this)}
            override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{textChunks.collect{};emit(TtsStreamChunk.Completed("ok"))}
            override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float)=error("Unused")
        }
        val c=VoiceConversationCoordinator(backgroundScope,object:ChatProtocol{
            override fun streamChat(request:ChatStreamRequest)=flow{
                f.requests+=request
                emit(ChatStreamEvent.TextDelta("Take your time."))
                if (f.holdReply) awaitCancellation()
                emit(ChatStreamEvent.Completed(null))
            }
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
        },object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription{f.asrCalls++;return AsrTranscription(null,f.transcript,null)}},
            tts,BoundedAudioQueue(),object:VoicePlayback{
                override fun startPlaybackLoop(generationId:Long,onFirstAudioFramePlayed:()->Unit){}
                override fun interruptAsync(){}
                override fun playLocalWavFile(wavFile:File,generationId:Long){}
            },TurnTelemetryTracker(object:MonotonicClock{override fun elapsedNanos()=testScheduler.currentTime*1_000_000L}),
            {"test"},{"en-US-AvaNeural"},{CommunicationPreferences()},ioDispatcher=dispatcher,
            validateConfiguration={f.validations++;check(!f.failValidation){"Missing credential"}},
            teachingModeAllowed=allowed,pendingAssistance={assisted},onLearningUtterance={_,_,_,_,_,_,_->f.learningCalls++},
            sessionStore=if(saved==null)null else object:ChatSessionStorage{
                override suspend fun load()=saved
                override suspend fun save(session:SavedChatSession){}
            },
            assessPronunciation={file,text->f.scores+=file to text;PronunciationAssessmentResult.Scored(81,wordScores=emptyList(),diagnoses=emptyList())},
            discardUnsentRecording={f.discarded+=it})
        f=Fixture(c);return f
    }
    private fun enable(f:Fixture)=f.coordinator.updatePracticeSettings(SessionPracticeSettings(confirmVoiceBeforeSend=true))

    @Test fun spokenClarificationUsesLatestWordsAndOnlyAppliesToThatTurn() = runTest {
        for (teaching in listOf(false, true)) {
            val f = fixture()
            f.coordinator.updatePracticeSettings(SessionPracticeSettings(teachingMode = teaching, streamReplies = !teaching))
            f.coordinator.submitRecordedTurn(temp.newFile())
            runCurrent()
            val original = f.coordinator.uiState.value.bubbles.first { it.role == ChatRole.USER }
            assertFalse(f.requests.single().messages.first().content.contains(ConversationalSpeech.CLARIFICATION))
            f.transcript = "No, no, I meant, doesn't you miss home?"
            f.coordinator.submitRecordedTurn(temp.newFile())
            runCurrent()
            val request = f.requests.last()
            assertEquals(!teaching, request.streaming)
            val system = request.messages.first().content
            assertTrue(system.contains(ConversationalSpeech.CLARIFICATION))
            assertEquals(teaching, system.contains(TeachingMode.INSTRUCTIONS))
            assertEquals(f.transcript, request.messages.last().content)
            assertEquals(original, f.coordinator.uiState.value.bubbles.first { it.id == original.id })
            assertEquals(2, f.asrCalls)
            assertEquals(2, f.learningCalls)
            f.coordinator.submitTextTurn("What do you miss the most?")
            runCurrent()
            assertFalse(f.requests.last().messages.first().content.contains(ConversationalSpeech.CLARIFICATION))
        }
    }

    @Test fun clarificationCuesAllowSpeechPunctuationWithoutMatchingOrdinaryReplies() {
        for (text in listOf("NO NO I MEAN DOESN'T YOU MISS HOME", "No—I said Tuesday.", "You misheard me.", "不是，我是说我想家了。")) {
            assertTrue(text, ConversationalSpeech.opensWithClarification(text))
        }
        for (text in listOf("No, I like it.", "I mean well.", "He said you misheard me.", "I said that yesterday.")) {
            assertFalse(text, ConversationalSpeech.opensWithClarification(text))
        }
    }

    @Test fun interruptingReplyReleasesRealtimeWaitAndAcceptsAnotherUtterance() = runTest {
        val f = fixture()
        val chat = f.coordinator
        f.holdReply = true
        val before = chat.uiState.value
        chat.submitRecordedTurn(temp.newFile())
        val waiting = async { awaitVoiceReply(chat.uiState, before.bubbles.size, before.discardedRecordingRevision) {} }
        runCurrent()
        val first = chat.uiState.value.bubbles.last()
        assertTrue(first.isStreaming)
        chat.interruptReply(first.id)
        runCurrent()
        assertTrue(waiting.await())
        assertTrue(chat.uiState.value.bubbles.last().replyInterrupted)
        f.transcript = "No, I meant do you miss home?"
        chat.submitRecordedTurn(temp.newFile())
        runCurrent()
        chat.interruptReply(first.id)
        assertTrue(chat.uiState.value.bubbles.last().isStreaming)
        assertEquals(before.sessionId, chat.uiState.value.sessionId)
        assertTrue(f.requests.last().messages.first().content.contains(ConversationalSpeech.CLARIFICATION))
        chat.interruptActiveTurn()
    }

    @Test fun confirmationWaitsWithoutChatTtsLearningOrScoringAndUsesOneAsrAfterEditing()=runTest {
        val f=fixture();enable(f);val wav=temp.newFile();f.coordinator.submitRecordedTurn(wav);runCurrent()
        val waiting=f.coordinator.uiState.value;val draft=waiting.pendingVoice!!
        assertEquals(1,f.asrCalls);assertEquals(0,f.ttsPreparations);assertEquals(0,f.learningCalls);assertTrue(f.scores.isEmpty());assertTrue(f.requests.isEmpty())
        f.coordinator.submitTextTurn("Should not bypass");runCurrent();assertEquals(draft,f.coordinator.uiState.value.pendingVoice)
        val corrected="no no I mean doesn't you miss home?"
        f.coordinator.confirmVoiceDraft(draft.id,corrected);f.coordinator.confirmVoiceDraft(draft.id,"Duplicate");runCurrent()
        assertNull(f.coordinator.uiState.value.pendingVoice);assertEquals(1,f.asrCalls);assertEquals(1,f.requests.size);assertEquals(1,f.learningCalls)
        val user=f.coordinator.uiState.value.bubbles.single{it.role==ChatRole.USER}
        assertEquals(corrected,user.text);assertEquals(draft.recognizedText,user.speechTranscript!!.recognizedText)
        assertEquals(wav.absolutePath,user.localUserAudioPath);assertEquals(listOf(wav.absoluteFile to corrected),f.scores)
        assertEquals(corrected,f.requests.single().messages.last().content)
    }
    @Test fun cancelAndStaleConfirmNeverCreateMessagesAndDiscardOnlyClaimedDraft()=runTest {
        val f=fixture();enable(f);f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
        val draft=f.coordinator.uiState.value.pendingVoice!!
        f.coordinator.confirmVoiceDraft(draft.id,"  ");assertNotNull(f.coordinator.uiState.value.pendingVoice)
        f.coordinator.discardVoiceDraft("unrelated");assertNotNull(f.coordinator.uiState.value.pendingVoice)
        f.coordinator.discardVoiceDraft(draft.id);f.coordinator.confirmVoiceDraft(draft.id,"Stale");runCurrent()
        assertNull(f.coordinator.uiState.value.pendingVoice);assertNull(f.coordinator.uiState.value.activeStatusText)
        assertEquals(listOf(File(draft.wavPath)),f.discarded);assertTrue(f.requests.isEmpty());assertEquals(0,f.learningCalls)
        assertEquals(1L,f.coordinator.uiState.value.discardedRecordingRevision)
    }
    @Test fun newConversationAndStopClearDraftButNeverSendIt()=runTest {
        for(newChat in listOf(false,true)){
            val f=fixture();enable(f);f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
            val draft=f.coordinator.uiState.value.pendingVoice!!
            if(newChat)f.coordinator.startNewConversation()else f.coordinator.interruptActiveTurn()
            f.coordinator.confirmVoiceDraft(draft.id,"Late");runCurrent()
            assertNull(f.coordinator.uiState.value.pendingVoice);assertEquals(1,f.discarded.size);assertTrue(f.requests.isEmpty())
        }
    }
    @Test fun failedValidationRestoresEditedDraftWithoutAutomaticRetry()=runTest {
        val f=fixture();enable(f);f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
        val draft=f.coordinator.uiState.value.pendingVoice!!;f.failValidation=true
        f.coordinator.confirmVoiceDraft(draft.id,"I miss home.");runCurrent()
        assertEquals("I miss home.",f.coordinator.uiState.value.pendingVoice!!.text);assertTrue(f.requests.isEmpty());assertEquals(2,f.validations)
        f.failValidation=false;f.coordinator.confirmVoiceDraft(draft.id,"I miss home.");runCurrent()
        assertEquals(1,f.requests.size);assertEquals(1,f.asrCalls)
    }
    @Test fun defaultFastPathAndPhoneAndCourseDoNotWaitForConfirmation()=runTest {
        for(mode in listOf("default","phone","course")){
            val f=fixture(allowed=mode!="phone")
            if(mode=="course")f.coordinator.startNewConversation(lessonSession=true)
            if(mode!="default")enable(f)
            f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
            assertNull(f.coordinator.uiState.value.pendingVoice);assertEquals(1,f.requests.size);assertEquals(1,f.ttsPreparations)
        }
    }
    @Test fun postSendCorrectionKeepsOriginalScoreAndAudioAndNeverReplaysLearningOrAsr()=runTest {
        val f=fixture();f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
        val old=f.coordinator.uiState.value;val source=old.bubbles.single{it.role==ChatRole.USER}
        f.coordinator.correctVoiceTranscript(old.sessionId,source.id,source.text,"doesn't you miss home?");runCurrent()
        val state=f.coordinator.uiState.value;assertEquals(source,state.bubbles.first{it.id==source.id})
        assertEquals(2,f.requests.size);assertEquals(1,f.asrCalls);assertEquals(1,f.learningCalls);assertEquals(1,f.scores.size)
        val revision=state.bubbles.last{it.role==ChatRole.USER};assertEquals(source.id,revision.speechTranscript!!.correctionOf)
        assertEquals(source.localUserAudioPath,revision.localUserAudioPath);assertNull(revision.pronunciation)
        assertTrue(f.requests.last().messages.last().content.contains("Actual words: doesn't you miss home?"))
        assertEquals(old.userActivityRevision,state.userActivityRevision);assertEquals(1,ChatRecap.capture(state.bubbles).userTurns)
        assertEquals(revision.text,ChatRecap.capture(state.bubbles).recent.single().text)
        f.coordinator.correctVoiceTranscript(old.sessionId,revision.id,revision.text,"Chain");runCurrent();assertEquals(2,f.requests.size)
    }
    @Test fun staleOrUnchangedCorrectionCannotAffectAnotherConversation()=runTest {
        val f=fixture();f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
        val old=f.coordinator.uiState.value;val source=old.bubbles.single{it.role==ChatRole.USER}
        f.coordinator.correctVoiceTranscript(old.sessionId,source.id,"wrong expected","Changed")
        f.coordinator.correctVoiceTranscript(old.sessionId,source.id,source.text,source.text)
        f.coordinator.startNewConversation();f.coordinator.correctVoiceTranscript(old.sessionId,source.id,source.text,"Late");runCurrent()
        assertEquals(1,f.requests.size);assertFalse(f.coordinator.uiState.value.bubbles.any{it.role==ChatRole.USER})
    }
    @Test fun correctionRetainsOriginalAssistedReadLabelWithoutConsumingAnotherLearningTurn()=runTest {
        val f=fixture(assisted=true);f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
        val old=f.coordinator.uiState.value;val source=old.bubbles.single{it.role==ChatRole.USER};assertTrue(source.assistedRead)
        f.coordinator.correctVoiceTranscript(old.sessionId,source.id,source.text,"I miss home.");runCurrent()
        assertTrue(f.coordinator.uiState.value.bubbles.last{it.role==ChatRole.USER}.assistedRead)
        assertEquals(1,f.learningCalls);assertEquals(1,f.scores.size)
    }
    @Test fun correctionOfRestoredMissingAudioKeepsUnavailableAndAssistedLabels()=runTest {
        val source=com.eloise.app.core.pipeline.ConversationBubble("old-voice",ChatRole.USER,"Hello",audioUnavailable=true,assistedRead=true)
        val f=fixture(saved=SavedChatSession(sessionId="restored",bubbles=listOf(source)));runCurrent()
        f.coordinator.correctVoiceTranscript("restored",source.id,source.text,"I miss home.");runCurrent()
        val revision=f.coordinator.uiState.value.bubbles.last{it.role==ChatRole.USER}
        assertTrue(revision.audioUnavailable);assertTrue(revision.assistedRead);assertNull(revision.localUserAudioPath)
        assertEquals(0,f.asrCalls);assertTrue(f.scores.isEmpty());assertEquals(0,f.learningCalls)
    }
    @Test fun legacySettingsSerializationIsUnchangedAndTranscriptRoundTripsWithoutPersistingDraft()=runTest {
        assertEquals("{\"initiative\":0,\"listeningMode\":false}",EloiseJson.instance.encodeToString(SessionPracticeSettings()))
        val f=fixture();enable(f);f.coordinator.submitRecordedTurn(temp.newFile());runCurrent()
        assertFalse(EloiseJson.instance.encodeToString(SavedChatSession.capture(f.coordinator.uiState.value)).contains("recognizedText"))
        f.coordinator.confirmVoiceDraft(f.coordinator.uiState.value.pendingVoice!!.id,"I miss home.");runCurrent()
        val saved=SavedChatSession.capture(f.coordinator.uiState.value)
        val json=EloiseJson.instance.encodeToString(saved)
        assertEquals(saved,EloiseJson.instance.decodeFromString<SavedChatSession>(json).validate())
        assertTrue(saved.practiceSettings.confirmVoiceBeforeSend)
    }
}
