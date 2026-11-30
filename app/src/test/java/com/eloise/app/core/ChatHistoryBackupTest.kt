package com.eloise.app.core

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.learning.SessionPracticeSettings
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.*
import com.eloise.app.core.storage.*
import java.io.*
import java.util.zip.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatHistoryBackupTest {
    @get:Rule val temp=TemporaryFolder()
    private class Fixture(val root:File,val max:Int=100) {
        val recordings=File(root,"utterance_recordings").apply{mkdirs()}
        val audio=File(recordings,"voice.wav").apply{writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(3200){(it%80).toByte()},PcmAudioFormat.MIC_RECORD_PCM_16K))}
        val directory=File(root,"history")
        fun history()=ChatHistoryRepository(directory,listOf(recordings),now={12345},maxEntries=max)
        val history=history()
        val chats=ChatBackupRepository(root,File(root,"single_cache"))
        val cache=File(root,"history_cache")
        val backups=ChatHistoryBackupRepository(history,chats,root,cache)
        val current=ChatSessionStore(File(root,"current"),listOf(recordings))
        fun session(id:String="a")=SavedChatSession(sessionId=id,practiceSettings=SessionPracticeSettings(-2,true),bubbles=listOf(
            ConversationBubble("u",ChatRole.USER,"A conversation $id",localUserAudioPath=audio.path,assistedRead=true,pronunciationReference="A conversation",
                pronunciation=PronunciationAssessmentResult.Scored(85,wordScores=listOf(WordPronunciationScore("conversation",85)),diagnoses=emptyList())),
            ConversationBubble("a",ChatRole.ASSISTANT,"A partial reply",isStreaming=true)))
        suspend fun seed(){for(id in listOf("a","b")){val key=history.archive(session(id))!!;history.rename(key,"Title $id")}}
        suspend fun bytes()=ByteArrayOutputStream().also{backups.export(it)}.toByteArray()
        fun imports()=File(recordings,"history_imports").listFiles().orEmpty()
    }
    private fun fixture(max:Int=100)=Fixture(temp.newFolder(),max)
    private fun unzip(bytes:ByteArray)=linkedMapOf<String,ByteArray>().also{entries->ZipInputStream(bytes.inputStream()).use{zip->while(true){val e=zip.nextEntry ?: break;entries[e.name]=zip.readBytes()}}}
    private fun zip(entries:Map<String,ByteArray>)=ByteArrayOutputStream().also{out->ZipOutputStream(out).use{zip->entries.forEach{(n,b)->zip.putNextEntry(ZipEntry(n));zip.write(b);zip.closeEntry()}}}.toByteArray()
    private fun mutate(bytes:ByteArray,change:(HistoryBackupEnvelope)->HistoryBackupEnvelope):ByteArray {
        val entries=unzip(bytes)
        val changed=change(EloiseJson.instance.decodeFromString<HistoryBackupEnvelope>(entries.getValue("manifest.json").toString(Charsets.UTF_8)))
        entries["manifest.json"]=EloiseJson.instance.encodeToString(changed.copy(payloadSha256=Hashing.sha256Hex(EloiseJson.instance.encodeToString(changed.payload)))).toByteArray()
        return zip(entries)
    }
    @Test fun multipleSnapshotsShareAudioAndMergePreservesCurrentMetadataScoreAndSettingsAcrossRestart()=runBlocking {
        val source=fixture();source.seed();val bytes=source.bytes();assertEquals(2,unzip(bytes).size)
        val manifest=unzip(bytes).getValue("manifest.json").toString(Charsets.UTF_8)
        for(value in listOf(source.root.absolutePath.replace("\\","\\\\"),"baseUrl","credentialAlias","characterSetting"))assertFalse(manifest.contains(value))
        val target=fixture();target.current.save(target.session("current"));val current=File(target.root,"current/current.json").readBytes()
        val keep=target.history.archive(target.session("keep"))!!
        target.backups.prepare(bytes.inputStream()).use{preview->
            assertEquals(2,preview.conversationCount);assertEquals(4,preview.messageCount);assertEquals(1,preview.recordingCount)
            assertEquals(HistoryMergeResult(2,0),target.backups.restore(preview))
        }
        val fresh=target.history();val entries=fresh.list();assertEquals(3,entries.size);assertTrue(entries.any{it.id==keep})
        val imported=entries.first{it.title=="Title a"};assertEquals(12345L,imported.savedAt)
        val restored=fresh.load(imported.id);assertEquals(source.session().practiceSettings,restored.practiceSettings)
        assertEquals(source.session().bubbles[0].pronunciation,restored.bubbles[0].pronunciation)
        assertTrue(restored.bubbles[1].replyInterrupted);assertFalse(restored.bubbles.any{it.isStreaming || it.isAssessingPronunciation})
        val audio=File(restored.bubbles[0].localUserAudioPath!!)
        assertArrayEquals(source.audio.readBytes(),audio.readBytes());assertTrue(audio.canonicalPath.startsWith(File(target.recordings,"history_imports").canonicalPath+File.separator))
        assertEquals(audio.path,fresh.load(entries.first{it.title=="Title b"}.id).bubbles[0].localUserAudioPath)
        assertArrayEquals(current,File(target.root,"current/current.json").readBytes())
        fresh.rename(imported.id,"Local title");target.backups.prepare(bytes.inputStream()).use{assertEquals(HistoryMergeResult(0,2),target.backups.restore(it))}
        assertEquals("Local title",fresh.list().first{it.id==imported.id}.title);assertEquals(1,target.imports().size)
    }
    @Test fun importingOwnExportSkipsExistingSourceIdsAndRemovesUnneededCopiedAudio()=runBlocking {
        val f=fixture();f.seed();val before=f.history.list()
        f.backups.prepare(f.bytes().inputStream()).use{assertEquals(HistoryMergeResult(0,2),f.backups.restore(it))}
        assertEquals(before,f.history.list());assertTrue(f.imports().isEmpty())
    }
    @Test fun cancelPreviewAndClosedPreviewNeverAddHistoryOrChangeCurrent()=runBlocking {
        val source=fixture();source.seed();val target=fixture();target.current.save(target.session("keep"))
        val before=File(target.root,"current/current.json").readBytes()
        val preview=target.backups.prepare(source.bytes().inputStream());val folder=preview.folder
        preview.close();assertFalse(folder.exists());assertTrue(runCatching{target.backups.restore(preview)}.isFailure)
        assertTrue(target.history.list().isEmpty());assertTrue(target.imports().isEmpty());assertArrayEquals(before,File(target.root,"current/current.json").readBytes())
    }
    @Test fun hashTamperingMissingAudioExtraAudioAndTraversalAllFailBeforeAnyHistoryChange()=runBlocking {
        val source=fixture();source.seed();val entries=unzip(source.bytes());val audio=entries.keys.first{it.startsWith("audio/")}
        val cases=listOf(
            entries.toMutableMap().apply{this["manifest.json"]=getValue("manifest.json").toString(Charsets.UTF_8).replace("Title a","Forged a").toByteArray()},
            entries.toMutableMap().apply{remove(audio)},
            entries.toMutableMap().apply{this[audio]=getValue(audio).copyOf().also{it[it.lastIndex]=1}},
            entries.toMutableMap().apply{this["audio/"+"a".repeat(64)+".wav"]=source.audio.readBytes()},
            entries.toMutableMap().apply{this["../outside"]=byteArrayOf(1)})
        val target=fixture();target.history.archive(target.session("keep"));val before=target.history.list()
        for(candidate in cases){assertTrue(runCatching{target.backups.prepare(zip(candidate).inputStream())}.isFailure);assertEquals(before,target.history.list())}
        assertTrue(target.cache.listFiles().orEmpty().isEmpty());assertTrue(target.imports().isEmpty());assertFalse(File(target.root,"outside").exists())
    }
    @Test fun recomputingChecksumCannotBypassEntryAndChatValidation()=runBlocking {
        val f=fixture();f.seed();val bytes=f.bytes()
        val cases=listOf<(HistoryBackupEnvelope)->HistoryBackupEnvelope>(
            {it.copy(format="eloise.chat")},{it.copy(version=2)},
            {it.copy(payload=it.payload.copy(entries=emptyList()))},
            {it.copy(payload=it.payload.copy(entries=it.payload.entries+it.payload.entries.first()))},
            {it.copy(payload=HistoryBackupPayload(it.payload.entries.map{e->e.copy(title=" ")}))},
            {it.copy(payload=HistoryBackupPayload(it.payload.entries.map{e->e.copy(savedAt=0)}))},
            {it.copy(payload=HistoryBackupPayload(it.payload.entries.map{e->e.copy(sourceId="../unsafe")}))},
            {it.copy(payload=HistoryBackupPayload(it.payload.entries.map{e->e.copy(chat=e.chat.copy(session=e.chat.session.copy(bubbles=e.chat.session.bubbles.map{b->b.copy(role=ChatRole.SYSTEM)})))}))})
        for(change in cases)assertTrue(runCatching{f.backups.prepare(mutate(bytes,change).inputStream())}.isFailure)
        assertEquals(2,f.history.list().size);assertTrue(f.cache.listFiles().orEmpty().isEmpty())
    }
    @Test fun previewAudioChangeIsRecheckedAndNoHistoryOrAudioBatchIsCommitted()=runBlocking {
        val source=fixture();source.seed();val target=fixture()
        target.backups.prepare(source.bytes().inputStream()).use{preview->
            val hash=preview.payload.entries.first().chat.recordings.first().sha256
            File(preview.folder,hash).appendBytes(byteArrayOf(0))
            assertTrue(runCatching{target.backups.restore(preview)}.isFailure)
        }
        assertTrue(target.history.list().isEmpty());assertTrue(target.imports().isEmpty())
    }
    @Test fun quotaFailureDoesNotPublishAnyPartOfTheBatchOrLeaveImportedAudio()=runBlocking {
        val source=fixture();source.seed();val target=fixture(max=2);val keep=target.history.archive(target.session("keep"))!!
        target.backups.prepare(source.bytes().inputStream()).use{assertTrue(runCatching{target.backups.restore(it)}.isFailure)}
        assertEquals(listOf(keep),target.history.list().map{it.id});assertTrue(target.imports().isEmpty())
        assertTrue(target.directory.listFiles().orEmpty().none{it.isDirectory})
    }
    @Test fun committedBatchesCanBeRenamedDeletedAndReexportedAfterRepositoryRecreation()=runBlocking {
        val source=fixture();source.seed();val target=fixture()
        target.backups.prepare(source.bytes().inputStream()).use{target.backups.restore(it)}
        val history=target.history();val item=history.list().first();val recording=File(history.load(item.id).bubbles.first().localUserAudioPath!!)
        history.rename(item.id,"Renamed imported history");assertEquals("Renamed imported history",target.history().list().first{it.id==item.id}.title)
        history.delete(item.id);assertEquals(1,target.history().list().size);assertTrue(recording.isFile)
        target.backups.prepare(target.bytes().inputStream()).use{assertEquals(1,it.conversationCount)}
    }
    @Test fun reexportedImportedContentDeduplicatesAfterAnotherImportAndKeepsLocalRename()=runBlocking {
        val source=fixture();source.seed();val target=fixture()
        target.backups.prepare(source.bytes().inputStream()).use{target.backups.restore(it)}
        val bytes=target.bytes();val item=target.history.list().first();target.history.rename(item.id,"Local rename")
        target.backups.prepare(bytes.inputStream()).use{assertEquals(HistoryMergeResult(0,2),target.backups.restore(it))}
        assertEquals("Local rename",target.history.list().first{it.id==item.id}.title);assertEquals(1,target.imports().size)
    }
    @Test fun deletedSourceAndDeletedImportedContentStayDeletedWhenOldBackupIsMergedAgain()=runBlocking {
        val source=fixture();source.seed();val bytes=source.bytes()
        source.history.delete(source.history.list().first().id)
        source.backups.prepare(bytes.inputStream()).use{assertEquals(HistoryMergeResult(0,2),source.backups.restore(it))}
        assertEquals(1,source.history.list().size)
        val target=fixture();target.backups.prepare(bytes.inputStream()).use{target.backups.restore(it)}
        target.history.delete(target.history.list().first().id)
        val fresh=ChatHistoryBackupRepository(target.history(),target.chats,target.root,File(target.root,"fresh_cache"))
        fresh.prepare(bytes.inputStream()).use{assertEquals(HistoryMergeResult(0,2),fresh.restore(it))}
        assertEquals(1,target.history.list().size)
    }
    @Test fun missingAudioKeepsTextAndExistingScoreAndRemainsMissingOnReexport()=runBlocking {
        val source=fixture();source.seed();source.audio.delete();val target=fixture()
        target.backups.prepare(source.bytes().inputStream()).use{assertEquals(2,it.missingRecordings);assertEquals(0,it.recordingCount);target.backups.restore(it)}
        target.history.list().forEach{entry->val restored=target.history.load(entry.id)
            assertTrue(restored.bubbles.first().audioUnavailable);assertNull(restored.bubbles.first().localUserAudioPath)
            assertEquals(85,(restored.bubbles.first().pronunciation as PronunciationAssessmentResult.Scored).overallAccuracy)}
        target.backups.prepare(target.bytes().inputStream()).use{assertEquals(2,it.missingRecordings)}
    }
    @Test fun corruptLocalHistoryPreventsSilentPartialExportAndAbandonedStagingIsRecovered()=runBlocking {
        val f=fixture();f.seed();val id=f.history.list().first().id;File(f.directory,"$id.json").writeText("broken")
        assertTrue(runCatching{f.bytes()}.isFailure)
        val abandoned=File(f.directory,".pending-import-abandoned").apply{mkdirs()};File(abandoned,"incomplete.json").writeText("partial")
        assertEquals(2,f.history().list().size);assertFalse(abandoned.exists());assertTrue(f.history.list().any{it.unavailable})
    }
    @Test fun historyAndSingleChatFormatsAreRejectedByTheOtherImporter()=runBlocking {
        val f=fixture();f.seed();val single=ByteArrayOutputStream().also{f.chats.export(f.session(),it)}.toByteArray()
        assertTrue(runCatching{f.backups.prepare(single.inputStream())}.isFailure)
        assertTrue(runCatching{f.chats.prepare(f.bytes().inputStream())}.isFailure)
    }
    @Test fun smallCompressedArchiveCannotBypassExpandedManifestLimit()=runBlocking {
        val target=fixture()
        val compressed=ByteArrayOutputStream().also{out->ZipOutputStream(out).use{zip->
            zip.putNextEntry(ZipEntry("manifest.json"))
            val block=ByteArray(1024*1024)
            repeat(33){zip.write(block)}
            zip.closeEntry()
        }}.toByteArray()
        assertTrue(compressed.size<100_000)
        assertTrue(runCatching{target.backups.prepare(compressed.inputStream())}.isFailure)
        assertTrue(target.cache.listFiles().orEmpty().isEmpty());assertTrue(target.history.list().isEmpty())
    }
    @Test fun longConversationAndConcurrentRepeatedImportsRemainCompleteAndDeduplicated()=runBlocking {
        val source=fixture();val long=source.session().copy(bubbles=(0 until 2000).map{ConversationBubble("m$it",if(it%2==0)ChatRole.USER else ChatRole.ASSISTANT,"Message $it")})
        source.history.archive(long);val bytes=source.bytes();val target=fixture()
        coroutineScope{(1..4).map{async{target.backups.prepare(bytes.inputStream()).use{target.backups.restore(it)}}}.awaitAll()}
        assertEquals(1,target.history.list().size);assertEquals(long.bubbles,target.history.load(target.history.list().single().id).bubbles)
    }
}
