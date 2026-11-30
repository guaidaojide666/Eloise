package com.eloise.app.core

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.call.*
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.*
import java.io.*
import java.util.UUID
import java.util.zip.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CallBackupTest {
    @get:Rule val temp=TemporaryFolder()
    private class Fixture(val root:File) {
        val store=CallReportStore(File(root,"call_reports"))
        val cache=File(root,"cache")
        val repo=CallBackupRepository(store,root,cache)
        fun wav(name:String="${UUID.randomUUID()}.wav"):File=File(root,"utterance_recordings/session/$name").also{
            requireNotNull(it.parentFile).mkdirs();it.writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(3200){(it%90).toByte()},PcmAudioFormat.MIC_RECORD_PCM_16K))}
        fun report(audio:File?=null)=CallReport(UUID.randomUUID().toString(),1_700_000_000_000,9000,"主动挂断",listOf(
            CallLine("user",ChatRole.USER,"I like tea.",audioPath=audio?.absolutePath,
                pronunciation=PronunciationAssessmentResult.Scored(82,wordScores=listOf(WordPronunciationScore("tea",82)),diagnoses=emptyList())),
            CallLine("assistant",ChatRole.ASSISTANT,"A good choice.",interrupted=true)),
            CallRecap("聊了喝茶","I like green tea.","我喜欢绿茶",listOf(CallTranslation("user","我喜欢茶。"))))
        suspend fun bytes()=ByteArrayOutputStream().also{repo.export(it)}.toByteArray()
    }
    private fun fixture()=Fixture(temp.newFolder())
    private fun unzip(bytes:ByteArray):LinkedHashMap<String,ByteArray> = linkedMapOf<String,ByteArray>().also{map->
        ZipInputStream(bytes.inputStream()).use{zip->while(true){val entry=zip.nextEntry ?: break;map[entry.name]=zip.readBytes()}}}
    private fun zip(entries:Map<String,ByteArray>)=ByteArrayOutputStream().also{out->ZipOutputStream(out).use{zip->
        entries.forEach{(name,bytes)->zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry()}}}.toByteArray()
    private fun mutate(bytes:ByteArray,change:(CallBackupEnvelope)->CallBackupEnvelope):ByteArray {
        val entries=unzip(bytes)
        val before=EloiseJson.instance.decodeFromString<CallBackupEnvelope>(entries.getValue("manifest.json").toString(Charsets.UTF_8))
        val after=change(before)
        entries["manifest.json"]=EloiseJson.instance.encodeToString(after.copy(payloadSha256=Hashing.sha256Hex(EloiseJson.instance.encodeToString(after.payload)))).toByteArray()
        return zip(entries)
    }
    @Test fun portableRoundTripIncludesOriginalAudioScoresRecapAndNoPrivatePathsOrSettings()=runBlocking {
        val source=fixture();val recording=source.wav();val report=source.report(recording);source.store.save(report)
        val bytes=source.bytes();val entries=unzip(bytes)
        val text=entries.getValue("manifest.json").toString(Charsets.UTF_8)
        assertFalse(text.contains(source.root.absolutePath.replace("\\","\\\\")))
        assertFalse(text.contains("credentialAlias"));assertFalse(text.contains("baseUrl"))
        val target=fixture()
        target.repo.prepare(bytes.inputStream()).use{preview->
            assertEquals(1,preview.recordCount);assertEquals(1,preview.recordingCount);assertEquals(0,preview.missingRecordings)
            assertTrue(target.store.reports.value.isEmpty());assertEquals(1,target.repo.restore(preview))
        }
        val restored=target.store.reports.value.single();val path=File(restored.lines.first().audioPath!!)
        assertTrue(path.canonicalPath.startsWith(File(target.root,"call_reports/imports").canonicalPath+File.separator))
        assertArrayEquals(recording.readBytes(),path.readBytes())
        assertEquals(report.copy(lines=report.lines.map{it.copy(audioPath=if(it.role==ChatRole.USER)path.absolutePath else null)}),restored)
        val reopened=CallReportStore(File(target.root,"call_reports"));reopened.refresh();assertEquals(restored,reopened.reports.value.single())
        val portableAgain=target.bytes();assertFalse(unzip(portableAgain).getValue("manifest.json").toString(Charsets.UTF_8).contains(target.root.absolutePath))
    }
    @Test fun mergeSkipsDuplicateIdsPreservesEditsAndDeleteCannotResurrectImportedRecords()=runBlocking {
        val source=fixture();val report=source.report(source.wav());source.store.save(report);val bytes=source.bytes()
        val target=fixture();val unrelated=target.report();target.store.save(unrelated)
        target.repo.prepare(bytes.inputStream()).use{assertEquals(1,target.repo.restore(it))}
        target.store.update(report.id){it.copy(reason="edited")}
        target.repo.prepare(bytes.inputStream()).use{assertEquals(0,target.repo.restore(it))}
        assertEquals("edited",target.store.reports.value.first{it.id==report.id}.reason)
        target.store.delete(report.id);target.store.refresh();assertEquals(listOf(unrelated),target.store.reports.value)
        val reopened=CallReportStore(File(target.root,"call_reports"));reopened.refresh();assertEquals(listOf(unrelated),reopened.reports.value)
        target.repo.prepare(bytes.inputStream()).use{assertEquals(1,target.repo.restore(it))}
    }
    @Test fun cancelledPreviewHasNoSavedEffectsAndClosedPreviewCannotRestore()=runBlocking {
        val source=fixture();source.store.save(source.report(source.wav()));val target=fixture()
        val preview=target.repo.prepare(source.bytes().inputStream());val folder=preview.folder
        assertTrue(target.store.reports.value.isEmpty());preview.close();assertFalse(folder.exists())
        assertTrue(runCatching{target.repo.restore(preview)}.isFailure);assertTrue(target.store.reports.value.isEmpty())
    }
    @Test fun missingOriginalAudioKeepsTextScoreAndRecapWithoutPretendingAudioExists()=runBlocking {
        val source=fixture();val audio=source.wav();val report=source.report(audio);source.store.save(report);audio.delete()
        val target=fixture()
        target.repo.prepare(source.bytes().inputStream()).use{preview->
            assertEquals(0,preview.recordingCount);assertEquals(1,preview.missingRecordings);assertEquals(1,target.repo.restore(preview))}
        val restored=target.store.reports.value.single()
        assertTrue(restored.lines.first().audioUnavailable);assertNull(restored.lines.first().audioPath)
        assertEquals(report.lines.first().pronunciation,restored.lines.first().pronunciation);assertEquals(report.recap,restored.recap)
    }
    @Test fun corruptHashMissingExtraAndTamperedAudioCannotMutateSavedRecords()=runBlocking {
        val source=fixture();source.store.save(source.report(source.wav()));val bytes=source.bytes()
        val entries=unzip(bytes);val audio=entries.keys.first{it.startsWith("audio/")};val target=fixture();val old=target.report();target.store.save(old)
        val cases=listOf(
            zip(entries.toMutableMap().apply{this["manifest.json"]=getValue("manifest.json").toString(Charsets.UTF_8).replace("I like tea.","I hate tea.").toByteArray()}),
            zip(entries.toMutableMap().apply{remove(audio)}),
            zip(entries.toMutableMap().apply{this[audio]=getValue(audio).copyOf().also{it[it.lastIndex]=(it.last()+1).toByte()}}),
            zip(entries.toMutableMap().apply{this["audio/"+"a".repeat(64)+".wav"]=source.wav().readBytes()})
        )
        cases.forEach{assertTrue(runCatching{target.repo.prepare(it.inputStream())}.isFailure);assertEquals(listOf(old),target.store.reports.value)}
        assertTrue(target.cache.listFiles().orEmpty().isEmpty())
    }
    @Test fun traversalAbsolutePathsUnknownVersionsInvalidScoresAndIdsAreRejected()=runBlocking {
        val source=fixture();source.store.save(source.report(source.wav()));val bytes=source.bytes();val target=fixture()
        val cases=listOf(zip(mapOf("../escape" to byteArrayOf(1))),zip(mapOf("/absolute" to byteArrayOf(1))),
            mutate(bytes){it.copy(version=2)},mutate(bytes){it.copy(payload=it.payload.copy(reports=it.payload.reports+it.payload.reports))},
            mutate(bytes){it.copy(payload=it.payload.copy(reports=it.payload.reports.map{r->r.copy(lines=r.lines.map{l->if(l.role==ChatRole.USER)l.copy(audioPath="../../private.wav") else l})}))},
            mutate(bytes){it.copy(payload=it.payload.copy(reports=it.payload.reports.map{r->r.copy(lines=r.lines.map{l->l.copy(pronunciation=l.pronunciation?.copy(overallAccuracy=101))})}))})
        cases.forEach{assertTrue(runCatching{target.repo.prepare(it.inputStream())}.isFailure);assertTrue(target.store.reports.value.isEmpty())}
        assertFalse(File(target.root.parentFile,"escape").exists())
    }
    @Test fun changingPreviewAudioBeforeCommitRollsBackWholeBundleAndKeepsOldReports()=runBlocking {
        val source=fixture();source.store.save(source.report(source.wav()));val target=fixture();val old=target.report();target.store.save(old)
        target.repo.prepare(source.bytes().inputStream()).use{preview->
            File(preview.folder,preview.payload.recordings.single().sha256).appendBytes(byteArrayOf(9))
            assertTrue(runCatching{target.repo.restore(preview)}.isFailure)
            assertEquals(listOf(old),target.store.reports.value)
            assertTrue(File(target.root,"call_reports/imports").listFiles().orEmpty().isEmpty())
        }
    }
    @Test fun failedOrCancelledBundlePreparationAndAbandonedImportsAreInvisible()=runBlocking {
        val target=fixture();val old=target.report();target.store.save(old)
        assertTrue(runCatching{target.store.mergeBundle{pending,_,_->File(pending,"not-a-report.json").writeText("{}");throw IOException("disk full")}}.isFailure)
        assertTrue(runCatching{target.store.mergeBundle{_,_,_->throw CancellationException("cancelled")}}.exceptionOrNull() is CancellationException)
        assertEquals(listOf(old),target.store.reports.value)
        val abandoned=File(target.root,"call_reports/imports/.pending-abandoned");abandoned.mkdirs();File(abandoned,"${old.id}.json").writeText(EloiseJson.instance.encodeToString(old))
        val reopened=CallReportStore(File(target.root,"call_reports"));reopened.refresh();assertFalse(abandoned.exists());assertEquals(listOf(old),reopened.reports.value)
    }
    @Test fun exportingCannotReadOutsidePrivateRecordingRootsAndCorruptStoredFilesAreNotSilentlyOmitted()=runBlocking {
        val source=fixture();val outside=File(source.root,"private.wav");outside.writeBytes(source.wav().readBytes());source.store.save(source.report(outside))
        assertTrue(runCatching{source.bytes()}.isFailure)
        source.store.delete(source.store.reports.value.single().id);source.store.save(source.report())
        File(source.root,"call_reports/damaged.json").writeText("bad")
        assertTrue(runCatching{source.bytes()}.isFailure)
    }
    @Test fun duplicateRecordingBytesAreStoredOnceAndEntryAndRecordLimitsAreBounded()=runBlocking {
        val source=fixture();val a=source.wav();val b=source.wav();source.store.save(source.report(a));source.store.save(source.report(b))
        val bytes=source.bytes();assertEquals(2,unzip(bytes).size)
        val target=fixture();target.repo.prepare(bytes.inputStream()).use{assertEquals(2,it.recordCount);assertEquals(1,it.recordingCount)}
        val oversized=zip(mapOf("manifest.json" to ByteArray(CallBackupRepository.MAX_MANIFEST_BYTES+1)))
        assertTrue(runCatching{target.repo.prepare(oversized.inputStream())}.isFailure)
        val invalid=mutate(bytes){it.copy(payload=it.payload.copy(recordings=it.payload.recordings.map{r->r.copy(bytes=CallBackupRepository.MAX_AUDIO_BYTES+1L)}))}
        assertTrue(runCatching{target.repo.prepare(invalid.inputStream())}.isFailure)
        val junk=zip(mapOf("manifest.json" to byteArrayOf(1),"audio/"+"0".repeat(64)+".wav" to ByteArray(CallBackupRepository.MAX_AUDIO_BYTES+1)))
        assertTrue(runCatching{target.repo.prepare(junk.inputStream())}.isFailure)
    }
    @Test fun lateStartupRecoveryDoesNotDeleteAnActivePreview()=runBlocking {
        val source=fixture();source.store.save(source.report());val target=fixture()
        target.repo.prepare(source.bytes().inputStream()).use{preview->target.repo.pruneAbandonedPreviews();assertEquals(1,target.repo.restore(preview))}
    }
    @Test fun concurrentImportsRecheckExistingIdsInsideTheStoreCommitLock()=runBlocking {
        val source=fixture();source.store.save(source.report(source.wav()));val bytes=source.bytes();val target=fixture()
        val other=CallBackupRepository(target.store,target.root,File(target.root,"other-cache"))
        target.repo.prepare(bytes.inputStream()).use{one->other.prepare(bytes.inputStream()).use{two->
            val counts=coroutineScope{listOf(async{target.repo.restore(one)},async{other.restore(two)}).awaitAll()}
            assertEquals(listOf(0,1),counts.sorted());assertEquals(1,target.store.reports.value.size)
        }}
    }
    @Test fun duplicateZipNamesAndInvalidWavDataCannotReachThePrivateStore()=runBlocking {
        val target=fixture()
        val duplicate=zip(linkedMapOf("manifest.json" to byteArrayOf(1),"manifesx.json" to byteArrayOf(2)))
            .toString(Charsets.ISO_8859_1).replace("manifesx.json","manifest.json").toByteArray(Charsets.ISO_8859_1)
        assertTrue(runCatching{target.repo.prepare(duplicate.inputStream())}.isFailure)
        val source=fixture();val invalid=source.wav();invalid.writeBytes(ByteArray(100));source.store.save(source.report(invalid))
        assertTrue(runCatching{source.bytes()}.isFailure);assertTrue(target.store.reports.value.isEmpty())
    }
    @Test fun backupLimitsDoNotHideExistingLongCallsAndOversizedImportsCannotCommit()=runBlocking {
        val target=fixture();val old=target.report();target.store.save(old)
        val oversized=target.report().copy(lines=listOf(CallLine("large",ChatRole.USER,"x".repeat(8*1024*1024))))
        target.store.save(oversized)
        assertTrue(runCatching{target.bytes()}.isFailure)
        assertTrue(runCatching{target.store.mergeBundle{_,_,_->listOf(oversized.copy(id=UUID.randomUUID().toString()))}}.isFailure)
        assertEquals(setOf(old,oversized),target.store.reports.value.toSet())
        val reopened=CallReportStore(File(target.root,"call_reports"));reopened.refresh();assertEquals(setOf(old,oversized),reopened.reports.value.toSet())
    }
}
