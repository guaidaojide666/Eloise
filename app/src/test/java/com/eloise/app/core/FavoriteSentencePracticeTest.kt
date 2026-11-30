package com.eloise.app.core

import com.eloise.app.core.audio.*
import com.eloise.app.core.learning.*
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.*
import com.eloise.app.core.storage.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteSentencePracticeTest {
    @get:Rule val temp=TemporaryFolder()
    private val text="I would like some coffee."
    private fun sentence()=FavoriteSentenceEntity(Hashing.sha256Hex(text),text,"我想喝咖啡。","FREE_TALK",1)
    private fun score()=PronunciationAssessmentResult.Scored(80,wordScores=listOf("I","would","like","some","coffee").map{WordPronunciationScore(it,80)},diagnoses=emptyList())
    private fun record(mode:SentencePracticeMode=SentencePracticeMode.READ)=SentencePracticeEntity(UUID.randomUUID().toString(),sentence().sentenceId,text,mode,text,1000,500,true,10,if(mode==SentencePracticeMode.READ)80 else null,if(mode==SentencePracticeMode.READ)"model" else null)

    @Test fun strictReadGatePreservesWordsNumbersAndForeignTextInsteadOfClaimingApproximateReadAsExact() {
        assertTrue(FavoritePracticeRules.readMatches(text,"I WOULD LIKE SOME COFFEE!"))
        assertFalse(FavoritePracticeRules.readMatches(text,"I like coffee"))
        assertFalse(FavoritePracticeRules.readMatches("I have 7 cups.","I have cups."))
        assertFalse(FavoritePracticeRules.readMatches(text,"I would like some coffee 茶"))
        assertFalse(FavoritePracticeRules.readMatches("I can't go.","I can not go."))
        assertTrue(FavoritePracticeRules.readMatches("I can't go.","I CAN’T GO."))
        assertFalse(FavoritePracticeRules.recognizedEnglish("coffee",3))
        assertFalse(FavoritePracticeRules.eligible("我想喝咖啡"));assertFalse(FavoritePracticeRules.eligible("word ".repeat(61)))
    }
    @Test fun silenceAndWrongPcmNeverPassSpeechGateButRealSignalIsInspectedAndDetectorAlwaysCloses() {
        val root=temp.newFolder();val format=PcmAudioFormat(16000,1,16)
        val wav=File(root,"sample.wav").apply{writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(32000),format))}
        var closed=false
        val detector=object:SpeechFrameDetector{override val engine="test";override fun accept(samples:FloatArray,endpoint:SpeechEndpoint)=endpoint.accept(samples,false);override fun close(){closed=true}}
        assertTrue(runCatching{FavoritePracticeAudio.inspect(wav,detector)}.isFailure);assertTrue(closed)
        wav.writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(32000){if(it%2==0)0 else 20},format))
        assertEquals(1000,FavoritePracticeAudio.inspect(wav,RmsSpeechDetector()).speechMs)
        wav.writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(32000),PcmAudioFormat(24000,1,16)))
        assertTrue(runCatching{FavoritePracticeAudio.inspect(wav,RmsSpeechDetector())}.isFailure)
    }
    @Test fun recordValidationRejectsWrongSentenceNoSpeechUnverifiedReadAndRetellScores() {
        record().validate()
        for(bad in listOf(record().copy(sentenceId="other"),record().copy(speechMs=0),record().copy(recognizedText="other words"),
            record(SentencePracticeMode.RETELL).copy(accuracy=90,accuracyModel="invented"),record().copy(accuracy=101)))assertTrue(runCatching{bad.validate()}.isFailure)
    }
    @Test fun verifiedReadStoresOneRecordingAndRetryIsIdempotentAndPlaybackDoesNotSave()=runTest {
        val f=fixture();f.session.playReference(true);runCurrent();assertEquals(listOf(.8f),f.rates);assertTrue(f.saved.isEmpty())
        f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent()
        assertTrue(f.session.state.value.attempt!!.saved);assertEquals(1,f.saved.size);assertEquals(listOf(text),f.evaluated)
        f.session.playAttempt();runCurrent();f.session.retrySave();runCurrent();assertEquals(1,f.saved.size)
        f.session.close().join();assertFalse(f.files.directory.exists());assertTrue(f.reference.exists())
    }
    @Test fun retellStoresRecognizedSpeechWithoutNumericalOrIndependentMasteryClaim()=runTest {
        val f=fixture(SentencePracticeMode.RETELL);f.spoken="Could I have a cup of coffee please"
        f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent()
        val record=f.saved.values.single();assertEquals(SentencePracticeMode.RETELL,record.mode);assertNull(record.accuracy)
        assertFalse(record.referenceUsedInWindow);assertTrue(f.evaluated.isEmpty())
        f.session.markReferenceUsed();f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent()
        assertTrue(f.saved.values.last().referenceUsedInWindow);f.session.close().join()
    }
    @Test fun missingRecognizerMismatchSilenceAndTooShortRetellNeverSaveRecords()=runTest {
        for(failure in listOf("missing","wrong","silence","short-retell")) {
            val f=fixture(if(failure=="short-retell")SentencePracticeMode.RETELL else SentencePracticeMode.READ)
            f.spoken=when(failure){"missing"->null;"wrong"->"I want tea";"short-retell"->"coffee";else->text};f.silent=failure=="silence"
            f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent()
            assertTrue(f.saved.isEmpty());assertTrue(f.evaluated.isEmpty());assertNotNull(f.session.state.value.error)
            f.session.close().join()
        }
    }
    @Test fun unavailableScoreKeepsRealPracticeButNeverInventsAccuracy()=runTest {
        val f=fixture();f.assessment=PronunciationAssessmentResult.Unavailable("model unavailable")
        f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent()
        assertTrue(f.session.state.value.attempt!!.saved);assertNull(f.saved.values.single().accuracy);f.session.close().join()
    }
    @Test fun persistenceFailureCanRetrySameAttemptWithoutReRecordingOrDuplicating()=runTest {
        val f=fixture();f.saveFails=true
        f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent()
        val id=f.session.state.value.attempt!!.record.practiceId
        assertFalse(f.session.state.value.attempt!!.saved);assertNotNull(f.session.state.value.error)
        f.saveFails=false;f.session.retrySave();runCurrent()
        assertEquals(id,f.saved.values.single().practiceId);assertTrue(f.session.state.value.attempt!!.saved)
        f.session.close().join()
    }
    @Test fun mismatchedScoringReferenceDoesNotPublishNumericAccuracy()=runTest {
        val f=fixture();f.assessment=PronunciationAssessmentResult.Scored(95,wordScores=listOf(WordPronunciationScore("tea",95)),diagnoses=emptyList())
        f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent()
        assertTrue(f.session.state.value.attempt!!.assessment is PronunciationAssessmentResult.Unavailable)
        assertNull(f.saved.values.single().accuracy);f.session.close().join()
    }
    @Test fun thirtySecondRecordingLimitAndRecognitionTimeoutUseTheAudioClock()=runTest {
        val f=fixture();f.session.startRecording();runCurrent();advanceTimeBy(30_001);runCurrent()
        assertTrue(f.session.state.value.attempt!!.saved);f.session.close().join()
        val g=fixture();g.recognitionGate=CompletableDeferred();g.session.startRecording();runCurrent();g.session.finishRecording();runCurrent()
        advanceTimeBy(120_001);runCurrent();assertNotNull(g.session.state.value.error);assertTrue(g.saved.isEmpty());g.session.close().join()
    }
    @Test fun closeDuringNonCancellableRecognitionOrSynthesisDiscardsLateResultAndAudio()=runTest {
        val f=fixture();val gate=CompletableDeferred<Unit>();f.recognitionGate=gate;f.nonCancellable=true
        f.session.startRecording();runCurrent();f.session.finishRecording();runCurrent();val close=f.session.close();runCurrent()
        gate.complete(Unit);runCurrent();close.join();assertTrue(f.saved.isEmpty());assertFalse(f.files.directory.exists())
        val g=fixture();val audio=CompletableDeferred<Unit>();g.referenceGate=audio
        g.session.playReference();runCurrent();val closing=g.session.close();runCurrent();audio.complete(Unit);runCurrent();closing.join()
        assertEquals(0,g.played);assertTrue(g.saved.isEmpty());assertTrue(g.reference.exists())
    }
    @Test fun learningBackupFourRoundTripsPracticeAndVersionsOneToThreeRemainChecksumCompatible()=runTest {
        var payload=LearningBackupPayload(favoriteSentences=listOf(sentence()),sentencePractices=listOf(record()))
        val manager=BackupManager(object:TransactionalLearningStore{override suspend fun readPayload()=payload;override suspend fun replaceAllAtomically(value:LearningBackupPayload){payload=value}})
        val raw=manager.exportBackupJson();payload=LearningBackupPayload();assertTrue(manager.validateAndRestore(raw).isSuccess)
        assertEquals(1,payload.sentencePractices.size)
        val current=EloiseJson.instance.encodeToJsonElement(LearningBackupPayload.serializer(),LearningBackupPayload()).jsonObject
        for(version in 1..3) {
            val old=JsonObject(current.filterKeys{it!="sentencePractices" && (version>=3 || it!="lessonReports") && (version>=2 || it!="reviews")})
            val backup=buildJsonObject{put("format","eloise.learning.backup");put("schemaVersion",version);put("exportedAtEpochMs",1);put("payload",old);put("payloadSha256",Hashing.sha256Hex(old.toString()))}
            assertTrue(manager.validateAndRestore(backup.toString()).isSuccess);assertTrue(payload.sentencePractices.isEmpty())
        }
    }
    @Test fun orphanDuplicateAndOldVersionPracticeInjectionCannotRestoreAnyData()=runTest {
        var writes=0
        val valid=LearningBackupPayload(favoriteSentences=listOf(sentence()),sentencePractices=listOf(record()))
        val manager=BackupManager(object:TransactionalLearningStore{override suspend fun readPayload()=valid;override suspend fun replaceAllAtomically(value:LearningBackupPayload){writes++}})
        fun envelope(payload:LearningBackupPayload,version:Int=4):String {val element=EloiseJson.instance.encodeToJsonElement(LearningBackupPayload.serializer(),payload)
            return buildJsonObject{put("format","eloise.learning.backup");put("schemaVersion",version);put("exportedAtEpochMs",1);put("payload",element);put("payloadSha256",Hashing.sha256Hex(element.toString()))}.toString()}
        for(raw in listOf(envelope(valid.copy(favoriteSentences=emptyList())),envelope(valid.copy(sentencePractices=valid.sentencePractices+valid.sentencePractices)),envelope(valid,3)))assertTrue(manager.validateAndRestore(raw).isFailure)
        assertEquals(0,writes)
    }
    private inner class Fixture(val scope:CoroutineScope,val dispatcher:CoroutineDispatcher,mode:SentencePracticeMode) {
        val files=WordPracticeFiles(temp.newFolder(),emptyList());val reference=File(temp.newFolder(),"reference.wav").apply{writeBytes(ByteArray(50))}
        val saved=linkedMapOf<String,SentencePracticeEntity>();val evaluated=mutableListOf<String>();val rates=mutableListOf<Float>()
        var spoken:String?=text;var silent=false;var saveFails=false;var played=0;var assessment:PronunciationAssessmentResult=score()
        var recognitionGate:CompletableDeferred<Unit>?=null;var referenceGate:CompletableDeferred<Unit>?=null;var nonCancellable=false
        var captured:File?=null
        val session=FavoriteSentencePractice(sentence(),mode,files,scope,object:WordPracticeCapture {
            override suspend fun start()=File(files.directory,"${UUID.randomUUID()}.wav").apply{parentFile!!.mkdirs();writeBytes(ByteArray(100));captured=this}
            override suspend fun stop()=captured!!
            override suspend fun cancel()=Unit
        },prepare={},inspect={if(silent)error("silence");SentenceAudioInfo(1000,500)},recognize={
            if(nonCancellable)withContext(NonCancellable){recognitionGate?.await()} else recognitionGate?.await();spoken
        },evaluate={_,reference->evaluated+=reference;assessment},persist={record,valid->check(valid());if(saveFails)error("disk");saved.putIfAbsent(record.practiceId,record);Unit},
            reference={_,speed->rates+=speed;withContext(NonCancellable){referenceGate?.await()};reference},play={_,valid->if(valid())played++},stopAudio={},now={10},io=dispatcher)
    }
    private fun TestScope.fixture(mode:SentencePracticeMode=SentencePracticeMode.READ)=Fixture(this,StandardTestDispatcher(testScheduler),mode)
}
