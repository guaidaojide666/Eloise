package com.eloise.app.core

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.provider.*
import com.eloise.app.core.serialization.EloiseJson
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.mockwebserver.*
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExternalTtsProtocolTest {
    @get:Rule val temp=TemporaryFolder()
    private val key="contract-fixture-only"
    private fun adapter(server:MockWebServer,service:TtsService,cache:File=temp.newFolder(),timeout:Long=5_000)=
        ExternalTtsProtocol(service,QwenTtsRegion.BEIJING,{key},OkHttpClient(),cache,timeoutMs=timeout,endpointOverride=server.url("/speech").toString())
    private fun parse(text:String)=EloiseJson.instance.parseToJsonElement(text).jsonObject
    private fun event(task:String,type:String)="""{"header":{"task_id":"$task","event":"$type"},"payload":{}}"""
    private fun failure(error:Throwable?):IOException {assertTrue("Expected a handled I/O failure, got ${error?.javaClass}",error is IOException);return error as IOException}
    private fun qwen(onText:(WebSocket,String)->Unit={ws,_->ws.send(byteArrayOf(1,2,3).toByteString());ws.send(byteArrayOf(4).toByteString())},
        onFinish:(WebSocket,String)->Unit={ws,task->ws.send(event(task,"task-finished"))},received:MutableList<JsonObject>?=null)=object:WebSocketListener(){
        override fun onMessage(webSocket:WebSocket,text:String){
            val obj=parse(text);received?.add(obj);val header=obj.getValue("header").jsonObject;val task=header.getValue("task_id").jsonPrimitive.content
            when(header.getValue("action").jsonPrimitive.content){
                "run-task"->webSocket.send(event(task,"task-started"))
                "continue-task"->onText(webSocket,obj.getValue("payload").jsonObject.getValue("input").jsonObject.getValue("text").jsonPrimitive.content)
                "finish-task"->onFinish(webSocket,task)
            }
        }
        override fun onClosing(webSocket:WebSocket,code:Int,reason:String){webSocket.close(code,null)}
    }
    private fun eleven(received:MutableList<JsonObject>?=null,finish:(WebSocket)->Unit={ws->
        ws.send("""{"audio":"${Base64.getEncoder().encodeToString(byteArrayOf(1,2,3,4))}"}""");ws.send("""{"is_final":true}""")
    })=object:WebSocketListener(){
        override fun onMessage(webSocket:WebSocket,text:String){val obj=parse(text);received?.add(obj);if(obj["close_socket"]?.jsonPrimitive?.booleanOrNull==true)finish(webSocket)}
        override fun onClosing(webSocket:WebSocket,code:Int,reason:String){webSocket.close(code,null)}
    }

    @Test fun qwenDuplexUsesCurrentModelVoiceRateInstructionAndPcmWithAllTextInOneTask()=runBlocking {
        MockWebServer().use{server->
            val requests=java.util.Collections.synchronizedList(mutableListOf<JsonObject>())
            server.enqueue(MockResponse().withWebSocketUpgrade(qwen(received=requests)));server.start()
            val events=adapter(server,TtsService.QWEN).streamDialoguePcm(flowOf("First phrase.","Second phrase."),"en-US-AvaNeural",.9f).toList()
            val request=server.takeRequest();assertEquals("Bearer $key",request.getHeader("Authorization"));assertNull(request.getHeader("xi-api-key"))
            assertEquals(1,requests.count{it["header"]!!.jsonObject["action"]!!.jsonPrimitive.content=="run-task"})
            val payload=requests.first().getValue("payload").jsonObject;assertEquals(ExternalTtsProtocol.QWEN_MODEL,payload["model"]!!.jsonPrimitive.content)
            val params=payload["parameters"]!!.jsonObject;assertEquals("Abby_v3.1",params["voice"]!!.jsonPrimitive.content)
            assertEquals(.9f,params["rate"]!!.jsonPrimitive.float);assertEquals(24000,params["sample_rate"]!!.jsonPrimitive.int);assertEquals("pcm",params["format"]!!.jsonPrimitive.content)
            assertTrue(params["instruction"]!!.jsonPrimitive.content.contains("close friend"))
            assertArrayEquals(byteArrayOf(1,2,3,4,1,2,3,4),events.filterIsInstance<TtsStreamChunk.PcmFrame>().flatMap{it.pcmBytes.toList()}.toByteArray())
            assertTrue(events.last() is TtsStreamChunk.Completed)
        }
    }
    @Test fun elevenUsesDialogueRegistrationInputFramesAndExplicitFinishWithoutSendingKeyInJson()=runBlocking {
        MockWebServer().use{server->
            val messages=java.util.Collections.synchronizedList(mutableListOf<JsonObject>())
            server.enqueue(MockResponse().withWebSocketUpgrade(eleven(messages)));server.start()
            val events=adapter(server,TtsService.ELEVENLABS).streamDialoguePcm(flowOf("Hello.","We can take our time."),"zh-CN-XiaoyiNeural",1f).toList()
            assertEquals(key,server.takeRequest().getHeader("xi-api-key"))
            assertEquals("g7LVvkPWALzPxOQbF6OE",messages.first()["voices"]!!.jsonArray.single().jsonPrimitive.content)
            assertFalse(messages.first()["voice_settings"]!!.jsonObject.containsKey("speed"))
            assertEquals(listOf("Hello.","We can take our time."),messages.mapNotNull{it["inputs"]?.jsonArray?.single()?.jsonObject?.get("text")?.jsonPrimitive?.content})
            assertFalse(messages.any{it.toString().contains(key)});assertTrue(events.last() is TtsStreamChunk.Completed)
            assertArrayEquals(byteArrayOf(1,2,3,4),events.filterIsInstance<TtsStreamChunk.PcmFrame>().flatMap{it.pcmBytes.toList()}.toByteArray())
        }
    }
    @Test fun slowCollectorKeepsEveryPcmPacketInOrder()=runBlocking {
        MockWebServer().use{server->
            val expected=(0 until 200).flatMap{listOf(it.toByte(),0)}.toByteArray()
            server.enqueue(MockResponse().withWebSocketUpgrade(qwen(onText={ws,_->for(index in 0 until 200)ws.send(byteArrayOf(index.toByte(),0).toByteString())})));server.start()
            val received=mutableListOf<Byte>()
            adapter(server,TtsService.QWEN).streamDialoguePcm(flowOf("Hello"),"en-US-AvaNeural",1f).collect{if(it is TtsStreamChunk.PcmFrame){delay(2);received+=it.pcmBytes.toList()}}
            assertArrayEquals(expected,received.toByteArray())
        }
    }
    @Test fun authFailureDoesNotExposeRawResponseOrAutomaticallyRetry()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(401).setBody("echo $key"));server.start()
            val error=failure(runCatching{adapter(server,TtsService.QWEN).streamDialoguePcm(flowOf("Hello"),"x",1f).toList()}.exceptionOrNull())
            assertTrue(error.message!!.contains("鉴权"));assertFalse(error.message!!.contains(key));assertEquals(1,server.requestCount)
        }
    }
    @Test fun abnormalCloseKeepsPartialAudioAndNeverClaimsCompletion()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().withWebSocketUpgrade(qwen(onFinish={ws,_->ws.close(1000,"echo $key")})));server.start()
            val events=mutableListOf<TtsStreamChunk>()
            val error=failure(runCatching{adapter(server,TtsService.QWEN).streamDialoguePcm(flowOf("Hello"),"x",1f).collect{events+=it}}.exceptionOrNull())
            assertTrue(events.any{it is TtsStreamChunk.PcmFrame});assertFalse(events.any{it is TtsStreamChunk.Completed});assertFalse(error.message!!.contains(key))
        }
    }
    @Test fun emptyOrOddPcmCannotBeAcceptedAsACompleteReply()=runBlocking {
        for(bytes in listOf(byteArrayOf(),byteArrayOf(1)))MockWebServer().use{server->
            server.enqueue(MockResponse().withWebSocketUpgrade(qwen(onText={ws,_->if(bytes.isNotEmpty())ws.send(bytes.toByteString())})));server.start()
            failure(runCatching{adapter(server,TtsService.QWEN).streamDialoguePcm(flowOf("Hello"),"x",1f).toList()}.exceptionOrNull())
        }
    }
    @Test fun invalidJsonBase64TaskIdentityAndOversizedMessagesAreRejected()=runBlocking {
        for(message in listOf("not json","""{"audio":"!!!"}""","x".repeat(ExternalTtsProtocol.MAX_MESSAGE+1),"""{"header":{"task_id":"wrong","event":"task-finished"}}"""))MockWebServer().use{server->
            server.enqueue(MockResponse().withWebSocketUpgrade(eleven(finish={it.send(message)})));server.start()
            // A foreign task header is not an ElevenLabs completion and will time out safely.
            failure(runCatching{adapter(server,TtsService.ELEVENLABS,timeout=350).streamDialoguePcm(flowOf("Hello"),"x",1f).toList()}.exceptionOrNull())
        }
    }
    @Test fun qwenRejectsForeignTaskAndRemoteErrorsWithoutEchoingDetails()=runBlocking {
        for(event in listOf("wrong-task","task-failed"))MockWebServer().use{server->
            server.enqueue(MockResponse().withWebSocketUpgrade(qwen(onFinish={ws,task->ws.send(if(event=="wrong-task")this@ExternalTtsProtocolTest.event("other","task-finished") else """{"header":{"task_id":"$task","event":"task-failed","error_message":"$key"}}""")})));server.start()
            val error=failure(runCatching{adapter(server,TtsService.QWEN).streamDialoguePcm(flowOf("Hello"),"x",1f).toList()}.exceptionOrNull());assertFalse(error.message!!.contains(key))
        }
    }
    @Test fun cancellationAndTimeoutCloseTheSocketWithoutRetries()=runBlocking {
        for(cancel in listOf(true,false))MockWebServer().use{server->
            val closed=CountDownLatch(1)
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
                override fun onMessage(webSocket:WebSocket,text:String){}
                override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?){closed.countDown()}
                override fun onClosing(webSocket:WebSocket,code:Int,reason:String){closed.countDown();webSocket.close(code,null)}
            }));server.start()
            if(cancel){val job=launch{adapter(server,TtsService.QWEN).streamDialoguePcm(flowOf("Hello"),"x",1f).toList()};withContext(Dispatchers.IO){server.takeRequest(2,TimeUnit.SECONDS)};job.cancelAndJoin()}
            else failure(runCatching{adapter(server,TtsService.QWEN,timeout=200).streamDialoguePcm(flowOf("Hello"),"x",1f).toList()}.exceptionOrNull())
            assertTrue(withContext(Dispatchers.IO){closed.await(3,TimeUnit.SECONDS)});assertEquals(1,server.requestCount)
        }
    }
    @Test fun cachedWavIsAtomicHasActualFormatAndIsReusedWithoutANewRequest()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().withWebSocketUpgrade(qwen()));server.start()
            val dir=temp.newFolder();val adapter=adapter(server,TtsService.QWEN,dir)
            val wav=adapter.synthesizeCachedWav("Hello","x",1f);val decoded=WavCodec.decodePcm16(wav.readBytes())
            assertEquals(24000,decoded.format.sampleRateHz);assertArrayEquals(byteArrayOf(1,2,3,4),decoded.pcm)
            assertEquals(wav,adapter.synthesizeCachedWav("Hello","x",1f));assertEquals(1,server.requestCount);assertEquals(listOf(wav.name),dir.listFiles()!!.map{it.name})
        }
    }
    @Test fun failedSynthesisLeavesNoPartialCacheAndMissingKeyDoesNotOpenConnection()=runBlocking {
        MockWebServer().use{server->server.enqueue(MockResponse().setResponseCode(403));server.start();val dir=temp.newFolder()
            assertTrue(runCatching{adapter(server,TtsService.QWEN,dir).synthesizeCachedWav("Hello","x",1f)}.isFailure);assertTrue(dir.listFiles()!!.isEmpty())
            val missing=ExternalTtsProtocol(TtsService.QWEN,QwenTtsRegion.BEIJING,{null},OkHttpClient(),dir,endpointOverride=server.url("/").toString())
            assertTrue(runCatching{missing.streamDialoguePcm(flowOf("Hello"),"x",1f).toList()}.isFailure);assertEquals(1,server.requestCount)
        }
    }
}
