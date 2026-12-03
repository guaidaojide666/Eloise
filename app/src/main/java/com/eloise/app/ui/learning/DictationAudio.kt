package com.eloise.app.ui.learning

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first

/** Audio belongs to the question, not its lazy-list row. Scrolling cannot orphan playback. */
@Composable internal fun rememberDictationAudio(container:EloiseAppContainer,run:MeaningQuiz?,index:Int):WordbookAudioPreview? {
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current
    val preview=remember(container,run?.id,run?.revision,index){
        if(run==null || run.mode!=WordQuizMode.DICTATION || index !in run.questions.indices)null else {
            val owner=AtomicLong(-1)
            val frame=AtomicBoolean(false)
            WordbookAudioPreview(scope,allowed={
                val current=container.wordbooks.state.value.data.practice.dictation[run.bookId]
                val call=container.phoneCalls.state.value;val chat=container.voiceCoordinator.uiState.value
                current?.id==run.id && current.revision==run.revision &&
                    !call.active && !call.ending && !container.wavRecorder.isRecording.value && !container.realtimeChat.state.value.active &&
                    !chat.isRestoring && !chat.isUpdatingHistory && !chat.isLessonSession && !chat.contextBusy && chat.activeStatusText==null &&
                    chat.bubbles.none{it.isStreaming || it.isAssessingPronunciation} &&
                    (!container.voicePlayer.isBusy.value || owner.get()==container.voiceCoordinator.turnLifecycle.currentGenerationId)
            },synthesize={word,speed->container.ttsAdapter.synthesizeCachedWav(word,"en-US-AvaNeural",speed.toFloat())},play={file,current->
                frame.set(false)
                container.voiceCoordinator.playObservedLocalAudio(file.path,current,{owner.set(it)},{frame.set(true)})
                container.voicePlayer.isBusy.first{!it || !current()}
                currentCoroutineContext().ensureActive()
                check(current() && owner.get()==container.voiceCoordinator.turnLifecycle.currentGenerationId && frame.get()){"未播放音频"}
            },stopAudio={
                val own=owner.getAndSet(-1)
                if(own>=0 && own==container.voiceCoordinator.turnLifecycle.currentGenerationId && !container.phoneCalls.state.value.active)
                    container.voicePlayer.interruptAsync()
            },onPlayed={container.wordbooks.noteDictationPlayback(run.bookId,run.id,run.revision,index)})
        }
    }
    DisposableEffect(preview,lifecycle){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)preview?.stop()}
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer);preview?.stop()}
    }
    return preview
}
