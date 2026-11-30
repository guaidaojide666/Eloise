package com.eloise.app.core.provider

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import okhttp3.*
import okio.ByteString

internal class EdgeConnectionFailure(val status:Int?,val date:String?,cause:Throwable?=null):
    IOException("角色语音连接失败${status?.let{"（$it）"}.orEmpty()}，请稍后重试",cause)

/** One speech.config / one SSML exchange. Opening the connection never sends user text. */
internal class EdgeSpeechConnection(
    sockets:WebSocket.Factory,request:Request,private val scope:CoroutineScope,
    private val config:()->String,private val ssml:(String,String,Float)->String,
    val preconnected:Boolean,private val clock:()->Long={System.nanoTime()}
):Closeable {
    private val createdAt=clock()
    private val opened=CompletableDeferred<WebSocket>()
    private val incoming=Channel<ByteArray>(8192)
    private val socket=AtomicReference<WebSocket?>()
    private val cancelled=AtomicBoolean(false)
    private val cancelRequested=AtomicBoolean(false)
    private val ended=AtomicBoolean(false)
    private val terminalError=AtomicReference<Throwable?>()
    private val disposed=AtomicBoolean(false)
    private val consumed=AtomicBoolean(false)
    private val queued=AtomicLong(0)
    private val total=AtomicLong(0)
    private val submittedAt=AtomicLong(-1)
    private val firstAudioAt=AtomicLong(-1)
    private val deadline=AtomicReference<Job?>()
    private var useAt=0L
    var connectionWaitMs:Long?=null;private set
    val isFinished get()=ended.get()
    val submittedFirstAudioMs get()=firstAudioAt.get().takeIf{it>=0 && submittedAt.get()>=0}?.let{(it-submittedAt.get()).coerceAtLeast(0)/1_000_000}
    val preconnectionLeadMs get()=if(preconnected && useAt>0)(useAt-createdAt).coerceAtLeast(0)/1_000_000 else null
    fun firstAudioMs(start:Long)=firstAudioAt.get().takeIf{it>=start}?.let{(it-start)/1_000_000}

    init {
        if(!scope.isActive)finish(CancellationException("本轮语音已结束"))
        else try {
            val connection=sockets.newWebSocket(request,object:WebSocketListener() {
                override fun onOpen(webSocket:WebSocket,response:Response) {
                    if(ended.get()){cancelSocket();return}
                    try {
                        if(!webSocket.send(config()))throw IOException("语音连接已经关闭")
                        opened.complete(webSocket)
                    }catch(e:Exception){finish(EdgeConnectionFailure(null,null,e));cancelSocket()}
                }
                override fun onMessage(webSocket:WebSocket,bytes:ByteString) {
                    if(ended.get())return
                    try {
                        require(bytes.size in 2..256*1024){"语音音频块大小无效"}
                        val data=bytes.toByteArray();val size=((data[0].toInt() and 255) shl 8)+(data[1].toInt() and 255)
                        require(size+2<=data.size)
                        val header=String(data,2,size,Charsets.UTF_8)
                        if(header.lineSequence().any{it.trim().equals("Path:audio",true)}) {
                            val payload=data.copyOfRange(size+2,data.size)
                            if(payload.isEmpty())return
                            require(submittedAt.get()>=0){"角色语音返回了未请求的音频"}
                            require(total.addAndGet(payload.size.toLong())<=16L*1024*1024)
                            firstAudioAt.compareAndSet(-1,clock())
                            if(queued.addAndGet(payload.size.toLong())>4L*1024*1024) {
                                queued.addAndGet(-payload.size.toLong());throw IOException("角色语音缓冲超过限制")
                            }
                            if(incoming.trySend(payload).isFailure) {
                                queued.addAndGet(-payload.size.toLong());throw IOException("角色语音缓冲已满")
                            }
                        }
                    }catch(e:Exception){finish(IOException("角色语音返回的数据无效",e));cancelSocket()}
                }
                override fun onMessage(webSocket:WebSocket,text:String) {
                    if(text.lineSequence().any{it.trim().equals("Path:turn.end",true)}) {
                        if(submittedAt.get()<0)finish(EdgeConnectionFailure(null,null))
                        else if(total.get()>0)finish() else finish(IOException("角色语音没有返回音频"))
                        webSocket.close(1000,"done")
                    }
                }
                override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) {
                    finish(EdgeConnectionFailure(response?.code,response?.header("Date"),t))
                }
                override fun onClosed(webSocket:WebSocket,code:Int,reason:String){finish(EdgeConnectionFailure(null,null))}
            })
            socket.set(connection)
            if(cancelRequested.get())cancelSocket()
        }catch(e:Exception){finish(EdgeConnectionFailure(null,null,e));cancelSocket()}
    }
    fun audio(text:String,voice:String,speed:Float)=flow {
        coroutineScope {
        check(consumed.compareAndSet(false,true)){"语音连接已被使用"}
        useAt=clock()
        val timeout=launch { delay(45_000);finish(IOException("角色语音等待超时，请稍后重试"));cancelSocket() }
        deadline.set(timeout)
        if(ended.get())timeout.cancel()
        try {
            val connection=opened.await()
            currentCoroutineContext().ensureActive()
            terminalError.get()?.let{throw it}
            if(ended.get())throw EdgeConnectionFailure(null,null)
            connectionWaitMs=(clock()-useAt).coerceAtLeast(0)/1_000_000
            submittedAt.set(clock())
            if(!connection.send(ssml(text,voice,speed)))throw EdgeConnectionFailure(null,null)
            for(packet in incoming) {queued.addAndGet(-packet.size.toLong());emit(packet)}
        }finally {timeout.cancel();close()}
        }
    }
    private fun finish(error:Throwable?=null) {
        if(ended.compareAndSet(false,true)) {
            terminalError.set(error)
            deadline.get()?.cancel()
            if(error!=null)opened.completeExceptionally(error)
            incoming.close(error)
        }
    }
    private fun cancelSocket() {
        cancelRequested.set(true)
        socket.get()?.let{if(cancelled.compareAndSet(false,true))it.cancel()}
    }
    override fun close() {
        if(disposed.compareAndSet(false,true)) {
            finish(CancellationException("本轮语音已结束"))
            incoming.cancel();cancelSocket()
        }
    }
}
