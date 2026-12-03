package com.eloise.app.core.learning

import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WordbookAudioState(val preparing:Boolean=false,val playing:Boolean=false,val error:String?=null) {
    val busy get()=preparing || playing
}

/** A cancellable dictionary preview. The caller stops only audio whose generation it owns. */
class WordbookAudioPreview(private val scope:CoroutineScope,private val allowed:()->Boolean,
    private val synthesize:suspend(String,Double)->File,private val play:suspend(File,()->Boolean)->Unit,private val stopAudio:()->Unit,private val onPlayed:suspend()->Unit = {}) {
    private val _state=MutableStateFlow(WordbookAudioState());val state=_state.asStateFlow()
    private var revision=0L;private var job:Job?=null
    fun stop(){revision++;job?.cancel();job=null;stopAudio();_state.value=WordbookAudioState()}
    fun start(word:String,speed:Double=1.0){
        BookWord(word).validated();require(speed==1.0 || speed==.8)
        if(!allowed()){_state.value=WordbookAudioState(error="请先结束当前通话或语音操作");return}
        stop();val expected=revision
        fun current()=revision==expected && allowed()
        _state.value=WordbookAudioState(preparing=true)
        job=scope.launch{
            try{withTimeout(30_000){
                val file=synthesize(word,speed);ensureActive()
                if(!current())return@withTimeout
                _state.value=WordbookAudioState(playing=true);play(file,::current);ensureActive()
                if(current())onPlayed()
            }}catch(_:TimeoutCancellationException){if(revision==expected)_state.value=WordbookAudioState(error="发音准备超时，请重试")}
            catch(c:CancellationException){throw c}
            catch(_:Exception){if(revision==expected)_state.value=WordbookAudioState(error="发音暂不可用，请检查语音服务后重试")}
            finally{if(revision==expected){stopAudio();_state.value=_state.value.copy(preparing=false,playing=false)}}
        }
    }
}
