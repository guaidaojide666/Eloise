package com.eloise.app.core

import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.pipeline.LiveSessionUiState
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.ChatSessionStore
import com.eloise.app.core.storage.SavedChatSession
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatSessionStoreTest {
    @Test fun textAudioBothScoreKindsAndPracticeSettingsRoundTripWithoutActiveOperations() = runTest {
        val root=Files.createTempDirectory("chat-roundtrip").toFile()
        try {
            val recordings=File(root,"recordings").apply{mkdir()}
            val audio=File(recordings,"voice.wav").apply{writeBytes(byteArrayOf(1,2))}
            val store=ChatSessionStore(File(root,"session"),listOf(recordings),StandardTestDispatcher(testScheduler))
            assertNull(store.load())
            val scored=PronunciationAssessmentResult.Scored(83,wordScores=listOf(WordPronunciationScore("Hello",83)),diagnoses=emptyList())
            val original=SavedChatSession(sessionId="same-session",bubbles=listOf(
                ConversationBubble("u1",ChatRole.USER,"Hello",localUserAudioPath=audio.path,pronunciation=scored,
                    pronunciationReference="Hello",assistedRead=true),
                ConversationBubble("a1",ChatRole.ASSISTANT,"An unfinished reply",isStreaming=true),
                ConversationBubble("u2",ChatRole.USER,"Again",isAssessingPronunciation=true,
                    pronunciation=PronunciationAssessmentResult.Unavailable("Not enough speech"))
            ),practiceSettings=SessionPracticeSettings(-4,true))
            store.save(original)
            val fresh=ChatSessionStore(File(root,"session"),listOf(recordings),StandardTestDispatcher(testScheduler)).load()!!
            assertEquals(original.sessionId,fresh.sessionId);assertEquals(original.practiceSettings,fresh.practiceSettings)
            assertEquals(original.bubbles[0].copy(localUserAudioPath=audio.canonicalPath),fresh.bubbles[0])
            assertTrue(fresh.bubbles[1].replyInterrupted);assertFalse(fresh.bubbles[1].isStreaming)
            assertFalse(fresh.bubbles[2].isAssessingPronunciation)
            assertEquals(original.bubbles[2].pronunciation,fresh.bubbles[2].pronunciation)
            assertTrue(File(root,"session").listFiles()!!.none{it.extension=="pending"})
        }finally{root.deleteRecursively()}
    }
    @Test fun missingForeignAndEscapedAudioPathsAreRemovedWithoutDiscardingTextOrScores() = runTest {
        val root=Files.createTempDirectory("chat-paths").toFile()
        try {
            val recordings=File(root,"recordings").apply{mkdir()}
            val other=File(root,"other.wav").apply{writeText("other")}
            val adjacent=File(root,"recordings-elsewhere").apply{mkdir()}
            val foreign=File(adjacent,"other.wav").apply{writeText("other")}
            val paths=listOf(other.path,File(recordings,"missing.wav").path,File(recordings,"../other.wav").path,foreign.path)
            val store=ChatSessionStore(File(root,"session"),listOf(recordings),StandardTestDispatcher(testScheduler))
            store.save(SavedChatSession(sessionId="paths",bubbles=paths.mapIndexed{i,p->
                ConversationBubble("$i",ChatRole.USER,"Keep $i",localUserAudioPath=p,
                    pronunciation=PronunciationAssessmentResult.Unavailable("Preserved"))}))
            val restored=store.load()!!
            assertEquals(4,restored.bubbles.size)
            assertTrue(restored.bubbles.all{it.localUserAudioPath==null && it.pronunciation!=null && it.text.startsWith("Keep")})
        }finally{root.deleteRecursively()}
    }
    @Test fun malformedOrFutureVersionIsNeverSilentlyReplacedDuringRead() = runTest {
        val root=Files.createTempDirectory("chat-corrupt").toFile()
        try {
            val store=ChatSessionStore(root,emptyList(),StandardTestDispatcher(testScheduler))
            for(content in listOf("{broken", "{\"version\":9,\"sessionId\":\"future\",\"bubbles\":[]}")) {
                val file=File(root,"current.json").apply{writeText(content)}
                try{store.load();fail("Invalid session accepted")}catch(_:IllegalArgumentException){}
                assertEquals(content,file.readText())
            }
        }finally{root.deleteRecursively()}
    }
    @Test fun invalidReplacementPreservesLastCheckpointAndNewSessionReplacesAllOldMessages() = runTest {
        val root=Files.createTempDirectory("chat-atomic").toFile()
        try {
            val store=ChatSessionStore(root,emptyList(),StandardTestDispatcher(testScheduler))
            val saved=SavedChatSession(sessionId="old",bubbles=listOf(ConversationBubble("u",ChatRole.USER,"Old")))
            store.save(saved);val before=File(root,"current.json").readBytes()
            for(invalid in listOf(saved.copy(version=2),saved.copy(bubbles=saved.bubbles+saved.bubbles),
                saved.copy(bubbles=listOf(ConversationBubble("sys",ChatRole.SYSTEM,"Forbidden"))))) {
                try{store.save(invalid);fail("Invalid replacement accepted")}catch(_:IllegalArgumentException){}
                assertArrayEquals(before,File(root,"current.json").readBytes())
            }
            store.save(SavedChatSession.capture(LiveSessionUiState(sessionId="new")))
            assertEquals("new",store.load()!!.sessionId)
            assertFalse(File(root,"current.json").readText().contains("Old"))
        }finally{root.deleteRecursively()}
    }
    @Test fun lessonSnapshotContainsNoLessonDialogueAndTransientUiIsNotPartOfTheFile() {
        val state=LiveSessionUiState(sessionId="lesson",isLessonSession=true,
            bubbles=listOf(ConversationBubble("lesson-u",ChatRole.USER,"Private lesson dialogue")),
            activeStatusText="Busy",errorBanner="Transient error",memoryNotice="Private memory",wordSteeringCandidate="cue")
        val snapshot=SavedChatSession.capture(state)
        assertTrue(snapshot.bubbles.isEmpty());assertEquals(SessionPracticeSettings(),snapshot.practiceSettings)
        val json=EloiseJson.instance.encodeToString(snapshot)
        for(text in listOf("Private lesson","Busy","Transient error","Private memory","cue","userActivityRevision"))assertFalse(json.contains(text))
    }
    @Test fun longSessionRetainsEveryMessageAndIdentifierInOrder() = runTest {
        val root=Files.createTempDirectory("chat-long").toFile()
        try {
            val store=ChatSessionStore(root,emptyList(),StandardTestDispatcher(testScheduler))
            val messages=(0 until 2000).map{ConversationBubble("m$it",if(it%2==0)ChatRole.USER else ChatRole.ASSISTANT,"Message $it")}
            store.save(SavedChatSession(sessionId="long",bubbles=messages))
            assertEquals(messages,store.load()!!.bubbles)
        }finally{root.deleteRecursively()}
    }
}
