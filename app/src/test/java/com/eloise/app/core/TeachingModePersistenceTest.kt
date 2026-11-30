package com.eloise.app.core

import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.storage.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TeachingModePersistenceTest {
    @get:Rule val temp=TemporaryFolder()
    @Test fun legacyPayloadIsUnchangedAndTeachingDefaultsOff() {
        val legacy="""{"initiative":-3,"listeningMode":true}"""
        val original=EloiseJson.instance.decodeFromString<SessionPracticeSettings>(legacy)
        assertFalse(original.teachingMode);assertEquals(legacy,EloiseJson.instance.encodeToString(original))
        val teaching=original.copy(teachingMode=true)
        assertEquals(teaching,EloiseJson.instance.decodeFromString<SessionPracticeSettings>(EloiseJson.instance.encodeToString(teaching)))
    }
    @Test fun teachingSurvivesCurrentSessionHistoryAndBothBackupFormats():Unit=runBlocking {
        val root=temp.newFolder();val audioRoots=listOf(root.resolve("utterance_recordings"))
        val session=SavedChatSession(sessionId="teaching",bubbles=listOf(ConversationBubble("user",ChatRole.USER,"I want to explain this.")),
            practiceSettings=SessionPracticeSettings(teachingMode=true,streamReplies=false))
        val store=ChatSessionStore(root.resolve("current"),audioRoots);store.save(session)
        assertTrue(store.load()!!.practiceSettings.teachingMode)
        val history=ChatHistoryRepository(root.resolve("history"),audioRoots);val id=history.archive(session)!!
        assertTrue(history.load(id).practiceSettings.teachingMode)
        val chat=ChatBackupRepository(root,root.resolve("cache"));val bytes=ByteArrayOutputStream().also{chat.export(session,it)}.toByteArray()
        chat.prepare(bytes.inputStream()).use{assertTrue(it.payload.session.practiceSettings.teachingMode)}
        val all=ChatHistoryBackupRepository(history,chat,root,root.resolve("history-cache"))
        val zip=ByteArrayOutputStream().also{all.export(it)}.toByteArray()
        val target=temp.newFolder();val otherHistory=ChatHistoryRepository(target.resolve("history"),listOf(target.resolve("utterance_recordings")))
        val other=ChatHistoryBackupRepository(otherHistory,ChatBackupRepository(target,target.resolve("cache")),target,target.resolve("history-cache"))
        other.prepare(zip.inputStream()).use{other.restore(it)}
        assertTrue(otherHistory.load(otherHistory.list().single().id).practiceSettings.teachingMode)
    }
}
