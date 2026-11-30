package com.eloise.app.core

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.learning.*
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.provider.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class WordPronunciationPracticeTest {
    @get:Rule val temp=TemporaryFolder()
    private val format=PcmAudioFormat(16000,1,16)
    private fun wav(file:File,ms:Int=1000)=file.apply {parentFile.mkdirs();writeBytes(WavCodec.encodePcm16ToWavBytes(ByteArray(ms*32){(it%117+1).toByte()},format))}
    private fun score(word:String="tea",n:Int=82,start:Long=200,end:Long=400)=PronunciationAssessmentResult.Scored(n,
        wordScores=listOf(WordPronunciationScore(word,n,startMs=start,endMs=end)),diagnoses=emptyList(),
        phoneScores=listOf(PhonePronunciationScore(word,"T",n,start,end)))

    @Test fun repeatedWordTargetsAndOriginalCropUseTheSelectedOccurrenceWithoutChangingSource() {
        val root=temp.newFolder();val original=wav(File(root,"recordings/source.wav"));val bytes=original.readBytes()
        val scored=PronunciationAssessmentResult.Scored(60,wordScores=listOf(
            WordPronunciationScore("tea",30,startMs=100,endMs=300),WordPronunciationScore("tea",90,startMs=600,endMs=800)),
            diagnoses=emptyList(),phoneScores=listOf(PhonePronunciationScore("tea","T",30,100,300),PhonePronunciationScore("tea","T",90,600,800)))
        val target=WordPracticeTarget.from(scored,1,original.path)
        assertEquals(1,target.occurrence);assertEquals(90,target.phones.single().accuracyScore)
        val files=WordPracticeFiles(File(root,"cache"),listOf(File(root,"recordings")))
        val clip=files.originalClip(target)
        assertArrayEquals(WavCodec.decodePcm16(bytes).pcm.copyOfRange(540*32,860*32),WavCodec.decodePcm16(clip.readBytes()).pcm)
        assertArrayEquals(bytes,original.readBytes());files.close();assertTrue(original.exists());assertFalse(files.directory.exists())
    }
    @Test fun invalidAndExternalAudioNeverFallsBackToAnotherFileOrDeletesOriginal() {
        val root=temp.newFolder();val original=wav(File(root,"outside.wav"));val files=WordPracticeFiles(File(root,"cache"),listOf(File(root,"allowed")))
        val target=WordPracticeTarget.from(score(),0,original.path)
        assertTrue(runCatching{files.originalClip(target)}.isFailure)
        assertTrue(runCatching{files.delete(original)}.isFailure)
        val allowed=wav(File(root,"allowed/recording.wav"))
        for(bounds in listOf(0L to 0L,-1L to 100L,500L to 2000L)) {
            val invalid=target.copy(originalAudioPath=allowed.path,word=target.word.copy(startMs=bounds.first,endMs=bounds.second))
            assertTrue(runCatching{files.originalClip(invalid)}.isFailure)
        }
        files.close();assertTrue(original.exists());assertTrue(allowed.exists())
    }
    @Test fun verifiedAttemptUsesOnlyTargetAndReplacesOnlyItsOwnPreviousRecording()=runTest {
        val f=fixture();val original=f.original.readBytes()
        f.practice.startRecording();runCurrent();assertEquals(WordPracticePhase.RECORDING,f.practice.state.value.phase)
        f.practice.finishRecording();runCurrent()
        val first=f.practice.state.value.attempt!!
        assertEquals(listOf("tea"),f.evaluated);assertEquals("tea",first.recognized);assertTrue(first.result is PronunciationAssessmentResult.Scored)
        f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
        assertFalse(first.wav.exists());assertTrue(f.practice.state.value.attempt!!.wav.exists())
        assertArrayEquals(original,f.original.readBytes());assertEquals(82,f.practice.target.word.accuracyScore)
        f.practice.close().join();assertTrue(f.original.exists());assertFalse(f.files.directory.exists())
    }
    @Test fun missingRecognitionWrongWordAndRepeatedWordsNeverBecomeNumericScores()=runTest {
        for(spoken in listOf(null,"","coffee","tea tea","tea 42","茶 tea")) {
            val f=fixture();f.spoken=spoken
            f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
            assertTrue(f.evaluated.isEmpty());assertTrue(f.practice.state.value.attempt!!.result is PronunciationAssessmentResult.Unavailable)
            assertEquals(WordPracticePhase.IDLE,f.practice.state.value.phase);f.practice.close().join()
        }
        assertFalse(WordPronunciationPractice.matches("can't","can not"))
        assertTrue(WordPronunciationPractice.matches("can't","CAN’T."))
        assertFalse(WordPronunciationPractice.matches("tea","tea عربي"))
        assertTrue(WordPronunciationPractice.matches("tea","Tea."))
    }
    @Test fun unavailableOrMismatchedModelResultStaysUnavailableAndAllowsAnotherRecording()=runTest {
        for(result in listOf(PronunciationAssessmentResult.Unavailable("quiet"),score("coffee"))) {
            val f=fixture();f.result=result
            f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
            assertTrue(f.practice.state.value.attempt!!.result is PronunciationAssessmentResult.Unavailable)
            f.result=score();f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
            assertTrue(f.practice.state.value.attempt!!.result is PronunciationAssessmentResult.Scored);f.practice.close().join()
        }
    }
    @Test fun tooShortRecordingOrRecognitionFailureReturnsToIdleWithoutInventingResult()=runTest {
        for(short in listOf(false,true)) {
            val f=fixture();f.capture.short=short;f.recognizeError=!short
            f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
            assertNull(f.practice.state.value.attempt);assertNotNull(f.practice.state.value.error)
            assertEquals(WordPracticePhase.IDLE,f.practice.state.value.phase)
            f.capture.short=false;f.recognizeError=false;f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
            assertNotNull(f.practice.state.value.attempt);f.practice.close().join()
        }
    }
    @Test fun assessmentTimeoutIsVisibleAndRetryWorks()=runTest {
        val f=fixture();f.evaluateGate=CompletableDeferred()
        f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
        advanceTimeBy(90_000);runCurrent()
        assertEquals(WordPracticePhase.IDLE,f.practice.state.value.phase);assertNotNull(f.practice.state.value.error)
        f.evaluateGate=null;f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
        assertTrue(f.practice.state.value.attempt!!.result is PronunciationAssessmentResult.Scored);f.practice.close().join()
    }
    @Test fun recordingAutomaticallyStopsAndScoresAtFifteenSeconds()=runTest {
        val f=fixture();f.practice.startRecording();runCurrent();advanceTimeBy(15_000);runCurrent()
        assertEquals(1,f.capture.stops);assertFalse(f.capture.recording);assertNotNull(f.practice.state.value.attempt)
        f.practice.close().join()
    }
    @Test fun closingDuringLateNonCancellableSynthesisPreventsPlaybackAndPreservesSharedCache()=runTest {
        val f=fixture();val gate=CompletableDeferred<File>();f.referenceGate=gate
        f.practice.playReference(true);runCurrent();val closing=f.practice.close();runCurrent()
        gate.complete(f.cached);runCurrent();closing.join()
        assertTrue(f.played.isEmpty());assertTrue(f.cached.exists());assertTrue(f.original.exists());assertFalse(f.files.directory.exists())
    }
    @Test fun stoppingPreparationAndRecordingCannotBeUndoneByLateAudio()=runTest {
        val f=fixture();val gate=CompletableDeferred<File>();f.referenceGate=gate
        f.practice.playReference();runCurrent();f.practice.stopPlayback();f.practice.startRecording();runCurrent()
        gate.complete(f.cached);runCurrent()
        assertTrue(f.played.isEmpty());assertEquals(WordPracticePhase.RECORDING,f.practice.state.value.phase)
        f.practice.close().join();assertFalse(f.capture.recording)
    }
    @Test fun closeDuringLateScoringDoesNotPublishAnAttemptAndRemovesItsAudio()=runTest {
        val f=fixture();val gate=CompletableDeferred<Unit>();f.evaluateGate=gate;f.ignoreEvaluationCancellation=true
        f.practice.startRecording();runCurrent();f.practice.finishRecording();runCurrent()
        val closing=f.practice.close();runCurrent();gate.complete(Unit);runCurrent();closing.join()
        assertNull(f.practice.state.value.attempt);assertFalse(f.files.directory.exists());assertTrue(f.original.exists())
    }
    @Test fun referenceSpeedsAndMissingOriginalDoNotRequireAnAssessmentOrDeleteCachedTts()=runTest {
        val f=fixture(originalAvailable=false)
        f.practice.playOriginal();runCurrent();assertNotNull(f.practice.state.value.error)
        f.practice.playReference();runCurrent();f.practice.playReference(true);runCurrent()
        assertEquals(listOf(1f,.8f),f.referenceSpeeds);assertEquals(2,f.played.size);assertTrue(f.evaluated.isEmpty())
        f.practice.close().join();assertTrue(f.cached.exists())
    }

    private inner class Capture(val files:WordPracticeFiles):WordPracticeCapture {
        var recording=false;var stops=0;var short=false;var file:File?=null
        override suspend fun start():File {recording=true;return wav(File(files.directory,"attempts/${java.util.UUID.randomUUID()}.wav"),500).also{file=it}}
        override suspend fun stop():File {stops++;recording=false;if(short)error("too short");return file!!}
        override suspend fun cancel(){recording=false}
    }
    private inner class Fixture(val files:WordPracticeFiles,val original:File,val cached:File) {
        var spoken:String?="tea";var result:PronunciationAssessmentResult=score();var recognizeError=false
        var evaluateGate:CompletableDeferred<Unit>?=null;var ignoreEvaluationCancellation=false
        var referenceGate:CompletableDeferred<File>?=null
        val evaluated=mutableListOf<String>();val played=mutableListOf<File>();val referenceSpeeds=mutableListOf<Float>()
        val capture=Capture(files);lateinit var practice:WordPronunciationPractice
    }
    private fun TestScope.fixture(originalAvailable:Boolean=true):Fixture {
        val root=temp.newFolder();val original=wav(File(root,"recordings/original.wav"));val cached=wav(File(root,"tts.wav"))
        val f=Fixture(WordPracticeFiles(File(root,"cache"),listOf(File(root,"recordings"))),original,cached)
        f.practice=WordPronunciationPractice(WordPracticeTarget.from(score(),0,if(originalAvailable)original.path else null),
            f.files,backgroundScope,this,f.capture,prepare={},recognize={if(f.recognizeError)error("recognizer failed");f.spoken},
            evaluate={_,word->f.evaluated+=word;f.evaluateGate?.let{if(f.ignoreEvaluationCancellation)withContext(NonCancellable){it.await()} else it.await()};f.result},
            reference={_,speed->f.referenceSpeeds+=speed;f.referenceGate?.let{withContext(NonCancellable){it.await()}} ?: cached},
            play={file,valid->if(valid())f.played+=file},stopAudio={},io=StandardTestDispatcher(testScheduler))
        return f
    }
}
