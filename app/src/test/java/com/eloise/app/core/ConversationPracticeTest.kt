package com.eloise.app.core

import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationPracticeTest {
    @Test fun readbackAllowsMinorAsrDifferencesAndContractionsButNotWrongLanguageOrPartialReply() {
        assertTrue(ReadingMatch.accepts("I'm happy to try.","I am happy to try!"))
        assertTrue(ReadingMatch.accepts("Mark is going to see an elephant.","Mark is going to see elephant."))
        assertFalse(ReadingMatch.accepts("I went to the park yesterday.","我昨天去了公园"))
        assertFalse(ReadingMatch.accepts("I went to the park yesterday.","I went"))
        assertFalse(ReadingMatch.accepts("I I I", "I"))
        assertFalse(ReadingMatch.accepts("Hello", ""))
    }
    @Test fun translationAndReadbackDoNotSendAnythingAndRequireASeparateRecording() = runTest {
        val directory=Files.createTempDirectory("eloise-practice").toFile()
        val original=directory.resolve("chinese.wav").apply{writeBytes(ByteArray(200))}
        val english=directory.resolve("read.wav").apply{writeBytes(ByteArray(200))}
        var recognized="I am happy to try."
        var asrCalls=0
        val service=ConversationPractice(chat(),object:AsrProtocol {
            override suspend fun transcribeWavFile(audioWavFile:java.io.File):AsrTranscription{asrCalls++;return AsrTranscription(null,recognized,null)}
        },{"model"},{2})
        try {
            val reference=service.translate("我很想试试")
            assertEquals("I'm happy to try.",reference.english)
            assertEquals(0,asrCalls)
            assertTrue(runCatching{service.verifyRead(original,reference,original)}.isFailure)
            assertEquals(0,asrCalls)
            recognized="我想试试"
            assertTrue(runCatching{service.verifyRead(english,reference,original)}.isFailure)
            recognized="I am happy to try."
            val verified=service.verifyRead(english,reference,original)
            verified.consume()
            assertThrows(IllegalStateException::class.java){verified.consume()}
            assertTrue(runCatching{service.translate("only English")}.isFailure)
        } finally {original.delete();english.delete();directory.delete()}
    }
    @Test fun helperRequestsHaveAnOverallTimeoutAndRejectMalformedReferences() = runTest {
        val service=ConversationPractice(chat(wait=true),object:AsrProtocol{
            override suspend fun transcribeWavFile(audioWavFile:java.io.File):AsrTranscription=error("Unused")
        },{"model"},{2})
        val result=async{runCatching{service.translate("我很想试试")}}
        runCurrent();advanceTimeBy(45_001);runCurrent()
        assertTrue(result.await().exceptionOrNull()!!.message!!.contains("超时"))
        assertThrows(IllegalArgumentException::class.java){PracticeReference("中文提示","解释").validated()}
    }
    @Test fun backupPreviewDoesNotMutateDataAndBoundedReaderAcceptsUtf8Bom() = runTest {
        var writes=0
        val manager=BackupManager(object:TransactionalLearningStore {
            override suspend fun readPayload()=LearningBackupPayload()
            override suspend fun replaceAllAtomically(payload:LearningBackupPayload){writes++}
        })
        val raw=manager.exportBackupJson()
        manager.validate(raw)
        assertEquals(0,writes)
        assertEquals(raw,LearningBackupFiles.read(ByteArrayInputStream(("\uFEFF"+raw).toByteArray())))
        assertTrue(manager.validateAndRestore(raw).isSuccess)
        assertEquals(1,writes)
        assertThrows(IllegalArgumentException::class.java){LearningBackupFiles.read(ByteArrayInputStream(ByteArray(LearningBackupFiles.MAX_BYTES+1)))}
    }
    private fun chat(wait:Boolean=false)=object:ChatProtocol {
        override fun streamChat(request:ChatStreamRequest)=emptyFlow<ChatStreamEvent>()
        override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String {
            if(wait)awaitCancellation()
            return """{"english":"I'm happy to try.","explanationZh":"简短的英文回应。"}"""
        }
    }
}
