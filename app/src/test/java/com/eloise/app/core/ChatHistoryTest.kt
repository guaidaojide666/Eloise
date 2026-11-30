package com.eloise.app.core

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.*
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatHistoryTest {
    @get:Rule val temp=TemporaryFolder()
    private class Fixture(val root:File) {
        val recordings=File(root,"utterance_recordings").apply{mkdirs()}
        val audio=File(recordings,"voice.wav").apply{writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(3200),PcmAudioFormat.MIC_RECORD_PCM_16K))}
        val directory=File(root,"history")
        fun repo(max:Int=100,total:Long=128L*1024*1024)=ChatHistoryRepository(directory,listOf(recordings),now={12345},maxEntries=max,maxTotalBytes=total)
        val repo=repo()
        fun session(id:String="one",text:String="A conversation about hiking")=SavedChatSession(sessionId=id,practiceSettings=SessionPracticeSettings(3,true),bubbles=listOf(
            ConversationBubble("u",ChatRole.USER,text,localUserAudioPath=audio.path,pronunciationReference=text,
                pronunciation=PronunciationAssessmentResult.Scored(84,wordScores=listOf(WordPronunciationScore("hiking",84)),diagnoses=emptyList())),
            ConversationBubble("a",ChatRole.ASSISTANT,"A partial reply",isStreaming=true)))
    }
    private fun fixture()=Fixture(temp.newFolder())
    @Test fun explicitManualSaveCanRestoreADeletedCheckpointWhileAutomaticSavingCannot()=runBlocking {
        val f=fixture();val id=f.repo.archive(f.session())!!
        f.repo.delete(id);assertNull(f.repo.archive(f.session()))
        assertEquals(id,f.repo.archive(f.session(),restoreDeleted=true))
        assertFalse(File(f.directory,"$id.deleted").exists())
        assertEquals(id,f.repo().list().single().id);assertEquals("one",f.repo().load(id).sessionId)
    }
    @Test fun archiveRoundTripKeepsAudioFeedbackSettingsAndDeduplicatesIdenticalCheckpoints()=runBlocking {
        val f=fixture();assertNull(f.repo.archive(SavedChatSession(sessionId="empty",bubbles=emptyList())))
        val source=f.session();val id=f.repo.archive(source)!!
        assertEquals(id,f.repo.archive(source));assertEquals(1,f.repo.list().size)
        val entry=f.repo.list().single();assertEquals("A conversation about hiking",entry.title);assertEquals(2,entry.messageCount)
        val restored=f.repo.load(id)
        assertEquals(source.sessionId,restored.sessionId);assertEquals(source.practiceSettings,restored.practiceSettings)
        assertEquals(source.bubbles.first().pronunciation,restored.bubbles.first().pronunciation)
        assertArrayEquals(f.audio.readBytes(),File(restored.bubbles.first().localUserAudioPath!!).readBytes())
        assertFalse(restored.bubbles.last().isStreaming);assertTrue(restored.bubbles.last().replyInterrupted)
    }
    @Test fun renameChangesOnlyTitleAndSurvivesNewRepositoryInstance()=runBlocking {
        val f=fixture();val id=f.repo.archive(f.session())!!;val before=f.repo.load(id)
        f.repo.rename(id,"  周末旅行  ")
        val opened=f.repo();assertEquals("周末旅行",opened.list().single().title)
        assertEquals(before,opened.load(id));assertEquals(12345L,opened.list().single().savedAt)
        assertEquals(id,opened.archive(f.session()));assertEquals("周末旅行",opened.list().single().title)
        assertTrue(runCatching{opened.rename(id," ")}.isFailure);assertTrue(runCatching{opened.rename(id,"x".repeat(81))}.isFailure)
    }
    @Test fun deleteDoesNotTouchCurrentOrRecordingAndIdenticalAutomaticSaveCannotResurrectIt()=runBlocking {
        val f=fixture();val current=ChatSessionStore(File(f.root,"current"),listOf(f.recordings));current.save(f.session())
        val before=File(f.root,"current/current.json").readBytes();val id=f.repo.archive(f.session())!!
        f.repo.delete(id);val fresh=f.repo()
        assertTrue(fresh.list().isEmpty());assertNull(fresh.archive(f.session()));assertTrue(fresh.list().isEmpty())
        assertTrue(File(f.directory,"$id.deleted").isFile);assertFalse(File(f.directory,"$id.json").exists())
        assertArrayEquals(before,File(f.root,"current/current.json").readBytes());assertTrue(f.audio.isFile)
        assertNotNull(fresh.archive(f.session(text="An updated conversation")));assertEquals(1,fresh.list().size)
    }
    @Test fun corruptedEntryIsVisibleButCannotOpenAndIsNeverSilentlyOverwritten()=runBlocking {
        val f=fixture();val id=f.repo.archive(f.session())!!;val file=File(f.directory,"$id.json");file.writeText("{broken")
        val entries=f.repo.list();assertTrue(entries.single().unavailable);assertEquals(id,entries.single().id)
        assertTrue(runCatching{f.repo.load(id)}.isFailure)
        assertTrue(runCatching{f.repo.archive(f.session())}.isFailure);assertEquals("{broken",file.readText())
        f.repo.delete(id);assertTrue(f.repo.list().isEmpty())
        // Deleting a corrupt file must not prohibit saving the still-valid current conversation.
        assertEquals(id,f.repo.archive(f.session()));assertFalse(f.repo.list().single().unavailable)
    }
    @Test fun checksumOrVersionTamperingDoesNotDiscardOtherValidEntries()=runBlocking {
        val f=fixture();val first=f.repo.archive(f.session())!!;val second=f.repo.archive(f.session("two","Another topic"))!!
        val file=File(f.directory,"$first.json");val original=file.readText()
        file.writeText(original.replace("A partial reply","Tampered reply"))
        assertTrue(f.repo.list().first{it.id==first}.unavailable);assertFalse(f.repo.list().first{it.id==second}.unavailable)
        file.writeText(original.replace("\"version\":1","\"version\":9"));assertTrue(runCatching{f.repo.load(first)}.isFailure)
        assertEquals("two",f.repo.load(second).sessionId)
    }
    @Test fun countAndByteLimitsKeepExistingEntriesAndAllowDuplicatesAtTheLimit()=runBlocking {
        val f=fixture();val repo=f.repo(max=1);val id=repo.archive(f.session())!!
        assertEquals(id,repo.archive(f.session()))
        assertTrue(runCatching{repo.archive(f.session("other"))}.isFailure);assertEquals(1,repo.list().size)
        val tiny=Fixture(temp.newFolder());assertTrue(runCatching{tiny.repo(total=10).archive(tiny.session())}.isFailure)
        assertTrue(tiny.repo.list().isEmpty())
        val oversized=f.session().copy(bubbles=(0 until 340).map{ConversationBubble("large$it",ChatRole.USER,"x".repeat(100_000))})
        val fresh=Fixture(temp.newFolder())
        assertTrue(runCatching{fresh.repo.archive(oversized)}.isFailure)
        assertTrue(fresh.repo.list().isEmpty())
    }
    @Test fun invalidIdentifiersCannotReadRenameOrDeleteOutsideHistory()=runBlocking {
        val f=fixture();val keep=File(f.root,"keep.json").apply{writeText("keep")}
        for(id in listOf("../keep","/absolute","a".repeat(63),"A".repeat(64),"a/"+"b".repeat(64))){
            assertTrue(runCatching{f.repo.load(id)}.isFailure);assertTrue(runCatching{f.repo.rename(id,"bad")}.isFailure)
            assertTrue(runCatching{f.repo.delete(id)}.isFailure)
        }
        assertEquals("keep",keep.readText())
    }
    @Test fun abandonedPendingAndCommittedDeletionRecoverWithoutRemovingValidRecords()=runBlocking {
        val f=fixture();val id=f.repo.archive(f.session())!!
        val pending=File(f.directory,".pending-interrupted.tmp").apply{writeText("partial")}
        assertEquals(1,f.repo().list().size);assertFalse(pending.exists())
        File(f.directory,"$id.deleted").writeBytes(ByteArray(0))
        assertTrue(f.repo().list().isEmpty());assertFalse(File(f.directory,"$id.json").exists())
        assertTrue(f.audio.exists())
    }
    @Test fun missingAndForeignAudioKeepTextAndScoresWithoutRestoringBusyFlags()=runBlocking {
        val f=fixture();val source=f.session();f.audio.delete()
        val foreign=File(f.root,"foreign.wav").apply{writeText("not an owned recording")}
        val session=source.copy(bubbles=source.bubbles+source.bubbles.first().copy(id="foreign",localUserAudioPath=foreign.path,isAssessingPronunciation=true))
        val restored=f.repo.load(f.repo.archive(session)!!)
        assertTrue(restored.bubbles.filter{it.role==ChatRole.USER}.all{it.localUserAudioPath==null && it.audioUnavailable && it.pronunciation!=null})
        assertTrue(restored.bubbles.none{it.isStreaming || it.isAssessingPronunciation})
        assertEquals(session.bubbles.map{it.text},restored.bubbles.map{it.text})
    }
    @Test fun concurrentIdenticalSavesAndLongSessionRetainAllMessagesExactlyOnce()=runBlocking {
        val f=fixture();val messages=(0 until 2000).map{ConversationBubble("m$it",if(it%2==0)ChatRole.USER else ChatRole.ASSISTANT,"Message $it")}
        val session=SavedChatSession(sessionId="long",bubbles=messages)
        val ids=coroutineScope{(0 until 8).map{async{f.repo.archive(session)}}.awaitAll()}
        assertEquals(1,ids.toSet().size);assertEquals(1,f.repo.list().size)
        assertEquals(messages,f.repo.load(ids.first()!!).bubbles)
    }
}
