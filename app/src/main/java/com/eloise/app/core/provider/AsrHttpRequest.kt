package com.eloise.app.core.provider

import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.*
import okio.Buffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class AsrHttpFailure(val status:Int,val waitMs:Long?):IOException("语音识别服务返回 HTTP $status，请稍后重试")

/** Retry only an explicit service-busy rejection; never re-upload after an ambiguous transport failure. */
internal suspend fun OkHttpClient.executeAsr(request:Request):String {
    // OkHttp also follows 503/Retry-After:0 internally, independently of connection recovery.
    // Mark each call's body one-shot so only this coroutine owns the re-upload decision.
    val originalBody=requireNotNull(request.body)
    val singleAttempt=request.newBuilder().method(request.method,object:RequestBody(){
        override fun contentType()=originalBody.contentType()
        override fun contentLength()=originalBody.contentLength()
        override fun isOneShot()=true
        override fun writeTo(sink:okio.BufferedSink)=originalBody.writeTo(sink)
    }).build()
    val client=newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .addNetworkInterceptor{chain->
            val response=chain.proceed(chain.request())
            val wait=response.header("Retry-After")
            // OkHttp 4 parses this as Int before checking the one-shot body. Avoid overflow there.
            if(response.code==503 && wait!=null && wait.trim().toIntOrNull()==null)
                response.newBuilder().header("Retry-After","unsupported").build() else response
        }.build()
    repeat(2){attempt->
        currentCoroutineContext().ensureActive()
        try{return client.newCall(singleAttempt).awaitAsrBody()}
        catch(e:AsrHttpFailure){
            if(attempt==0 && e.status==503 && e.waitMs!=null)delay(e.waitMs) else throw e
        }
    }
    error("Unreachable")
}

private suspend fun Call.awaitAsrBody():String=suspendCancellableCoroutine{continuation->
    continuation.invokeOnCancellation{cancel()}
    enqueue(object:Callback {
        override fun onFailure(call:Call,e:IOException){
            if(continuation.isActive)continuation.resumeWithException(IOException("语音识别连接中断，请检查网络后重试"))
        }
        override fun onResponse(call:Call,response:Response){
            try {response.use{resp->
                if(!resp.isSuccessful){
                    val raw=resp.header("Retry-After")
                    val wait=if(raw==null)600L else raw.trim().toLongOrNull()?.takeIf{it in 0..3}?.times(1000)
                    throw AsrHttpFailure(resp.code,wait)
                }
                val body=resp.body ?: throw IOException("语音识别响应为空，请重试")
                val limit=64L*1024
                if(body.contentLength()>limit)throw IOException("语音识别响应超过大小限制，请重试")
                val buffer=Buffer();val source=body.source()
                while(true){
                    if(!continuation.isActive){call.cancel();return}
                    val read=source.read(buffer,minOf(8192L,limit+1-buffer.size))
                    if(read<0)break
                    if(buffer.size>limit)throw IOException("语音识别响应超过大小限制，请重试")
                }
                if(continuation.isActive)continuation.resume(buffer.readUtf8())
            }}catch(e:Exception){if(continuation.isActive)continuation.resumeWithException(
                if(e is AsrHttpFailure || e is IOException && e.message?.startsWith("语音识别")==true)e
                else IOException("语音识别响应中断，请重试"))}
        }
    })
}
