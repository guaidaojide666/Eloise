package com.eloise.app.core

import com.eloise.app.core.provider.*
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EdgePreconnectTest {
    private class Transport(private val outcomes:List<Any> = listOf("ok")):WebSocket.Factory {
        inner class Socket(val requestValue:Request,val listener:WebSocketListener,val index:Int):WebSocket {
            val sent=mutableListOf<String>();var cancellations=0
            override fun request()=requestValue
            override fun queueSize()=0L
            override fun send(text:String):Boolean {
                sent+=text
                if(text.contains("Path:ssml")) {
                    val header="Path:audio\r\n".toByteArray()
                    listener.onMessage(this,(byteArrayOf(0,header.size.toByte())+header+byteArrayOf((index+1).toByte(),0)).toByteString())
                    listener.onMessage(this,"Path:turn.end\r\n")
                }
                return true
            }
            override fun send(bytes:ByteString)=true
            override fun close(code:Int,reason:String?)=true
            override fun cancel(){cancellations++}
            fun fail(){listener.onFailure(this,IOException("closed while waiting for text"),null)}
        }
        val sockets=mutableListOf<Socket>()
        override fun newWebSocket(request:Request,listener:WebSocketListener):WebSocket {
            val socket=Socket(request,listener,sockets.size);sockets+=socket
            when(val outcome=outcomes[minOf(socket.index,outcomes.lastIndex)]) {
                is Throwable->listener.onFailure(socket,outcome,null)
                is Int->listener.onFailure(socket,IOException(),Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(outcome).message("failure").build())
                "opening"->Unit
                else->listener.onOpen(socket,Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(101).message("open").build())
            }
            return socket
        }
    }
    private fun TestScope.adapter(t:Transport)=EdgeTtsAdapter(OkHttpClient(),File("unused-preconnect-cache"),t,{it},StandardTestDispatcher(testScheduler))
    private suspend fun PreparedTtsReply.speak(text:String="A private phrase.",voice:String="en-US-AvaNeural")=
        protocol.streamDialoguePcm(flowOf(text),voice).filterIsInstance<TtsStreamChunk.PcmFrame>().toList()

    @Test fun preparationSendsOnlyConfigAndFirstPhraseClaimsOneConnection()=runTest {
        val t=Transport();val prepared=adapter(t).prepareReply(backgroundScope)
        try {
            assertEquals(1,t.sockets.size);assertEquals(1,t.sockets.single().sent.size)
            assertTrue(t.sockets.single().sent.single().contains("Path:speech.config"))
            assertFalse(t.sockets.single().sent.single().contains("A private phrase"))
            advanceTimeBy(2000);runCurrent()
            val frame=prepared.speak().single()
            assertTrue(frame.usedPreconnection);assertNotNull(frame.connectionWaitMs);assertNotNull(frame.submittedFirstAudioMs)
            assertEquals(1,t.sockets.size);assertEquals(1,t.sockets.single().sent.count{it.contains("Path:ssml")})
            assertFalse(prepared.protocol.supportsCachedStreamFallback)
        }finally{prepared.close()}
        assertEquals(1,t.sockets.single().cancellations)
    }
    @Test fun closeBeforeTextIsIdempotentAndCannotReopenForAStaleReply()=runTest {
        val t=Transport();val prepared=adapter(t).prepareReply(backgroundScope)
        prepared.close();prepared.close();runCurrent()
        assertEquals(1,t.sockets.single().cancellations)
        assertFalse(t.sockets.single().sent.any{it.contains("Path:ssml")})
        assertTrue(runCatching{prepared.speak()}.exceptionOrNull() is CancellationException)
        assertEquals(1,t.sockets.size)
    }
    @Test fun cancellingOwnerClosesAHandshakeThatHasNotFinished()=runTest {
        val t=Transport(listOf("opening"));val owner=CoroutineScope(SupervisorJob()+StandardTestDispatcher(testScheduler))
        val prepared=adapter(t).prepareReply(owner)
        owner.cancel();runCurrent();prepared.close()
        assertEquals(1,t.sockets.single().cancellations);assertTrue(t.sockets.single().sent.isEmpty())
    }
    @Test fun alreadyCancelledOwnerCannotOpenOrLaterReopenAConnection()=runTest {
        val t=Transport();val owner=CoroutineScope(SupervisorJob()+StandardTestDispatcher(testScheduler));owner.cancel()
        val prepared=adapter(t).prepareReply(owner)
        try {
            assertTrue(t.sockets.isEmpty())
            assertTrue(runCatching{prepared.speak()}.exceptionOrNull() is CancellationException)
            assertTrue(t.sockets.isEmpty())
        }finally{prepared.close()}
    }
    @Test fun idleExpiryClosesUnusedSocketAndActualSpeechUsesAFreshConnection()=runTest {
        val t=Transport();val prepared=adapter(t).prepareReply(backgroundScope)
        try {
            advanceTimeBy(15001);runCurrent()
            assertEquals(1,t.sockets.single().cancellations)
            val frame=prepared.speak().single()
            assertFalse(frame.usedPreconnection);assertEquals(2,t.sockets.size)
            assertFalse(t.sockets[0].sent.any{it.contains("Path:ssml")})
            assertEquals(1,t.sockets[1].sent.count{it.contains("Path:ssml")})
        }finally{prepared.close()}
    }
    @Test fun failedPreparationUsesTheSameFiniteRetryPolicyBeforeAnyPcm()=runTest {
        val t=Transport(listOf(IOException("reset"),"ok"));val prepared=adapter(t).prepareReply(backgroundScope)
        try {
            val output=prepared.speak();assertEquals(1,output.size);assertFalse(output.single().usedPreconnection)
            assertEquals(2,t.sockets.size);assertEquals(400L,testScheduler.currentTime)
        }finally{prepared.close()}
    }
    @Test fun permanentPreparationFailureIsNotBypassedByOpeningAnotherSocket()=runTest {
        for(status in listOf(401,429,SSLHandshakeException("certificate"))) {
            val t=Transport(listOf(status,"ok"));val prepared=adapter(t).prepareReply(backgroundScope)
            try {assertTrue(runCatching{prepared.speak()}.exceptionOrNull() is IOException);assertEquals(1,t.sockets.size)}
            finally{prepared.close()}
        }
    }
    @Test fun remoteCloseAfterHandshakeDoesNotSendSsmlOnADeadSocket()=runTest {
        val t=Transport();val prepared=adapter(t).prepareReply(backgroundScope)
        t.sockets.single().fail()
        try {
            assertEquals(1,prepared.speak().size);assertEquals(2,t.sockets.size)
            assertFalse(t.sockets[0].sent.any{it.contains("Path:ssml")})
        }finally{prepared.close()}
    }
    @Test fun parallelReplyPreparationsCannotExchangeTextVoicesOrAudio()=runTest {
        val t=Transport();val adapter=adapter(t)
        val a=adapter.prepareReply(backgroundScope);val b=adapter.prepareReply(backgroundScope)
        try {
            val aAudio=a.speak("Only alpha.","en-US-AvaNeural").single()
            val bAudio=b.speak("Only beta.","zh-CN-XiaoyiNeural").single()
            assertArrayEquals(byteArrayOf(1,0),aAudio.pcmBytes);assertArrayEquals(byteArrayOf(2,0),bAudio.pcmBytes)
            val first=t.sockets[0].sent.last();val second=t.sockets[1].sent.last()
            assertTrue(first.contains("Only alpha.") && first.contains("AvaNeural"));assertFalse(first.contains("Only beta."))
            assertTrue(second.contains("Only beta.") && second.contains("XiaoyiNeural"));assertFalse(second.contains("Only alpha."))
        }finally{a.close();b.close()}
    }
    @Test fun laterPhraseUsesANewSocketRatherThanReusingTheFinishedFirstExchange()=runTest {
        val t=Transport();val prepared=adapter(t).prepareReply(backgroundScope)
        try {
            val frames=prepared.protocol.streamDialoguePcm(flowOf("First phrase.","Second phrase."),"en-US-AvaNeural").filterIsInstance<TtsStreamChunk.PcmFrame>().toList()
            assertEquals(listOf(true,false),frames.map{it.usedPreconnection});assertEquals(2,t.sockets.size)
            assertTrue(t.sockets[0].sent.last().contains("First phrase."));assertTrue(t.sockets[1].sent.last().contains("Second phrase."))
        }finally{prepared.close()}
    }
}
