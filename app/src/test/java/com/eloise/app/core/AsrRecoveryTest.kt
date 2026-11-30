package com.eloise.app.core

import com.eloise.app.core.provider.*
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AsrRecoveryTest {
    @get:Rule val temp=TemporaryFolder()
    private fun wav()=temp.newFile().also{it.writeBytes(ByteArray(100){1})}
    private fun adapter(server:MockWebServer,client:OkHttpClient=OkHttpClient(),timeout:Long=45_000)=
        DeepSeekAsrAdapter(client,{server.url("/").toString()},{"test-only-not-a-credential"},requestTimeoutMs=timeout)
    private fun ok()=MockResponse().setBody("""{"text":"no no I mean doesn't you miss home?","duration_ms":3000}""")
    @Test fun busyRejectionRetriesSameAudioExactlyOnceAndPreservesTranscript()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After","0"));server.enqueue(ok());server.start()
            val file=wav();val result=adapter(server).transcribeWavFile(file)
            assertEquals("no no I mean doesn't you miss home?",result.text);assertEquals(3000L,result.durationMs)
            val first=server.takeRequest();val second=server.takeRequest()
            assertEquals("/v1/tools/asr",first.path);assertEquals(first.body.readByteString(),second.body.readByteString());assertEquals(2,server.requestCount)
        }
    }
    @Test fun twoBusyRepliesStopAndServerBodyIsNotExposed()=runBlocking {
        MockWebServer().use{server->repeat(2){server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After","0").setBody("PRIVATE SERVER DETAIL"))};server.start()
            val error=runCatching{adapter(server).transcribeWavFile(wav())}.exceptionOrNull()!!
            assertTrue(error.message!!.contains("503"));assertFalse(error.message!!.contains("PRIVATE"));assertEquals(2,server.requestCount)
        }
    }
    @Test fun fatalAndUncertainStatusesNeverRetry()=runBlocking {
        for(code in listOf(307,400,401,403,408,413,429,500,504))MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(code).setHeader("Location","/redirect").setBody("PRIVATE"));server.start()
            val error=runCatching{adapter(server).transcribeWavFile(wav())}.exceptionOrNull()!!
            assertFalse(error.message.orEmpty().contains("PRIVATE"));assertEquals(1,server.requestCount)
        }
    }
    @Test fun longOrUnrecognizedRetryAfterDoesNotRetryEarly()=runBlocking {
        for(header in listOf("60","-1","invalid","9".repeat(100),"Wed, 01 Jan 2031 00:00:00 GMT"))MockWebServer().use{server->
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After",header));server.start()
            assertTrue(runCatching{adapter(server).transcribeWavFile(wav())}.isFailure);assertEquals(1,server.requestCount)
        }
    }
    @Test fun cancellationDuringBusyWaitStopsFurtherUpload()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After","3"));server.start()
            val job=async{adapter(server).transcribeWavFile(wav())}
            withContext(Dispatchers.IO){assertNotNull(server.takeRequest(2,TimeUnit.SECONDS))};delay(100);job.cancelAndJoin();delay(100)
            assertEquals(1,server.requestCount)
        }
    }
    @Test fun timeoutAndParentCancellationCancelOutstandingHttp()=runBlocking {
        for(parent in listOf(false,true))MockWebServer().use{server->server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));server.start()
            val client=OkHttpClient.Builder().readTimeout(0,TimeUnit.SECONDS).build()
            val result=runCatching{if(parent)withTimeout(200){adapter(server,client).transcribeWavFile(wav())}else adapter(server,client,200).transcribeWavFile(wav())}
            assertTrue(if(parent)result.exceptionOrNull() is CancellationException else result.exceptionOrNull() is IOException)
            withTimeout(3000){while(client.dispatcher.runningCallsCount()>0)delay(10)};assertEquals(1,server.requestCount)
        }
    }
    @Test fun oversizedDeclaredAndChunkedResponsesAreRejectedWithoutRetry()=runBlocking {
        for(chunked in listOf(false,true))MockWebServer().use{server->val body="x".repeat(65_537)
            server.enqueue(if(chunked)MockResponse().setChunkedBody(body,1024)else MockResponse().setBody(body));server.start()
            assertTrue(runCatching{adapter(server).transcribeWavFile(wav())}.isFailure);assertEquals(1,server.requestCount)
        }
    }
    @Test fun malformedResultsFailAndValidEmptySpeechIsPreserved()=runBlocking {
        for(body in listOf("invalid","{}","""{"text":42}""","""{"text":null}""","""{"text":"ok","duration_ms":-1}"""))MockWebServer().use{server->
            server.enqueue(MockResponse().setBody(body));server.start();val error=runCatching{adapter(server).transcribeWavFile(wav())}.exceptionOrNull()!!
            assertEquals("语音识别返回格式无效，请重试",error.message);assertEquals(1,server.requestCount)
        }
        MockWebServer().use{server->server.enqueue(MockResponse().setBody("""{"text":"  "}"""));server.start();assertEquals("",adapter(server).transcribeWavFile(wav()).text)}
    }
    @Test fun transportFailureAndInvalidInputDoNotProduceExtraCalls()=runBlocking {
        MockWebServer().use{server->server.start();var calls=0
            val client=OkHttpClient.Builder().addInterceptor{calls++;throw IOException("PRIVATE TRANSPORT DETAIL")}.build()
            val error=runCatching{adapter(server,client).transcribeWavFile(wav())}.exceptionOrNull()!!
            assertFalse(error.message.orEmpty().contains("PRIVATE"));assertEquals(1,calls)
            assertTrue(runCatching{adapter(server,client).transcribeWavFile(File(temp.root,"missing"))}.isFailure);assertEquals(1,calls)
        }
    }
}
