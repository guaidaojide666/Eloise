package com.eloise.app.core.audio

import android.content.res.AssetManager
import com.eloise.app.core.provider.ModelPackCatalog
import com.eloise.app.core.provider.ModelPackManager
import com.eloise.app.core.serialization.Hashing
import com.k2fsa.sherpa.onnx.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NativeSpeechProtection(private val assets:AssetManager,private val packs:ModelPackManager,
    private val target:NativeTargetSpeechExtractor?=null):SpeechProtectionBackend {
    override suspend fun extract(samples:FloatArray,reference:FloatArray)=
        (target ?: error("目标声音提取暂不可用")).extract(samples,reference)
    private val mutex=Mutex()
    private var denoiser:OfflineSpeechDenoiser?=null
    private var speaker:SpeakerEmbeddingExtractor?=null
    override suspend fun clean(samples:FloatArray)=withContext(Dispatchers.IO){mutex.withLock {
        currentCoroutineContext().ensureActive()
        val model=denoiser ?: run {
            check(Hashing.sha256Hex(assets.open("speech-cleanup/gtcrn_simple.onnx").use{it.readBytes()})==GTCRN_SHA)
            OfflineSpeechDenoiser(assets,OfflineSpeechDenoiserConfig(model=OfflineSpeechDenoiserModelConfig(
                gtcrn=OfflineSpeechDenoiserGtcrnModelConfig(model="speech-cleanup/gtcrn_simple.onnx"),numThreads=1))).also{denoiser=it}
        }
        val result=model.run(samples,16000);check(result.sampleRate==16000)
        currentCoroutineContext().ensureActive();result.samples
    }}
    override suspend fun voicedSamples(samples:FloatArray)=withContext(Dispatchers.IO){
        val model=Vad(assets,VadModelConfig(tenVadModelConfig=TenVadModelConfig(model="vad/ten-vad.onnx",windowSize=256,threshold=.5f),sampleRate=16000,numThreads=1))
        try {
            val frames=(samples.size+255)/256;val mask=BooleanArray(frames)
            for(i in 0 until frames){currentCoroutineContext().ensureActive();val chunk=FloatArray(256){j->samples.getOrElse(i*256+j){0f}}
                mask[i]=model.compute(chunk)>=.5f
            }
            // Preserve neighbouring phonemes without treating long pauses as voice evidence.
            val expanded=BooleanArray(frames){i->(maxOf(0,i-3)..minOf(frames-1,i+3)).any{mask[it]}}
            val result=FloatArray(expanded.count{it}*256);var written=0
            for(i in expanded.indices)if(expanded[i])for(j in 0..255)result[written++]=samples.getOrElse(i*256+j){0f}
            result
        }finally{model.release()}
    }
    override suspend fun embeddings(voiced:FloatArray)=withContext(Dispatchers.IO){mutex.withLock {
        val dir=packs.installedDirectory(ModelPackCatalog.OWNER_VOICE) ?: error("请先下载我的声音识别包")
        val extractor=speaker ?: SpeakerEmbeddingExtractor(config=SpeakerEmbeddingExtractorConfig(
            model=File(dir,"speaker.onnx").path,numThreads=2)).also{speaker=it}
        require(voiced.size>=6400){"声音太短，暂时无法确认说话人"}
        val result=mutableListOf<FloatArray>();var offset=0
        while(offset<voiced.size){
            currentCoroutineContext().ensureActive()
            val remaining=voiced.size-offset
            val count=if(remaining<=40000)remaining else 32000
            val stream=extractor.createStream()
            try{stream.acceptWaveform(voiced.copyOfRange(offset,offset+count),16000);stream.inputFinished()
                check(extractor.isReady(stream)){"声音不足以确认说话人，请说完整一句"}
                result+=extractor.compute(stream)
            }finally{stream.release()}
            offset+=count
        }
        result
    }}
    companion object{const val GTCRN_SHA="e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534"}
}
