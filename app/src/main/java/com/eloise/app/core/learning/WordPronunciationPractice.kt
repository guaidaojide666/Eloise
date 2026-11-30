package com.eloise.app.core.learning

import com.eloise.app.core.audio.WavCodec
import com.eloise.app.core.provider.*
import java.io.File
import java.util.UUID
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WordPracticeTarget(
    val occurrence:Int,
    val word:WordPronunciationScore,
    val phones:List<PhonePronunciationScore>,
    val modelName:String,
    val originalAudioPath:String?
) {
    init {
        require(occurrence>=0 && Regex("[A-Za-z]+(?:['’][A-Za-z]+)*").matches(word.word) && word.word.length<=64)
        require(word.accuracyScore in 0..100)
    }
    companion object {
        fun from(result:PronunciationAssessmentResult.Scored,index:Int,path:String?):WordPracticeTarget {
            val word=result.wordScores[index]
            val phones=result.phoneScores.filter {
                it.word.equals(word.word,true) && it.startMs>=word.startMs && it.endMs<=word.endMs && it.endMs>it.startMs
            }
            return WordPracticeTarget(index,word,phones,result.modelName,path)
        }
    }
}

/** Owns only this exercise's cache directory. Original recordings and TTS caches are read-only. */
class WordPracticeFiles(private val root:File,private val recordingRoots:List<File>) {
    val directory=File(root,"word-${UUID.randomUUID()}")
    fun requireOwned(file:File):File {
        require(file.canonicalPath.startsWith(directory.canonicalPath+File.separator)){"练习录音路径无效"}
        return file
    }
    fun originalClip(target:WordPracticeTarget):File {
        val source=File(requireNotNull(target.originalAudioPath){"原声文件不可用"}).canonicalFile
        require(recordingRoots.any{source.path.startsWith(it.canonicalPath+File.separator)} && source.isFile && source.length()<=16*1024*1024){"原声文件不可用"}
        val decoded=WavCodec.decodePcm16(source.readBytes())
        require(decoded.format.sampleRateHz==16000 && decoded.format.channelCount==1 && decoded.format.bitDepth==16){"原声格式不支持单词定位"}
        val duration=decoded.format.bytesToDurationMs(decoded.pcm.size.toLong())
        val word=target.word
        require(word.startMs>=0 && word.endMs>word.startMs && word.endMs<=duration){"这条评分没有可用的单词时间位置"}
        val first=((word.startMs-60).coerceAtLeast(0)*32).toInt()
        val last=((word.endMs+60).coerceAtMost(duration)*32).toInt()
        directory.mkdirs()
        return File(directory,"original.wav").apply {
            writeBytes(WavCodec.encodePcm16ToWavBytes(decoded.pcm.copyOfRange(first,last),decoded.format))
        }
    }
    fun delete(file:File){requireOwned(file).delete()}
    fun close(){
        check(directory.canonicalFile.parentFile==root.canonicalFile && directory.name.startsWith("word-"))
        directory.deleteRecursively()
    }
}

interface WordPracticeCapture {
    suspend fun start():File
    suspend fun stop():File
    suspend fun cancel()
}

enum class WordPracticePhase { IDLE, STARTING, RECORDING, ASSESSING, PREPARING_AUDIO, PLAYING }
data class WordPracticeAttempt(val wav:File,val recognized:String?,val result:PronunciationAssessmentResult)
data class WordPracticeState(val phase:WordPracticePhase=WordPracticePhase.IDLE,
    val attempt:WordPracticeAttempt?=null,val error:String?=null)

/** Private, transient practice. No chat, history, learning evidence, or score mutation callbacks. */
class WordPronunciationPractice(
    val target:WordPracticeTarget,
    private val files:WordPracticeFiles,
    private val scope:CoroutineScope,
    private val cleanupScope:CoroutineScope,
    private val capture:WordPracticeCapture,
    private val prepare:suspend()->Unit,
    private val recognize:suspend(File)->String?,
    private val evaluate:suspend(File,String)->PronunciationAssessmentResult,
    private val reference:suspend(String,Float)->File,
    private val play:suspend(File,()->Boolean)->Unit,
    private val stopAudio:()->Unit,
    private val io:CoroutineDispatcher=Dispatchers.IO
) {
    private val _state=MutableStateFlow(WordPracticeState())
    val state=_state.asStateFlow()
    private val revision=AtomicLong()
    private val jobs=ConcurrentHashMap.newKeySet<Job>()
    private var operation:Job?=null
    private var recordingLimit:Job?=null
    private var pending:File?=null
    @Volatile private var closed=false
    private var closing:Job?=null
    private fun available()=!closed && _state.value.phase in listOf(WordPracticePhase.IDLE,WordPracticePhase.PLAYING)
    private fun current(id:Long)=!closed && revision.get()==id
    private fun action(phase:WordPracticePhase,block:suspend(Long)->Unit) {
        if(closed)return
        val id=revision.incrementAndGet()
        operation?.cancel();recordingLimit?.cancel();stopAudio()
        _state.value=_state.value.copy(phase=phase,error=null)
        val job=scope.launch {
            try{block(id)}catch(t:TimeoutCancellationException){if(current(id))_state.value=_state.value.copy(error="练习处理超时，请重试")}
            catch(c:CancellationException){throw c}
            catch(e:Exception){if(current(id))_state.value=_state.value.copy(error=e.message ?: "练习暂不可用，请重试")}
            finally{if(current(id) && _state.value.phase!=WordPracticePhase.RECORDING)_state.value=_state.value.copy(phase=WordPracticePhase.IDLE)}
        }
        operation=job;jobs+=job;job.invokeOnCompletion{jobs-=job}
    }
    fun startRecording() {
        if(!available())return
        action(WordPracticePhase.STARTING){id->
            prepare()
            pending?.let{withContext(io){files.delete(it)}};pending=null
            pending=withContext(io){files.requireOwned(capture.start())}
            if(current(id)) {
                _state.value=_state.value.copy(phase=WordPracticePhase.RECORDING)
                // Audio deadlines must not share a UI animation/test clock.
                recordingLimit=scope.launch(io){delay(15_000);withContext(scope.coroutineContext.minusKey(Job)){finishRecording()}}
            }
        }
    }
    fun finishRecording() {
        if(closed || _state.value.phase!=WordPracticePhase.RECORDING)return
        action(WordPracticePhase.ASSESSING){id->
            val wav=withContext(io){files.requireOwned(capture.stop())}
            pending=wav
            val attempt=withContext(io){withTimeout(90_000){
                val spoken=recognize(wav)
                val result=when {
                    spoken==null->PronunciationAssessmentResult.Unavailable("请先在设置下载离线识别包，核对跟读内容后才能评分。")
                    !matches(target.word.word,spoken)->PronunciationAssessmentResult.Unavailable("没有核对到目标词，请只读 ${target.word.word} 后重试。")
                    else->evaluate(wav,target.word.word).let { result ->
                        if(result is PronunciationAssessmentResult.Scored && (result.wordScores.size!=1 ||
                            !matches(target.word.word,result.wordScores.single().word)))
                            PronunciationAssessmentResult.Unavailable("本次评分与目标词不匹配，请重新跟读。") else result
                    }
                }
                WordPracticeAttempt(wav,spoken?.take(160),result)
            }}
            if(current(id)) {
                val old=_state.value.attempt
                _state.value=_state.value.copy(attempt=attempt)
                pending=null
                if(old!=null && old.wav!=wav)withContext(io){files.delete(old.wav)}
            }
        }
    }
    private fun audio(source:suspend()->File) {
        if(!available())return
        action(WordPracticePhase.PREPARING_AUDIO){id->
            prepare()
            val wav=withContext(io){withTimeout(60_000){source()}}
            if(current(id)) {
                _state.value=_state.value.copy(phase=WordPracticePhase.PLAYING)
                play(wav){current(id)}
            }
        }
    }
    fun playReference(slow:Boolean=false)=audio{reference(target.word.word,if(slow).8f else 1f)}
    fun playOriginal()=audio{files.originalClip(target)}
    fun playAttempt(){val attempt=_state.value.attempt ?: return;audio{files.requireOwned(attempt.wav)}}
    fun stopPlayback() {
        if(_state.value.phase !in listOf(WordPracticePhase.PREPARING_AUDIO,WordPracticePhase.PLAYING))return
        revision.incrementAndGet();operation?.cancel();stopAudio()
        _state.value=_state.value.copy(phase=WordPracticePhase.IDLE)
    }
    fun close():Job {
        closing?.let{return it}
        closed=true;revision.incrementAndGet();operation?.cancel();recordingLimit?.cancel();stopAudio()
        return cleanupScope.launch {
            withContext(NonCancellable){
                withContext(io){capture.cancel()}
                jobs.toList().forEach{it.join()}
                withContext(io){files.close()}
            }
        }.also{closing=it}
    }
    companion object {
        // A sentence read-back's contraction expansion is too permissive for one-word phoneme alignment.
        fun matches(target:String,spoken:String):Boolean {
            fun canonical(text:String)=text.replace('’','\'').trim{it.isWhitespace() || it in ".!?,;:()[]\"“”"}.lowercase(Locale.US)
            val expected=canonical(target)
            return Regex("[a-z]+(?:'[a-z]+)*").matches(expected) && expected==canonical(spoken)
        }
    }
}
