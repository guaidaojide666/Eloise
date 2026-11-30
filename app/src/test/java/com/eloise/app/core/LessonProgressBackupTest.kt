package com.eloise.app.core

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.learning.*
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.provider.PronunciationAssessmentResult
import com.eloise.app.core.serialization.*
import java.io.*
import java.util.UUID
import java.util.zip.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LessonProgressBackupTest {
    @get:Rule val temp=TemporaryFolder()
    private fun lesson()=ActiveLesson(UUID.randomUUID().toString(),"source-session",LessonCatalog.plans(3).single{it.id=="family_3"},10,
        turns=listOf(LessonTurn("turn-1","I miss our routine.",true,false,setOf("miss","routine"),
            audioRelativePath="utterance_recordings/source.wav",reply="Take your time.",
            pronunciation=PronunciationAssessmentResult.Scored(81,wordScores=emptyList(),diagnoses=emptyList()),pronunciationReference="I miss our routine.")),checkedGoals=setOf(1))
    private class Fixture(val root:File,val scope:CoroutineScope,val controller:GuidedLessonController,val repo:LessonProgressBackupRepository,
        val reports:MutableList<LessonReport>,var owner:String="eloise"):Closeable {
        override fun close(){runBlocking{scope.coroutineContext.job.cancelAndJoin()}}
    }
    private suspend fun fixture(saved:ActiveLesson?=lesson(),matcher:suspend(Set<String>)->(String)->Set<String> = {targets->{text->targets.filter{text.contains(it)}.toSet()}}):Fixture {
        val root=temp.newFolder();val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val checkpoint=LessonCheckpointStore(File(root,"checkpoint"));checkpoint.save(saved)
        File(root,"utterance_recordings").mkdirs()
        File(root,"utterance_recordings/source.wav").writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(3200){1},PcmAudioFormat.MIC_RECORD_PCM_16K))
        val reports=java.util.Collections.synchronizedList(mutableListOf<LessonReport>())
        val controller=GuidedLessonController(scope,matcher,{reports+=it},root,checkpoint=checkpoint)
        controller.checkpointReady.first{it}
        lateinit var f:Fixture
        val repo=LessonProgressBackupRepository(root,File(root,"cache"),controller,{f.owner},companionName={id->
            if(id.startsWith("custom_"))"Custom companion" else com.eloise.app.core.character.CompanionProfile.entries.firstOrNull{it.id==id}?.displayName
        }){owner,expected,incoming->
            check(owner==f.owner);controller.replacePendingFromBackup(expected,incoming)
        }
        f=Fixture(root,scope,controller,repo,reports);return f
    }
    private suspend fun export(f:Fixture)=ByteArrayOutputStream().also{f.repo.export(it)}.toByteArray()
    private fun entries(bytes:ByteArray)=ZipInputStream(bytes.inputStream()).use{zip->buildMap<String,ByteArray>{while(true){val e=zip.nextEntry ?: break;put(e.name,zip.readBytes())}}}
    private fun zip(entries:Map<String,ByteArray>)=ByteArrayOutputStream().also{out->ZipOutputStream(out).use{z->entries.forEach{(name,bytes)->z.putNextEntry(ZipEntry(name));z.write(bytes);z.closeEntry()}}}.toByteArray()

    @Test fun portableProgressRetainsOriginalMaterialsScoresAndAudioWithoutPrivatePaths()=runBlocking {
        fixture().use{f->val original=f.controller.pending.value!!;val bytes=export(f)
            assertEquals(setOf("manifest.json","conversation.zip"),entries(bytes).keys)
            assertFalse(entries(bytes).getValue("manifest.json").toString(Charsets.UTF_8).contains(f.root.path))
            val checkpoint=File(f.root,"checkpoint/current.json").readBytes()
            f.repo.prepare(bytes.inputStream()).use{p->assertEquals(original.plan.title,p.title);assertEquals(1,p.recordingCount)
                f.repo.restore(p,original)}
            val imported=f.controller.pending.value!!;assertNotEquals(original.id,imported.id);assertNotEquals(original.sessionId,imported.sessionId)
            assertEquals(original.plan,imported.plan);assertEquals(original.checkedGoals,imported.checkedGoals)
            assertEquals(original.turns.first().pronunciation,imported.turns.first().pronunciation)
            assertArrayEquals(File(f.root,"utterance_recordings/source.wav").readBytes(),f.controller.recording(imported.turns.first().audioRelativePath)!!.readBytes())
            assertNotEquals(checkpoint.toList(),File(f.root,"checkpoint/current.json").readBytes().toList())
            assertEquals(imported,LessonCheckpointStore(File(f.root,"checkpoint")).load());assertNull(f.controller.active.value);assertTrue(f.reports.isEmpty())
        }
    }
    @Test fun emptyCourseAndMissingAudioRemainPortableWithoutInventingRecordings()=runBlocking {
        for(empty in listOf(false,true))fixture(lesson().let{if(empty)it.copy(turns=emptyList())else it}).use{f->
            File(f.root,"utterance_recordings/source.wav").delete()
            val original=f.controller.pending.value
            f.repo.prepare(export(f).inputStream()).use{p->assertEquals(0,p.recordingCount);assertEquals(if(empty)0 else 1,p.missingRecordings);f.repo.restore(p,original)}
            val incoming=f.controller.pending.value!!
            if(empty)assertTrue(incoming.turns.isEmpty())else {assertNotNull(incoming.turns.first().audioRelativePath);assertNull(f.controller.recording(incoming.turns.first().audioRelativePath))}
        }
    }
    @Test fun previewAndCancelDoNotChangeProgressAndClosedPreviewCannotCommit()=runBlocking {
        fixture().use{f->val original=f.controller.pending.value;val disk=File(f.root,"checkpoint/current.json").readBytes()
            val p=f.repo.prepare(export(f).inputStream());assertEquals(original,f.controller.pending.value)
            f.repo.pruneAbandonedPreviews();assertTrue(p.folder.exists());p.close()
            assertTrue(runCatching{f.repo.restore(p,original)}.isFailure)
            assertArrayEquals(disk,File(f.root,"checkpoint/current.json").readBytes());assertTrue(f.reports.isEmpty())
        }
    }
    @Test fun foreignRoleAndRoleChangedAfterPreviewCannotReplaceProgress()=runBlocking {
        fixture().use{f->val bytes=export(f);val original=f.controller.pending.value
            val p=f.repo.prepare(bytes.inputStream());f.owner="ursula"
            assertTrue(runCatching{f.repo.prepare(bytes.inputStream())}.isFailure)
            assertTrue(runCatching{f.repo.restore(p,original)}.isFailure);p.close();assertEquals(original,f.controller.pending.value)
        }
    }
    @Test fun customRoleReassignmentRequiresConsentAndReexportsUnderTargetIdentity()=runBlocking {
        fixture().use{f->
            val source="custom_${UUID.randomUUID()}";val target="custom_${UUID.randomUUID()}"
            f.owner=source;val bytes=export(f);val original=f.controller.pending.value
            f.owner=target
            f.repo.prepare(bytes.inputStream()).use{p->
                assertTrue(p.requiresRoleReassignment);assertEquals(source,p.payload.companionId);assertEquals(target,p.targetCompanionId)
                assertEquals("Custom companion",p.sourceCompanionName)
                assertTrue(runCatching{f.repo.restore(p,original)}.isFailure)
                assertEquals(original,f.controller.pending.value)
                assertTrue(File(f.root,"utterance_recordings/lesson_imports").listFiles().orEmpty().isEmpty())
                f.repo.restore(p,original,confirmRoleReassignment=true)
            }
            val incoming=f.controller.pending.value!!
            assertEquals(original!!.plan,incoming.plan);assertEquals(original.turns.first().pronunciation,incoming.turns.first().pronunciation)
            assertArrayEquals(File(f.root,"utterance_recordings/source.wav").readBytes(),f.controller.recording(incoming.turns.first().audioRelativePath)!!.readBytes())
            assertEquals(incoming,LessonCheckpointStore(File(f.root,"checkpoint")).load())
            f.repo.prepare(export(f).inputStream()).use{p->assertEquals(target,p.payload.companionId);assertFalse(p.requiresRoleReassignment)}
            assertTrue(f.reports.isEmpty());assertNull(f.controller.active.value)
        }
    }
    @Test fun legacyCustomProgressWithoutDisplayNameKeepsItsOriginalChecksumAndCanBeReassigned()=runBlocking {
        fixture().use{f->
            f.owner="custom_${UUID.randomUUID()}"
            val entries=entries(export(f)).toMutableMap()
            val envelope=EloiseJson.instance.decodeFromString<LessonProgressEnvelope>(entries.getValue("manifest.json").toString(Charsets.UTF_8))
            val legacy=envelope.payload.copy(companionName=null)
            val serialized=EloiseJson.instance.encodeToString(legacy)
            assertFalse(serialized.contains("companionName"))
            entries["manifest.json"]=EloiseJson.instance.encodeToString(envelope.copy(payload=legacy,payloadSha256=Hashing.sha256Hex(serialized))).toByteArray()
            f.owner="custom_${UUID.randomUUID()}"
            f.repo.prepare(zip(entries).inputStream()).use{p->
                assertEquals("自定义角色（旧备份）",p.sourceCompanionName)
                f.repo.restore(p,f.controller.pending.value,true)
            }
        }
    }
    @Test fun consentNeverAllowsBuiltInRoleTransfersOrMalformedCustomIdentities()=runBlocking {
        fixture().use{f->
            val custom="custom_${UUID.randomUUID()}"
            for((source,target) in listOf("eloise" to "ursula","eloise" to custom,custom to "eloise","custom_invalid" to custom)){
                f.owner=source;val bytes=export(f);f.owner=target
                assertTrue("$source -> $target",runCatching{f.repo.prepare(bytes.inputStream()).use{f.repo.restore(it,f.controller.pending.value,true)}}.isFailure)
            }
        }
    }
    @Test fun reassignmentPreviewIsBoundToItsTargetAndStaleProgressRollsBackCopiedAudio()=runBlocking {
        fixture().use{f->
            f.owner="custom_${UUID.randomUUID()}";val bytes=export(f);f.owner="custom_${UUID.randomUUID()}"
            val original=f.controller.pending.value
            f.repo.prepare(bytes.inputStream()).use{p->
                val target=f.owner;f.owner="custom_${UUID.randomUUID()}"
                assertTrue(runCatching{f.repo.restore(p,original,true)}.isFailure);assertEquals(original,f.controller.pending.value)
                f.owner=target;val newer=lesson();f.controller.replacePendingFromBackup(original,newer)
                assertTrue(runCatching{f.repo.restore(p,original,true)}.isFailure);assertEquals(newer,f.controller.pending.value)
                assertTrue(File(f.root,"utterance_recordings/lesson_imports").listFiles().orEmpty().isEmpty())
            }
        }
    }
    @Test fun stalePendingSnapshotRollsBackImportedAudio()=runBlocking {
        fixture().use{f->val original=f.controller.pending.value;val p=f.repo.prepare(export(f).inputStream())
            val newer=lesson();f.controller.replacePendingFromBackup(original,newer)
            assertTrue(runCatching{f.repo.restore(p,original)}.isFailure);p.close()
            assertEquals(newer,f.controller.pending.value)
            assertTrue(File(f.root,"utterance_recordings/lesson_imports").listFiles().orEmpty().isEmpty())
        }
    }
    @Test fun tamperedManifestArchiveAndPreviewAudioAreRejectedWithoutProgressWrites()=runBlocking {
        fixture().use{f->val original=f.controller.pending.value;val bytes=export(f);val files=entries(bytes)
            val broken=files.toMutableMap();broken["manifest.json"]=files.getValue("manifest.json").toString(Charsets.UTF_8).replace("家庭与朋友","篡改的课程").toByteArray()
            assertTrue(runCatching{f.repo.prepare(zip(broken).inputStream())}.isFailure)
            val archive=files.toMutableMap();archive["conversation.zip"]=byteArrayOf(1,2,3)
            assertTrue(runCatching{f.repo.prepare(zip(archive).inputStream())}.isFailure)
            f.repo.prepare(bytes.inputStream()).use{p->File(p.chat.folder,p.chat.payload.recordings.single().sha256).writeBytes(byteArrayOf(1))
                assertTrue(runCatching{f.repo.restore(p,original)}.isFailure)}
            assertEquals(original,f.controller.pending.value)
        }
    }
    @Test fun validChecksumsStillRequireManifestAndTranscriptToDescribeTheSameCourse()=runBlocking {
        fixture().use{f->val files=entries(export(f)).toMutableMap()
            val envelope=EloiseJson.instance.decodeFromString<LessonProgressEnvelope>(files.getValue("manifest.json").toString(Charsets.UTF_8))
            val payload=envelope.payload.copy(lesson=envelope.payload.lesson.copy(plan=envelope.payload.lesson.plan.copy(title="Other plan")))
            files["manifest.json"]=EloiseJson.instance.encodeToString(envelope.copy(payload=payload,payloadSha256=Hashing.sha256Hex(EloiseJson.instance.encodeToString(payload)))).toByteArray()
            assertTrue(runCatching{f.repo.prepare(zip(files).inputStream())}.isFailure)
        }
    }
    @Test fun invalidOuterPathsMissingEntriesAndExcessiveManifestsAreRejected()=runBlocking {
        fixture().use{f->for(data in listOf(zip(mapOf("../outside" to byteArrayOf(1))),zip(mapOf("manifest.json" to "{}".toByteArray())),
                zip(mapOf("manifest.json" to ByteArray((LessonCheckpointStore.MAX_BYTES+1).toInt()))))) {
                assertTrue(runCatching{f.repo.prepare(data.inputStream())}.isFailure)
            };assertFalse(File(f.root,"outside").exists())
        }
    }
    @Test fun savedReportImportsAsNewInstanceAndResumeDoesNotReplayTurnsAsNewEvidence()=runBlocking {
        val source=lesson();val report=LessonReport(source.id,source.plan,source.startedAt,20,source.turns,source.checkedGoals,true)
        fixture(source.copy(report=report,phase=LessonPhase.SAVE_FAILED)).use{f->
            val old=f.controller.pending.value
            f.repo.prepare(export(f).inputStream()).use{f.repo.restore(it,old)}
            val incoming=f.controller.pending.value!!;assertEquals(incoming.id,incoming.report!!.id);assertNotEquals(report.id,incoming.report.id)
            f.controller.resume{true};withTimeout(5000){f.controller.active.first{it?.phase==LessonPhase.FINISHED}}
            assertEquals(1,f.reports.size);assertEquals(incoming.id,f.reports.single().id);assertEquals(20L,f.reports.single().finishedAt)
            f.controller.finish();assertEquals(1,f.reports.size)
        }
    }
    @Test fun beginWaitingForMatcherCannotOverwriteAnImportedPendingCourse()=runBlocking {
        val gate=CompletableDeferred<Unit>();val entered=CompletableDeferred<Unit>()
        fixture(null){targets->entered.complete(Unit);gate.await();{text:String->targets.filter{text.contains(it)}.toSet()}}.use{f->
            val begin=async{runCatching{f.controller.begin(lesson().plan,"new-session")}}
            entered.await();val incoming=lesson();f.controller.replacePendingFromBackup(null,incoming)
            gate.complete(Unit);assertTrue(begin.await().isFailure);assertNull(f.controller.active.value);assertEquals(incoming,f.controller.pending.value)
        }
    }
    @Test fun stableCompanionCommitSerializesWithSettingChangesAndRejectsStaleRole()=runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val directory=temp.newFolder()
        val store=com.eloise.app.core.storage.ProviderSettingsStore(androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            scope=scope,produceFile={File(directory,"roles.preferences_pb")}))
        try {
            val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            val commit=async{store.withStableCompanion("eloise"){entered.complete(Unit);release.await()}}
            entered.await();val switch=async{store.update{it.copy(selectedCompanionId="ursula")}}
            delay(50);assertFalse(switch.isCompleted);assertEquals("eloise",store.strictSnapshot().selectedCompanionId)
            release.complete(Unit);commit.await();switch.await()
            var called=false
            assertTrue(runCatching{store.withStableCompanion("eloise"){called=true}}.isFailure);assertFalse(called)
        }finally{scope.coroutineContext.job.cancelAndJoin()}
    }
}
