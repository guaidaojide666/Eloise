package com.eloise.app.core.audio

import com.eloise.app.core.provider.CredentialStore
import com.eloise.app.core.serialization.EloiseJson
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.math.sqrt

class IgnoredSpeechException(message:String):IOException(message)
class RecognitionAudio(val file:File,private val temporary:Boolean=false):Closeable {
    override fun close(){if(temporary)file.delete()}
}

@Serializable data class UserVoiceTemplate(val version:Int=1,val modelSha256:String,val embedding:List<Float>,val createdAt:Long,
    val extractionReference:String?=null) {
    fun validated():UserVoiceTemplate {
        require(version==1 && modelSha256==SPEAKER_MODEL_SHA && embedding.size in 64..1024 && createdAt>=0)
        VoiceSimilarity.normalized(embedding.toFloatArray())
        extractionReference?.let{require(it.length==128000 && Base64.getDecoder().decode(it).size==96000){"声音参考损坏，请重新录入"}}
        return this
    }
    companion object {
        const val ALIAS="speech_owner_template_v1"
        const val SPEAKER_MODEL_SHA="98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5"
    }
}

object VoiceSimilarity {
    fun normalized(vector:FloatArray):FloatArray {
        require(vector.isNotEmpty() && vector.all{it.isFinite()})
        val norm=sqrt(vector.sumOf{it.toDouble()*it});require(norm>1e-8)
        return FloatArray(vector.size){(vector[it]/norm).toFloat()}
    }
    fun cosine(a:FloatArray,b:FloatArray):Float {
        require(a.size==b.size);val left=normalized(a);val right=normalized(b)
        return left.indices.sumOf{left[it].toDouble()*right[it]}.toFloat().coerceIn(-1f,1f)
    }
    fun centroid(vectors:List<FloatArray>):FloatArray {
        require(vectors.isNotEmpty());val size=vectors.first().size;require(vectors.all{it.size==size})
        val mean=FloatArray(size)
        vectors.forEach{v->normalized(v).forEachIndexed{i,value->mean[i]+=value/vectors.size}}
        return normalized(mean)
    }
    /** Reject uncertain/other-speaker windows instead of extracting or rewriting their words. */
    fun accepts(scores:List<Float>):Boolean {
        if(scores.isEmpty() || scores.any{!it.isFinite()})return false
        if(scores.size==1)return scores.single()>=.65f
        return scores.min()>=.50f && scores.sorted()[scores.size/2]>=.60f
    }
}

interface SpeechProtectionBackend {
    suspend fun clean(samples:FloatArray):FloatArray
    suspend fun voicedSamples(samples:FloatArray):FloatArray
    suspend fun embeddings(voiced:FloatArray):List<FloatArray>
    suspend fun extract(samples:FloatArray,reference:FloatArray):FloatArray=throw IOException("目标声音提取暂不可用")
}

/** Before ASR, chat, TTS preconnection and learning writes. Originals remain the scoring/replay source. */
class SpeechInputProtection(private val backend:SpeechProtectionBackend,private val vault:CredentialStore,
    private val noiseEnabled:()->Boolean,private val ownerOnly:()->Boolean,
    private val cache:File,private val managedRecordings:File,private val now:()->Long=System::currentTimeMillis,
    private val extractionEnabled:()->Boolean={false}) {
    private val templateMutex=Mutex()
    private val recoveryMutex=Mutex();private var recovered=false
    suspend fun pruneAbandoned()=withContext(Dispatchers.IO){recoveryMutex.withLock {
        if(!recovered){cache.listFiles().orEmpty().filter{it.isFile && it.name.startsWith("asr-clean-") && it.extension=="wav" && it.canonicalFile.parentFile==cache.canonicalFile}.forEach{it.delete()};recovered=true}
    }}
    suspend fun hasTemplate()=vault.hasSecret(UserVoiceTemplate.ALIAS)
    suspend fun hasExtractionReference():Boolean=try{template()?.extractionReference!=null}
        catch(c:CancellationException){throw c}catch(_:Exception){false}
    suspend fun clearTemplate()=templateMutex.withLock{vault.deleteSecret(UserVoiceTemplate.ALIAS)}
    private suspend fun template():UserVoiceTemplate? {
        val text=vault.getSecret(UserVoiceTemplate.ALIAS) ?: return null
        require(text.length<192*1024){"我的声音资料损坏，请重新录入"}
        return EloiseJson.instance.decodeFromString<UserVoiceTemplate>(text).validated()
    }
    private fun read(file:File):FloatArray {
        require(file.length() in 44..(16000*2*90+4096).toLong()){"录音不可用或超过 90 秒，请分段说话"}
        val decoded=WavCodec.decodePcm16(file.readBytes())
        require(decoded.format.sampleRateHz==16000 && decoded.format.channelCount==1){"收音格式无效，请重新录音"}
        return FloatArray(decoded.pcm.size/2){i->(((decoded.pcm[i*2+1].toInt() shl 8) or (decoded.pcm[i*2].toInt() and 255)).toShort()/32768f)}
    }
    private fun wav(samples:FloatArray):ByteArray {
        require(samples.all{it.isFinite()})
        val pcm=ByteArray(samples.size*2)
        for(i in samples.indices){val value=(samples[i].coerceIn(-1f,1f)*32767).toInt();pcm[i*2]=value.toByte();pcm[i*2+1]=(value shr 8).toByte()}
        return WavCodec.encodePcm16ToWavBytes(pcm,com.eloise.app.core.model.PcmAudioFormat.MIC_RECORD_PCM_16K)
    }
    private fun discardIfManaged(file:File){
        val root=managedRecordings.canonicalFile;val target=file.canonicalFile
        if(target.toPath().startsWith(root.toPath()) && target!=root && target.extension=="wav")target.delete()
    }
    suspend fun prepare(file:File):RecognitionAudio {
        var created:File?=null
        try{return withContext(Dispatchers.IO){
        pruneAbandoned()
        val reduce=noiseEnabled();val only=ownerOnly();val extract=reduce && only && extractionEnabled()
        if(!reduce && !only)return@withContext RecognitionAudio(file)
        val source=read(file)
        val expected=if(only)template() ?: throw IOException("请先在设置中录入我的声音，或关闭只听我")else null
        val cleaned=if(extract){
            val reference=expected?.extractionReference ?: throw IOException("请重新录入我的声音，才能提取重叠人声")
            val pcm=Base64.getDecoder().decode(reference)
            val samples=FloatArray(pcm.size/2){i->(((pcm[i*2+1].toInt() shl 8) or (pcm[i*2].toInt() and 255)).toShort()/32768f)}
            backend.extract(source,samples)
        }else if(reduce)backend.clean(source)else source
        require(cleaned.isNotEmpty() && cleaned.size<=source.size+1600 && cleaned.all{it.isFinite()}){"降噪处理失败，请重试或在设置中关闭环境降噪"}
        val voiced=backend.voicedSamples(cleaned)
        if(voiced.size<3200){discardIfManaged(file);throw IgnoredSpeechException("未检测到清楚的人声，已忽略这段录音")}
        if(only){
            if(voiced.size<6400){discardIfManaged(file);throw IgnoredSpeechException("声音太短，暂时无法确认是你，请说完整一句")}
            val scores=backend.embeddings(voiced).map{VoiceSimilarity.cosine(it,expected!!.embedding.toFloatArray())}
            if(!VoiceSimilarity.accepts(scores)){discardIfManaged(file);throw IgnoredSpeechException("未能确认是你的声音，已忽略这段录音")}
            currentCoroutineContext().ensureActive()
            // A deletion or replacement during inference invalidates the old decision.
            check(ownerOnly() && template()==expected && (!extract || extractionEnabled())){"我的声音设置已变化，请重新说话"}
        }
        if(!reduce)return@withContext RecognitionAudio(file)
        check(cache.isDirectory || cache.mkdirs())
        val temporary=File.createTempFile("asr-clean-",".wav",cache)
        created=temporary
        try{temporary.writeBytes(wav(cleaned));currentCoroutineContext().ensureActive();RecognitionAudio(temporary,true)}
        catch(t:Throwable){temporary.delete();throw t}
        }}catch(t:Throwable){created?.delete();throw t}
    }
    suspend fun enroll(file:File)=withContext(Dispatchers.IO){templateMutex.withLock {
        val samples=read(file);require(samples.size in 6*16000..20*16000){"请在安静处录制 6–20 秒自己的声音"}
        val clean=backend.clean(samples);val voiced=backend.voicedSamples(clean)
        require(voiced.size>=4*16000){"有效说话不足 4 秒，请在安静处连续说话后重录"}
        val vectors=backend.embeddings(voiced);require(vectors.size>=2){"声音样本太短，请重新录入"}
        val mean=VoiceSimilarity.centroid(vectors)
        // Short windows vary with phonetic content; use the runtime window floor,
        // rather than the stricter whole-turn median, for enrollment consistency.
        require(vectors.indices.all{i->(0 until i).all{j->VoiceSimilarity.cosine(vectors[i],vectors[j])>=.50f}}){"录音中的声音不够一致，请独自录入并避免旁人说话"}
        // Persist exactly three seconds of reference PCM only inside the existing
        // encrypted vault; the temporary full enrollment WAV is still deleted.
        val reference=ByteArray(96000)
        for(i in 0 until 48000){val v=(voiced[i].coerceIn(-1f,1f)*32767).toInt();reference[i*2]=v.toByte();reference[i*2+1]=(v shr 8).toByte()}
        val value=UserVoiceTemplate(modelSha256=UserVoiceTemplate.SPEAKER_MODEL_SHA,embedding=mean.toList(),createdAt=now(),
            extractionReference=Base64.getEncoder().encodeToString(reference)).validated()
        currentCoroutineContext().ensureActive();vault.putSecret(UserVoiceTemplate.ALIAS,EloiseJson.instance.encodeToString(value))
    }}
}
