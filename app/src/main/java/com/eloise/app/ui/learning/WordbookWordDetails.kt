package com.eloise.app.ui.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.MessageActionButton
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WordbookWordDetails(container:EloiseAppContainer,entry:BookWord,studying:Boolean,favorite:Boolean,busy:Boolean,
    onFavorite:()->Unit,onStudy:()->Unit,onEdit:()->Unit,onRemove:(()->Unit)?,onDismiss:()->Unit) {
    val evidence by container.learningRepository.evidence.collectAsState(initial=emptyList())
    val contexts=remember(evidence,entry.word){evidence.filter{it.wordLower==entry.word && it.contextSentence.isNotBlank()}.map{it.contextSentence}.distinct().take(3)}
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current
    val preview=remember(entry.word,container){
        var generation:Long?=null
        WordbookAudioPreview(scope,allowed={
            val call=container.phoneCalls.state.value;val session=container.voiceCoordinator.uiState.value
            !call.active && !call.ending && !container.wavRecorder.isRecording.value && !container.realtimeChat.state.value.active &&
                !session.isRestoring && !session.isUpdatingHistory && !session.isLessonSession && !session.contextBusy && session.activeStatusText==null &&
                session.bubbles.none{it.isStreaming || it.isAssessingPronunciation} &&
                (!container.voicePlayer.isBusy.value || generation==container.voiceCoordinator.turnLifecycle.currentGenerationId)
        },synthesize={word,speed->container.ttsAdapter.synthesizeCachedWav(word,"en-US-AvaNeural",speed.toFloat())},play={file,current->
            container.voiceCoordinator.playLocalAudio(file.path,current){generation=it}
            container.voicePlayer.isBusy.first{!it || !current()}
        },stopAudio={
            val own=generation;generation=null
            if(own!=null && own==container.voiceCoordinator.turnLifecycle.currentGenerationId && !container.phoneCalls.state.value.active)
                container.voicePlayer.interruptAsync()
        })
    }
    val audio by preview.state.collectAsState()
    DisposableEffect(preview,lifecycle){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)preview.stop()}
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer);preview.stop()}
    }
    val height=(with(LocalDensity.current){LocalWindowInfo.current.containerSize.height.toDp()}*.54f).coerceAtMost(440.dp)
    AlertDialog(onDismissRequest=onDismiss,modifier=Modifier.testTag("book-word-details"),title={Text(entry.word)},text={
        Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()).testTag("book-details-content"),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text(entry.meaning.ifBlank{"尚未填写释义"},modifier=Modifier.testTag("book-details-meaning"))
            Text(if(studying)"已加入学习"else "尚未加入学习",style=MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                MessageActionButton(enabled=!audio.busy,onClick={preview.start(entry.word)},modifier=Modifier.testTag("book-listen")){Text("听发音")}
                MessageActionButton(enabled=!audio.busy,onClick={preview.start(entry.word,.8)},modifier=Modifier.testTag("book-listen-slow")){Text("慢速听")}
                if(audio.busy)MessageActionButton(onClick=preview::stop,modifier=Modifier.testTag("book-audio-stop")){Text("停止")}
            }
            if(audio.preparing)LinearProgressIndicator(Modifier.fillMaxWidth())
            audio.error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("book-audio-error"))}
            WordDictionaryReference(container,entry.word,onSourceOpen=preview::stop)
            if(contexts.isNotEmpty()){
                Text("我的使用语境",style=MaterialTheme.typography.titleSmall)
                contexts.forEach{Text(it)}
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                MessageActionButton(enabled=!busy,onClick=onFavorite,modifier=Modifier.testTag("book-detail-favorite")){Text(if(favorite)"取消收藏"else "收藏")}
                if(!studying)MessageActionButton(enabled=!busy,onClick=onStudy,modifier=Modifier.testTag("book-detail-study")){Text("加入学习")}
                MessageActionButton(enabled=!busy,onClick=onEdit,modifier=Modifier.testTag("book-edit-${entry.word}")){Text("编辑释义")}
                if(onRemove!=null)MessageActionButton(enabled=!busy,onClick=onRemove,modifier=Modifier.testTag("book-remove-${entry.word}")){Text("移出词表")}
            }
        }
    },confirmButton={MessageActionButton(onClick=onDismiss,modifier=Modifier.testTag("book-detail-close")){Text("关闭")}})
}
