package com.eloise.app.core.provider

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** Drain codec output while the network is still open; never wait for a complete MP3 file. */
internal object EdgeMp3Decoder {
    fun decode(input:Flow<ByteArray>):Flow<ByteArray> = channelFlow {
        val frames=Channel<ByteArray>(32)
        val source=launch {
            val parser=EdgeMp3Frames()
            try {
                input.collect{packet->parser.append(packet).forEach{frames.send(it)}}
                parser.finish();frames.close()
            }catch(t:Throwable){frames.close(t);throw t}
        }
        var codec:MediaCodec?=null
        try {
            val decoder=MediaCodec.createDecoderByType("audio/mpeg");codec=decoder
            val format=MediaFormat.createAudioFormat("audio/mpeg",24000,1).apply {
                setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4096)
            }
            decoder.configure(format,null,null,0);decoder.start()
            val info=MediaCodec.BufferInfo()
            var next:ByteArray?=null;var sourceEnded=false;var inputEnded=false;var outputEnded=false
            var samples=0L
            var lastProgress=System.nanoTime()
            while(!outputEnded) {
                currentCoroutineContext().ensureActive()
                if(!inputEnded) {
                    if(next==null && !sourceEnded) {
                        val received=frames.tryReceive();next=received.getOrNull()
                        if(received.isClosed){received.exceptionOrNull()?.let{throw it};sourceEnded=true}
                    }
                    if(next!=null || sourceEnded) {
                        val index=decoder.dequeueInputBuffer(0)
                        if(index>=0) {
                            lastProgress=System.nanoTime()
                            val buffer=requireNotNull(decoder.getInputBuffer(index));buffer.clear()
                            val frame=next
                            if(frame==null){decoder.queueInputBuffer(index,0,0,samples*1_000_000/24000,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true}
                            else {require(buffer.remaining()>=frame.size);buffer.put(frame)
                                decoder.queueInputBuffer(index,0,frame.size,samples*1_000_000/24000,0);samples+=576;next=null}
                        }
                    }
                }
                when(val index=decoder.dequeueOutputBuffer(info,10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED->{val out=decoder.outputFormat
                        require(out.getInteger(MediaFormat.KEY_SAMPLE_RATE)==24000 && out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)==1){"设备不支持当前角色语音格式"}
                        require(!out.containsKey(MediaFormat.KEY_PCM_ENCODING) || out.getInteger(MediaFormat.KEY_PCM_ENCODING)==AudioFormat.ENCODING_PCM_16BIT)}
                    else->if(index>=0) {
                        val end=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                        val pcm=try{if(info.size>0)ByteArray(info.size).also{bytes->
                            require(info.size%2==0);requireNotNull(decoder.getOutputBuffer(index)).apply{position(info.offset);limit(info.offset+info.size);get(bytes)}
                        }else null}finally{decoder.releaseOutputBuffer(index,false)}
                        if(pcm!=null)send(pcm)
                        lastProgress=System.nanoTime()
                        outputEnded=end
                    }
                }
                if((next!=null || inputEnded) && System.nanoTime()-lastProgress>5_000_000_000L)throw IOException("角色语音解码超时，请重试")
                yield()
            }
            source.join()
        }finally {
            source.cancel();frames.cancel()
            runCatching{codec?.stop()};runCatching{codec?.release()}
        }
    }.buffer(2).flowOn(Dispatchers.IO)
}
