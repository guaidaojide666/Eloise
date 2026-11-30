package com.eloise.app.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.provider.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.MessageActionButton
import java.util.UUID
import kotlinx.coroutines.*

@Composable
fun SpeechProtectionSettings(container:EloiseAppContainer) {
    val config by container.liveConfig.collectAsState()
    val packs by container.modelPackManager.states.collectAsState()
    val call by container.phoneCalls.state.collectAsState()
    val realtime by container.realtimeChat.state.collectAsState()
    val voice by container.voiceCoordinator.uiState.collectAsState()
    val recording by container.wavRecorder.isRecording.collectAsState()
    var enrolled by remember{mutableStateOf(false)};var reference by remember{mutableStateOf(false)};var refreshed by remember{mutableIntStateOf(0)}
    var trial by remember{mutableStateOf(false)}
    var showEnrollment by remember{mutableStateOf(false)};var remove by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope();val context=LocalContext.current
    val idle=!call.active && !call.ending && !realtime.active && !recording && voice.activeStatusText==null
    val spec=ModelPackCatalog.OWNER_VOICE;val state=packs[spec.id] ?: ModelPackState.NotInstalled
    val targetSpec=ModelPackCatalog.TARGET_SPEECH;val targetState=packs[targetSpec.id] ?: ModelPackState.NotInstalled
    LaunchedEffect(refreshed){enrolled=container.speechProtection.hasTemplate();reference=container.speechProtection.hasExtractionReference()}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        if(granted && idle)showEnrollment=true else if(!granted)notice="需要麦克风权限才能录入自己的声音"
    }
    Card(Modifier.fillMaxWidth().testTag("speech-protection-settings")) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("降噪与我的声音",style=MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("降噪模式",Modifier.weight(1f));Switch(config.noiseReductionEnabled,{value->scope.launch{container.settingsStore.update{it.copy(noiseReductionEnabled=value)}}},
                    enabled=idle,modifier=Modifier.testTag("noise-reduction-setting"))
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("只听我 · 实验性",Modifier.weight(1f));Switch(config.onlyMyVoice,{value->scope.launch{container.settingsStore.update{it.copy(onlyMyVoice=value)}}},
                    enabled=idle && enrolled && config.noiseReductionEnabled,modifier=Modifier.testTag("owner-voice-setting"))
            }
            Text(if(enrolled)"已录入我的声音" else "录入后可先核对说话人，再识别内容。",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("owner-voice-status"))
            Text("声音特征与 3 秒声音参考仅在本机加密保存，不上传、不备份；短句或重叠讲话仍可能误判。",style=MaterialTheme.typography.bodySmall)
            if(state !is ModelPackState.Ready)ModelPackDownloadControls(spec,state,onDownload={container.appScope.launch{container.modelPackManager.downloadAndInstall(spec)}},
                onPause={container.modelPackManager.pauseDownload(spec.id)})
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                MessageActionButton(enabled=idle && state is ModelPackState.Ready,onClick={
                    notice=null
                    if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)showEnrollment=true
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                },modifier=Modifier.testTag("owner-voice-enroll")){Text(if(enrolled)"重新录入" else "录入我的声音")}
                if(enrolled)MessageActionButton(enabled=idle,onClick={remove=true},modifier=Modifier.testTag("owner-voice-delete")){Text("删除")}
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("重叠人声提取 · 实验性",Modifier.weight(1f));Switch(config.targetSpeechExtraction,{value->scope.launch{container.settingsStore.update{it.copy(targetSpeechExtraction=value)}}},
                    enabled=idle && reference && config.noiseReductionEnabled && config.onlyMyVoice && targetState is ModelPackState.Ready,
                    modifier=Modifier.testTag("target-speech-setting"))
            }
            Text("每句话录完后提取你的声音，再核对和识别。可能增加等待、漏词或残留旁人声音。",style=MaterialTheme.typography.bodySmall)
            if(enrolled && !reference)Text("旧版录入需重新录入，才能提供声音参考。",style=MaterialTheme.typography.bodySmall)
            if(targetState !is ModelPackState.Ready)ModelPackDownloadControls(targetSpec,targetState,
                onDownload={container.appScope.launch{container.modelPackManager.downloadAndInstall(targetSpec)}},onPause={container.modelPackManager.pauseDownload(targetSpec.id)})
            MessageActionButton(enabled=idle && config.noiseReductionEnabled && config.onlyMyVoice && config.targetSpeechExtraction && reference && targetState is ModelPackState.Ready,
                onClick={trial=true},modifier=Modifier.testTag("target-speech-trial")){Text("录音对照测试")}
            notice?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
        }
    }
    if(showEnrollment)VoiceEnrollmentDialog(container,onClose={showEnrollment=false},onSaved={showEnrollment=false;refreshed++;notice="已录入，可以开启只听我"})
    if(trial)SpeechExtractionTrialDialog(container){trial=false}
    if(remove)AlertDialog(onDismissRequest={remove=false},title={Text("删除我的声音？")},text={Text("删除本机声音特征和声音参考，并关闭只听我与重叠人声提取。")},
        confirmButton={MessageActionButton(onClick={scope.launch{
            container.settingsStore.update{it.copy(onlyMyVoice=false,targetSpeechExtraction=false)};container.speechProtection.clearTemplate();refreshed++;remove=false
        }},modifier=Modifier.testTag("owner-voice-delete-confirm")){Text("删除")}},dismissButton={MessageActionButton(onClick={remove=false}){Text("取消")}})
}

@Composable
private fun VoiceEnrollmentDialog(container:EloiseAppContainer,onClose:()->Unit,onSaved:()->Unit) {
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current
    var capturing by remember{mutableStateOf(false)};var saving by remember{mutableStateOf(false)}
    var elapsed by remember{mutableIntStateOf(0)};var error by remember{mutableStateOf<String?>(null)}
    var ownsCapture by remember{mutableStateOf(false)}
    var captureFile by remember{mutableStateOf<java.io.File?>(null)}
    var operation by remember{mutableStateOf<Job?>(null)}
    fun cancel(){operation?.cancel();if(ownsCapture){ownsCapture=false;captureFile?.let{file->container.appScope.launch{container.wavRecorder.cancelRecordingIfOwned(file)}}};capturing=false}
    fun finish(){if(!capturing || saving)return
        saving=true;capturing=false
        operation=scope.launch{
            var file:java.io.File?=null
            try{
                val recorded=container.wavRecorder.stopRecording().getOrThrow();ownsCapture=false;file=recorded.wavFile
                container.speechProtection.enroll(recorded.wavFile);onSaved()
            }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message ?: "录入失败，请在安静处重试"}
            finally{file?.delete();saving=false}
        }
    }
    // Leave room for capture/dispatch latency before the 20-second input limit.
    LaunchedEffect(capturing){if(capturing){elapsed=0;while(capturing && elapsed<19){delay(1000);elapsed++};if(capturing)finish()}}
    DisposableEffect(lifecycle){val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)cancel()}
        lifecycle.lifecycle.addObserver(observer);onDispose{lifecycle.lifecycle.removeObserver(observer);cancel()}}
    AlertDialog(onDismissRequest={if(!saving){cancel();onClose()}},title={Text("录入我的声音")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("请独自在安静处自然说话 6–20 秒。在本机加密保存声音特征及 3 秒声音参考，供核对与提取使用。其余录入录音删除，不发送聊天或评分。")
            if(capturing)Text("正在录音 · ${elapsed}秒")
            if(saving)Text("正在本机处理…")
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    },confirmButton={MessageActionButton(enabled=!saving && (!capturing || elapsed>=6),onClick={
        if(capturing)finish()else {error=null;operation=scope.launch{
            try{captureFile=container.wavRecorder.startRecording("voice-enrollment",UUID.randomUUID().toString()).getOrThrow();ownsCapture=true;capturing=true}
            catch(c:CancellationException){throw c}catch(e:Exception){error=e.message ?: "录音启动失败"}
        }}
    }){Text(if(capturing)"完成录入" else "开始录音")}},dismissButton={MessageActionButton(enabled=!saving,onClick={cancel();onClose()}){Text("取消")}})
}
