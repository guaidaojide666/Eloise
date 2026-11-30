package com.eloise.app.core.learning

import com.eloise.app.core.audio.*
import com.eloise.app.core.provider.PronunciationAssessmentResult
import com.eloise.app.core.storage.FavoriteSentenceEntity
import com.eloise.app.core.storage.SentencePracticeEntity
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable enum class SentencePracticeMode { READ, RETELL }
object FavoritePracticeRules {
    private val token=Regex("[a-z]+(?:'[a-z]+)*|[0-9]+")
    private fun tokens(text:String)=token.findAll(text.replace('’','\'').lowercase(Locale.US)).map{it.value}.toList()
    fun recognizedEnglish(text:String,minWords:Int=1)=text.length<=1200 && text.any{it in 'a'..'z' || it in 'A'..'Z'} &&
        text.none{it.isLetter() && it !in 'a'..'z' && it !in 'A'..'Z'} && tokens(text).size in minWords..80
    fun eligible(text:String)=text.isNotBlank() && text.length<=800 && recognizedEnglish(text) && tokens(text).size<=60
    fun readMatches(reference:String,spoken:String)=eligible(reference) && recognizedEnglish(spoken) && tokens(reference)==tokens(spoken)
}
data class SentenceAudioInfo(val durationMs:Long,val speechMs:Int)
object FavoritePracticeAudio {
    fun inspect(wav:File,detector:SpeechFrameDetector):SentenceAudioInfo=detector.use {
        require(wav.isFile && wav.length() in 45..2_000_000){"练习录音无效"}
        val decoded=WavCodec.decodePcm16(wav.readBytes())
        require(decoded.format.sampleRateHz==16000 && decoded.format.channelCount==1 && decoded.format.bitDepth==16)
        val duration=decoded.format.bytesToDurationMs(decoded.pcm.size.toLong())
        require(duration in 400..31_000){"请录制 0.4–30 秒英文"}
        val samples=FloatArray(decoded.pcm.size/2){i->
            (((decoded.pcm[i*2].toInt() and 255) or (decoded.pcm[i*2+1].toInt() shl 8)).toShort())/32768f
        }
        val endpoint=SpeechEndpoint()
        for(offset in samples.indices step 1600)detector.accept(samples.copyOfRange(offset,minOf(offset+1600,samples.size)),endpoint)
        require(endpoint.speechMs>=300){"没有检测到足够人声，请重新录音"}
        SentenceAudioInfo(duration,endpoint.speechMs)
    }
}
data class SentencePracticeAttempt(val wav:File,val record:SentencePracticeEntity,val assessment:PronunciationAssessmentResult?,val saved:Boolean=false)
data class SentencePracticeState(val phase:WordPracticePhase=WordPracticePhase.IDLE,val attempt:SentencePracticeAttempt?=null,val error:String?=null)

/** A recorded practice is not independent vocabulary evidence or an FSRS review. */
class FavoriteSentencePractice(val sentence:FavoriteSentenceEntity,val mode:SentencePracticeMode,
    private val files:WordPracticeFiles,private val scope:CoroutineScope,private val capture:WordPracticeCapture,
    private val prepare:suspend()->Unit,private val inspect:suspend(File)->SentenceAudioInfo,
    private val recognize:suspend(File)->String?,private val evaluate:suspend(File,String)->PronunciationAssessmentResult,
    private val persist:suspend(SentencePracticeEntity,()->Boolean)->Unit,
    private val reference:suspend(String,Float)->File,private val play:suspend(File,()->Boolean)->Unit,private val stopAudio:()->Unit,
    private val now:()->Long=System::currentTimeMillis,private val io:CoroutineDispatcher=Dispatchers.IO) {
    init {require(FavoritePracticeRules.eligible(sentence.englishText))}
    private val _state=MutableStateFlow(SentencePracticeState());val state=_state.asStateFlow()
    private val revision=AtomicLong();private val jobs=ConcurrentHashMap.newKeySet<Job>()
    private var operation:Job?=null;private var limit:Job?=null;private var pending:File?=null
    @Volatile private var closed=false
    private var closing:Job?=null
    private var referenceUsed=mode==SentencePracticeMode.READ
    fun markReferenceUsed(){referenceUsed=true}
    private fun current(id:Long)=!closed && revision.get()==id
    private fun ready()=!closed && _state.value.phase in listOf(WordPracticePhase.IDLE,WordPracticePhase.PLAYING)
    private fun action(phase:WordPracticePhase,block:suspend(Long)->Unit) {
        if(closed)return
        val id=revision.incrementAndGet();operation?.cancel();limit?.cancel();stopAudio()
        _state.value=_state.value.copy(phase=phase,error=null)
        val job=scope.launch {
            try{block(id)}catch(t:TimeoutCancellationException){if(current(id))_state.value=_state.value.copy(error="练习处理超时，请重试")}
            catch(c:CancellationException){throw c}
            catch(e:Exception){if(current(id))_state.value=_state.value.copy(error=e.message ?: "练习失败，请重试")}
            finally{if(current(id) && _state.value.phase!=WordPracticePhase.RECORDING)_state.value=_state.value.copy(phase=WordPracticePhase.IDLE)}
        }
        operation=job;jobs+=job;job.invokeOnCompletion{jobs-=job}
    }
    fun startRecording(){if(!ready())return;action(WordPracticePhase.STARTING){id->
        prepare();pending?.let{withContext(io){files.delete(it)}};pending=null
        pending=withContext(io){files.requireOwned(capture.start())}
        if(current(id)){
            _state.value=_state.value.copy(phase=WordPracticePhase.RECORDING)
            limit=scope.launch(io){delay(30_000);withContext(scope.coroutineContext.minusKey(Job)){finishRecording()}}
        }
    }}
    fun finishRecording(){if(closed || _state.value.phase!=WordPracticePhase.RECORDING)return
        val used=referenceUsed
        action(WordPracticePhase.ASSESSING){id->
            val wav=withContext(io){files.requireOwned(capture.stop())};pending=wav
            val attempt=withContext(io){withTimeout(120_000){
                val info=inspect(wav)
                val text=recognize(wav)?.trim() ?: error("请先在设置下载离线识别包，核对录音后才能记录练习。")
                require(FavoritePracticeRules.recognizedEnglish(text,if(mode==SentencePracticeMode.RETELL)3 else 1)){"没有识别到足够的英文，请重新录音。"}
                require(mode!=SentencePracticeMode.READ || FavoritePracticeRules.readMatches(sentence.englishText,text)){"识别内容与原句不一致，本次未记为跟读。可重录或使用复述练习。"}
                val assessment=if(mode==SentencePracticeMode.READ)evaluate(wav,sentence.englishText).let{result->
                    if(result is PronunciationAssessmentResult.Scored && !FavoritePracticeRules.readMatches(sentence.englishText,result.wordScores.joinToString(" "){it.word}))
                        PronunciationAssessmentResult.Unavailable("评分参考与原句不匹配，本次不显示数字分。") else result
                } else null
                val score=assessment as? PronunciationAssessmentResult.Scored
                val record=SentencePracticeEntity(UUID.randomUUID().toString(),sentence.sentenceId,sentence.englishText,mode,text,
                    info.durationMs,info.speechMs,used,now(),score?.overallAccuracy,score?.modelName).validate()
                SentencePracticeAttempt(wav,record,assessment)
            }}
            if(current(id)) {
                val old=_state.value.attempt;_state.value=_state.value.copy(attempt=attempt);pending=null
                if(old!=null && old.wav!=wav)withContext(io){files.delete(old.wav)}
                withContext(io){persist(attempt.record){current(id)}}
                if(current(id))_state.value=_state.value.copy(attempt=attempt.copy(saved=true))
            }
        }
    }
    fun retrySave(){val attempt=_state.value.attempt?.takeIf{!it.saved} ?: return;if(!ready())return
        action(WordPracticePhase.ASSESSING){id->withContext(io){persist(attempt.record){current(id)}}
            if(current(id))_state.value=_state.value.copy(attempt=attempt.copy(saved=true))}
    }
    private fun audio(source:suspend()->File){if(!ready())return;action(WordPracticePhase.PREPARING_AUDIO){id->
        prepare();val wav=withContext(io){withTimeout(60_000){source()}}
        if(current(id)){_state.value=_state.value.copy(phase=WordPracticePhase.PLAYING);play(wav){current(id)}}
    }}
    fun playReference(slow:Boolean=false){markReferenceUsed();audio{reference(sentence.englishText,if(slow).8f else 1f)}}
    fun playAttempt(){val wav=_state.value.attempt?.wav ?: return;audio{files.requireOwned(wav)}}
    fun stopPlayback(){if(_state.value.phase !in listOf(WordPracticePhase.PLAYING,WordPracticePhase.PREPARING_AUDIO))return
        revision.incrementAndGet();operation?.cancel();stopAudio();_state.value=_state.value.copy(phase=WordPracticePhase.IDLE)}
    fun close():Job {
        closing?.let{return it};closed=true;revision.incrementAndGet();operation?.cancel();limit?.cancel();stopAudio()
        return scope.launch{withContext(NonCancellable){withContext(io){capture.cancel()};jobs.toList().forEach{it.join()};withContext(io){files.close()}}}.also{closing=it}
    }
}
