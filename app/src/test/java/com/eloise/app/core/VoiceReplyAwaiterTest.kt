package com.eloise.app.core

import com.eloise.app.core.pipeline.*
import com.eloise.app.core.provider.ChatRole
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceReplyAwaiterTest {
    private fun draft()=PendingVoiceDraft("draft","s","/test.wav","Hello",true,false)
    @Test fun editingCanExceedTwoMinutesThenSendAndWaitForActualReply()=runTest {
        val state=MutableStateFlow(LiveSessionUiState(activeStatusText="ASR"));var confirmations=0
        val result=async{awaitVoiceReply(state,1,0){confirmations++}};runCurrent()
        state.value=state.value.copy(pendingVoice=draft(),activeStatusText="Confirm");runCurrent()
        advanceTimeBy(300_000);runCurrent();assertFalse(result.isCompleted);assertEquals(1,confirmations)
        state.value=state.value.copy(pendingVoice=null,activeStatusText="Sending");runCurrent()
        advanceTimeBy(10_000);state.value=state.value.copy(activeStatusText=null,bubbles=listOf(
            ConversationBubble("u",ChatRole.USER,"Hello"),ConversationBubble("a",ChatRole.ASSISTANT,"Hi")))
        runCurrent();assertTrue(result.await())
    }
    @Test fun validationRetryCanReturnToAnotherUnboundedConfirmationWait()=runTest {
        val state=MutableStateFlow(LiveSessionUiState(pendingVoice=draft(),activeStatusText="Confirm"))
        val result=async{awaitVoiceReply(state,1,0){}};runCurrent()
        state.value=state.value.copy(pendingVoice=null,activeStatusText="Sending");runCurrent()
        state.value=state.value.copy(pendingVoice=draft(),activeStatusText="Confirm",errorBanner="Missing key");runCurrent()
        advanceTimeBy(300_000);runCurrent();assertFalse(result.isCompleted)
        state.value=state.value.copy(pendingVoice=null,activeStatusText=null,discardedRecordingRevision=1);runCurrent()
        assertFalse(result.await())
    }
    @Test fun actualAsrNetworkWaitStillTimesOutAndCancellationPropagates()=runTest {
        val state=MutableStateFlow(LiveSessionUiState(activeStatusText="ASR"))
        val result=async{runCatching{awaitVoiceReply(state,1,0){}}};runCurrent();advanceTimeBy(120_001);runCurrent()
        assertTrue(result.await().exceptionOrNull() is TimeoutCancellationException)
        state.value=state.value.copy(pendingVoice=draft())
        val waiting=async{awaitVoiceReply(state,1,0){}};runCurrent();waiting.cancelAndJoin();assertTrue(waiting.isCancelled)
    }
    @Test fun ignoredSpeechReturnsWithoutAReplyAndServiceErrorRemainsAnError()=runTest {
        val ignored=MutableStateFlow(LiveSessionUiState(discardedRecordingRevision=2))
        assertFalse(awaitVoiceReply(ignored,1,1){error("Unexpected confirmation")})
        val failed=MutableStateFlow(LiveSessionUiState(errorBanner="ASR failure"))
        assertEquals("ASR failure",runCatching{awaitVoiceReply(failed,1,0){}}.exceptionOrNull()!!.message)
    }
}
