package com.eloise.app.core

import com.eloise.app.core.learning.CompanionMemory
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.storage.*
import com.eloise.app.core.call.*
import com.eloise.app.core.serialization.EloiseJson
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CompanionSpacesTest {
    @get:Rule val temp=TemporaryFolder()
    private fun session(owner:String?=null)=SavedChatSession(sessionId=UUID.randomUUID().toString(),
        bubbles=listOf(ConversationBubble("u",ChatRole.USER,"A private conversation")),companionId=owner)
    @Test fun legacyOwnerIsDurableAndRoleDirectoriesCannotEscapeRoot():Unit=runBlocking {
        val root=temp.newFolder();val first=CompanionSpaces(root);first.initialize("ursula")
        assertEquals(root.resolve("chat_session"),first.directory("ursula","chat_session"))
        first.select("eloise");assertNotEquals(first.directory("eloise","chat_session"),first.directory("ursula","chat_session"))
        assertTrue(first.directory("../../elsewhere","chat_session").canonicalPath.startsWith(root.canonicalPath+java.io.File.separator))
        val restarted=CompanionSpaces(root);restarted.initialize("eloise");assertEquals("ursula",restarted.legacyOwner)
    }
    @Test fun sessionWritesUseSnapshotOwnerEvenAfterSelectionChangesAndLegacyBytesStayCompatible():Unit=runBlocking {
        val root=temp.newFolder();val old=session();ChatSessionStore(root.resolve("chat_session"),emptyList()).save(old)
        val raw=root.resolve("chat_session/current.json").readBytes()
        val spaces=CompanionSpaces(root);spaces.initialize("eloise");val storage=CompanionChatStorage(spaces,emptyList())
        val eloise=storage.load()!!;assertEquals(old.copy(companionId="eloise"),eloise)
        spaces.select("ursula");assertTrue(storage.load()!!.bubbles.isEmpty())
        storage.save(eloise);assertArrayEquals(raw,root.resolve("chat_session/current.json").readBytes())
        val ursula=session("ursula");storage.save(ursula)
        assertEquals(ursula,storage.load());spaces.select("eloise");assertEquals(eloise,storage.load())
    }
    @Test fun historiesAndDeletedMarkersStaySeparateAndWrongOwnerImportsFail():Unit=runBlocking {
        val root=temp.newFolder();val spaces=CompanionSpaces(root);spaces.initialize("eloise")
        fun history(id:String)=ChatHistoryRepository(spaces.directory(id,"chat_history"),emptyList(),companionId=id)
        val e=history("eloise");val u=history("ursula");val s=session("eloise")
        val id=e.archive(s)!!;assertTrue(u.list().isEmpty());assertEquals(s,e.load(id))
        assertTrue(runCatching{u.archive(s)}.isFailure)
        val legacyId=com.eloise.app.core.serialization.Hashing.sha256Hex(EloiseJson.instance.encodeToString(s.copy(companionId=null)))
        assertEquals(legacyId,id);e.delete(id);assertNull(e.archive(s))
        assertNotNull(u.archive(s.copy(companionId="ursula")))
    }
    @Test fun callsCarryOwnerAcrossBackupAndCrossRoleRestoreIsRejected():Unit=runBlocking {
        val root=temp.newFolder();val e=CallReportStore(root.resolve("e"),"eloise");val u=CallReportStore(root.resolve("u"),"ursula")
        val report=CallReport(UUID.randomUUID().toString(),1,100,"end",listOf(CallLine("u",ChatRole.USER,"Hello")))
        e.save(report);assertTrue(u.snapshot().isEmpty());assertEquals("eloise",e.snapshot().single().companionId)
        val exporter=CallBackupRepository(e,root,root.resolve("export"))
        val data=ByteArrayOutputStream().also{exporter.export(it)}.toByteArray()
        val importer=CallBackupRepository(u,root,root.resolve("import"))
        importer.prepare(data.inputStream()).use{assertTrue(runCatching{importer.restore(it)}.isFailure)}
        assertTrue(u.snapshot().isEmpty());assertEquals(1,e.snapshot().size)
    }
    @Test fun memoryNamespacesPreserveOwnerAndLegacyHasOneOwnerOnly() {
        val e=CompanionMemory.id("eloise","same-original-id");val u=CompanionMemory.id("ursula","same-original-id")
        assertNotEquals(e,u);assertTrue(CompanionMemory.tagged(e))
        assertTrue(CompanionMemory.belongs(e,"eloise","ursula"));assertFalse(CompanionMemory.belongs(e,"ursula","ursula"))
        assertTrue(CompanionMemory.belongs("old-memory","ursula","ursula"));assertFalse(CompanionMemory.belongs("old-memory","eloise","ursula"))
    }
}
