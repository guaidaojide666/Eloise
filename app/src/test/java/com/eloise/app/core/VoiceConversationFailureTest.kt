package com.eloise.app.core

import com.eloise.app.core.audio.VoicePlayback
import com.eloise.app.core.model.CommunicationPreferences
import com.eloise.app.core.pipeline.BoundedAudioQueue
import com.eloise.app.core.pipeline.VoiceConversationCoordinator
import com.eloise.app.core.provider.AsrProtocol
import com.eloise.app.core.provider.AsrTranscription
import com.eloise.app.core.provider.ChatProtocol
import com.eloise.app.core.provider.ChatStreamEvent
import com.eloise.app.core.provider.ChatStreamRequest
import com.eloise.app.core.provider.TtsProtocol
import com.eloise.app.core.provider.TtsStreamChunk
import com.eloise.app.core.provider.PronunciationAssessmentResult
import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.learning.VerifiedPracticeRead
import com.eloise.app.core.telemetry.MonotonicClock
import com.eloise.app.core.telemetry.TurnTelemetryTracker
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceConversationFailureTest {
    @Test fun configuredSpeedReachesDialogueSynthesisWithoutChangingVoice()=runTest {
        var received:Float?=null;var receivedVoice:String?=null
        val f=fixture(speed={.9f},voice={"role-voice"},tts=object:StubTts(){
            override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{
                received=speed;receivedVoice=voiceId;textChunks.collect{};emit(TtsStreamChunk.Completed("ok"))
            }
        })
        f.coordinator.submitTextTurn("Hello");runCurrent()
        assertEquals(.9f,checkNotNull(received),.001f);assertEquals("role-voice",receivedVoice);assertTrue(f.uncaught.isEmpty())
    }
    @Test fun replayCannotReplaceAnInFlightReplyOrReadAUserBubble()=runTest {
        var replays=0
        val fixture=fixture(chat=chat{awaitCancellation()},tts=object:StubTts(){
            override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float):File {replays++;return File("unexpected.wav")}
        })
        fixture.coordinator.replayAssistantReply("missing");runCurrent();assertEquals(0,replays)
        fixture.coordinator.submitTextTurn("Hello");runCurrent()
        val before=fixture.coordinator.uiState.value
        before.bubbles.forEach{fixture.coordinator.replayAssistantReply(it.id,true)}
        runCurrent();assertEquals(0,replays);assertEquals(before,fixture.coordinator.uiState.value)
        fixture.coordinator.interruptActiveTurn();runCurrent()
        fixture.coordinator.replayAssistantReply(before.bubbles.first{it.role==com.eloise.app.core.provider.ChatRole.USER}.id)
        runCurrent();assertEquals(0,replays);assertTrue(fixture.uncaught.isEmpty())
    }
    @Test fun assistantReplayCapturesVoiceAndSpeedWithoutCallingModelOrChangingHistoryOrLearning()=runTest {
        var voice="first-voice";var learn=0
        val calls=mutableListOf<Triple<String,String,Float>>()
        val gate=CompletableDeferred<File>()
        val fixture=fixture(voice={voice},chat=chat{error("Replay must not call chat")},
            onLearning={_,_,_,_,_,_,_->learn++},tts=object:StubTts(){
                override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float):File {
                    calls+=Triple(text,voiceId,speed);return gate.await()
                }
            })
        fixture.coordinator.startNewConversation("A quiet afternoon sounds lovely.")
        val before=fixture.coordinator.uiState.value
        val assistant=before.bubbles.single()
        fixture.coordinator.replayAssistantReply(assistant.id,slow=true);runCurrent()
        voice="second-voice";gate.complete(File("slow.wav"));runCurrent()
        assertEquals(listOf(Triple(assistant.text,"first-voice",.8f)),calls)
        assertEquals(listOf("slow.wav"),fixture.player.files)
        assertEquals(before,fixture.coordinator.uiState.value);assertEquals(0,learn)
        fixture.coordinator.replayAssistantReply(assistant.id);runCurrent()
        assertEquals(Triple(assistant.text,"second-voice",1f),calls.last())
        assertEquals(2,fixture.player.files.size);assertTrue(fixture.uncaught.isEmpty())
    }
    @Test fun newConversationOrStopCancelsSlowReplayAndLateNonCancellableSynthesisCannotPlay()=runTest {
        for(newChat in listOf(false,true)) {
            val gate=CompletableDeferred<File>()
            var started=false
            val fixture=fixture(tts=object:StubTts(){
                override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float):File {
                    started=true;return kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){gate.await()}
                }
            })
            fixture.coordinator.startNewConversation("A quiet afternoon sounds lovely.")
            fixture.coordinator.replayAssistantReply(fixture.coordinator.uiState.value.bubbles.single().id,true);runCurrent()
            assertTrue(started)
            if(newChat)fixture.coordinator.startNewConversation() else fixture.coordinator.interruptActiveTurn()
            runCurrent();val state=fixture.coordinator.uiState.value
            gate.complete(File("late.wav"));runCurrent()
            assertTrue(fixture.player.files.isEmpty());assertEquals(state,fixture.coordinator.uiState.value)
            assertNull(state.activeStatusText);assertTrue(fixture.uncaught.isEmpty())
        }
    }
    @Test fun replayFailureAndTimeoutKeepConversationAndAllowRetry()=runTest {
        for(timeout in listOf(false,true)) {
            var fail=true
            val fixture=fixture(tts=object:StubTts(){
                override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float):File {
                    if(fail){if(timeout)awaitCancellation() else throw IOException("offline")}
                    return File("retry.wav")
                }
            })
            fixture.coordinator.startNewConversation("A quiet afternoon sounds lovely.")
            val before=fixture.coordinator.uiState.value
            fixture.coordinator.replayAssistantReply(before.bubbles.single().id,true);runCurrent()
            if(timeout){advanceTimeBy(90_000);runCurrent()}
            assertNotNull(fixture.coordinator.uiState.value.errorBanner)
            assertNull(fixture.coordinator.uiState.value.activeStatusText)
            assertEquals(before.bubbles,fixture.coordinator.uiState.value.bubbles)
            fail=false;fixture.coordinator.replayAssistantReply(before.bubbles.single().id);runCurrent()
            assertEquals(listOf("retry.wav"),fixture.player.files);assertNull(fixture.coordinator.uiState.value.errorBanner)
            assertTrue(fixture.uncaught.isEmpty())
        }
    }
    @Test fun replyModeIsCapturedWhenTextIsSentAndChangingItAppliesToTheNextTurn()=runTest {
        val gate=CompletableDeferred<Unit>();val requests=mutableListOf<ChatStreamRequest>();var validations=0
        val f=fixture(validate={if(validations++==0)gate.await()},chat=object:ChatProtocol{
            override fun streamChat(request:ChatStreamRequest)=flow{requests+=request;emit(ChatStreamEvent.TextDelta("A complete answer."));emit(ChatStreamEvent.Completed("stop"))}
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
        })
        f.coordinator.updatePracticeSettings(SessionPracticeSettings(streamReplies=false))
        f.coordinator.submitTextTurn("First");runCurrent()
        f.coordinator.updatePracticeSettings(SessionPracticeSettings(streamReplies=true))
        gate.complete(Unit);runCurrent()
        assertFalse(requests.single().streaming)
        f.coordinator.submitTextTurn("Second");runCurrent();assertTrue(requests.last().streaming)
        f.coordinator.startNewConversation();assertTrue(f.coordinator.uiState.value.practiceSettings.streamReplies)
        assertTrue(f.uncaught.isEmpty())
    }
    @Test fun voiceReplyModeIsCapturedBeforeRecognitionAndCompleteReplyKeepsSpeechGuard()=runTest {
        val recognition=CompletableDeferred<AsrTranscription>();val requests=mutableListOf<ChatStreamRequest>();val spoken=mutableListOf<String>()
        val f=fixture(preferences={CommunicationPreferences(noTrailingQuestions=true,conciseReplies=false)},
            asr=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File)=recognition.await()},
            chat=object:ChatProtocol{
                override fun streamChat(request:ChatStreamRequest)=flow{requests+=request;emit(ChatStreamEvent.TextDelta("That sounds relaxing. What did you do?"));emit(ChatStreamEvent.Completed("stop"))}
                override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
            },tts=object:StubTts(){override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{
                textChunks.collect{spoken+=it};emit(TtsStreamChunk.Completed("ok"))
            }})
        f.coordinator.updatePracticeSettings(SessionPracticeSettings(streamReplies=false))
        f.coordinator.submitRecordedTurn(File("fixture.wav"));runCurrent()
        assertTrue(spoken.isEmpty());assertTrue(requests.isEmpty())
        f.coordinator.updatePracticeSettings(SessionPracticeSettings(streamReplies=true))
        recognition.complete(AsrTranscription(null,"I went for a walk.",null));runCurrent()
        assertFalse(requests.single().streaming);assertEquals(listOf("That sounds relaxing."),spoken)
        assertEquals("That sounds relaxing.",f.coordinator.uiState.value.bubbles.last().text)
        assertTrue(f.uncaught.isEmpty())
    }
    @Test fun cancellingWhileCompleteReplyIsPendingPublishesNoLateTextOrSpeech()=runTest {
        val gate=CompletableDeferred<Unit>();val spoken=mutableListOf<String>();val requested=mutableListOf<ChatStreamRequest>()
        val f=fixture(chat=object:ChatProtocol{
            override fun streamChat(request:ChatStreamRequest)=flow{requested+=request;gate.await();emit(ChatStreamEvent.TextDelta("A late reply."))}
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
        },tts=object:StubTts(){override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{
            textChunks.collect{spoken+=it};emit(TtsStreamChunk.Completed("ok"))
        }})
        f.coordinator.updatePracticeSettings(SessionPracticeSettings(streamReplies=false))
        f.coordinator.submitTextTurn("Hello");runCurrent()
        assertFalse(requested.single().streaming);assertEquals("",f.coordinator.uiState.value.bubbles.last().text);assertTrue(spoken.isEmpty())
        f.coordinator.startNewConversation();gate.complete(Unit);runCurrent()
        assertEquals(1,f.coordinator.uiState.value.bubbles.size);assertTrue(spoken.isEmpty());assertNull(f.coordinator.uiState.value.errorBanner)
        assertTrue(f.uncaught.isEmpty())
    }
    @Test fun newChatArchivesThePreviousConversationAndOpeningItDoesNotRepeatLearningOrPlayback()=runTest {
        val root=java.nio.file.Files.createTempDirectory("history-coordinator").toFile()
        try {
            val repo=com.eloise.app.core.storage.ChatHistoryRepository(root,emptyList(),dispatcher=StandardTestDispatcher(testScheduler))
            val requests=mutableListOf<ChatStreamRequest>();var learning=0
            val f=fixture(history=repo,sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
                override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=null
                override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){}
            },onLearning={_,_,_,_,_,_,_->learning++},chat=object:ChatProtocol {
                override fun streamChat(request:ChatStreamRequest)=flow{requests+=request;emit(ChatStreamEvent.TextDelta("We can go hiking."))}
                override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
            })
            runCurrent();f.coordinator.submitTextTurn("I like the mountains.");runCurrent()
            val original=f.coordinator.snapshotForBackup();assertTrue(f.coordinator.startNewConversation())
            val entry=repo.list().single();assertEquals(original,repo.load(entry.id))
            val starts=f.player.starts;val count=learning
            f.coordinator.replaceFromBackup(f.coordinator.snapshotForBackup(),repo.load(entry.id));runCurrent()
            assertEquals(original,f.coordinator.snapshotForBackup());assertEquals(starts,f.player.starts)
            assertEquals(count,learning);assertEquals(1,requests.size)
            f.coordinator.submitTextTurn("Let's go again.");runCurrent()
            assertTrue(requests.last().messages.any{it.content=="I like the mountains."})
            assertEquals(2,learning)
        }finally{root.deleteRecursively()}
    }
    @Test fun enteringLessonArchivesFreeChatButLeavingLessonNeverArchivesItsDialogue()=runTest {
        val root=java.nio.file.Files.createTempDirectory("history-lesson").toFile()
        try {
            val repo=com.eloise.app.core.storage.ChatHistoryRepository(root,emptyList(),dispatcher=StandardTestDispatcher(testScheduler))
            val f=fixture(history=repo,sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
                override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=null
                override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){}
            })
            runCurrent();assertTrue(f.coordinator.startNewConversation("Free conversation"))
            assertTrue(f.coordinator.startNewConversation("Lesson-only dialogue",lessonSession=true))
            assertEquals(1,repo.list().size);assertEquals("Free conversation",repo.list().single().title)
            assertTrue(f.coordinator.startNewConversation());assertEquals(1,repo.list().size)
        }finally{root.deleteRecursively()}
    }
    @Test fun fullHistoryPreventsNewConversationAndPreservesTheCurrentMessages()=runTest {
        val root=java.nio.file.Files.createTempDirectory("history-full").toFile()
        try {
            val repo=com.eloise.app.core.storage.ChatHistoryRepository(root,emptyList(),dispatcher=StandardTestDispatcher(testScheduler),maxEntries=1)
            val source=com.eloise.app.core.storage.SavedChatSession(sessionId="current",bubbles=listOf(
                com.eloise.app.core.pipeline.ConversationBubble("u",com.eloise.app.core.provider.ChatRole.USER,"Current topic")))
            repo.archive(source.copy(sessionId="old"))
            val f=fixture(history=repo,sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
                override suspend fun load()=source
                override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){}
            })
            runCurrent();assertFalse(f.coordinator.startNewConversation())
            assertEquals(source,f.coordinator.snapshotForBackup());assertTrue(f.coordinator.uiState.value.errorBanner!!.contains("上限"))
        }finally{root.deleteRecursively()}
    }
    @Test fun failedFreshCheckpointRetainsCurrentUiAndTheSafelyArchivedOriginal()=runTest {
        val root=java.nio.file.Files.createTempDirectory("history-checkpoint").toFile()
        try {
            val repo=com.eloise.app.core.storage.ChatHistoryRepository(root,emptyList(),dispatcher=StandardTestDispatcher(testScheduler))
            val source=com.eloise.app.core.storage.SavedChatSession(sessionId="current",bubbles=listOf(
                com.eloise.app.core.pipeline.ConversationBubble("u",com.eloise.app.core.provider.ChatRole.USER,"Keep this")))
            var fail=true
            val f=fixture(history=repo,sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
                override suspend fun load()=source
                override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){if(fail && session.sessionId!="current")throw IOException("Cannot save")}
            })
            runCurrent();assertFalse(f.coordinator.startNewConversation());assertEquals(source,f.coordinator.snapshotForBackup())
            assertEquals(source,repo.load(repo.list().single().id))
            fail=false;assertTrue(f.coordinator.startNewConversation());assertNotEquals("current",f.coordinator.uiState.value.sessionId)
            assertEquals(1,repo.list().size)
        }finally{root.deleteRecursively()}
    }
    @Test fun backupReplacementPersistsSameSessionIdAndSettingsWithoutPlayingOrRepeatingLearning()=runTest {
        val writes=mutableListOf<com.eloise.app.core.storage.SavedChatSession>();var requests=0;var learning=0
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=null
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){writes+=session}
        },chat=chat{requests++;emit(ChatStreamEvent.TextDelta("Unexpected"))},onLearning={_,_,_,_,_,_,_->learning++})
        runCurrent();val expected=f.coordinator.snapshotForBackup();val revision=f.coordinator.uiState.value.historyRevision
        val incoming=expected.copy(bubbles=listOf(com.eloise.app.core.pipeline.ConversationBubble("imported",com.eloise.app.core.provider.ChatRole.ASSISTANT,"Restored message")),
            practiceSettings=SessionPracticeSettings(-4,true))
        f.coordinator.replaceFromBackup(expected,incoming);runCurrent();f.coordinator.flushSession()
        assertEquals(incoming,writes.last());assertEquals(incoming,f.coordinator.snapshotForBackup())
        assertEquals(revision+1,f.coordinator.uiState.value.historyRevision)
        assertEquals(0L,f.coordinator.uiState.value.userActivityRevision)
        assertEquals(0,f.player.starts);assertEquals(0,requests);assertEquals(0,learning)
    }
    @Test fun staleBackupPreviewAndActiveOrLessonSessionCannotReplaceCurrentChat()=runTest {
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=null
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){}
        },chat=chat{awaitCancellation()})
        runCurrent();val expected=f.coordinator.snapshotForBackup()
        f.coordinator.updatePracticeSettings(SessionPracticeSettings(3))
        assertTrue(runCatching{f.coordinator.replaceFromBackup(expected,expected)}.isFailure)
        assertEquals(3,f.coordinator.uiState.value.practiceSettings.initiative)
        f.coordinator.submitTextTurn("A new live turn")
        assertTrue(runCatching{f.coordinator.snapshotForBackup()}.isFailure)
        f.coordinator.startNewConversation(lessonSession=true)
        assertTrue(runCatching{f.coordinator.snapshotForBackup()}.isFailure)
        assertTrue(runCatching{f.coordinator.replaceFromBackup(expected,expected)}.isFailure)
    }
    @Test fun failedBackupCommitKeepsOldUiAndCanRecoverFromAValidPreviewLater()=runTest {
        var fail=true
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=null
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){if(session.sessionId=="incoming" && fail)throw IOException("Full")}
        })
        runCurrent();val before=f.coordinator.uiState.value;val expected=f.coordinator.snapshotForBackup()
        val incoming=expected.copy(sessionId="incoming")
        assertTrue(runCatching{f.coordinator.replaceFromBackup(expected,incoming)}.isFailure)
        assertEquals(before,f.coordinator.uiState.value)
        fail=false;f.coordinator.replaceFromBackup(expected,incoming)
        assertEquals("incoming",f.coordinator.uiState.value.sessionId);assertFalse(f.coordinator.uiState.value.isUpdatingHistory)
    }
    @Test fun importCommitBlocksNewInputAndQueuedClearWinsAfterItWithoutStaleWrites()=runTest {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var requests=0
        val writes=mutableListOf<com.eloise.app.core.storage.SavedChatSession>()
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=null
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){
                if(session.sessionId=="incoming"){entered.complete(Unit);release.await()};writes+=session
            }
        },chat=chat{requests++;emit(ChatStreamEvent.TextDelta("Unexpected"))})
        runCurrent();val expected=f.coordinator.snapshotForBackup()
        val apply=backgroundScope.launch{f.coordinator.replaceFromBackup(expected,expected.copy(sessionId="incoming"))}
        runCurrent();entered.await();assertTrue(f.coordinator.uiState.value.isUpdatingHistory)
        f.coordinator.submitTextTurn("Must not start");f.coordinator.updatePracticeSettings(SessionPracticeSettings(5))
        assertEquals(expected.practiceSettings,f.coordinator.uiState.value.practiceSettings)
        val clear=backgroundScope.launch{f.coordinator.startNewConversation()};runCurrent()
        release.complete(Unit);runCurrent();apply.join();clear.join();f.coordinator.flushSession()
        assertEquals(0,requests);assertNotEquals("incoming",writes.last().sessionId)
        assertEquals(f.coordinator.uiState.value.sessionId,writes.last().sessionId)
        assertTrue(f.coordinator.uiState.value.bubbles.none{it.text.isNotBlank()});assertTrue(f.uncaught.isEmpty())
    }
    @Test fun streamingCheckpointSurvivesOwnerCancellationAndRestoresWithoutAnotherModelRequest() = runTest {
        val root=java.nio.file.Files.createTempDirectory("stream-checkpoint").toFile()
        try {
            val store=com.eloise.app.core.storage.ChatSessionStore(root,emptyList(),StandardTestDispatcher(testScheduler))
            var requests=0
            val first=fixture(sessionStore=store,chat=chat{requests++;emit(ChatStreamEvent.TextDelta("A partial sentence"));awaitCancellation()})
            runCurrent();first.coordinator.submitTextTurn("A saved question");runCurrent()
            advanceTimeBy(351);runCurrent()
            assertTrue(File(root,"current.json").readText().contains("\"isStreaming\":true"))
            first.scope.cancel();runCurrent()
            val second=fixture(sessionStore=store,chat=chat{requests++;error("Must not resume automatically")})
            runCurrent()
            val state=second.coordinator.uiState.value
            assertEquals(1,requests);assertTrue(state.bubbles.last().replyInterrupted)
            assertFalse(state.bubbles.any{it.isStreaming});assertNull(state.activeStatusText)
            assertEquals("A partial sentence",state.bubbles.last().text)
            assertEquals(0,second.player.starts);assertEquals(0L,state.userActivityRevision)
            second.scope.cancel()
        }finally{root.deleteRecursively()}
    }
    @Test fun restoredSessionContinuesItsContextWithoutReplayingOrRepeatingLearningEvidence() = runTest {
        val requests=mutableListOf<ChatStreamRequest>()
        var learning=0
        val saved=com.eloise.app.core.storage.SavedChatSession(sessionId="restored-session",bubbles=listOf(
            com.eloise.app.core.pipeline.ConversationBubble("old-u",com.eloise.app.core.provider.ChatRole.USER,"I like hiking."),
            com.eloise.app.core.pipeline.ConversationBubble("old-a",com.eloise.app.core.provider.ChatRole.ASSISTANT,"Mountains are peaceful.")
        ),practiceSettings=SessionPracticeSettings(4,true))
        val writes=mutableListOf<com.eloise.app.core.storage.SavedChatSession>()
        val storage=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load()=saved
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){writes+=session}
        }
        val f=fixture(sessionStore=storage,onLearning={_,_,_,_,_,_,_->learning++},preset={"Preset marker"},chat=object:ChatProtocol{
            override fun streamChat(request:ChatStreamRequest)=flow{requests+=request;emit(ChatStreamEvent.TextDelta("We could go again."))}
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
        })
        assertTrue(f.coordinator.uiState.value.isRestoring)
        f.coordinator.submitTextTurn("Blocked during loading")
        runCurrent()
        assertEquals(saved.sessionId,f.coordinator.uiState.value.sessionId)
        assertEquals(saved.practiceSettings,f.coordinator.uiState.value.practiceSettings)
        assertEquals(0,f.player.starts);assertEquals(0,requests.size);assertEquals(0,learning)
        assertEquals(0L,f.coordinator.uiState.value.userActivityRevision)
        f.coordinator.submitTextTurn("Let's go tomorrow.");runCurrent();f.coordinator.flushSession()
        assertEquals(1,requests.size);assertEquals(1,learning)
        assertTrue(requests.single().messages.any{it.content=="I like hiking."})
        assertTrue(requests.single().messages.first().content.contains("User turn: 2."))
        assertTrue(requests.single().messages.first().content.contains("Preset marker"))
        assertEquals(1L,f.coordinator.uiState.value.userActivityRevision)
        assertEquals(4,writes.last().bubbles.size)
    }

    @Test fun failedRestoreKeepsOriginalStorageUntouchedUntilExplicitNewConversation() = runTest {
        var calls=0;var writes=0
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=throw IOException("Bad file")
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){writes++}
        },chat=chat{calls++;emit(ChatStreamEvent.TextDelta("Hello."))})
        runCurrent();assertTrue(f.coordinator.uiState.value.restorationFailed)
        f.coordinator.submitTextTurn("Must not overwrite");runCurrent()
        assertEquals(0,calls);assertEquals(0,writes)
        f.coordinator.startNewConversation();runCurrent()
        assertFalse(f.coordinator.uiState.value.restorationFailed);assertTrue(writes>0)
        f.coordinator.submitTextTurn("Start safely");runCurrent()
        assertEquals(1,calls);assertTrue(f.uncaught.isEmpty())
    }

    @Test fun delayedCheckpointCannotResurrectMessagesAfterNewConversationOrStoreLessonDialogue() = runTest {
        val release=CompletableDeferred<Unit>()
        val writes=mutableListOf<com.eloise.app.core.storage.SavedChatSession>()
        val saved=com.eloise.app.core.storage.SavedChatSession(sessionId="old",bubbles=listOf(
            com.eloise.app.core.pipeline.ConversationBubble("u",com.eloise.app.core.provider.ChatRole.USER,"Old chat")))
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load()=saved
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){if(session.sessionId=="old")release.await();writes+=session}
        })
        runCurrent()
        val new=backgroundScope.launch{f.coordinator.startNewConversation("Lesson welcome",lessonSession=true)}
        runCurrent();release.complete(Unit);runCurrent();new.join()
        val fresh=f.coordinator.uiState.value.sessionId
        assertNotEquals("old",fresh);assertTrue(f.coordinator.uiState.value.isLessonSession)
        assertEquals(fresh,writes.last().sessionId);assertTrue(writes.last().bubbles.isEmpty())
        f.coordinator.flushSession();assertTrue(writes.last().bubbles.isEmpty())
        assertFalse(writes.last().bubbles.any{it.text.contains("Old chat")})
    }

    @Test fun saveFailureIsVisibleAndCanRetryWithoutFailingTheConversation() = runTest {
        var fail=true
        val writes=mutableListOf<com.eloise.app.core.storage.SavedChatSession>()
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load():com.eloise.app.core.storage.SavedChatSession?=null
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){if(fail)throw IOException("Full");writes+=session}
        })
        runCurrent();assertTrue(f.coordinator.uiState.value.errorBanner!!.contains("未能保存"))
        f.coordinator.submitTextTurn("Keep talking");runCurrent()
        assertTrue(f.coordinator.uiState.value.bubbles.any{it.role==com.eloise.app.core.provider.ChatRole.USER})
        assertTrue(f.uncaught.isEmpty())
        fail=false;f.coordinator.flushSession();assertTrue(writes.last().bubbles.any{it.text=="Keep talking"})
    }
    @Test fun presetIsMergedOnEveryTurnAndEveryNewConversationWithoutReplacingExistingRules() = runTest {
        val asset=File("src/main/assets/prompts/conversation_preset.txt").takeIf{it.isFile}
            ?: File("app/src/main/assets/prompts/conversation_preset.txt")
        val preset=asset.readText(Charsets.UTF_8).removePrefix("\uFEFF").trim()
        val requests=mutableListOf<ChatStreamRequest>()
        val protocol=object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=flow{
                requests+=request;emit(ChatStreamEvent.TextDelta("We can take our time."))
            }
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String=error("Unused")
        }
        // Free chat and phone use separate coordinators with the same preset provider.
        val free=fixture(chat=protocol,preset={preset},companionSetting={"Character sheet marker"},
            preferences={CommunicationPreferences(noTrailingQuestions=true,conciseReplies=true,simpleVocabulary=true,customInstruction="Preference marker")},
            memory={com.eloise.app.core.learning.MemoryContext("Memory marker",1)})
        free.coordinator.updatePracticeSettings(SessionPracticeSettings(initiative=4))
        free.coordinator.submitTextTurn("Hello");runCurrent()
        free.coordinator.submitTextTurn("Tell me more");runCurrent()
        val before=free.coordinator.uiState.value.sessionId
        free.coordinator.startNewConversation();free.coordinator.submitTextTurn("A new conversation");runCurrent()
        assertNotEquals(before,free.coordinator.uiState.value.sessionId)
        val phone=fixture(chat=protocol,preset={preset})
        phone.coordinator.startNewConversation();phone.coordinator.submitTextTurn("A phone conversation");runCurrent()
        phone.coordinator.startNewConversation();phone.coordinator.submitTextTurn("Another phone call");runCurrent()
        assertEquals(5,requests.size)
        requests.forEach{request->
            assertEquals(1,request.messages.count{it.role==com.eloise.app.core.provider.ChatRole.SYSTEM})
            val system=request.messages.first().content
            assertEquals(com.eloise.app.core.provider.ChatRole.SYSTEM,request.messages.first().role)
            assertTrue(system.contains(preset))
            assertEquals(system.indexOf(preset),system.lastIndexOf(preset))
            assertTrue(system.contains("CEFR A2"))
            assertTrue(system.contains("Speak in natural conversational English"))
            assertTrue(system.contains("Long-term memory is saved, edited or deleted only through the memory panel"))
            assertFalse(request.messages.drop(1).any{it.content.contains(preset)})
        }
        val first=requests.first().messages.first().content
        assertTrue(first.contains("Character sheet marker"));assertTrue(first.contains("Memory marker"))
        assertTrue(first.contains("NEVER ask questions"));assertTrue(first.contains("at most 1 to 2 short sentences"))
        assertTrue(first.contains("everyday CEFR A2-B1 vocabulary"));assertTrue(first.contains("Preference marker"))
        assertTrue(first.contains(SessionPracticeSettings(initiative=4).instructions()))
        assertTrue(requests[0].messages.first().content.contains("User turn: 1."))
        assertTrue(requests[1].messages.first().content.contains("User turn: 2."))
        assertTrue(requests.drop(2).all{it.messages.first().content.contains("User turn: 1.")})
        assertTrue(free.uncaught.isEmpty());assertTrue(phone.uncaught.isEmpty())
    }
    @Test fun companionSelectionReachesTheNextTurnWithoutResettingConversation() = runTest {
        var name = "Eloise"
        var persona = "Studies law and likes philosophy."
        var voice = "en-US-AvaNeural"
        val voices = mutableListOf<String>()
        val prompts = mutableListOf<String>()
        val fixture = fixture(companionName={name},companionSetting={persona},voice={voice},tts=object:StubTts(){
            override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{
                voices+=voiceId;textChunks.collect{};emit(TtsStreamChunk.Completed("test"))
            }
        },chat=object: ChatProtocol {
            override fun streamChat(request: ChatStreamRequest) = flow {
                prompts += request.messages.first().content
                emit(ChatStreamEvent.TextDelta("Hello again."))
            }
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String = error("Unused")
        })
        fixture.coordinator.submitTextTurn("Hello");runCurrent()
        val session = fixture.coordinator.uiState.value.sessionId
        name = "Ursula"
        persona = "Studies economics and enjoys cosplay."
        voice = "zh-CN-XiaoyiNeural"
        fixture.coordinator.submitTextTurn("What is your name?");runCurrent()
        assertTrue(prompts[0].startsWith("You are Eloise,"))
        assertTrue(prompts[1].startsWith("You are Ursula,"))
        assertTrue(prompts[0].contains("Studies law and likes philosophy."))
        assertTrue(prompts[1].contains("Studies economics and enjoys cosplay."))
        assertFalse(prompts[1].contains("Studies law and likes philosophy."))
        assertEquals(listOf("en-US-AvaNeural","zh-CN-XiaoyiNeural"),voices)
        assertEquals(session,fixture.coordinator.uiState.value.sessionId)
        assertEquals(2,fixture.coordinator.uiState.value.bubbles.count { it.role == com.eloise.app.core.provider.ChatRole.USER })
        assertNull(fixture.coordinator.uiState.value.errorBanner)
    }
    @Test fun chosenSpeechSpeedReachesStreamingAndHttpFallback() = runTest {
        val speeds = mutableListOf<Float>()
        val wav = java.nio.file.Files.createTempFile("speech-speed", ".wav").toFile().apply {
            writeBytes(com.eloise.app.core.audio.WavCodec.encodePcm16ToWavBytes(ByteArray(480), com.eloise.app.core.model.PcmAudioFormat.DEEPSEEK_TTS_PCM_24K))
        }
        val fixture = fixture(speed = { 1.2f }, tts = object : StubTts() {
            override fun streamDialoguePcm(textChunks: Flow<String>, voiceId: String, speed: Float) = flow<TtsStreamChunk> {
                speeds += speed; textChunks.collect { }; throw IOException("Use HTTP fallback")
            }
            override suspend fun synthesizeCachedWav(text: String, voiceId: String, speed: Float): File {
                speeds += speed; return wav
            }
        })
        try {
            fixture.coordinator.submitTextTurn("Hello"); runCurrent()
            assertEquals(listOf(1.2f, 1.2f), speeds)
            assertNull(fixture.coordinator.uiState.value.errorBanner)
            assertTrue(fixture.uncaught.isEmpty())
        } finally { wav.delete() }
    }
    @Test
    fun missingConfigurationShowsErrorBeforeChatOrPlaybackAndCanRecover() = runTest {
        var configured = false
        var chatCalls = 0
        val fixture = fixture(
            chat = chat { chatCalls++; emit(ChatStreamEvent.TextDelta("Hello again.")) },
            validate = { check(configured) { "尚未配置 DeepSeek API Key" } }
        )
        fixture.coordinator.submitTextTurn("Hello")
        runCurrent()
        fixture.assertHandled("尚未配置 DeepSeek API Key")
        assertEquals(0, chatCalls)
        assertEquals(0, fixture.player.starts)
        assertEquals(1, fixture.coordinator.uiState.value.bubbles.size)

        configured = true
        fixture.coordinator.submitTextTurn("Try again")
        runCurrent()
        assertEquals(1, chatCalls)
        assertNull(fixture.coordinator.uiState.value.errorBanner)
        assertNull(fixture.coordinator.uiState.value.activeStatusText)
        assertEquals("Hello again.", fixture.coordinator.uiState.value.bubbles.last().text)
        assertTrue(fixture.uncaught.isEmpty())
    }

    @Test
    fun ttsFailureCancelsSuspendedChatAndNeverEscapesToApplicationHandler() = runTest {
        var chatCancelled = false
        val fixture = fixture(
            chat = chat {
                try { awaitCancellation() } finally { chatCancelled = true }
            },
            tts = object : StubTts() {
                override fun streamDialoguePcm(textChunks: Flow<String>, voiceId: String, speed: Float) =
                    flow<TtsStreamChunk> { throw IllegalStateException("尚未配置 DeepSeek API Key") }
            }
        )
        fixture.coordinator.submitTextTurn("Hello")
        runCurrent()
        fixture.assertHandled("尚未配置 DeepSeek API Key")
        assertTrue(chatCancelled)
        assertTrue(fixture.player.interrupts >= 2)
        assertEquals(0L, fixture.queue.currentBufferedDurationMs())
    }

    @Test
    fun chatFailureCancelsTtsConsumerAndClearsStreamingState() = runTest {
        val ttsStarted = CompletableDeferred<Unit>()
        var ttsCancelled = false
        val fixture = fixture(
            chat = chat { ttsStarted.await(); throw IOException("Chat connection failed") },
            tts = object : StubTts() {
                override fun streamDialoguePcm(textChunks: Flow<String>, voiceId: String, speed: Float) =
                    flow<TtsStreamChunk> {
                        ttsStarted.complete(Unit)
                        try { textChunks.collect { } } finally { ttsCancelled = true }
                    }
            }
        )
        fixture.coordinator.submitTextTurn("Hello")
        runCurrent()
        fixture.assertHandled("Chat connection failed")
        assertTrue(ttsCancelled)
        assertEquals(0L, fixture.queue.currentBufferedDurationMs())
    }

    @Test
    fun httpFallbackFailureIsReportedAndNextTurnStillSucceeds() = runTest {
        var fail = true
        val fixture = fixture(tts = object : StubTts() {
            override fun streamDialoguePcm(textChunks: Flow<String>, voiceId: String, speed: Float) =
                flow<TtsStreamChunk> {
                    textChunks.collect { if (fail) throw IOException("WS refused") }
                    emit(TtsStreamChunk.Completed("ok"))
                }
            override suspend fun synthesizeCachedWav(text: String, voiceId: String, speed: Float): File {
                throw IOException("HTTP fallback refused")
            }
        })
        fixture.coordinator.submitTextTurn("Hello")
        runCurrent()
        fixture.assertHandled("HTTP fallback refused")

        fail = false
        fixture.coordinator.submitTextTurn("Try again")
        runCurrent()
        assertNull(fixture.coordinator.uiState.value.errorBanner)
        assertNull(fixture.coordinator.uiState.value.activeStatusText)
        assertTrue(fixture.uncaught.isEmpty())
    }

    @Test fun singleTransportFailureDoesNotReissueCachedSynthesisAndNextTurnCanRecover()=runTest {
        var fail=true;var cachedCalls=0
        val fixture=fixture(tts=object:StubTts() {
            override val supportsCachedStreamFallback=false
            override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{
                textChunks.collect{if(fail)throw IOException("Streaming service unavailable")}
                emit(TtsStreamChunk.Completed("ok"))
            }
            override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float):File{cachedCalls++;error("Must not repeat the same transport")}
        })
        fixture.coordinator.submitTextTurn("Hello");runCurrent()
        fixture.assertHandled("Streaming service unavailable");assertEquals(0,cachedCalls)
        fail=false;fixture.coordinator.submitTextTurn("Try again");runCurrent()
        assertNull(fixture.coordinator.uiState.value.errorBanner);assertEquals(0,cachedCalls)
    }

    @Test
    fun explicitCancellationDoesNotBecomeAnErrorBanner() = runTest {
        val fixture = fixture(chat = chat { awaitCancellation() })
        fixture.coordinator.submitTextTurn("Hello")
        runCurrent()
        fixture.coordinator.interruptActiveTurn()
        runCurrent()
        assertNull(fixture.coordinator.uiState.value.errorBanner)
        assertNull(fixture.coordinator.uiState.value.activeStatusText)
        assertFalse(fixture.coordinator.uiState.value.bubbles.any { it.isStreaming })
        assertTrue(fixture.uncaught.isEmpty())
    }

    @Test
    fun newConversationCancelsActiveReplyAndClearsTheNextRequestContext() = runTest {
        val requests = mutableListOf<ChatStreamRequest>()
        val fixture = fixture(chat = chat {
            emit(ChatStreamEvent.TextDelta("This belongs to the first chat."))
            awaitCancellation()
        }.let { firstChat ->
            object : ChatProtocol by firstChat {
                override fun streamChat(request: ChatStreamRequest): Flow<ChatStreamEvent> {
                    requests += request
                    return if (requests.size == 1) firstChat.streamChat(request) else flow {
                        emit(ChatStreamEvent.TextDelta("Welcome to the new chat."))
                    }
                }
            }
        })
        val previousSession = fixture.coordinator.uiState.value.sessionId
        fixture.coordinator.submitTextTurn("Old conversation topic")
        runCurrent()
        fixture.coordinator.startNewConversation()
        runCurrent()

        val newSession = fixture.coordinator.uiState.value
        assertFalse(previousSession == newSession.sessionId)
        assertEquals(listOf("welcome_0"), newSession.bubbles.map { it.id })
        assertNull(newSession.errorBanner)

        fixture.coordinator.submitTextTurn("New topic")
        runCurrent()
        assertTrue(requests.last().messages.none { "Old conversation topic" in it.content })
        assertEquals("New topic", requests.last().messages.last().content)
        assertEquals("Welcome to the new chat.", fixture.coordinator.uiState.value.bubbles.last().text)
        assertTrue(fixture.uncaught.isEmpty())
    }

    @Test
    fun voiceConfigurationFailureDoesNotStartAsr() = runTest {
        var asrCalls = 0
        val fixture = fixture(
            validate = { error("请先配置密钥") },
            asr = object : AsrProtocol {
                override suspend fun transcribeWavFile(audioWavFile: File): AsrTranscription {
                    asrCalls++
                    error("Must not reach ASR")
                }
            }
        )
        fixture.coordinator.submitRecordedTurn(File("not-read-by-this-test.wav"))
        runCurrent()
        fixture.assertHandled("请先配置密钥")
        assertEquals(0, asrCalls)
    }

    @Test
    fun retryingVoiceClearsPreviousErrorBeforeRealtimeWaitsForCompletion() = runTest {
        var configured = false
        val fixture = fixture(validate = { check(configured) { "请先配置密钥" } })
        fixture.coordinator.submitRecordedTurn(File("fixture.wav"))
        runCurrent()
        fixture.assertHandled("请先配置密钥")
        configured = true
        fixture.coordinator.submitRecordedTurn(File("fixture.wav"))
        assertNull(fixture.coordinator.uiState.value.errorBanner)
        assertTrue(fixture.coordinator.uiState.value.activeStatusText != null)
        runCurrent()
        assertNull(fixture.coordinator.uiState.value.errorBanner)
        assertEquals("Hello again.", fixture.coordinator.uiState.value.bubbles.last().text)
    }

    @Test
    fun pronunciationRunsWithoutBlockingChatAndSurvivesSpeechInterruption() = runTest {
        val result = CompletableDeferred<PronunciationAssessmentResult>()
        var calls = 0
        val fixture = fixture(assess = { _, _ -> calls++; result.await() })
        fixture.coordinator.submitRecordedTurn(File("fixture.wav"))
        runCurrent()
        val user = fixture.coordinator.uiState.value.bubbles.first { it.localUserAudioPath != null }
        assertTrue(user.isAssessingPronunciation)
        assertNull(fixture.coordinator.uiState.value.activeStatusText)
        assertEquals("Hello again.", fixture.coordinator.uiState.value.bubbles.last().text)
        fixture.coordinator.requestPronunciation(user.id, "Duplicate")
        runCurrent()
        assertEquals(1, calls)
        fixture.coordinator.interruptActiveTurn()
        result.complete(PronunciationAssessmentResult.Scored(82, wordScores = emptyList(), diagnoses = emptyList()))
        runCurrent()
        val updated = fixture.coordinator.uiState.value.bubbles.first { it.id == user.id }
        assertEquals(82, (updated.pronunciation as PronunciationAssessmentResult.Scored).overallAccuracy)
        assertFalse(updated.isAssessingPronunciation)
    }

    @Test
    fun scoringFailureDoesNotFailChatAndNewConversationCancelsPendingScoring() = runTest {
        val fixture = fixture(assess = { _, _ -> throw IOException("评分模型暂不可用") })
        fixture.coordinator.submitRecordedTurn(File("fixture.wav"))
        runCurrent()
        assertNull(fixture.coordinator.uiState.value.errorBanner)
        val user = fixture.coordinator.uiState.value.bubbles.first { it.localUserAudioPath != null }
        assertEquals("评分模型暂不可用", (user.pronunciation as PronunciationAssessmentResult.Unavailable).reason)

        var cancelled = false
        val pending = fixture(assess = { _, _ -> try { awaitCancellation() } finally { cancelled = true } })
        pending.coordinator.submitRecordedTurn(File("fixture.wav"))
        runCurrent()
        pending.coordinator.startNewConversation()
        runCurrent()
        assertTrue(cancelled)
        assertEquals(listOf("welcome_0"), pending.coordinator.uiState.value.bubbles.map { it.id })
        assertTrue(pending.uncaught.isEmpty())
    }

    @Test fun sessionInitiativeReachesTheNextPromptAndNewChatResetsIt() = runTest {
        var requested:ChatStreamRequest?=null
        val fixture=fixture(chat=object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=flow {requested=request;emit(ChatStreamEvent.TextDelta("Hello."))}
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
        })
        fixture.coordinator.updatePracticeSettings(SessionPracticeSettings(5,true))
        fixture.coordinator.submitTextTurn("Hello")
        runCurrent()
        assertTrue(requested!!.messages.first().content.contains("Conversation initiative: 5"))
        assertTrue(requested!!.messages.first().content.contains("CEFR A2"))
        assertTrue(requested!!.messages.first().content.contains("never send unsolicited background messages"))
        fixture.coordinator.startNewConversation()
        assertEquals(SessionPracticeSettings(),fixture.coordinator.uiState.value.practiceSettings)
    }
    @Test fun verifiedPracticeUsesItsOwnRecognizedAudioAndMarksAssistedEvidence() = runTest {
        val file=java.nio.file.Files.createTempFile("eloise-verified", ".wav").toFile().apply{writeBytes(ByteArray(200))}
        var recordedAssistance:Boolean?=null
        var asrCalls=0
        val fixture=fixture(asr=object:AsrProtocol {
            override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription{asrCalls++;error("Must use already verified read")}
        },onLearning={_,_,_,_,assisted,_,_->recordedAssistance=assisted})
        try {
            fixture.coordinator.submitPracticeRead(VerifiedPracticeRead(file,"Hello there.","Hello there."))
            runCurrent()
            assertEquals(0,asrCalls)
            assertEquals(true,recordedAssistance)
            val user=fixture.coordinator.uiState.value.bubbles.first{it.role==com.eloise.app.core.provider.ChatRole.USER}
            assertEquals("Hello there.",user.text)
            assertTrue(user.assistedRead)
            assertEquals(file.path,user.localUserAudioPath)
        }finally{file.delete()}
    }

    @Test fun lessonPromptAndFifteenTurnCapSurviveFinalReplyFailure() = runTest {
        val root=java.nio.file.Files.createTempDirectory("lesson-pipeline").toFile()
        val saved=mutableListOf<com.eloise.app.core.learning.LessonReport>()
        val lesson=com.eloise.app.core.learning.GuidedLessonController(backgroundScope,{{emptySet()}},{saved+=it},root,
            persistenceDispatcher=StandardTestDispatcher(testScheduler))
        var calls=0
        var lastPrompt=""
        var guidedLearning=false
        var memoryCalls=0
        var steeringReads=0
        val fixture=fixture(lesson=lesson,chat=object:ChatProtocol{
            override fun streamChat(request:ChatStreamRequest)=flow {
                calls++;lastPrompt=request.messages.first().content
                if(calls==15)throw IOException("Last reply failed")
                emit(ChatStreamEvent.TextDelta("Welcome to the cafe."))
            }
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
        },onLearning={_,_,_,_,_,guided,_->guidedLearning=guided},memory={memoryCalls++;com.eloise.app.core.learning.MemoryContext("private saved data",1)},
            steering=com.eloise.app.core.learning.WordSteeringEngine({steeringReads++;listOf("coffee")},{true},{0.0}))
        try {
            val plan=com.eloise.app.core.learning.LessonCatalog.plans(4).first()
            lesson.begin(plan,fixture.coordinator.uiState.value.sessionId)
            repeat(15){fixture.coordinator.submitTextTurn("Coffee please");runCurrent()}
            assertEquals(15,calls);assertTrue(guidedLearning)
            assertEquals(0,memoryCalls)
            assertEquals(0,steeringReads)
            assertTrue(lastPrompt.contains("CEFR B2"));assertTrue(lastPrompt.contains(plan.aiRole));assertTrue(lastPrompt.contains("final turn"))
            assertTrue(lastPrompt.contains(plan.languageFocus))
            assertEquals(15,saved.single().turns.size)
            assertNotNull(saved.single().turns.last().replyIssue)
            fixture.coordinator.submitTextTurn("An extra turn");runCurrent();assertEquals(15,calls)
            assertTrue(fixture.uncaught.isEmpty())
        }finally{root.delete()}
    }

    @Test fun replayDuringFifteenthReplyFinishesLessonInsteadOfLeavingItWaiting()=runTest {
        val root=java.nio.file.Files.createTempDirectory("lesson-interruption").toFile()
        val saved=mutableListOf<com.eloise.app.core.learning.LessonReport>()
        val lesson=com.eloise.app.core.learning.GuidedLessonController(backgroundScope,{{emptySet()}},{saved+=it},root,
            persistenceDispatcher=StandardTestDispatcher(testScheduler))
        var calls=0
        val fixture=fixture(lesson=lesson,chat=chat{
            calls++;emit(ChatStreamEvent.TextDelta("A partial reply."))
            if(calls==15)awaitCancellation()
        })
        try {
            lesson.begin(com.eloise.app.core.learning.LessonCatalog.plans(2).first(),fixture.coordinator.uiState.value.sessionId)
            repeat(15){fixture.coordinator.submitTextTurn("Coffee please");runCurrent()}
            assertEquals(com.eloise.app.core.learning.LessonPhase.FINAL_REPLY,lesson.active.value!!.phase)
            fixture.coordinator.replayUserRecording("fixture.wav");runCurrent()
            assertEquals(com.eloise.app.core.learning.LessonPhase.FINISHED,lesson.active.value!!.phase)
            assertEquals("回复被打断",saved.single().turns.last().replyIssue)
            assertEquals("A partial reply.",saved.single().turns.last().reply)
        }finally{root.delete()}
    }

    @Test fun memoryRefreshesForEachRequestAndReadFailureDoesNotFailChat()=runTest {
        var content="A saved personal detail"
        var fail=false
        val prompts=mutableListOf<String>()
        val fixture=fixture(memory={
            if(fail)throw IOException("Memory store unavailable")
            com.eloise.app.core.learning.MemoryContext(content,if(content.isBlank())0 else 1)
        },chat=object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=flow{prompts+=request.messages.first().content;emit(ChatStreamEvent.TextDelta("Hello."))}
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
        })
        fixture.coordinator.submitTextTurn("Hello");runCurrent()
        assertTrue(prompts.last().contains(content));assertEquals(1,fixture.coordinator.uiState.value.memoryCount)
        content="";fixture.coordinator.startNewConversation();fixture.coordinator.submitTextTurn("Hello");runCurrent()
        assertFalse(prompts.last().contains("A saved personal detail"));assertEquals(0,fixture.coordinator.uiState.value.memoryCount)
        fail=true;fixture.coordinator.submitTextTurn("Hello again");runCurrent()
        assertNull(fixture.coordinator.uiState.value.errorBanner)
        assertNotNull(fixture.coordinator.uiState.value.memoryNotice)
        assertEquals("Hello.",fixture.coordinator.uiState.value.bubbles.last().text)
    }
    @Test fun cancelledMemoryReadCannotPublishIntoANewConversation()=runTest {
        val pending=CompletableDeferred<com.eloise.app.core.learning.MemoryContext>()
        var calls=0
        val fixture=fixture(memory={pending.await()},chat=chat{calls++;emit(ChatStreamEvent.TextDelta("Stale"))})
        fixture.coordinator.submitTextTurn("Hello");runCurrent()
        fixture.coordinator.startNewConversation()
        pending.complete(com.eloise.app.core.learning.MemoryContext("stale memory",1));runCurrent()
        assertEquals(0,calls);assertEquals(0,fixture.coordinator.uiState.value.memoryCount)
        assertEquals(listOf("welcome_0"),fixture.coordinator.uiState.value.bubbles.map{it.id})
    }

    @Test fun steeringReachesTheExistingReplyAndCarriesActualAssistantTextToLearning()=runTest {
        val engine=com.eloise.app.core.learning.WordSteeringEngine({listOf("coffee")},{true},{0.0})
        var prompt=""
        val cues=mutableListOf<Map<String,String>>()
        val fixture=fixture(steering=engine,chat=object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=flow{
                prompt=request.messages.first().content;emit(ChatStreamEvent.TextDelta("A coffee sounds nice."))
            }
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("No extra model call expected")
        },onLearning={_,_,_,_,_,_,evidence->cues+=evidence})
        fixture.coordinator.submitTextTurn("I am at a cafe.");runCurrent()
        assertTrue(prompt.contains("Optional spaced-vocabulary"));assertEquals("coffee",fixture.coordinator.uiState.value.wordSteeringCandidate)
        assertTrue(cues.first().isEmpty())
        fixture.coordinator.submitRecordedTurn(File("fixture.wav"));runCurrent()
        assertEquals(mapOf("coffee" to "A coffee sounds nice."),cues.last())
        assertFalse(prompt.contains("Optional spaced-vocabulary"));assertNull(fixture.coordinator.uiState.value.wordSteeringCandidate)
        fixture.coordinator.startNewConversation();fixture.coordinator.submitTextTurn("I am sad today.");runCurrent()
        assertFalse(prompt.contains("Optional spaced-vocabulary"));assertTrue(cues.last().isEmpty())
    }
    @Test fun wordbookFailureDoesNotFailTheReplyAndTheNextAttemptCanRecover()=runTest {
        var fail=true
        val fixture=fixture(steering=com.eloise.app.core.learning.WordSteeringEngine({
            if(fail)throw IOException("Wordbook unavailable");listOf("coffee")
        },{true},{0.0}))
        fixture.coordinator.submitTextTurn("Hello");runCurrent()
        assertNull(fixture.coordinator.uiState.value.errorBanner);assertNull(fixture.coordinator.uiState.value.wordSteeringCandidate)
        assertEquals("Hello again.",fixture.coordinator.uiState.value.bubbles.last().text)
        fail=false;fixture.coordinator.submitTextTurn("Hello again");runCurrent()
        assertEquals("coffee",fixture.coordinator.uiState.value.wordSteeringCandidate)
        assertTrue(fixture.uncaught.isEmpty())
    }

    @Test fun preparationStartsBeforeAsrAndNewConversationClosesItWhileAsrIsPending()=runTest {
        var prepared=0;var closed=0
        val gate=CompletableDeferred<AsrTranscription>()
        val tts=object:StubTts(){override fun prepareReply(scope:CoroutineScope):com.eloise.app.core.provider.PreparedTtsReply {
            prepared++;return com.eloise.app.core.provider.PreparedTtsReply(this){closed++}
        }}
        val fixture=fixture(tts=tts,asr=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription {
            assertEquals(1,prepared);return gate.await()
        }})
        fixture.coordinator.submitRecordedTurn(File("fixture.wav"));runCurrent()
        assertEquals(1,prepared);assertEquals(0,closed)
        fixture.coordinator.startNewConversation();runCurrent()
        assertEquals(1,closed);assertEquals(1,fixture.coordinator.uiState.value.bubbles.size)
        assertTrue(fixture.uncaught.isEmpty())
    }
    @Test fun emptyRecognitionClosesPreparationWithoutCallingTheModel()=runTest {
        var closed=0;var modelCalls=0
        val fixture=fixture(tts=object:StubTts(){override fun prepareReply(scope:CoroutineScope)=
            com.eloise.app.core.provider.PreparedTtsReply(this){closed++}},
            chat=chat{modelCalls++;emit(ChatStreamEvent.TextDelta("Unexpected"))},
            asr=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File)=AsrTranscription(null,"   ",null)})
        fixture.coordinator.submitRecordedTurn(File("fixture.wav"));runCurrent()
        assertEquals(1,closed);assertEquals(0,modelCalls);assertTrue(fixture.uncaught.isEmpty())
    }
    @Test fun preparedProtocolIsUsedAndClosedAfterBothSuccessfulAndFailedTextReplies()=runTest {
        for(fail in listOf(false,true)) {
            var used=0;var closed=0
            val preparedProtocol=object:StubTts(){
                override val supportsCachedStreamFallback=false
                override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{
                    used++;textChunks.collect{}
                    if(fail)throw IOException("Prepared speech failed")
                    emit(TtsStreamChunk.Completed("ok"))
                }
            }
            val fixture=fixture(tts=object:StubTts(){
                override fun prepareReply(scope:CoroutineScope)=com.eloise.app.core.provider.PreparedTtsReply(preparedProtocol){closed++}
                override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float):Flow<TtsStreamChunk> =error("Must use prepared protocol")
            })
            fixture.coordinator.submitTextTurn("Hello");runCurrent()
            assertEquals(1,used);assertEquals(1,closed)
            if(fail)fixture.assertHandled("Prepared speech failed") else assertNull(fixture.coordinator.uiState.value.errorBanner)
            assertTrue(fixture.uncaught.isEmpty())
        }
    }

    @Test fun teachingKeepsCharacterAndPresetAllowsClarificationAndRestoresNormalPreferences()=runTest {
        for(streaming in listOf(true,false)) {
            val requests=mutableListOf<ChatStreamRequest>();val spoken=mutableListOf<String>();val guided=mutableListOf<Boolean>()
            val preferences=CommunicationPreferences(noTrailingQuestions=true)
            val protocol=object:ChatProtocol {
                override fun streamChat(request:ChatStreamRequest)=flow {
                    requests+=request;emit(ChatStreamEvent.TextDelta("Let's make that clear. Do you mean you miss home?"))
                }
                override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String=error("Unused")
            }
            val f=fixture(chat=protocol,preferences={preferences},companionSetting={"Character marker"},preset={"Preset marker"},
                onLearning={_,_,_,_,_,g,_->guided+=g},tts=object:StubTts(){
                    override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=flow<TtsStreamChunk>{textChunks.collect{spoken+=it};emit(TtsStreamChunk.Completed("ok"))}
                })
            f.coordinator.updatePracticeSettings(SessionPracticeSettings(initiative=5,streamReplies=streaming,teachingMode=true))
            f.coordinator.submitTextTurn("I... home... strange.");runCurrent()
            val system=requests.single().messages.first().content
            assertTrue(system.contains(com.eloise.app.core.pipeline.TeachingMode.INSTRUCTIONS))
            assertTrue(system.contains("Character marker"));assertTrue(system.contains("Preset marker"));assertTrue(system.contains("CEFR A2"))
            assertFalse(system.contains("Conversation initiative:"));assertFalse(system.contains("NEVER ask questions"))
            assertEquals(streaming,requests.single().streaming);assertTrue(spoken.joinToString(" ").endsWith("?"))
            assertTrue(f.coordinator.uiState.value.bubbles.last().text.endsWith("?"));assertEquals(listOf(true),guided)
            f.coordinator.updatePracticeSettings(f.coordinator.uiState.value.practiceSettings.copy(teachingMode=false))
            f.coordinator.submitTextTurn("Okay");runCurrent()
            assertFalse(requests.last().messages.first().content.contains("TEACHING MODE IS ON"))
            assertTrue(requests.last().messages.first().content.contains("NEVER ask questions"))
            assertFalse(f.coordinator.uiState.value.bubbles.last().text.contains("?"))
            assertEquals(listOf(true,false),guided);assertTrue(preferences.noTrailingQuestions)
        }
    }

    @Test fun teachingChoiceIsFixedAtSendBeforeAsrOrConfigurationWait()=runTest {
        for(voice in listOf(false,true)) {
            val gate=CompletableDeferred<Unit>();val requests=mutableListOf<ChatStreamRequest>()
            val protocol=object:ChatProtocol {
                override fun streamChat(request:ChatStreamRequest)=flow{requests+=request;emit(ChatStreamEvent.TextDelta("What do you want to say?"))}
                override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String=error("Unused")
            }
            val f=fixture(chat=protocol,validate={if(!voice)gate.await()},asr=object:AsrProtocol {
                override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription{gate.await();return AsrTranscription(null,"I miss...",null)}
            })
            f.coordinator.updatePracticeSettings(SessionPracticeSettings(teachingMode=true))
            if(voice)f.coordinator.submitRecordedTurn(File("snapshot-test.wav"))else f.coordinator.submitTextTurn("I miss...")
            runCurrent();f.coordinator.updatePracticeSettings(SessionPracticeSettings(teachingMode=false));gate.complete(Unit);runCurrent()
            assertTrue(requests.single().messages.first().content.contains("TEACHING MODE IS ON"))
            assertFalse(f.coordinator.uiState.value.practiceSettings.teachingMode)
        }
    }

    @Test fun teachingNeverLeaksIntoPhoneLessonsOrNewChat()=runTest {
        for(phone in listOf(false,true)) {
            val requests=mutableListOf<ChatStreamRequest>()
            val f=fixture(teachingAllowed=!phone,chat=object:ChatProtocol {
                override fun streamChat(request:ChatStreamRequest)=flow{requests+=request;emit(ChatStreamEvent.TextDelta("Hello."))}
                override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String=error("Unused")
            })
            if(!phone)f.coordinator.startNewConversation(lessonSession=true)
            f.coordinator.updatePracticeSettings(SessionPracticeSettings(teachingMode=true))
            f.coordinator.submitTextTurn("Hello");runCurrent()
            assertFalse(requests.single().messages.first().content.contains("TEACHING MODE IS ON"))
            f.coordinator.startNewConversation();assertFalse(f.coordinator.uiState.value.practiceSettings.teachingMode)
        }
    }

    @Test fun teachingDoesNotSteerToDueVocabularyAndSpokenEvidenceIsGuided()=runTest {
        var dueReads=0;val evidence=mutableListOf<Boolean>()
        val steering=com.eloise.app.core.learning.WordSteeringEngine({dueReads++;listOf("mountain")},{true},{0.0})
        val f=fixture(steering=steering,onLearning={_,_,_,spoken,_,guided,cues->
            assertTrue(spoken);assertTrue(cues.isEmpty());evidence+=guided
        })
        f.coordinator.updatePracticeSettings(SessionPracticeSettings(teachingMode=true))
        f.coordinator.submitRecordedTurn(File("guided-evidence-test.wav"));runCurrent()
        assertEquals(0,dueReads);assertEquals(listOf(true),evidence);assertNull(f.coordinator.uiState.value.wordSteeringCandidate)
    }

    @Test fun companionSwitchSavesOldOwnerCancelsItsReplyAndLoadsIndependentSession()=runTest {
        val writes=mutableListOf<com.eloise.app.core.storage.SavedChatSession>()
        val e=com.eloise.app.core.storage.SavedChatSession(sessionId="e",bubbles=emptyList(),companionId="eloise")
        val u=com.eloise.app.core.storage.SavedChatSession(sessionId="u",bubbles=listOf(com.eloise.app.core.pipeline.ConversationBubble("u0",com.eloise.app.core.provider.ChatRole.USER,"Ursula only")),companionId="ursula")
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load()=e
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){writes+=session}
        },chat=chat{emit(ChatStreamEvent.TextDelta("Old partial reply"));awaitCancellation()})
        runCurrent();f.coordinator.submitTextTurn("Eloise only");runCurrent()
        var committed=false
        f.coordinator.switchCompanion("ursula",{u}){committed=true};runCurrent()
        assertTrue(committed);assertEquals("ursula",f.coordinator.uiState.value.companionId)
        f.coordinator.flushSession()
        assertEquals(u.bubbles,f.coordinator.uiState.value.bubbles);assertFalse(f.coordinator.uiState.value.bubbles.any{it.isStreaming})
        assertTrue(writes.any{it.companionId=="eloise" && it.bubbles.any{it.text=="Eloise only"}})
        assertTrue(writes.last().companionId=="ursula")
        f.coordinator.startNewConversation();assertEquals("ursula",f.coordinator.uiState.value.companionId)
    }

    @Test fun failedCompanionLoadKeepsStoppedOldSessionAndNeverCommitsSelection()=runTest {
        val e=com.eloise.app.core.storage.SavedChatSession(sessionId="e",bubbles=emptyList(),companionId="eloise")
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load()=e
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){}
        },chat=chat{emit(ChatStreamEvent.TextDelta("Partial"));awaitCancellation()})
        runCurrent();f.coordinator.submitTextTurn("Old input");runCurrent()
        var committed=false
        assertTrue(runCatching{f.coordinator.switchCompanion("ursula",{throw IOException("unreadable")}){committed=true}}.isFailure)
        assertFalse(committed);assertEquals("eloise",f.coordinator.uiState.value.companionId)
        assertFalse(f.coordinator.uiState.value.isUpdatingHistory);assertFalse(f.coordinator.uiState.value.bubbles.any{it.isStreaming})
        assertTrue(f.coordinator.uiState.value.bubbles.any{it.text=="Old input"})
    }

    @Test fun queuedOldRoleInputCannotStartAfterSwitchCommits()=runTest {
        var calls=0
        val e=com.eloise.app.core.storage.SavedChatSession(sessionId="e",bubbles=emptyList(),companionId="eloise")
        val f=fixture(sessionStore=object:com.eloise.app.core.storage.ChatSessionStorage {
            override suspend fun load()=e
            override suspend fun save(session:com.eloise.app.core.storage.SavedChatSession){}
        },chat=chat{calls++;emit(ChatStreamEvent.TextDelta("Must not send"))})
        runCurrent();f.coordinator.submitTextTurn("Queued Eloise input")
        f.coordinator.switchCompanion("ursula",{e.copy(sessionId="u",companionId="ursula")}){}
        runCurrent();assertEquals(0,calls);assertTrue(f.coordinator.uiState.value.bubbles.isEmpty())
    }

    @Test fun profileJoinsFreeTeachingAndPhonePromptsAndUpdatesWithoutStartingANewChat()=runTest {
        var profile=com.eloise.app.core.model.UserProfile("ProfileAlex","Profile biography","Profile interests")
        val requests=mutableListOf<ChatStreamRequest>()
        val protocol=object:ChatProtocol {
            override fun streamChat(request:ChatStreamRequest)=flow{requests+=request;emit(ChatStreamEvent.TextDelta("Hello."))}
            override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("No extra model call")
        }
        val free=fixture(chat=protocol,profile={profile},companionSetting={"Character marker"},preset={"Preset marker"})
        free.coordinator.submitTextTurn("Hello");runCurrent()
        free.coordinator.updatePracticeSettings(SessionPracticeSettings(teachingMode=true));free.coordinator.submitTextTurn("Help me explain");runCurrent()
        val phone=fixture(chat=protocol,profile={profile},teachingAllowed=false)
        phone.coordinator.submitTextTurn("Hello on the phone");runCurrent()
        assertEquals(3,requests.size)
        requests.forEach{request->
            assertEquals(1,request.messages.count{it.role==com.eloise.app.core.provider.ChatRole.SYSTEM})
            assertTrue(request.messages.first().content.contains(profile.instructions()))
            assertTrue(request.messages.first().content.contains("CEFR A2"))
            assertFalse(request.messages.drop(1).any{it.content.contains("ProfileAlex")})
        }
        assertTrue(requests[0].messages.first().content.contains("Character marker"));assertTrue(requests[0].messages.first().content.contains("Preset marker"))
        assertTrue(requests[1].messages.first().content.contains(com.eloise.app.core.pipeline.TeachingMode.INSTRUCTIONS))
        val session=free.coordinator.uiState.value.sessionId
        profile=com.eloise.app.core.model.UserProfile("ProfileRobin")
        free.coordinator.submitTextTurn("Again");runCurrent()
        assertTrue(requests.last().messages.first().content.contains("ProfileRobin"));assertFalse(requests.last().messages.first().content.contains("ProfileAlex"))
        profile=com.eloise.app.core.model.UserProfile()
        free.coordinator.submitTextTurn("Still here");runCurrent()
        assertFalse(requests.last().messages.first().content.contains("User-provided personal background"));assertEquals(session,free.coordinator.uiState.value.sessionId)
    }
    @Test fun lessonRoleplayDoesNotReadOrSendGlobalPersonalBackground()=runTest {
        val root=java.nio.file.Files.createTempDirectory("lesson-profile").toFile()
        try {
            val lesson=com.eloise.app.core.learning.GuidedLessonController(backgroundScope,{{emptySet()}},{},root,persistenceDispatcher=StandardTestDispatcher(testScheduler))
            var prompt="";var profileReads=0
            val f=fixture(lesson=lesson,profile={profileReads++;com.eloise.app.core.model.UserProfile("PrivateName")},chat=object:ChatProtocol{
                override fun streamChat(request:ChatStreamRequest)=flow{prompt=request.messages.first().content;emit(ChatStreamEvent.TextDelta("Hello."))}
                override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int)=error("Unused")
            })
            runCurrent();lesson.begin(com.eloise.app.core.learning.LessonCatalog.plans(2).first(),f.coordinator.uiState.value.sessionId)
            f.coordinator.submitTextTurn("A coffee please");runCurrent()
            assertEquals(0,profileReads);assertFalse(prompt.contains("PrivateName"));assertFalse(prompt.contains("User-provided personal background"));assertTrue(prompt.contains("CEFR A2"))
        }finally{root.deleteRecursively()}
    }

    @Test fun rejectedRecordingDoesNotCallAsrChatTtsOrWriteLearningAndDoesNotFailTheSession()=runTest {
        var asr=0;var chatCalls=0;var ttsPrepare=0;var learning=0
        val tts=object:TtsProtocol by StubTts(){override fun prepareReply(scope:CoroutineScope):com.eloise.app.core.provider.PreparedTtsReply{ttsPrepare++;return com.eloise.app.core.provider.PreparedTtsReply(this)}}
        val f=fixture(tts=tts,asr=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription{asr++;error("Rejected audio must not upload")}},
            chat=chat{chatCalls++;emit(ChatStreamEvent.TextDelta("Hello."))},onLearning={_,_,_,_,_,_,_->learning++},
            prepareAudio={throw com.eloise.app.core.audio.IgnoredSpeechException("Not the owner")})
        val original=f.coordinator.uiState.value.bubbles
        f.coordinator.submitRecordedTurn(File("other.wav"));runCurrent()
        assertEquals(0,asr);assertEquals(0,chatCalls);assertEquals(0,ttsPrepare);assertEquals(0,learning)
        assertEquals(original,f.coordinator.uiState.value.bubbles);assertNull(f.coordinator.uiState.value.errorBanner)
        assertEquals(1L,f.coordinator.uiState.value.discardedRecordingRevision);assertEquals("Not the owner",f.coordinator.uiState.value.inputNotice)
        f.coordinator.submitTextTurn("Hello");runCurrent();assertEquals(1,chatCalls);assertNull(f.coordinator.uiState.value.inputNotice)
    }
    @Test fun recognitionUsesCleanTemporaryAudioButScoringAndReplayKeepOriginalAndTempIsClosed()=runTest {
        val original=java.nio.file.Files.createTempFile("original-recording",".wav").toFile()
        val cleaned=java.nio.file.Files.createTempFile("cleaned-recording",".wav").toFile()
        var recognized:File?=null;var scored:File?=null
        try {
            val f=fixture(prepareAudio={assertEquals(original,it);com.eloise.app.core.audio.RecognitionAudio(cleaned,true)},
                asr=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription{recognized=audioWavFile;assertTrue(audioWavFile.exists());return AsrTranscription(null,"Hello",null)}},
                assess={wav,_->scored=wav;PronunciationAssessmentResult.Unavailable("fixture")})
            f.coordinator.submitRecordedTurn(original);runCurrent()
            assertEquals(cleaned,recognized);assertEquals(original,scored);assertFalse(cleaned.exists());assertTrue(original.exists())
            assertEquals(original.path,f.coordinator.uiState.value.bubbles.first{it.role==com.eloise.app.core.provider.ChatRole.USER}.localUserAudioPath)
        }finally{original.delete();cleaned.delete()}
    }

    @Test fun realtimeChatKeepsListeningAfterAnIgnoredSpeakerWithoutAnyAsrOrReply()=runTest {
        var calls=0;var starts=0
        val f=fixture(prepareAudio={throw com.eloise.app.core.audio.IgnoredSpeechException("Other voice")},
            chat=chat{calls++;emit(ChatStreamEvent.TextDelta("Must not reply"))})
        val mic=object:com.eloise.app.core.audio.VoiceInputRecorder {
            override val isRecording=kotlinx.coroutines.flow.MutableStateFlow(false)
            override val captureError=kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
            override suspend fun startRecording(sessionId:String,turnHintId:String,onAudio:(FloatArray)->Unit):Result<File> {
                starts++;isRecording.value=true
                if(starts>1)kotlinx.coroutines.awaitCancellation()
                onAudio(FloatArray(8000){.2f});onAudio(FloatArray(32000))
                return Result.success(File("ignored-recording.wav"))
            }
            override suspend fun stopRecording():Result<com.eloise.app.core.audio.RecordedUtterance>{isRecording.value=false;return Result.success(com.eloise.app.core.audio.RecordedUtterance(File("ignored-recording.wav"),2500,80000))}
            override suspend fun cancelRecording(){isRecording.value=false}
        }
        val realtime=com.eloise.app.core.pipeline.RealtimeChatController(backgroundScope,mic,f.coordinator,com.eloise.app.core.audio.StreamingVoicePlayer(f.queue),{}, {true})
        realtime.start()
        // Detector construction and cleanup use the real IO dispatcher; let those
        // boundaries complete while advancing the virtual endpoint timers.
        repeat(100) {
            if(starts<2) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default){kotlinx.coroutines.delay(10)}
                advanceTimeBy(200);runCurrent()
            }
        }
        assertTrue(starts>=2);assertTrue(realtime.state.value.active);assertNull(realtime.state.value.error);assertEquals(0,calls)
        assertEquals(1L,f.coordinator.uiState.value.discardedRecordingRevision)
        realtime.stopAndJoin();assertFalse(realtime.state.value.active)
    }

    @Test fun observedLocalAudioUsesFirstFrameCallbackAndKeepsOldPlaybackBoundary()=runTest {
        val f=fixture();runCurrent();var frames=0;var owner:Long?=null
        val job=launch{f.coordinator.playObservedLocalAudio("observed.wav",{true},{owner=it},{frames++})}
        runCurrent();job.join();assertNotNull(owner);assertEquals(1,frames);assertEquals(1,f.player.observed)
        val old=launch{f.coordinator.playLocalAudio("old.wav")};runCurrent();old.join()
        assertEquals(1,f.player.observed);assertEquals(listOf("observed.wav","old.wav"),f.player.files)
    }
    @Test fun observedStartDoesNotPretendToBeAFrameAndStalePlaybackIsIgnored()=runTest {
        val f=fixture();runCurrent();f.player.emitFrame=false;var frames=0;var starts=0
        val job=launch{f.coordinator.playObservedLocalAudio("silent.wav",{true},{starts++},{frames++})}
        runCurrent();job.join();assertEquals(1,starts);assertEquals(0,frames)
        val stale=launch{f.coordinator.playObservedLocalAudio("stale.wav",{false},{starts++},{frames++})}
        runCurrent();stale.join();assertEquals(listOf("silent.wav"),f.player.files);assertEquals(1,starts)
    }

    private fun TestScope.fixture(
        chat: ChatProtocol = chat { emit(ChatStreamEvent.TextDelta("Hello again.")) },
        tts: TtsProtocol = StubTts(),
        speed: () -> Float = { 1f },
        companionName: () -> String = { "Eloise" },
        companionSetting: () -> String = { "" },
        preset: () -> String = { "" },
        profile: () -> com.eloise.app.core.model.UserProfile = {com.eloise.app.core.model.UserProfile()},
        prepareAudio:suspend(File)->com.eloise.app.core.audio.RecognitionAudio={com.eloise.app.core.audio.RecognitionAudio(it)},
        preferences: () -> CommunicationPreferences = { CommunicationPreferences() },
        voice: () -> String = { "test-voice" },
        validate: suspend () -> Unit = {},
        assess: suspend (File, String) -> PronunciationAssessmentResult = { _, _ -> PronunciationAssessmentResult.Unavailable("Test") },
        onLearning:suspend(String,String,String,Boolean,Boolean,Boolean,Map<String,String>)->Unit={_,_,_,_,_,_,_->},
        lesson:com.eloise.app.core.learning.GuidedLessonController?=null,
        steering:com.eloise.app.core.learning.WordSteeringEngine?=null,
        memory:suspend()->com.eloise.app.core.learning.MemoryContext={com.eloise.app.core.learning.MemoryContext()},
        sessionStore:com.eloise.app.core.storage.ChatSessionStorage?=null,
        history:com.eloise.app.core.storage.ChatHistoryRepository?=null,
        teachingAllowed:Boolean=true,
        asr: AsrProtocol = object : AsrProtocol {
            override suspend fun transcribeWavFile(audioWavFile: File) =
                AsrTranscription(null, "Hello", null)
        }
    ): Fixture {
        val uncaught = mutableListOf<Throwable>()
        val queue = BoundedAudioQueue()
        val player = FakePlayback()
        val scope = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.SupervisorJob(backgroundScope.coroutineContext[kotlinx.coroutines.Job]) +
            CoroutineExceptionHandler { _, error -> uncaught += error })
        val coordinator = VoiceConversationCoordinator(
            appScope = scope,
            sessionStore=sessionStore,
            chatHistory=history,
            teachingModeAllowed=teachingAllowed,
            chatProtocol = chat,
            asrProtocol = asr,
            ttsProtocol = tts,
            audioQueue = queue,
            voicePlayer = player,
            telemetryTracker = TurnTelemetryTracker(object : MonotonicClock {
                override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            }),
            modelProvider = { "test-model" },
            voiceIdProvider = voice,
            speedProvider = speed,
            companionNameProvider = companionName,
            companionSettingProvider = companionSetting,
            conversationPresetProvider = preset,
            userProfileProvider = profile,
            prepareRecognitionAudio = prepareAudio,
            preferencesProvider = preferences,
            validateConfiguration = validate,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            assessPronunciation = assess,
            onLearningUtterance = onLearning,
            memoryProvider=memory,
            wordSteering=steering,
            lessonGuidance={lesson?.guidance(it)},
            onLessonTurn={s,id,text,spoken,assisted,path->lesson?.accept(s,id,text,spoken,assisted,path)},
            onLessonReply={id,text,issue->lesson?.replyFinished(id,text,issue)}
        )
        return Fixture(coordinator, player, queue, uncaught, scope)
    }

    private data class Fixture(
        val coordinator: VoiceConversationCoordinator,
        val player: FakePlayback,
        val queue: BoundedAudioQueue,
        val uncaught: List<Throwable>,
        val scope: CoroutineScope
    ) {
        fun assertHandled(message: String) {
            assertEquals(message, coordinator.uiState.value.errorBanner)
            assertNull(coordinator.uiState.value.activeStatusText)
            assertFalse(coordinator.uiState.value.bubbles.any { it.isStreaming })
            assertTrue("Unexpected uncaught exceptions: $uncaught", uncaught.isEmpty())
        }
    }

    private class FakePlayback : VoicePlayback {
        val files=mutableListOf<String>()
        var starts = 0
        var interrupts = 0
        var observed=0
        var emitFrame=true
        override fun playLocalWavFileObserved(wavFile:File,generationId:Long,stillCurrent:()->Boolean,onFirstFrame:()->Unit){
            if(stillCurrent()){observed++;files+=wavFile.path;if(emitFrame)onFirstFrame()}
        }
        override fun startPlaybackLoop(generationId: Long, onFirstAudioFramePlayed: () -> Unit) { starts++ }
        override fun interruptAsync() { interrupts++ }
        override fun playLocalWavFile(wavFile: File, generationId: Long) {files+=wavFile.path}
    }

    private open class StubTts : TtsProtocol {
        override fun streamDialoguePcm(textChunks: Flow<String>, voiceId: String, speed: Float) =
            flow<TtsStreamChunk> {
                textChunks.collect { }
                emit(TtsStreamChunk.Completed("ok"))
            }
        override suspend fun synthesizeCachedWav(text: String, voiceId: String, speed: Float): File =
            error("Unexpected HTTP fallback")
    }

    private fun chat(block: suspend kotlinx.coroutines.flow.FlowCollector<ChatStreamEvent>.() -> Unit) =
        object : ChatProtocol {
            override fun streamChat(request: ChatStreamRequest) = flow(block)
            override suspend fun completeJson(model: String, systemPrompt: String, userPrompt: String,
                temperature: Double, maxTokens: Int): String = error("Unused")
        }
}
