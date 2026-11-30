package com.eloise.app.core

import com.eloise.app.core.provider.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.mockwebserver.*
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class ChatTransportTest {
    private fun request(stream:Boolean=true)=ChatStreamRequest("deepseek-chat",listOf(ChatMessage(ChatRole.USER,"Hello")),streaming=stream)
    private fun delta(text:String,reason:String?=null)="data: {\"choices\":[{\"delta\":{\"content\":\"$text\"},\"finish_reason\":${reason?.let{"\"$it\""} ?: "null"}}]}\n\n"
    private fun whole(reason:String="stop",content:String="Hello")="""{"choices":[{"message":{"content":"$content"},"finish_reason":"$reason"}]}"""
    private fun adapter(server:MockWebServer,client:OkHttpClient=OkHttpClient(),timeout:Long=180_000)=
        DeepSeekChatAdapter(client,{server.url("/").toString()},{"protocol-test-only"},requestTimeoutMs=timeout)
    private suspend fun failure(block:suspend()->Unit):IOException {
        val error=runCatching{block()}.exceptionOrNull()
        assertTrue("Expected IOException, got $error",error is IOException)
        return error as IOException
    }
    private suspend fun json(adapter:DeepSeekChatAdapter)=adapter.completeJson("deepseek-chat","Return JSON.","Hello",.2,32)

    @Test fun slowCollectorReceivesEveryDeltaInOrderAndExactlyOneCompletion()=runBlocking {
        MockWebServer().use{server->
            val pieces=(0 until 240).map{"word$it, 中文! "}
            server.enqueue(MockResponse().setBody(pieces.joinToString(""){delta(it)}+"data: [DONE]\n"));server.start()
            val received=mutableListOf<ChatStreamEvent>()
            adapter(server).streamChat(request()).collect{delay(2);received+=it}
            assertEquals(pieces,received.filterIsInstance<ChatStreamEvent.TextDelta>().map{it.delta})
            assertEquals(1,received.count{it is ChatStreamEvent.Completed});assertTrue(received.last() is ChatStreamEvent.Completed)
        }
    }
    @Test fun plainEofPreservesPartialTextButCannotClaimCompletion()=runBlocking {
        for(body in listOf(delta("First part."),delta("First part.")+": heartbeat\n\n"))MockWebServer().use{server->
            server.enqueue(MockResponse().setBody(body));server.start();val events=mutableListOf<ChatStreamEvent>()
            val e=failure{adapter(server).streamChat(request()).collect{events+=it}}
            assertEquals(listOf(ChatStreamEvent.TextDelta("First part.")),events);assertTrue(e.message!!.contains("未完成"))
        }
    }
    @Test fun explicitStopAtEofAndDoneOnlyServersAreBothCompatible()=runBlocking {
        for(body in listOf(delta("Hello","stop"),delta("Hello")+"data: [DONE]"))MockWebServer().use{server->
            server.enqueue(MockResponse().setChunkedBody(body,1));server.start()
            val events=adapter(server).streamChat(request()).toList()
            assertEquals("Hello",events.filterIsInstance<ChatStreamEvent.TextDelta>().joinToString(""){it.delta})
            assertTrue(events.last() is ChatStreamEvent.Completed)
        }
    }
    @Test fun abnormalFinishReasonsAreNotSuccessfulInAnyResponseMode()=runBlocking {
        for(reason in listOf("length","content_filter","insufficient_system_resource","aborted","tool_calls","unknown")) {
            for(mode in 0..2)MockWebServer().use{server->
                server.enqueue(MockResponse().setBody(if(mode==0)delta("Partial.",reason)+"data: [DONE]\n" else whole(reason)));server.start()
                val events=mutableListOf<ChatStreamEvent>()
                failure{if(mode==2)json(adapter(server))else adapter(server).streamChat(request(mode==0)).collect{events+=it}}
                assertFalse(events.any{it is ChatStreamEvent.Completed});assertEquals(1,server.requestCount)
            }
        }
    }
    @Test fun malformedOrErrorChunksFailWithoutExposingServerDetails()=runBlocking {
        for(tail in listOf("data: invalid\n\n","data: {\"error\":{\"message\":\"PRIVATE DETAIL\"}}\n\n",
            "data: {\"choices\":[{\"delta\":{\"content\":42}}]}\n\n"))MockWebServer().use{server->
            server.enqueue(MockResponse().setBody(delta("Visible.")+tail));server.start();val events=mutableListOf<ChatStreamEvent>()
            val e=failure{adapter(server).streamChat(request()).collect{events+=it}}
            assertFalse(e.message.orEmpty().contains("PRIVATE"));assertEquals(listOf(ChatStreamEvent.TextDelta("Visible.")),events)
        }
    }
    @Test fun emptyReasoningOnlyAndWhitespaceStreamsCannotComplete()=runBlocking {
        for(body in listOf("data: [DONE]\n",delta("   ")+"data: [DONE]\n",
            "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"internal\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n"))MockWebServer().use{server->
            server.enqueue(MockResponse().setBody(body));server.start();val events=mutableListOf<ChatStreamEvent>()
            failure{adapter(server).streamChat(request()).collect{events+=it}}
            assertFalse(events.any{it is ChatStreamEvent.Completed});assertFalse(events.toString().contains("internal"))
        }
    }
    @Test fun httpErrorsIncludingRetryAfterZeroNeverReplayOrExposeBody()=runBlocking {
        for(code in listOf(307,401,408,429,500,503))for(mode in 0..2)MockWebServer().use{server->
            server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After","0").setHeader("Location","/other").setBody("PRIVATE DETAIL"))
            server.enqueue(MockResponse().setBody(whole()));server.start()
            val e=failure{if(mode==2)json(adapter(server))else adapter(server).streamChat(request(mode==0)).toList()}
            assertTrue(e.message!!.contains(code.toString()));assertFalse(e.message!!.contains("PRIVATE"));assertEquals(1,server.requestCount)
        }
    }
    @Test fun enormousRetryAfterHeaderIsHandledWithoutIntegerOverflow()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After","9".repeat(200)));server.start()
            assertTrue(failure{adapter(server).streamChat(request()).toList()}.message!!.contains("503"));assertEquals(1,server.requestCount)
        }
    }
    @Test fun wholeRequestDeadlineBoundsHeaderAndBodyWaitsInAllModes()=runBlocking {
        for(mode in 0..2)for(bodyWait in listOf(false,true))MockWebServer().use{server->
            server.enqueue(if(bodyWait)MockResponse().setBody(if(mode==0)delta("Hello") else whole()).setBodyDelay(5,TimeUnit.SECONDS)
                else MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));server.start()
            val client=OkHttpClient.Builder().readTimeout(0,TimeUnit.SECONDS).build()
            withTimeout(4000){failure{if(mode==2)json(adapter(server,client,200))else adapter(server,client,200).streamChat(request(mode==0)).toList()}}
            assertEquals(1,server.requestCount);client.connectionPool.evictAll()
        }
    }
    @Test fun heartbeatTrafficCannotKeepAnUnfinishedReplyAliveForever()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().setChunkedBody(": ping\n\n".repeat(200_000),8192).throttleBody(8192,100,TimeUnit.MILLISECONDS));server.start()
            val bytes=java.util.concurrent.atomic.AtomicLong()
            val client=OkHttpClient.Builder().readTimeout(0,TimeUnit.SECONDS).addNetworkInterceptor{chain->
                val response=chain.proceed(chain.request());val body=response.body!!
                val source=object:ForwardingSource(body.source()){
                    override fun read(sink:Buffer,byteCount:Long):Long=super.read(sink,byteCount).also{if(it>0)bytes.addAndGet(it)}
                }.buffer()
                response.newBuilder().body(object:ResponseBody(){
                    override fun contentType()=body.contentType();override fun contentLength()=body.contentLength();override fun source()=source
                }).build()
            }.build()
            val e=withTimeout(5000){failure{adapter(server,client,1500).streamChat(request()).toList()}}
            assertTrue(e.message!!.contains("等待超时"))
            assertTrue("Heartbeat bytes must actually arrive before the deadline",bytes.get()>0)
            assertEquals(1,server.requestCount)
        }
    }
    @Test fun explicitStopCompletesWithoutWaitingForTheSocketToClose()=runBlocking {
        MockWebServer().use{server->val stop=delta("Hello","stop")
            server.enqueue(MockResponse().setBody(stop).setHeader("Content-Length","100000"));server.start()
            val events=withTimeout(4000){adapter(server,timeout=1500).streamChat(request()).toList()}
            assertEquals(listOf(ChatStreamEvent.TextDelta("Hello"),ChatStreamEvent.Completed("stop")),events)
        }
    }
    @Test fun cancellingAResponseBodyReadClosesOutstandingCalls()=runBlocking {
        for(mode in 0..2)MockWebServer().use{server->
            server.enqueue(MockResponse().setBody(if(mode==0)delta("Hello") else whole()).setBodyDelay(5,TimeUnit.SECONDS));server.start()
            val client=OkHttpClient.Builder().readTimeout(0,TimeUnit.SECONDS).build()
            val job=launch(Dispatchers.Default){if(mode==2)json(adapter(server,client))else adapter(server,client).streamChat(request(mode==0)).collect()}
            assertNotNull(withContext(Dispatchers.IO){server.takeRequest(2,TimeUnit.SECONDS)});delay(60)
            withTimeout(3000){job.cancelAndJoin();while(client.dispatcher.runningCallsCount()>0)delay(10)}
            assertTrue(job.isCancelled);assertEquals(1,server.requestCount)
        }
    }
    @Test fun declaredAndChunkedBodiesHaveAnEnforcedTotalSizeLimit()=runBlocking {
        for(mode in 0..2)for(chunked in listOf(false,true))MockWebServer().use{server->
            val data=if(mode==0)(": "+"x".repeat(60*1024)+"\n\n").repeat(35) else "x".repeat(2*1024*1024+1)
            server.enqueue(if(chunked)MockResponse().setChunkedBody(data,1024)else MockResponse().setBody(data));server.start()
            val e=failure{if(mode==2)json(adapter(server))else adapter(server).streamChat(request(mode==0)).toList()}
            assertTrue(e.message!!.contains("大小限制"));assertEquals(1,server.requestCount)
        }
    }
    @Test fun oversizedSseLineAndInvalidUtf8AreRejected()=runBlocking {
        for(body in listOf(Buffer().writeUtf8(delta("x".repeat(70*1024))),Buffer().writeByte(255).writeUtf8("\n")))MockWebServer().use{server->
            server.enqueue(MockResponse().setChunkedBody(body,256));server.start()
            failure{adapter(server).streamChat(request()).toList()};assertEquals(1,server.requestCount)
        }
    }
    @Test fun malformedJsonAndNonTextContentDoNotReturnPartialAnalysis()=runBlocking {
        for(body in listOf("{\"choices\":[",whole(content="   "),"{\"choices\":[{\"message\":{\"content\":42}}]}"))MockWebServer().use{server->
            server.enqueue(MockResponse().setBody(body));server.start();failure{json(adapter(server))}
        }
    }
    @Test fun unexpectedTransportExceptionsDoNotExposePrivateMessages()=runBlocking {
        val client=OkHttpClient.Builder().addInterceptor{throw IOException("PRIVATE TRANSPORT DETAIL")}.build()
        MockWebServer().use{server->server.start()
            val e=failure{adapter(server,client).streamChat(request()).toList()};assertFalse(e.message.orEmpty().contains("PRIVATE"))
        }
    }
}
