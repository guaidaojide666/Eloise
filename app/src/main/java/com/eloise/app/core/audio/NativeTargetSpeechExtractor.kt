package com.eloise.app.core.audio

import com.eloise.app.core.model.PcmAudioFormat
import com.eloise.app.core.provider.ModelPackCatalog
import com.eloise.app.core.provider.ModelPackManager
import com.k2fsa.sherpa.onnx.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Explicit enrollment only: never let VoxLock auto-select the loudest talker. */
class NativeTargetSpeechExtractor(private val packs:ModelPackManager,private val cache:File) {
    private val mutex=Mutex()
    suspend fun pruneAbandoned()=withContext(Dispatchers.IO){mutex.withLock{
        cache.listFiles().orEmpty().filter{it.isFile && it.name.startsWith("target-reference-") && it.extension=="wav"}.forEach{it.delete()}
    }}
    suspend fun extract(samples:FloatArray,reference:FloatArray):FloatArray=withContext(Dispatchers.IO){mutex.withLock {
        require(reference.size==48000 && reference.all{it.isFinite()}){"声音参考无效，请重新录入"}
        require(samples.isNotEmpty() && samples.size<=90*16000 && samples.all{it.isFinite()})
        val dir=packs.installedDirectory(ModelPackCatalog.TARGET_SPEECH) ?: error("请先下载重叠人声提取包")
        check(cache.isDirectory || cache.mkdirs())
        val file=File.createTempFile("target-reference-",".wav",cache)
        var denoiser:OfflineSpeechDenoiser?=null
        try {
            val pcm=ByteArray(96000)
            for(i in reference.indices){val v=(reference[i].coerceIn(-1f,1f)*32767).toInt();pcm[i*2]=v.toByte();pcm[i*2+1]=(v shr 8).toByte()}
            file.writeBytes(WavCodec.encodePcm16ToWavBytes(pcm,PcmAudioFormat.MIC_RECORD_PCM_16K))
            // The native API silently auto-enrolls if this file is unreadable or
            // shorter than 3s. Validate its actual on-disk bytes before handing it off.
            val decoded=WavCodec.decodePcm16(file.readBytes())
            check(decoded.pcm.size==96000 && decoded.format==PcmAudioFormat.MIC_RECORD_PCM_16K)
            currentCoroutineContext().ensureActive()
            denoiser=OfflineSpeechDenoiser(config=OfflineSpeechDenoiserConfig(OfflineSpeechDenoiserModelConfig(
                voxlock=OfflineSpeechDenoiserVoxLockModelConfig(enrollModel=File(dir,"enroll.onnx").path,
                    chunkModel=File(dir,"chunk-int8.onnx").path,voiceSample=file.path),numThreads=2)))
            val output=denoiser.run(samples,16000)
            currentCoroutineContext().ensureActive()
            check(output.sampleRate==16000 && output.samples.size==samples.size && output.samples.all{it.isFinite()}){"目标声音提取失败，请重试或关闭提取"}
            output.samples
        }finally{denoiser?.release();file.delete()}
    }}
}
