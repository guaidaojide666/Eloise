package com.eloise.app.ui.learning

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
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.PronunciationAssessmentResult
import com.eloise.app.core.storage.FavoriteSentenceEntity
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog

@Composable
fun SentencePracticeDialog(container:EloiseAppContainer,sentence:FavoriteSentenceEntity,mode:SentencePracticeMode,onDismiss:()->Unit) {
    val practice=remember(sentence.sentenceId,mode){container.createSentencePractice(sentence,mode)}
    val context=LocalContext.current;val lifecycle=LocalLifecycleOwner.current
    var notice by remember{mutableStateOf<String?>(null)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        notice=if(it)"已授权，请点击开始录音" else "需要麦克风权限才能练习"
    }
    DisposableEffect(practice,lifecycle){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP){practice.close();onDismiss()}}
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer);practice.close()}
    }
    SentencePracticeContent(practice,onDismiss,notice){
        if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)practice.startRecording()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
}

@Composable
internal fun SentencePracticeContent(practice:FavoriteSentencePractice,onDismiss:()->Unit,notice:String?=null,onStart:()->Unit={practice.startRecording()}) {
    val state by practice.state.collectAsState()
    var revealed by remember{mutableStateOf(practice.mode==SentencePracticeMode.READ)}
    val ready=state.phase in listOf(WordPracticePhase.IDLE,WordPracticePhase.PLAYING)
    val recording=state.phase==WordPracticePhase.RECORDING
    val bounds=LocalWindowInfo.current.containerSize
    val height=(with(LocalDensity.current){bounds.height.toDp()}*.55f).coerceAtMost(430.dp)
    AlertDialog(onDismissRequest=onDismiss,modifier=Modifier.navigationBarsPadding().testTag("sentence-practice-dialog"),title={Text(if(practice.mode==SentencePracticeMode.READ)"收藏句跟读" else "收藏句复述")},text={
        Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(revealed){Text(practice.sentence.englishText,Modifier.testTag("sentence-reference"),style=MaterialTheme.typography.titleMedium)
                if(practice.sentence.chineseTranslation.isNotBlank())Text(practice.sentence.chineseTranslation)}
            if(practice.mode==SentencePracticeMode.RETELL) {
                Text("用自己的英文复述；仅保存识别内容，不判定含义是否一致。",style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=ready,onClick={revealed=!revealed;if(revealed)practice.markReferenceUsed()},modifier=Modifier.testTag("sentence-reveal")){Text(if(revealed)"隐藏原句" else "查看原句")}
            }
            Row {
                TextButton(enabled=ready,onClick={practice.playReference()},modifier=Modifier.testTag("sentence-listen")){Text("美音示范")}
                TextButton(enabled=ready,onClick={practice.playReference(true)},modifier=Modifier.testTag("sentence-listen-slow")){Text("慢速示范")}
            }
            if(state.phase in listOf(WordPracticePhase.PREPARING_AUDIO,WordPracticePhase.PLAYING))TextButton(onClick=practice::stopPlayback,modifier=Modifier.testTag("sentence-stop-audio")){Text("停止播放")}
            when(state.phase) {
                WordPracticePhase.STARTING->Text("正在准备录音…")
                WordPracticePhase.RECORDING->Text("正在录音，最多 30 秒。",Modifier.testTag("sentence-recording"))
                WordPracticePhase.ASSESSING->{LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在核对并保存…")}
                WordPracticePhase.PREPARING_AUDIO->{LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在准备示范…")}
                else->Unit
            }
            notice?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
            state.error?.let{Text(it,Modifier.testTag("sentence-practice-error"),color=MaterialTheme.colorScheme.error)}
            state.attempt?.let{attempt->
                Text(if(attempt.saved)"最近练习 · 已保存" else "最近录音 · 尚未保存",Modifier.testTag("sentence-save-state"),style=MaterialTheme.typography.labelLarge)
                Text("识别：${attempt.record.recognizedText}",Modifier.testTag("sentence-recognized"))
                (attempt.assessment as? PronunciationAssessmentResult.Scored)?.let{score->
                    Text("实验性美音准确度 ${score.overallAccuracy}/100",Modifier.testTag("sentence-score"))
                    Text("未评估流利度、韵律和重音。",style=MaterialTheme.typography.bodySmall)
                }
                (attempt.assessment as? PronunciationAssessmentResult.Unavailable)?.let{Text(it.reason,style=MaterialTheme.typography.bodySmall)}
                TextButton(enabled=ready,onClick=practice::playAttempt,modifier=Modifier.testTag("sentence-replay")){Text("回听本次录音")}
                if(!attempt.saved)TextButton(enabled=ready,onClick=practice::retrySave,modifier=Modifier.testTag("sentence-save-retry")){Text("重试保存")}
            }
            Text("需离线识别包。录音在关闭后清理，保留练习文字记录；不提升词汇掌握等级。",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(enabled=ready || recording,onClick={if(recording)practice.finishRecording() else onStart()},modifier=Modifier.testTag("sentence-record")){Text(if(recording)"结束并核对" else "开始录音")}},
        dismissButton={TextButton(onClick=onDismiss){Text("关闭")}})
}
