package com.eloise.app.core

import com.eloise.app.core.provider.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EdgeStreamingProtocolTest {
    private class Transport(private val outcomes:List<String>):WebSocket.Factory {
        var attempts=0;var cancellations=0
        lateinit var listener:WebSocketListener;lateinit var socket:WebSocket
        override fun newWebSocket(request:Request,listener:WebSocketListener):WebSocket {
            this.listener=listener
            val outcome=outcomes[minOf(attempts++,outcomes.lastIndex)]
            socket=object:WebSocket {
                override fun request()=request
                override fun queueSize()=0L
                override fun send(text:String):Boolean {
                    if(text.contains("Path:ssml"))when(outcome) {
                        "oversize"->audio(ByteArray(256*1024))
                        "ok"->{audio(byteArrayOf(1,2));listener.onMessage(this,"Path:turn.end\r\n")}
                        "pending"->audio(byteArrayOf(1,2))
                    }
                    return true
                }
                override fun send(bytes:ByteString)=true
                override fun close(code:Int,reason:String?)=true
                override fun cancel(){cancellations++}
            }
            if(outcome=="fail")listener.onFailure(socket,IOException("reset"),null)
            else listener.onOpen(socket,Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(101).message("open").build())
            return socket
        }
        fun audio(payload:ByteArray){val header="Path:audio\r\n".toByteArray();listener.onMessage(socket,(byteArrayOf(0,header.size.toByte())+header+payload).toByteString())}
        fun fail(){listener.onFailure(socket,IOException("reset after audio"),null)}
    }
    private fun TestScope.adapter(t:Transport)=EdgeTtsAdapter(OkHttpClient(),File("unused-edge-stream-cache"),t,{it},StandardTestDispatcher(testScheduler))
    @Test fun firstPcmIsDeliveredWhileSocketAndTextInputRemainOpenAndCancellationClosesBoth()=runTest {
        val t=Transport(listOf("pending"));var inputCancelled=false;val output=mutableListOf<TtsStreamChunk>()
        val adapter=adapter(t);assertFalse(adapter.supportsCachedStreamFallback)
        val job=launch{adapter.streamDialoguePcm(flow{try{emit("Hello there.");awaitCancellation()}finally{inputCancelled=true}},"en-US-AvaNeural").collect{output+=it}}
        runCurrent();assertEquals(1,output.size);assertTrue(output.single() is TtsStreamChunk.PcmFrame)
        assertNotNull((output.single() as TtsStreamChunk.PcmFrame).firstNetworkAudioMs)
        job.cancelAndJoin();assertTrue(inputCancelled);assertEquals(1,t.attempts);assertEquals(1,t.cancellations)
    }
    @Test fun failureAfterAnyPcmDoesNotRetryOrSignalSuccessfulCompletion()=runTest {
        val t=Transport(listOf("pending","ok"));val output=mutableListOf<TtsStreamChunk>();var error:Throwable?=null
        val job=launch{try{adapter(t).streamDialoguePcm(flowOf("Hello there."),"en-US-AvaNeural").collect{output+=it}}catch(e:Throwable){error=e}}
        runCurrent();assertEquals(1,output.size);t.fail();advanceUntilIdle();job.join()
        assertTrue(error is IOException);assertEquals(1,t.attempts);assertEquals(1,output.size)
        assertFalse(output.any{it is TtsStreamChunk.Completed})
    }
    @Test fun transientFailureBeforePcmRetriesOnceWithoutDuplicatingOutput()=runTest {
        val t=Transport(listOf("fail","ok"))
        val output=adapter(t).streamDialoguePcm(flowOf("Hello there."),"en-US-AvaNeural").toList()
        assertEquals(2,t.attempts);assertEquals(400,testScheduler.currentTime)
        assertEquals(1,output.count{it is TtsStreamChunk.PcmFrame});assertTrue(output.last() is TtsStreamChunk.Completed)
    }
    @Test fun invalidOversizedPacketIsNotRetried()=runTest {
        val t=Transport(listOf("oversize","ok"))
        assertTrue(runCatching{adapter(t).streamDialoguePcm(flowOf("Hello there."),"en-US-AvaNeural").toList()}.exceptionOrNull() is IOException)
        assertEquals(1,t.attempts)
    }
    @Test fun pendingRequestTimeoutCancelsSocketAndNeverRetries()=runTest {
        val t=Transport(listOf("pending","ok"));var failure:Throwable?=null
        launch{try{withTimeout(1000){adapter(t).streamDialoguePcm(flowOf("Hello there."),"en-US-AvaNeural").toList()}}catch(e:Throwable){failure=e}}
        advanceUntilIdle();assertTrue(failure is TimeoutCancellationException);assertEquals(1,t.attempts);assertEquals(1,t.cancellations)
    }
    @Test fun asynchronouslyFailingInputCanReleaseDecoderScopeAndRetryBeforePcm()=runTest {
        val t=Transport(listOf("fail","ok"))
        val adapter=EdgeTtsAdapter(OkHttpClient(),File("unused-edge-stream-cache"),t,{input->channelFlow {
            launch{input.collect{send(it)}}
        }},StandardTestDispatcher(testScheduler))
        val output=withTimeout(1000){adapter.streamDialoguePcm(flowOf("Hello there."),"en-US-AvaNeural").toList()}
        assertEquals(2,t.attempts);assertEquals(1,output.count{it is TtsStreamChunk.PcmFrame})
        assertTrue(output.last() is TtsStreamChunk.Completed)
    }
    @Test fun asynchronouslyFailingDecoderDoesNotWaitForNetworkDeadlineOrRetry()=runTest {
        val t=Transport(listOf("ok"))
        val adapter=EdgeTtsAdapter(OkHttpClient(),File("unused-edge-stream-cache"),t,{input->channelFlow {
            launch{input.collect{send(it)};throw IOException("Decoder rejected tail")}
        }},StandardTestDispatcher(testScheduler))
        val error=runCatching{withTimeout(1000){adapter.streamDialoguePcm(flowOf("Hello there."),"en-US-AvaNeural").toList()}}.exceptionOrNull()
        assertTrue(error is IOException);assertEquals(1,t.attempts)
        assertTrue(testScheduler.currentTime<1000)
    }
}
