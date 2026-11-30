package com.eloise.app.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.PronunciationAssessmentResult
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog

@Composable
fun WordPracticePicker(result:PronunciationAssessmentResult.Scored,path:String?,onDismiss:()->Unit,onSelect:(WordPracticeTarget)->Unit) {
    AlertDialog(onDismissRequest=onDismiss,title={Text("逐词练习")},text={
        Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())) {
            result.wordScores.forEachIndexed{index,word->
                val target=remember(result,index,path){runCatching{WordPracticeTarget.from(result,index,path)}.getOrNull()}
                TextButton(enabled=target!=null,onClick={target?.let(onSelect)},modifier=Modifier.testTag("pick-practice-word-$index")) {
                    Text("${word.word}   ${word.accuracyScore}/100")
                }
            }
        }},confirmButton={TextButton(onClick=onDismiss){Text("关闭")}})
}

@Composable
fun WordPracticeDialog(container:EloiseAppContainer,target:WordPracticeTarget,phone:Boolean=false,onDismiss:()->Unit) {
    val practice=remember(target){container.createWordPractice(target,phone)}
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current
    var notice by remember{mutableStateOf<String?>(null)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notice=if(it)"已授权，请点击开始跟读" else "需要麦克风权限才能跟读"
    }
    DisposableEffect(practice,lifecycle) {
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP){practice.close();onDismiss()}}
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer);practice.close()}
    }
    WordPracticeContent(practice,onDismiss,notice){
        if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)practice.startRecording()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
}

@Composable
internal fun WordPracticeContent(practice:WordPronunciationPractice,onDismiss:()->Unit,notice:String?=null,onStart:()->Unit={practice.startRecording()}) {
    val state by practice.state.collectAsState()
    val target=practice.target
    val ready=state.phase in listOf(WordPracticePhase.IDLE,WordPracticePhase.PLAYING)
    val playing=state.phase in listOf(WordPracticePhase.PLAYING,WordPracticePhase.PREPARING_AUDIO)
    val recording=state.phase==WordPracticePhase.RECORDING
    val result=state.attempt?.result as? PronunciationAssessmentResult.Scored
    val bounds=LocalWindowInfo.current.containerSize
    val height=(with(LocalDensity.current){bounds.height.toDp()}*.55f).coerceAtMost(430.dp)
    AlertDialog(modifier=Modifier.navigationBarsPadding().testTag("word-practice-dialog"),onDismissRequest=onDismiss,
        title={Text(target.word.word)},text={
        Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("单词跟读 · 实验性美音评分",style=MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(24.dp)) {
                Column{Text("原句中",style=MaterialTheme.typography.labelLarge);Text("${target.word.accuracyScore}/100",style=MaterialTheme.typography.titleLarge)}
                Column{Text("最近跟读",style=MaterialTheme.typography.labelLarge);Text(result?.let{"${it.overallAccuracy}/100"} ?: "—",Modifier.testTag("word-practice-score"),style=MaterialTheme.typography.titleLarge)}
            }
            Text("不同上下文，仅作练习对照；分差不代表能力变化。",style=MaterialTheme.typography.bodySmall)
            Row {
                TextButton(enabled=ready,onClick={practice.playReference()},modifier=Modifier.testTag("word-reference")){Text("美音示范")}
                TextButton(enabled=ready,onClick={practice.playReference(true)},modifier=Modifier.testTag("word-reference-slow")){Text("慢速示范")}
            }
            Row {
                TextButton(enabled=ready && target.originalAudioPath!=null,onClick={practice.playOriginal()},modifier=Modifier.testTag("word-original")){Text("原声片段")}
                if(state.attempt!=null)TextButton(enabled=ready,onClick={practice.playAttempt()},modifier=Modifier.testTag("word-attempt")){Text("最近跟读")}
            }
            if(target.originalAudioPath==null)Text("原声不可用，可以听示范后跟读。",style=MaterialTheme.typography.bodySmall)
            if(playing)TextButton(onClick={practice.stopPlayback()},modifier=Modifier.testTag("word-stop-audio")){Text("停止播放")}
            when(state.phase) {
                WordPracticePhase.STARTING->Text("正在准备录音…")
                WordPracticePhase.RECORDING->Text("只读 ${target.word.word}，最多 15 秒。",Modifier.testTag("word-recording"))
                WordPracticePhase.ASSESSING->{LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在核对并评分…")}
                WordPracticePhase.PREPARING_AUDIO->{LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在准备示范…")}
                else->Unit
            }
            notice?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
            state.error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("word-practice-error"))}
            state.attempt?.recognized?.let{Text("识别：$it",style=MaterialTheme.typography.bodySmall)}
            (state.attempt?.result as? PronunciationAssessmentResult.Unavailable)?.let{Text(it.reason,Modifier.testTag("word-practice-unavailable"))}
            val phones=if(target.phones.isNotEmpty())target.phones else result?.phoneScores.orEmpty()
            if(phones.isNotEmpty()) {
                Text("参考音素 · ARPAbet",style=MaterialTheme.typography.labelLarge)
                val comparable=target.phones.map{it.phone}==result?.phoneScores?.map{it.phone}
                phones.forEachIndexed { index,phone ->
                    val before=target.phones.getOrNull(index)?.accuracyScore?.toString() ?: "—"
                    val after=(if(target.phones.isEmpty() || comparable)result?.phoneScores?.getOrNull(index)?.accuracyScore else null)?.toString() ?: "—"
                    Text("${phone.phone.removeSuffix("0")}   原句 $before · 跟读 $after",style=MaterialTheme.typography.bodySmall)
                }
                Text("低分不等于确定发错了某个音。",style=MaterialTheme.typography.bodySmall)
            }
        }},confirmButton={TextButton(enabled=ready || recording,onClick={if(recording)practice.finishRecording() else onStart()},
            modifier=Modifier.testTag("word-record")){Text(if(recording)"结束并评分" else "开始跟读")}},
        dismissButton={TextButton(onClick=onDismiss){Text("关闭")}})
}
