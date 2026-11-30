package com.eloise.app.core.provider

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.model.PcmAudioFormat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import java.io.*
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** Incremental MP3-to-PCM for live replies; complete WAV caching remains available for manual playback. */
class EdgeTtsAdapter(http:OkHttpClient,private val directory:File,private val sockets:WebSocket.Factory=http,
    private val decodeStream:(Flow<ByteArray>)->Flow<ByteArray> = EdgeMp3Decoder::decode,
    private val streamDispatcher:CoroutineDispatcher=Dispatchers.IO,
    private val preconnectTtlMs:Long=15_000):TtsProtocol {
    override val supportsCachedStreamFallback=false
    private val cacheLock=Mutex()
    @Volatile private var clockOffset=0L
    override fun prepareReply(scope:CoroutineScope):PreparedTtsReply {
        val warm=WarmReply(scope)
        val protocol=object:TtsProtocol by this {
            override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=streamReply(textChunks,voiceId,speed,warm)
        }
        return PreparedTtsReply(protocol){warm.close()}
    }
    private inner class WarmReply(private val scope:CoroutineScope):Closeable {
        private val connection=newConnection(scope,true)
        private val state=AtomicInteger(0) // idle / claimed / expired / closed
        private val expiry=scope.launch {
            delay(preconnectTtlMs)
            if(!connection.isFinished && state.compareAndSet(0,2))connection.close()
        }
        private val guard=scope.launch(start=CoroutineStart.UNDISPATCHED) {
            try{awaitCancellation()}finally{connection.close()}
        }
        fun take():EdgeSpeechConnection? {
            if(!scope.isActive || state.get()==3)throw CancellationException("本轮语音已结束")
            return if(state.compareAndSet(0,1)){expiry.cancel();connection}else null
        }
        override fun close(){state.set(3);expiry.cancel();guard.cancel();connection.close()}
    }
    override fun streamDialoguePcm(textChunks:Flow<String>,voiceId:String,speed:Float)=streamReply(textChunks,voiceId,speed,null)
    private fun streamReply(textChunks:Flow<String>,voiceId:String,speed:Float,warm:WarmReply?):Flow<TtsStreamChunk> = flow {
        textChunks.collect{text->
            if(text.isNotBlank()) {
                validate(text,voiceId)
                for(part in splitText(text.trim())) {
                    var emitted=false
                    val start=System.nanoTime()
                    retryBeforeOutput({!emitted}) {
                        coroutineScope {
                            val connection=warm?.take() ?: newConnection(this,false)
                            try {
                                decodeStream(connection.audio(part,voiceId,speed)).collect{pcm->
                                    currentCoroutineContext().ensureActive()
                                    if(pcm.isNotEmpty()) {
                                        val first=!emitted;emitted=true
                                        emit(TtsStreamChunk.PcmFrame(pcm,PcmAudioFormat.DEEPSEEK_TTS_PCM_24K,
                                            if(first)connection.firstAudioMs(start) else null,
                                            if(first)connection.connectionWaitMs else null,
                                            if(first)connection.submittedFirstAudioMs else null,
                                            first && connection.preconnected,
                                            if(first)connection.preconnectionLeadMs else null))
                                    }
                                }
                            }finally{connection.close()}
                        }
                    }
                }
            }
        }
        emit(TtsStreamChunk.Completed("edge"))
    }.buffer(2).flowOn(streamDispatcher)

    override suspend fun synthesizeCachedWav(text:String,voiceId:String,speed:Float):File=withContext(Dispatchers.IO){cacheLock.withLock {
        validate(text,voiceId)
        val clean=text.trim()
        val hash=MessageDigest.getInstance("SHA-256").digest("edge-v2|$voiceId|$speed|$clean".toByteArray()).joinToString(""){String.format(Locale.ROOT,"%02x",it)}
        directory.mkdirs();val target=File(directory,"$hash.wav")
        if(target.isFile && target.length()>44)return@withLock target
        val pending=File.createTempFile("edge-",".wav",directory)
        try {
            pending.outputStream().use{output->
                output.write(WavCodec.buildWavHeader(0,PcmAudioFormat.DEEPSEEK_TTS_PCM_24K))
                for(part in splitText(clean)) {
                    val mp3=withTimeout(45_000){requestAudio(part,voiceId,speed)}
                    val compressed=File.createTempFile("edge-",".mp3",directory)
                    try{compressed.writeBytes(mp3);decode(compressed){pcm->output.write(pcm)}}finally{compressed.delete()}
                }
            }
            WavCodec.patchWavHeaderLengths(pending,PcmAudioFormat.DEEPSEEK_TTS_PCM_24K)
            require(pending.length()>44){"角色语音没有返回音频"}
            java.nio.file.Files.move(pending.toPath(),target.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            target
        }finally{pending.delete()}
    }}
    /** Audio is returned atomically: retrying an incomplete sentence cannot replay emitted PCM. */
    internal suspend fun requestAudio(text:String,voice:String,speed:Float):ByteArray {
        return retryBeforeOutput({true}) {
            val audio=ByteArrayOutputStream()
            audioChunks(text,voice,speed).collect{audio.write(it)}
            audio.toByteArray()
        }
    }
    private suspend fun <T> retryBeforeOutput(canRetry:()->Boolean,block:suspend()->T):T {
        var clockRetried=false
        var connectionRetried=false
        while(true) {
            currentCoroutineContext().ensureActive()
            try{return block()}catch(e:EdgeConnectionFailure){
                if(!canRetry())throw e
                if(e.status==403 && e.date!=null && !clockRetried) {
                    val server=runCatching{ZonedDateTime.parse(e.date,DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()}.getOrNull() ?: throw e
                    clockOffset=server-System.currentTimeMillis()/1000
                    clockRetried=true
                } else if(!connectionRetried && (e.status==null || e.status in listOf(408,500,502,503,504)) && e.cause !is javax.net.ssl.SSLException) {
                    connectionRetried=true
                    delay(400)
                } else throw e
            }
        }
    }
    private fun audioChunks(text:String,voice:String,speed:Float):Flow<ByteArray> = flow {
        coroutineScope {
            val connection=newConnection(this,false)
            try{emitAll(connection.audio(text,voice,speed))}finally{connection.close()}
        }
    }
    private fun newConnection(scope:CoroutineScope,warm:Boolean):EdgeSpeechConnection {
        val token=EdgeToken.generate(System.currentTimeMillis()/1000+clockOffset)
        val url="wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1?TrustedClientToken=${EdgeToken.CLIENT_TOKEN}&ConnectionId=${UUID.randomUUID().toString().replace("-","")}&Sec-MS-GEC=$token&Sec-MS-GEC-Version=2-143.0.3650.75"
        val request=Request.Builder().url(url).header("Origin","chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
            .header("Cookie","muid=${UUID.randomUUID().toString().replace("-","").uppercase(Locale.ROOT)};")
            .header("Cache-Control","no-cache").header("Pragma","no-cache").build()
        return EdgeSpeechConnection(sockets,request,scope,{
            "X-Timestamp:${timestamp()}\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"
        },{text,voice,speed->
            val locale=voice.substringBeforeLast("-");val name=voice.substringAfterLast("-")
            val rate=((speed.coerceIn(.5f,2f)-1)*100).roundToInt();val rateString=if(rate>=0)"+$rate%" else "$rate%"
            val ssml="<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='$locale'><voice name='Microsoft Server Speech Text to Speech Voice ($locale, $name)'><prosody pitch='+0Hz' rate='$rateString' volume='+0%'>${escape(text)}</prosody></voice></speak>"
            "X-RequestId:${UUID.randomUUID().toString().replace("-","")}\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:${timestamp()}Z\r\nPath:ssml\r\n\r\n$ssml"
        },warm)
    }
    private fun timestamp()=SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",Locale.US).apply{timeZone=TimeZone.getTimeZone("UTC")}.format(Date())
    private fun validate(text:String,voice:String) {
        require(voice.length<=128 && Regex("[a-z]{2}-[A-Z]{2}-[A-Za-z0-9-]+Neural").matches(voice)){"请选择有效的 Edge 音色"}
        require(text.trim().isNotEmpty() && text.length<=100000){"语音文本为空或过长"}
    }
    private suspend fun decode(file:File,consume:(ByteArray)->Unit){
        val extractor=MediaExtractor();var decoder:MediaCodec?=null
        try{
            extractor.setDataSource(file.path);require(extractor.trackCount>0){"语音音频无效"};extractor.selectTrack(0)
            val format=extractor.getTrackFormat(0);format.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
            val codec=MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)));decoder=codec
            codec.configure(format,null,null,0);codec.start()
            val info=MediaCodec.BufferInfo();var inputEnd=false;var outputEnd=false
            while(!outputEnd){currentCoroutineContext().ensureActive()
                if(!inputEnd){val index=codec.dequeueInputBuffer(10000)
                    if(index>=0){val buffer=requireNotNull(codec.getInputBuffer(index));buffer.clear();val size=extractor.readSampleData(buffer,0)
                        if(size<0){codec.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnd=true}
                        else{codec.queueInputBuffer(index,0,size,extractor.sampleTime,0);extractor.advance()}}}
                val index=codec.dequeueOutputBuffer(info,10000)
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){val out=codec.outputFormat
                    require(out.getInteger(MediaFormat.KEY_SAMPLE_RATE)==24000 && out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==1){"设备不支持当前角色语音格式"}
                    require(!out.containsKey(MediaFormat.KEY_PCM_ENCODING) || out.getInteger(MediaFormat.KEY_PCM_ENCODING)==AudioFormat.ENCODING_PCM_16BIT)}
                else if(index>=0){val out=requireNotNull(codec.getOutputBuffer(index));out.position(info.offset);out.limit(info.offset+info.size)
                    if(info.size>0){val bytes=ByteArray(info.size);out.get(bytes);consume(bytes)}
                    outputEnd=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0;codec.releaseOutputBuffer(index,false)}
            }
        }finally{runCatching{decoder?.stop()};decoder?.release();extractor.release()}
    }
    companion object {
        fun escape(text:String)=text.filter{it>=' ' || it=='\n' || it=='\t'}.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
        fun splitText(text:String):List<String>{
            val result=mutableListOf<String>();val pending=StringBuilder();val iterator=text.codePoints().iterator()
            while(iterator.hasNext()){val cp=iterator.nextInt();pending.appendCodePoint(cp)
                if(pending.toString().toByteArray().size>=3000){val space=pending.lastIndexOf(" ")
                    if(space>pending.length/2){result+=pending.substring(0,space);pending.delete(0,space+1)}else{result+=pending.toString();pending.clear()}}}
            if(pending.isNotBlank())result+=pending.toString();return result
        }
    }
}
