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

class ChatBackupTest {
    @get:Rule val temp=TemporaryFolder()
    private class Fixture(val root:File) {
        val repo=ChatBackupRepository(root,File(root,"cache"))
        val store=ChatSessionStore(File(root,"session"),listOf(File(root,"utterance_recordings"),File(root,"practice_recordings")))
        val audio=File(root,"utterance_recordings/voice.wav").apply{parentFile!!.mkdirs();writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(3200){(it%80).toByte()},PcmAudioFormat.MIC_RECORD_PCM_16K))}
        fun session()=SavedChatSession(sessionId="portable-chat",practiceSettings=SessionPracticeSettings(-3,true),bubbles=listOf(
            ConversationBubble("u",ChatRole.USER,"Hello there.",localUserAudioPath=audio.path,assistedRead=true,pronunciationReference="Hello there.",
                pronunciation=PronunciationAssessmentResult.Scored(82,wordScores=listOf(WordPronunciationScore("Hello",82)),diagnoses=emptyList())),
            ConversationBubble("a",ChatRole.ASSISTANT,"A partial response.",isStreaming=true),
            ConversationBubble("u2",ChatRole.USER,"Again.",localUserAudioPath=audio.path,pronunciation=PronunciationAssessmentResult.Unavailable("No score"))))
        suspend fun bytes(session:SavedChatSession=session())=ByteArrayOutputStream().also{repo.export(session,it)}.toByteArray()
    }
    private fun fixture()=Fixture(temp.newFolder())
    private fun unzip(bytes:ByteArray)=linkedMapOf<String,ByteArray>().also{entries->ZipInputStream(bytes.inputStream()).use{zip->while(true){val e=zip.nextEntry ?: break;entries[e.name]=zip.readBytes()}}}
    private fun zip(entries:Map<String,ByteArray>)=ByteArrayOutputStream().also{out->ZipOutputStream(out).use{zip->entries.forEach{(n,b)->zip.putNextEntry(ZipEntry(n));zip.write(b);zip.closeEntry()}}}.toByteArray()
    private fun mutate(bytes:ByteArray,change:(ChatBackupEnvelope)->ChatBackupEnvelope):ByteArray {
        val entries=unzip(bytes)
        val envelope=change(EloiseJson.instance.decodeFromString<ChatBackupEnvelope>(entries.getValue("manifest.json").toString(Charsets.UTF_8)))
        entries["manifest.json"]=EloiseJson.instance.encodeToString(envelope.copy(payloadSha256=Hashing.sha256Hex(EloiseJson.instance.encodeToString(envelope.payload)))).toByteArray()
        return zip(entries)
    }
    @Test fun portableRoundTripDeduplicatesAudioPreservesScoresAndSettingsAndCanExportAgain()=runBlocking {
        val source=fixture();val bytes=source.bytes();val entries=unzip(bytes)
        assertEquals(2,entries.size)
        val manifest=entries.getValue("manifest.json").toString(Charsets.UTF_8)
        for(text in listOf(source.root.absolutePath.replace("\\","\\\\"),"credentialAlias","baseUrl","characterSetting"))assertFalse(manifest.contains(text))
        val target=fixture()
        target.repo.prepare(bytes.inputStream()).use{preview->
            assertEquals(3,preview.messageCount);assertEquals(1,preview.recordingCount);assertEquals(0,preview.missingRecordings)
            assertNull(target.store.load());target.repo.restore(preview){target.store.save(it)}
        }
        val restored=target.store.load()!!;val user=restored.bubbles.first();val audio=File(user.localUserAudioPath!!)
        assertArrayEquals(source.audio.readBytes(),audio.readBytes());assertTrue(audio.canonicalPath.startsWith(File(target.root,"utterance_recordings/chat_imports").canonicalPath+File.separator))
        assertEquals(restored.bubbles[0].localUserAudioPath,restored.bubbles[2].localUserAudioPath)
        assertTrue(restored.bubbles[1].replyInterrupted);assertFalse(restored.bubbles.any{it.isStreaming || it.isAssessingPronunciation})
        assertEquals(source.session().practiceSettings,restored.practiceSettings)
        assertEquals(source.session().bubbles[0].pronunciation,user.pronunciation)
        assertEquals(source.session().bubbles[2].pronunciation,restored.bubbles[2].pronunciation)
        val again=target.bytes(restored);assertFalse(unzip(again).getValue("manifest.json").toString(Charsets.UTF_8).contains(target.root.absolutePath.replace("\\","\\\\")))
    }
    @Test fun transcriptCorrectionAndConfirmationSettingRoundTripWithOneSharedOriginalRecording()=runBlocking {
        val source=fixture();val base=source.session();val original=base.bubbles.first().copy(
            speechTranscript=com.eloise.app.core.pipeline.SpeechTranscript("Hello there."))
        val revision=original.copy(id="correction",text="I miss home.",pronunciation=null,pronunciationReference=null,
            speechTranscript=com.eloise.app.core.pipeline.SpeechTranscript("Hello there.",original.id))
        val session=base.copy(practiceSettings=base.practiceSettings.copy(confirmVoiceBeforeSend=true),bubbles=listOf(original,revision))
        val target=fixture()
        target.repo.prepare(source.bytes(session).inputStream()).use{preview->
            assertEquals(1,preview.recordingCount);target.repo.restore(preview){target.store.save(it)}
        }
        val saved=target.store.load()!!
        assertTrue(saved.practiceSettings.confirmVoiceBeforeSend)
        assertEquals(original.speechTranscript,saved.bubbles[0].speechTranscript)
        assertEquals(revision.speechTranscript,saved.bubbles[1].speechTranscript)
        assertEquals(saved.bubbles[0].localUserAudioPath,saved.bubbles[1].localUserAudioPath)
        assertEquals(original.pronunciation,saved.bubbles[0].pronunciation);assertNull(saved.bubbles[1].pronunciation)
        assertArrayEquals(source.audio.readBytes(),File(saved.bubbles[1].localUserAudioPath!!).readBytes())
    }
    @Test fun layeredContextMetadataTravelsWithChatAndAudioPathsDoNotInvalidateItsSourceDigest()=runBlocking {
        val source=fixture();val session=source.session().copy(sessionId="context-chat",companionId="eloise",
            bubbles=longChatFixture(12).mapIndexed{i,b->if(i==0)b.copy(localUserAudioPath=source.audio.path)else b})
        val sources=com.eloise.app.core.context.ContextHistory.sources(session.bubbles)
        val archive=com.eloise.app.core.context.ChatContextArchive("eloise",session.sessionId,listOf(contextNote(sources.take(8))))
        val incoming=session.copy(contextArchive=archive,practiceSettings=session.practiceSettings.copy(contextTextKiB=24,autoContextSummary=false))
        val target=fixture();target.repo.prepare(source.bytes(incoming).inputStream()).use{target.repo.restore(it){target.store.save(it)}}
        val saved=target.store.load()!!;assertEquals(archive,saved.contextArchive);assertEquals(incoming.practiceSettings,saved.practiceSettings)
        assertEquals(archive,com.eloise.app.core.context.ContextHistory.normalize(saved.contextArchive,"eloise",saved.sessionId,saved.bubbles,
            com.eloise.app.core.context.ContextHistory.sources(saved.bubbles)))
        assertArrayEquals(source.audio.readBytes(),File(saved.bubbles.first().localUserAudioPath!!).readBytes())
        assertTrue(runCatching{saved.copy(companionId="ursula").validate()}.isFailure)
    }
    @Test fun previewCancelAndClosedPreviewHaveNoEffects()=runBlocking {
        val source=fixture();val target=fixture();val old=target.session().copy(sessionId="keep");target.store.save(old)
        val preview=target.repo.prepare(source.bytes().inputStream());val folder=preview.folder
        assertEquals("keep",target.store.load()!!.sessionId);preview.close();assertFalse(folder.exists())
        assertTrue(runCatching{target.repo.restore(preview){target.store.save(it)}}.isFailure)
        assertEquals("keep",target.store.load()!!.sessionId)
    }
    @Test fun missingOriginalAudioKeepsBothScoreKindsAndText()=runBlocking {
        val source=fixture();source.audio.delete();val target=fixture()
        target.repo.prepare(source.bytes().inputStream()).use{preview->
            assertEquals(0,preview.recordingCount);assertEquals(2,preview.missingRecordings)
            target.repo.restore(preview){target.store.save(it)}
        }
        val restored=target.store.load()!!
        assertTrue(restored.bubbles.all{it.localUserAudioPath==null})
        assertTrue(restored.bubbles.filter{it.role==ChatRole.USER}.all{it.audioUnavailable})
        assertEquals(source.session().bubbles.map{it.text},restored.bubbles.map{it.text})
        assertEquals(source.session().bubbles.map{it.pronunciation},restored.bubbles.map{it.pronunciation})
        target.repo.prepare(target.bytes(restored).inputStream()).use{assertEquals(2,it.missingRecordings)}
    }
    @Test fun corruptManifestAudioMissingAndExtraFilesFailBeforeAnySavedEffects()=runBlocking {
        val source=fixture();val entries=unzip(source.bytes());val name=entries.keys.first{it.startsWith("audio/")}
        val target=fixture();val old=target.session().copy(sessionId="keep");target.store.save(old)
        val before=File(target.root,"session/current.json").readBytes()
        val cases=listOf(
            entries.toMutableMap().apply{this["manifest.json"]=getValue("manifest.json").toString(Charsets.UTF_8).replace("Hello there.","Tampered text").toByteArray()},
            entries.toMutableMap().apply{remove(name)},
            entries.toMutableMap().apply{this[name]=getValue(name).copyOf().also{it[it.lastIndex]=(it.last()+1).toByte()}},
            entries.toMutableMap().apply{this["audio/"+"a".repeat(64)+".wav"]=source.audio.readBytes()})
        for(candidate in cases){assertTrue(runCatching{target.repo.prepare(zip(candidate).inputStream())}.isFailure)
            assertArrayEquals(before,File(target.root,"session/current.json").readBytes())}
        assertTrue(File(target.root,"cache").listFiles().orEmpty().isEmpty())
    }
    @Test fun recomputedHashCannotBypassSchemaRoleScoreOrPathValidation()=runBlocking {
        val source=fixture();val bytes=source.bytes();val target=fixture()
        val changes:List<(ChatBackupEnvelope)->ChatBackupEnvelope> = listOf(
            {it.copy(format="eloise.calls")},{it.copy(version=3)},
            {e->e.copy(payload=e.payload.copy(session=e.payload.session.copy(bubbles=e.payload.session.bubbles.mapIndexed{i,b->if(i==0)b.copy(role=ChatRole.SYSTEM) else b})))},
            {e->e.copy(payload=e.payload.copy(session=e.payload.session.copy(bubbles=e.payload.session.bubbles.mapIndexed{i,b->if(i==0)b.copy(localUserAudioPath="../../private.wav") else b})))},
            {e->e.copy(payload=e.payload.copy(session=e.payload.session.copy(bubbles=e.payload.session.bubbles.mapIndexed{i,b->if(i==0)b.copy(pronunciation=(b.pronunciation as PronunciationAssessmentResult.Scored).copy(overallAccuracy=999)) else b})))},
            {e->e.copy(payload=e.payload.copy(session=e.payload.session.copy(bubbles=e.payload.session.bubbles+e.payload.session.bubbles.first())))},
            {e->e.copy(payload=e.payload.copy(session=e.payload.session.copy(bubbles=e.payload.session.bubbles.map{it.copy(isStreaming=true)})))}
        )
        for(change in changes)assertTrue(runCatching{target.repo.prepare(mutate(bytes,change).inputStream())}.isFailure)
        assertNull(target.store.load())
    }
    @Test fun unsafeZipNamesOversizedEntriesAndForeignSourcePathsAreRejected()=runBlocking {
        val target=fixture()
        for(name in listOf("../outside","/absolute","audio\\escape.wav","audio/../escape.wav","manifest.json/","other.txt"))
            assertTrue(runCatching{target.repo.prepare(zip(mapOf(name to byteArrayOf(1))).inputStream())}.isFailure)
        val duplicate=zip(mapOf("manifest.json" to byteArrayOf(1),"manifesz.json" to byteArrayOf(1)))
            .toString(Charsets.ISO_8859_1).replace("manifesz.json","manifest.json").toByteArray(Charsets.ISO_8859_1)
        assertTrue(runCatching{target.repo.prepare(duplicate.inputStream())}.exceptionOrNull()!!.message!!.contains("重复"))
        val bomb=zip(mapOf("audio/"+"a".repeat(64)+".wav" to ByteArray(ChatBackupRepository.MAX_AUDIO_BYTES+1)))
        assertTrue(runCatching{target.repo.prepare(bomb.inputStream())}.isFailure)
        val source=fixture();val foreign=File(source.root,"foreign.wav").apply{writeBytes(source.audio.readBytes())}
        assertTrue(runCatching{source.bytes(source.session().copy(bubbles=listOf(source.session().bubbles.first().copy(localUserAudioPath=foreign.path))))}.isFailure)
    }
    @Test fun failedSessionCommitRollsBackImportedAudioAndPreservesOriginalFile()=runBlocking {
        val source=fixture();val target=fixture();target.store.save(target.session().copy(sessionId="keep"))
        val before=File(target.root,"session/current.json").readBytes()
        target.repo.prepare(source.bytes().inputStream()).use{preview->
            assertTrue(runCatching{target.repo.restore(preview){throw IOException("Cannot commit")}}.isFailure)
            assertArrayEquals(before,File(target.root,"session/current.json").readBytes())
            assertTrue(File(target.root,"utterance_recordings/chat_imports").listFiles().orEmpty().isEmpty())
        }
    }
    @Test fun modifiedPreviewAudioIsRecheckedAtCommit()=runBlocking {
        val source=fixture();val target=fixture()
        target.repo.prepare(source.bytes().inputStream()).use{preview->
            File(preview.folder,preview.payload.recordings.single().sha256).appendBytes(byteArrayOf(1))
            assertTrue(runCatching{target.repo.restore(preview){target.store.save(it)}}.isFailure);assertNull(target.store.load())
        }
    }
    @Test fun cancellationDuringFinalCommitFinishesConsistentlyWithoutDeletingReferencedAudio()=runBlocking {
        val source=fixture();val target=fixture();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        target.repo.prepare(source.bytes().inputStream()).use{preview->
            val job=launch{target.repo.restore(preview){entered.complete(Unit);release.await();target.store.save(it)}}
            entered.await();job.cancel();release.complete(Unit);job.join()
            val saved=target.store.load()!!;assertTrue(File(saved.bubbles.first().localUserAudioPath!!).isFile)
        }
    }
    @Test fun longChatAndStaleTemporaryDirectoriesRecoverWithoutTouchingCommittedAudio()=runBlocking {
        val source=fixture();val messages=(0 until 2000).map{ConversationBubble("m$it",if(it%2==0)ChatRole.USER else ChatRole.ASSISTANT,"Message $it")}
        val target=fixture();val pending=File(target.root,"utterance_recordings/chat_imports/.pending-abandoned").apply{mkdirs()}
        File(pending,"incomplete").writeText("abandoned")
        val keep=File(target.root,"utterance_recordings/chat_imports/keep").apply{mkdirs()};File(keep,"keep.wav").writeBytes(target.audio.readBytes())
        target.repo.prepare(source.bytes(SavedChatSession(sessionId="long",bubbles=messages)).inputStream()).use{preview->target.repo.restore(preview){target.store.save(it)}}
        assertEquals(messages,target.store.load()!!.bubbles);assertFalse(pending.exists());assertTrue(File(keep,"keep.wav").isFile)
    }
}
