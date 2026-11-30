package com.eloise.app.core.provider

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.core.serialization.Hashing
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString

/** One duplex connection per reply, shared by incremental text and audio. No paid automatic retries. */
class ExternalTtsProtocol(
    private val service:TtsService,
    private val region:QwenTtsRegion,
    private val keyProvider:suspend()->String?,
    private val sockets:WebSocket.Factory,
    private val cache:File,
    private val dispatcher:CoroutineDispatcher=Dispatchers.IO,
    private val timeoutMs:Long=90_000,
    private val endpointOverride:String?=null
):TtsProtocol {
    init{require(service!=TtsService.EDGE)}
    override val supportsCachedStreamFallback=false
    private val cacheMutex=Mutex()
    private suspend fun key():String=keyProvider()?.trim().orEmpty().also{
        require(it.isNotEmpty()){ "请在设置中填写 ${service.label} API Key" }
        require(it.length<=4096 && it.none{c->c.isISOControl()}){"${service.label} API Key 格式无效"}
    }
    override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float):Flow<TtsStreamChunk> = flow {
        val credential=key()
        emitAll(stream(textChunks,voiceId,speed,credential))
    }.flowOn(dispatcher)

    private fun stream(textChunks:Flow<String>,edgeVoice:String,speed:Float,credential:String):Flow<TtsStreamChunk> = flow {
        try {withTimeout(timeoutMs){coroutineScope {
            require(speed.isFinite() && speed in .5f..2f){"语速无效"}
            val incoming=Channel<ByteArray>(Channel.UNLIMITED)
            val opened=CompletableDeferred<WebSocket>();val started=CompletableDeferred<Unit>()
            val ended=AtomicBoolean(false);val submitted=AtomicBoolean(false);val inputDone=AtomicBoolean(false)
            val queued=AtomicLong();val total=AtomicLong();val firstAt=AtomicLong(-1)
            val task=UUID.randomUUID().toString();val beginning=System.nanoTime()
            var socket:WebSocket?=null
            fun failure(message:String)=IOException("${service.label}：$message")
            fun finish(error:Throwable?=null){if(ended.compareAndSet(false,true)){
                if(error!=null){opened.completeExceptionally(error);started.completeExceptionally(error)}
                incoming.close(error)
            }}
            fun audio(bytes:ByteArray){
                if(ended.get())return
                require(submitted.get() && started.isCompleted){"未请求的音频"}
                if(bytes.isEmpty())return
                require(bytes.size<=MAX_FRAME && total.addAndGet(bytes.size.toLong())<=MAX_AUDIO){"音频超过大小限制"}
                firstAt.compareAndSet(-1,System.nanoTime())
                require(queued.addAndGet(bytes.size.toLong())<=MAX_QUEUED){"语音缓冲已满"}
                check(incoming.trySend(bytes).isSuccess){"语音通道已关闭"}
            }
            fun complete(){
                check(inputDone.get() && total.get()>0 && total.get()%2L==0L){"语音返回不完整"}
                finish();socket?.close(1000,"done")
            }
            val voice=if(service==TtsService.QWEN)ExternalTtsVoices.qwen(edgeVoice)else ExternalTtsVoices.eleven(edgeVoice)
            val url=endpointOverride ?: if(service==TtsService.QWEN)region.endpoint else ELEVEN_ENDPOINT
            val request=Request.Builder().url(url).header(if(service==TtsService.QWEN)"Authorization" else "xi-api-key",
                if(service==TtsService.QWEN)"Bearer $credential" else credential).build()
            val listener=object:WebSocketListener(){
                override fun onOpen(ws:WebSocket,response:Response){opened.complete(ws)}
                override fun onMessage(ws:WebSocket,bytes:ByteString){
                    try{check(service==TtsService.QWEN);audio(bytes.toByteArray())}
                    catch(_:Exception){finish(failure("音频数据无效或超过限制"));ws.cancel()}
                }
                override fun onMessage(ws:WebSocket,text:String){
                    if(ended.get())return
                    try {
                        require(text.length<=MAX_MESSAGE)
                        val obj=EloiseJson.instance.parseToJsonElement(text).jsonObject
                        if(service==TtsService.QWEN){
                            val header=obj.getValue("header").jsonObject
                            require(header["task_id"]?.jsonPrimitive?.content==task)
                            when(header["event"]?.jsonPrimitive?.content){
                                "task-started"->{check(!started.isCompleted);started.complete(Unit)}
                                "task-finished"->complete()
                                "task-failed"->{finish(failure("合成失败，请检查密钥地域、模型权限或余额"));ws.cancel()}
                                "result-generated"->Unit
                                else->throw IOException("Unknown event")
                            }
                        }else{
                            if(obj["error"]?.let{it!=JsonNull && it!=JsonPrimitive(false)}==true || obj["type"]?.jsonPrimitive?.contentOrNull=="error"){
                                finish(failure("合成失败，请检查密钥权限、音色访问权限或余额"));ws.cancel();return
                            }
                            obj["audio"]?.jsonPrimitive?.contentOrNull?.takeIf{it.isNotEmpty()}?.let{
                                require(it.length<=MAX_MESSAGE);audio(Base64.getDecoder().decode(it))
                            }
                            if(obj["is_final"]?.jsonPrimitive?.booleanOrNull==true)complete()
                        }
                    }catch(_:Exception){finish(failure("返回数据无效或语音未完成"));ws.cancel()}
                }
                override fun onFailure(ws:WebSocket,t:Throwable,response:Response?){
                    finish(failure(when(response?.code){401,403->"鉴权失败，请检查密钥、地域与权限";429->"请求受限或额度不足";null->"连接中断，请重试";else->"服务不可用（HTTP ${response.code}）"}))
                }
                override fun onClosed(ws:WebSocket,code:Int,reason:String){finish(failure("连接已关闭，语音未完成"))}
                override fun onClosing(ws:WebSocket,code:Int,reason:String){finish(failure("连接已关闭，语音未完成"));ws.close(code,null)}
            }
            var sender:Job?=null;var keepAlive:Job?=null
            try {
                socket=sockets.newWebSocket(request,listener)
                val ws=withTimeout(20_000){opened.await()}
                fun send(message:JsonObject){check(!ended.get() && ws.send(message.toString())){"${service.label}：连接已结束"}}
                fun qwen(action:String,payload:JsonObject)=buildJsonObject {
                    putJsonObject("header"){put("action",action);put("task_id",task);put("streaming","duplex")};put("payload",payload)
                }
                if(service==TtsService.QWEN){
                    send(qwen("run-task",buildJsonObject {
                        putJsonObject("input"){};put("task_group","audio");put("task","tts");put("function","SpeechSynthesizer");put("model",QWEN_MODEL)
                        putJsonObject("parameters"){
                            put("text_type","PlainText");put("voice",voice);put("format","pcm");put("sample_rate",24000);put("rate",speed)
                            put("instruction",NATURAL_INSTRUCTION)
                        }
                    }))
                    withTimeout(20_000){started.await()}
                }else{
                    send(buildJsonObject{putJsonArray("voices"){add(voice)};putJsonObject("voice_settings"){put("stability",.5)}})
                    started.complete(Unit)
                    keepAlive=launch{while(isActive){delay(8_000);send(buildJsonObject{put("keep_alive",true)})}}
                }
                sender=launch {
                    var count=0
                    textChunks.collect{text->
                        if(text.isNotBlank()){
                            count+=text.length;require(count<=MAX_TEXT){"合成文字超过长度限制"};submitted.set(true)
                            for(part in text.chunked(600)){
                                if(service==TtsService.QWEN)send(qwen("continue-task",buildJsonObject{putJsonObject("input"){put("text",part)}}))
                                else send(buildJsonObject{putJsonArray("inputs"){add(buildJsonObject{put("text",part);put("voice_id",voice);put("new_turn",false)})}})
                            }
                        }
                    }
                    inputDone.set(true)
                    if(!submitted.get()){finish();ws.close(1000,"empty")}
                    else if(service==TtsService.QWEN)send(qwen("finish-task",buildJsonObject{putJsonObject("input") {}}))
                    else {keepAlive?.cancel();send(buildJsonObject{put("close_socket",true)})}
                }
                val tempo=if(service==TtsService.ELEVENLABS)com.eloise.app.core.audio.SpeechTempo(speed)else null
                try {
                var tail:Byte?=null;var emitted=false
                for(packet in incoming){
                    queued.addAndGet(-packet.size.toLong())
                    val bytes=tail?.let{byteArrayOf(it)+packet} ?: packet
                    val aligned=bytes.size-bytes.size%2;tail=if(aligned<bytes.size)bytes.last()else null
                    if(aligned>0){
                        val pcm=tempo?.push(bytes.copyOf(aligned)) ?: bytes.copyOf(aligned)
                        if(pcm.isNotEmpty()){
                            emit(TtsStreamChunk.PcmFrame(pcm,FORMAT,firstNetworkAudioMs=if(!emitted)(firstAt.get()-beginning)/1_000_000 else null))
                            emitted=true
                        }
                    }
                }
                sender.join();check(tail==null){"${service.label}：音频帧不完整"}
                tempo?.finish()?.takeIf{it.isNotEmpty()}?.let{emit(TtsStreamChunk.PcmFrame(it,FORMAT))}
                emit(TtsStreamChunk.Completed(service.name.lowercase()))
                }finally{tempo?.close()}
            }finally{sender?.cancel();keepAlive?.cancel();finish(CancellationException());incoming.cancel();socket?.cancel()}
        }}}catch(c:TimeoutCancellationException){currentCoroutineContext().ensureActive();throw IOException("${service.label}：合成超时，请重试")}
    }

    override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float):File=withContext(dispatcher){cacheMutex.withLock {
        require(text.isNotBlank() && text.length<=MAX_TEXT){"合成文字为空或过长"}
        val credential=key()
        val id=Hashing.sha256Hex("external-v1|$service|$region|$voiceId|$speed|${Hashing.sha256Hex(credential)}|$text")
        check(cache.isDirectory || cache.mkdirs());val target=File(cache,"$id.wav")
        if(target.isFile){runCatching{WavCodec.decodePcm16(target.readBytes())}.getOrNull()?.let{return@withLock target};target.delete()}
        val pending=File.createTempFile("tts-",".wav",cache)
        try {
            pending.outputStream().use{output->
                output.write(WavCodec.buildWavHeader(0,FORMAT))
                stream(flowOf(text),voiceId,speed,credential).collect{if(it is TtsStreamChunk.PcmFrame)output.write(it.pcmBytes)}
            }
            require(pending.length()>44){"${service.label} 没有返回音频"};WavCodec.patchWavHeaderLengths(pending,FORMAT)
            currentCoroutineContext().ensureActive()
            Files.move(pending.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);target
        }finally{pending.delete()}
    }}
    companion object {
        const val QWEN_MODEL="qwen-audio-3.1-tts-flash"
        const val ELEVEN_ENDPOINT="wss://api.elevenlabs.io/v1/text-to-dialogue/stream-input?model_id=eleven_v4_turbo&output_format=pcm_24000"
        const val NATURAL_INSTRUCTION="Speak naturally like a close friend, with warm, relaxed conversational intonation. Follow the emotion of the words with subtle changes in emphasis and pauses. Avoid an announcer or exam-listening delivery. Do not add words, laughter or other sounds that are not in the text."
        val FORMAT=PcmAudioFormat(24000,1,16)
        const val MAX_MESSAGE=1024*1024
        const val MAX_FRAME=768*1024
        const val MAX_AUDIO=32L*1024*1024
        const val MAX_QUEUED=4L*1024*1024
        const val MAX_TEXT=10_000
    }
}
