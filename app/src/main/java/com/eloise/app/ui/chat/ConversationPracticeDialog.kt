package com.eloise.app.ui.chat

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.ChatMessage
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

enum class PracticeDialogMode { HINT, CHINESE }
private enum class RecordingStage { CHINESE, ENGLISH }

@Composable
fun ConversationPracticeDialog(container:EloiseAppContainer,mode:PracticeDialogMode,onDismiss:()->Unit) {
    val session by container.voiceCoordinator.uiState.collectAsState()
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current
    var source by remember{mutableStateOf("")}
    var originalAudio by remember{mutableStateOf<File?>(null)}
    var reference by remember{mutableStateOf<PracticeReference?>(null)}
    var read by remember{mutableStateOf<VerifiedPracticeRead?>(null)}
    var recording by remember{mutableStateOf<RecordingStage?>(null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    var handedOff by remember{mutableStateOf(false)}
    val height=(LocalConfiguration.current.screenHeightDp.dp*.5f).coerceAtMost(360.dp)
    fun perform(block:suspend()->Unit) { scope.launch {
        busy=true;error=null;notice=null
        try{block()}catch(cancelled:CancellationException){throw cancelled}
        catch(failure:Exception){error=failure.message ?: "练习辅助失败，请重试"}finally{busy=false}
    } }
    fun generate() {
        reference=null;read=null
        perform {
            reference=if(mode==PracticeDialogMode.HINT) container.conversationPractice.hint(
                session.bubbles.filter{!it.isStreaming}.map{ChatMessage(it.role,it.text)},container.guidedLesson.unusedWords())
            else container.conversationPractice.translate(source)
            container.coaching.markReferenceShown()
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        notice=if(granted)"麦克风已授权，请再次点击录音按钮" else "未授权麦克风，可以先输入想表达的中文"
    }
    fun start(stage:RecordingStage) {
        if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO);return
        }
        read=null
        perform {
            container.voiceCoordinator.interruptActiveTurn("practice_recording")
            container.practiceRecorder.startRecording(session.sessionId,"practice_${UUID.randomUUID()}").getOrThrow()
            recording=stage
        }
    }
    fun stop() {
        val stage=recording ?: return
        recording=null
        perform {
            val wav=container.practiceRecorder.stopRecording().getOrThrow().wavFile
            if(stage==RecordingStage.CHINESE) {
                originalAudio=wav;reference=null;read=null
                source=container.conversationPractice.recognizeChinese(wav)
                notice="中文已识别，请核对后生成英文"
            } else {
                read=container.conversationPractice.verifyRead(wav,checkNotNull(reference),originalAudio)
                notice="已核对跟读文本，请确认后发送自己的录音"
            }
        }
    }
    LaunchedEffect(recording) { if(recording!=null){delay(30_000);stop()} }
    LaunchedEffect(mode) { if(mode==PracticeDialogMode.HINT)generate() }
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP){
            container.appScope.launch{container.practiceRecorder.cancelRecording()}
            container.voicePlayer.interruptAsync()
            onDismiss()
        }}
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            lifecycle.lifecycle.removeObserver(observer)
            container.appScope.launch{container.practiceRecorder.cancelRecording()}
            if(!handedOff)container.voicePlayer.interruptAsync()
        }
    }
    AlertDialog(modifier=Modifier.navigationBarsPadding(),onDismissRequest=onDismiss,
        title={Text(if(mode==PracticeDialogMode.HINT)"英文提示" else "中译英跟读")},text={
        Column(Modifier.heightIn(max=height).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("提示不会代你发送。先核对意思，再用自己的声音跟读；这次使用记为辅助朗读。",style=MaterialTheme.typography.bodySmall)
            if(mode==PracticeDialogMode.CHINESE) {
                OutlinedTextField(value=source,onValueChange={source=it;reference=null;read=null},label={Text("想表达的中文")},
                    enabled=!busy && recording==null,modifier=Modifier.fillMaxWidth().testTag("practice-source"),minLines=2)
                TextButton(enabled=!busy && (recording==null || recording==RecordingStage.CHINESE),
                    onClick={if(recording==RecordingStage.CHINESE)stop() else start(RecordingStage.CHINESE)},
                    modifier=Modifier.testTag("practice-chinese-record")) {Text(if(recording==RecordingStage.CHINESE)"结束中文录音" else "录一段中文")}
            }
            TextButton(enabled=!busy && recording==null && (mode==PracticeDialogMode.HINT || source.isNotBlank()),
                onClick={generate()},modifier=Modifier.testTag("practice-generate")) {
                Text(if(mode==PracticeDialogMode.HINT)"换一个英文提示" else "生成英文参考")
            }
            if(busy){LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在处理…")}
            error?.let{Text(it,Modifier.testTag("practice-error"),color=MaterialTheme.colorScheme.error)}
            notice?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
            reference?.let { ref ->
                Text(ref.english,Modifier.testTag("practice-reference"),style=MaterialTheme.typography.titleMedium)
                Text(ref.explanationZh)
                Row {
                    TextButton(enabled=!busy && recording==null,onClick={perform {
                        val config=container.liveConfig.value.primaryDeepSeekConnection()
                        val audio=container.ttsAdapter.synthesizeCachedWav(ref.english,container.liveConfig.value.selectedCompanion().voiceId)
                        container.voiceCoordinator.replayUserRecording(audio.path)
                    }}){Text("听参考读音")}
                    TextButton(enabled=!busy && (recording==null || recording==RecordingStage.ENGLISH),
                        onClick={if(recording==RecordingStage.ENGLISH)stop() else start(RecordingStage.ENGLISH)},
                        modifier=Modifier.testTag("practice-english-record")){Text(if(recording==RecordingStage.ENGLISH)"结束英文跟读" else "录制英文跟读")}
                }
                if(recording!=null) Text("正在录音，最多 30 秒…")
            }
            read?.let{Text("识别到的跟读：${it.spokenText}")}
        }
    },confirmButton={TextButton(enabled=read!=null && !busy && recording==null,onClick={
        try{container.voiceCoordinator.submitPracticeRead(checkNotNull(read));handedOff=true;onDismiss()}
        catch(failure:Exception){error=failure.message;read=null}
    },modifier=Modifier.testTag("practice-send")){Text("发送自己的录音")}},
        dismissButton={TextButton(onClick=onDismiss){Text("关闭")}})
}
