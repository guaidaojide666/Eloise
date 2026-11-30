package com.eloise.app.core

import com.eloise.app.core.provider.EdgeTtsAdapter
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EdgeConnectionRetryTest {
    private class Transport(private val outcomes: List<Any>) : WebSocket.Factory {
        var attempts=0
        var cancelled=0
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val result=outcomes[minOf(attempts++,outcomes.lastIndex)]
            val socket=object:WebSocket {
                override fun request()=request
                override fun queueSize()=0L
                override fun send(text:String):Boolean {
                    if(text.contains("Path:ssml"))when(result) {
                        "invalid"->listener.onMessage(this,byteArrayOf(127,127).toByteString())
                        "pending"->Unit
                        else->{val header="Path:audio\r\n".toByteArray()
                            listener.onMessage(this,(byteArrayOf(0,header.size.toByte())+header+byteArrayOf(1,2,3)).toByteString())
                            listener.onMessage(this,"Path:turn.end\r\n")}
                    }
                    return true
                }
                override fun send(bytes:ByteString)=true
                override fun close(code:Int,reason:String?)=true
                override fun cancel(){cancelled++}
            }
            when(result) {
                is Throwable->listener.onFailure(socket,result,null)
                is Int->listener.onFailure(socket,IOException(),Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(result).message("failure").build())
                "clock"->listener.onFailure(socket,IOException(),Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(403).message("clock")
                    .header("Date","Mon, 23 Nov 2026 08:00:00 GMT").build())
                else->listener.onOpen(socket,Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(101).message("open").build())
            }
            return socket
        }
        fun adapter()=EdgeTtsAdapter(OkHttpClient(),File("unused-edge-cache"),this)
    }
    @Test fun transientConnectionRetriesOnceBeforeReturningOneCompleteSentence()=runTest {
        val t=Transport(listOf(IOException("connection reset"),"ok"))
        assertArrayEquals(byteArrayOf(1,2,3),t.adapter().requestAudio("Hello","en-US-AvaNeural",1f))
        assertEquals(2,t.attempts); assertEquals(400L,testScheduler.currentTime)
    }
    @Test fun repeatedFailureHasFiniteAttemptsAndDoesNotHideTheError()=runTest {
        val t=Transport(listOf(503))
        val result=runCatching{t.adapter().requestAudio("Hello","en-US-AvaNeural",1f)}
        assertTrue(result.exceptionOrNull() is IOException);assertEquals(2,t.attempts)
    }
    @Test fun authRateLimitCertificateAndMalformedAudioAreNotRetried()=runTest {
        for(outcome in listOf(401,403,429,SSLHandshakeException("certificate"),"invalid")) {
            val t=Transport(listOf(outcome,"ok"))
            assertTrue(runCatching{t.adapter().requestAudio("Hello","en-US-AvaNeural",1f)}.isFailure)
            assertEquals(outcome.toString(),1,t.attempts)
        }
    }
    @Test fun clockCorrectionAndConnectionRetryTogetherStayBounded()=runTest {
        val t=Transport(listOf("clock",IOException("reset"),"ok"))
        assertArrayEquals(byteArrayOf(1,2,3),t.adapter().requestAudio("Hello","en-US-AvaNeural",1f))
        assertEquals(3,t.attempts)
        val denied=Transport(listOf("clock"))
        assertTrue(runCatching{denied.adapter().requestAudio("Hello","en-US-AvaNeural",1f)}.isFailure)
        assertEquals(2,denied.attempts)
    }
    @Test fun cancellingBackoffDoesNotStartAnotherRequest()=runTest {
        val t=Transport(listOf(IOException("reset"),"ok"))
        val job=launch{t.adapter().requestAudio("Hello","en-US-AvaNeural",1f)}
        runCurrent();assertEquals(1,t.attempts)
        job.cancelAndJoin();advanceUntilIdle();assertEquals(1,t.attempts)
    }
    @Test fun cancellingOrTimingOutPendingSocketClosesTransportWithoutRetry()=runTest {
        val t=Transport(listOf("pending"))
        val job=launch{t.adapter().requestAudio("Hello","en-US-AvaNeural",1f)}
        runCurrent();job.cancelAndJoin();assertEquals(1,t.cancelled);assertEquals(1,t.attempts)
        val timeout=Transport(listOf("pending"))
        assertTrue(runCatching{withTimeout(1_000){timeout.adapter().requestAudio("Hello","en-US-AvaNeural",1f)}}.exceptionOrNull() is TimeoutCancellationException)
        assertEquals(1,timeout.attempts);assertEquals(1,timeout.cancelled)
    }
}
