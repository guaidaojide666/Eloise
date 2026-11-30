package com.eloise.app.core

import com.eloise.app.core.pipeline.ConversationalSpeech
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.AppConfigurationState
import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationalVoiceTest {
    @Test fun explicitAsrChoiceUsesOnlySelectedEngineAndKeepsOriginalGrammar()=runTest {
        var cloudCalls=0;var localCalls=0;var mode=ConversationAsrMode.CLOUD
        val cloud=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File)=AsrTranscription(null,"no no I mean doesn't you miss home?",null).also{cloudCalls++}}
        val local=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File)=AsrTranscription(null,"NO NO I MEAN THOUSAND YOU MISS HOME",null).also{localCalls++}}
        val router=ConversationAsr(cloud,local){mode}
        assertTrue(router.transcribeWavFile(File("fixture.wav")).text.contains("doesn't you"));assertEquals(1,cloudCalls);assertEquals(0,localCalls)
        mode=ConversationAsrMode.LOCAL;assertTrue(router.transcribeWavFile(File("fixture.wav")).text.contains("THOUSAND"));assertEquals(1,cloudCalls);assertEquals(1,localCalls)
    }
    @Test fun localFailureDoesNotSilentlyUploadOrRetryCloud()=runTest {
        var cloudCalls=0
        val cloud=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription{cloudCalls++;error("not expected")}}
        val local=object:AsrProtocol{override suspend fun transcribeWavFile(audioWavFile:File):AsrTranscription=error("missing local model")}
        assertTrue(runCatching{ConversationAsr(cloud,local){ConversationAsrMode.LOCAL}.transcribeWavFile(File("fixture.wav"))}.isFailure)
        assertEquals(0,cloudCalls)
    }
    @Test fun shortSentencesAndClausesShareOneRequestWithoutChangingWords()=runTest {
        val parts=listOf("Yeah, I do.","Especially when I get home late,","and there's nobody to talk to.")
        assertEquals(listOf(parts.joinToString(" ")),ConversationalSpeech.phrases(parts.asFlow()).toList())
        assertTrue(ConversationalSpeech.INSTRUCTIONS.contains("not a listening exercise"))
    }
    @Test fun longRepliesFlushInOrderAndCancelledPendingSpeechIsNeverEmitted()=runTest {
        val parts=listOf("a".repeat(130),"b".repeat(130),"c".repeat(40))
        val result=ConversationalSpeech.phrases(parts.asFlow()).toList()
        assertEquals(parts.joinToString(" "),result.joinToString(" "));assertEquals(2,result.size)
        val emitted=mutableListOf<String>()
        val job=launch{ConversationalSpeech.phrases(flow{emit("Don't play this cancelled reply.");awaitCancellation()}).toList(emitted)}
        runCurrent();job.cancelAndJoin();assertTrue(emitted.isEmpty())
    }
    @Test fun oldSettingsDefaultToExplicitCloudAndLocalChoiceRoundTrips() {
        assertEquals(ConversationAsrMode.CLOUD,EloiseJson.instance.decodeFromString<AppConfigurationState>("{}").conversationAsrMode)
        val local=AppConfigurationState(conversationAsrMode=ConversationAsrMode.LOCAL)
        assertEquals(local,EloiseJson.instance.decodeFromString<AppConfigurationState>(EloiseJson.instance.encodeToString(local)))
    }
}
