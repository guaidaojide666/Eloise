package com.eloise.app.core.provider

import com.eloise.app.core.serialization.EloiseJson
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSource
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private class ChatResponseFailure(message:String):IOException(message)

/** A single request owns its output: transport recovery must never silently replay a conversation. */
class DeepSeekChatAdapter(
    httpClient:OkHttpClient,
    private val baseUrlProvider:()->String,
    private val apiKeyProvider:suspend()->String,
    private val ioDispatcher:CoroutineDispatcher=Dispatchers.IO,
    private val requestTimeoutMs:Long=180_000
):ChatProtocol {
    init { require(requestTimeoutMs>0) }
    private val client=httpClient.newBuilder().retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false)
        .addNetworkInterceptor{chain->
            val response=chain.proceed(chain.request())
            val retry=response.header("Retry-After")
            if(response.code in listOf(408,503) && retry!=null && retry.trim().toIntOrNull()==null)
                response.newBuilder().header("Retry-After","unsupported").build() else response
        }.build()

    private suspend fun newCall(payload:JsonObject,streaming:Boolean):Call {
        val key=apiKeyProvider().trim()
        check(key.isNotEmpty()){"尚未配置 DeepSeek API Key，请先在设置页保存密钥"}
        val body=payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val oneShot=object:RequestBody(){
            override fun contentType()=body.contentType()
            override fun contentLength()=body.contentLength()
            override fun isOneShot()=true
            override fun writeTo(sink:okio.BufferedSink)=body.writeTo(sink)
        }
        return client.newCall(Request.Builder()
            .url(UrlNormalizer.resolveChatCompletionsUrl(baseUrlProvider(),ProviderType.DEEPSEEK))
            .header("Authorization","Bearer $key")
            .header("Accept",if(streaming)"text/event-stream" else "application/json")
            .post(oneShot).build()).also{it.timeout().timeout(requestTimeoutMs,TimeUnit.MILLISECONDS)}
    }

    override fun streamChat(request:ChatStreamRequest):Flow<ChatStreamEvent> = callbackFlow {
        val payload=buildJsonObject{
            put("model",request.model.ifBlank{"deepseek-chat"});put("stream",request.streaming)
            put("temperature",request.temperature);put("max_tokens",request.maxTokens)
            put("messages",buildJsonArray{request.messages.forEach{message->add(buildJsonObject{
                put("role",when(message.role){ChatRole.SYSTEM->"system";ChatRole.USER->"user";ChatRole.ASSISTANT->"assistant"})
                put("content",message.content)
            })}})
        }
        val call=newCall(payload,request.streaming)
        val reader=launch(ioDispatcher){
            var completed=false
            try {
                call.execute().use{response->
                    val body=checkedBody(response)
                    if(!request.streaming) {
                        val choice=choice(parseObject(readBody(body)))
                        val text=string(choice["message"]?.let{objectValue(it)}?.get("content"))
                        if(text.isNullOrBlank())throw ChatResponseFailure("对话服务未返回有效回复，请重试")
                        val reason=string(choice["finish_reason"])
                        checkFinish(reason)
                        send(ChatStreamEvent.TextDelta(text));send(ChatStreamEvent.Completed(reason))
                    } else {
                        val source=body.source();var total=0L;var done=false;var hasText=false;var reason:String?=null
                        while(true) {
                            ensureActive()
                            val raw=readLine(source) ?: break
                            total+=raw.size
                            if(total>MAX_RESPONSE_BYTES)throw ChatResponseFailure("对话回复超过大小限制，请重试")
                            val line=try{raw.decodeToString(throwOnInvalidSequence=true).trim()}catch(_:Exception){throw malformed()}
                            if(line.isEmpty() || line.startsWith(":"))continue
                            if(!line.startsWith("data:"))continue
                            val data=line.removePrefix("data:").trim()
                            if(data=="[DONE]"){done=true;break}
                            val root=parseObject(data)
                            if(root["error"]!=null && root["error"]!=JsonNull)throw ChatResponseFailure("对话服务中断了回复，请重试")
                            val choices=root["choices"] as? JsonArray ?: throw malformed()
                            if(choices.isEmpty())continue // Compatible usage-only chunks contain no text.
                            val item=objectValue(choices.first())
                            string(item["finish_reason"])?.let{reason=it}
                            val delta=item["delta"]?.let{objectValue(it)}
                            val text=string(delta?.get("content"))
                            if(!text.isNullOrEmpty()) {
                                hasText=hasText || text.isNotBlank()
                                // Suspend at the bounded channel instead of dropping a full-buffer delta.
                                send(ChatStreamEvent.TextDelta(text))
                            }
                            checkFinish(reason)
                            if(reason=="stop")break
                        }
                        if(!done && reason!="stop")throw ChatResponseFailure("对话连接提前结束，回复未完成，请重试")
                        if(!hasText)throw ChatResponseFailure("对话服务未返回有效回复，请重试")
                        send(ChatStreamEvent.Completed(reason))
                    }
                    completed=true
                    // An explicit terminal chunk ends the reply even if the server leaves its body open.
                    call.cancel()
                }
                close()
            }catch(c:CancellationException){call.cancel();throw c}
            catch(e:Exception){if(completed)close() else close(publicFailure(e))}
        }
        awaitClose{call.cancel();reader.cancel()}
    }.flowOn(ioDispatcher)

    override suspend fun completeJson(model:String,systemPrompt:String,userPrompt:String,temperature:Double,maxTokens:Int):String=withContext(ioDispatcher){
        val payload=buildJsonObject{
            put("model",model.ifBlank{"deepseek-chat"});put("stream",false);put("temperature",temperature);put("max_tokens",maxTokens)
            put("response_format",buildJsonObject{put("type","json_object")})
            put("thinking",buildJsonObject{put("type","disabled")})
            put("messages",buildJsonArray{
                add(buildJsonObject{put("role","system");put("content",systemPrompt)})
                add(buildJsonObject{put("role","user");put("content",userPrompt)})
            })
        }
        val call=newCall(payload,false)
        val body=call.awaitChatBody()
        val first=choice(parseObject(body));checkFinish(string(first["finish_reason"]))
        string(first["message"]?.let{objectValue(it)}?.get("content"))?.takeIf{it.isNotBlank()}
            ?: throw ChatResponseFailure("对话服务未返回有效 JSON 内容，请重试")
    }

    private suspend fun Call.awaitChatBody():String=suspendCancellableCoroutine{continuation->
        continuation.invokeOnCancellation{cancel()}
        enqueue(object:Callback {
            override fun onFailure(call:Call,e:IOException){if(continuation.isActive)continuation.resumeWithException(publicFailure(e))}
            override fun onResponse(call:Call,response:Response){
                if(!continuation.isActive){response.close();return}
                try{response.use{val text=readBody(checkedBody(it));if(continuation.isActive)continuation.resume(text)}}
                catch(e:Exception){if(continuation.isActive)continuation.resumeWithException(publicFailure(e))}
            }
        })
    }

    private fun checkedBody(response:Response):ResponseBody {
        if(!response.isSuccessful)throw ChatResponseFailure("对话服务返回 HTTP ${response.code}，请检查设置或稍后重试")
        val body=response.body ?: throw ChatResponseFailure("对话服务响应为空，请重试")
        if(body.contentLength()>MAX_RESPONSE_BYTES)throw ChatResponseFailure("对话回复超过大小限制，请重试")
        return body
    }
    private fun readBody(body:ResponseBody):String {
        val buffer=Buffer();val source=body.source()
        while(source.read(buffer,minOf(8192L,MAX_RESPONSE_BYTES+1-buffer.size))>=0) {
            if(buffer.size>MAX_RESPONSE_BYTES)throw ChatResponseFailure("对话回复超过大小限制，请重试")
        }
        return try{buffer.readByteArray().decodeToString(throwOnInvalidSequence=true)}catch(_:Exception){throw malformed()}
    }
    private fun readLine(source:BufferedSource):ByteArray? {
        val newline=source.indexOf(10.toByte(),0,MAX_LINE_BYTES+1)
        if(newline>=0)return source.readByteArray(newline+1)
        if(source.buffer.size>MAX_LINE_BYTES)throw ChatResponseFailure("对话片段超过大小限制，请重试")
        return if(source.buffer.size>0)source.readByteArray() else null
    }
    private fun parseObject(text:String):JsonObject=try{objectValue(EloiseJson.instance.parseToJsonElement(text))}catch(_:Exception){throw malformed()}
    private fun objectValue(value:JsonElement):JsonObject=value as? JsonObject ?: throw malformed()
    private fun choice(root:JsonObject):JsonObject {
        if(root["error"]!=null && root["error"]!=JsonNull)throw ChatResponseFailure("对话服务中断了回复，请重试")
        return (root["choices"] as? JsonArray)?.firstOrNull()?.let{objectValue(it)} ?: throw malformed()
    }
    private fun string(value:JsonElement?):String? = when(value){null,JsonNull->null;is JsonPrimitive->if(value.isString)value.content else throw malformed();else->throw malformed()}
    private fun checkFinish(reason:String?) {
        when(reason){
            null,"stop"->Unit
            "length"->throw ChatResponseFailure("回复达到长度上限，内容未完成，请缩短问题后重试")
            "insufficient_system_resource"->throw ChatResponseFailure("对话服务繁忙，回复未完成，请稍后重试")
            else->throw ChatResponseFailure("对话服务未完成回复，请重试")
        }
    }
    private fun malformed()=ChatResponseFailure("对话服务返回格式无效，请重试")
    private fun publicFailure(error:Exception)=if(error is ChatResponseFailure)error else ChatResponseFailure("对话连接中断或等待超时，请检查网络后重试")

    companion object { private const val MAX_RESPONSE_BYTES=2L*1024*1024;private const val MAX_LINE_BYTES=64L*1024 }
}
