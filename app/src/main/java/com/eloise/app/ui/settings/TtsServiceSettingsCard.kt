package com.eloise.app.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.provider.*
import com.eloise.app.core.storage.AppConfigurationState
import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.MessageActionButton
import kotlinx.coroutines.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TtsServiceSettingsCard(container:EloiseAppContainer) {
    val config by container.settingsStore.state.collectAsState(initial=AppConfigurationState())
    val call by container.phoneCalls.state.collectAsState()
    val recording by container.wavRecorder.isRecording.collectAsState()
    val realtime by container.realtimeChat.state.collectAsState()
    val session by container.voiceCoordinator.uiState.collectAsState()
    val playing by container.voicePlayer.isBusy.collectAsState()
    var service by remember(config.ttsService){mutableStateOf(config.ttsService)}
    var region by remember(config.qwenTtsRegion){mutableStateOf(config.qwenTtsRegion)}
    // Do not put API-key drafts in saved instance state or the preference JSON.
    var keyDraft by remember(service){mutableStateOf("")}
    var hasKey by remember(service){mutableStateOf(false)}
    var keyReady by remember(service){mutableStateOf(false)}
    var refresh by remember{mutableIntStateOf(0)}
    var menu by remember{mutableStateOf(false)}
    var regionMenu by remember{mutableStateOf(false)}
    var saving by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(false)}
    var ownsPreview by remember{mutableStateOf(false)}
    var previewJob by remember{mutableStateOf<Job?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    var remove by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current
    val idle=!call.active && !call.ending && !recording && !realtime.active && session.activeStatusText==null && !playing
    val enabled=idle && !saving && !loading
    val previewBusy=loading || ownsPreview && playing
    LaunchedEffect(playing,loading){if(!playing && !loading)ownsPreview=false}
    fun stop(){previewJob?.cancel();previewJob=null;loading=false;if(ownsPreview)container.voicePlayer.interruptAsync();ownsPreview=false}
    DisposableEffect(lifecycle){val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)stop()}
        lifecycle.lifecycle.addObserver(observer);onDispose{lifecycle.lifecycle.removeObserver(observer);stop()}}
    LaunchedEffect(service,refresh){keyReady=false;hasKey=service.credentialAlias?.let{container.credentialStore.hasSecret(it)} ?: false;keyReady=true}
    Card(Modifier.fillMaxWidth().testTag("tts-settings")) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("语音合成",style=MaterialTheme.typography.titleMedium)
            Box {
                MessageActionButton(enabled=enabled && keyReady,onClick={menu=true},modifier=Modifier.fillMaxWidth().testTag("tts-service-picker")){Text("${service.label} ▾")}
                DropdownMenu(menu,{menu=false}){TtsService.entries.forEach{choice->
                    DropdownMenuItem(text={Text(choice.label)},onClick={menu=false;service=choice;notice=null},modifier=Modifier.testTag("tts-service-${choice.name}"))
                }}
            }
            if(service!=TtsService.EDGE){
                Text(if(hasKey)"密钥已保存" else "填写该服务的 API Key",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("tts-key-status"))
                OutlinedTextField(keyDraft,{keyDraft=it.take(4096)},label={Text("API Key")},placeholder={if(hasKey)Text("留空保留已保存密钥")},
                    singleLine=true,visualTransformation=PasswordVisualTransformation(),enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("tts-api-key"))
                if(service==TtsService.QWEN)Box {
                    TextButton(enabled=enabled,onClick={regionMenu=true},modifier=Modifier.testTag("tts-qwen-region")){Text("密钥地域：${region.label} ▾")}
                    DropdownMenu(regionMenu,{regionMenu=false}){QwenTtsRegion.entries.forEach{choice->
                        DropdownMenuItem(text={Text(choice.label)},onClick={region=choice;regionMenu=false},modifier=Modifier.testTag("tts-region-${choice.name}"))
                    }}
                }
                Text("回复文字将发送给该语音服务，费用按服务账户计收。",style=MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                MessageActionButton(enabled=enabled && keyReady && (service==TtsService.EDGE || hasKey || keyDraft.isNotBlank()),onClick={scope.launch{
                    saving=true;notice=null
                    try{container.ttsServiceSettings.save(service,region,keyDraft);keyDraft="";refresh++;notice="已保存"}
                    catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "保存失败，请重试"}finally{saving=false}
                }},modifier=Modifier.testTag("tts-save")){Text("保存")}
                MessageActionButton(enabled=previewBusy || enabled && service==config.ttsService && region==config.qwenTtsRegion && keyDraft.isEmpty() && (service==TtsService.EDGE || hasKey),onClick={
                    if(previewBusy)stop()else {
                        ownsPreview=true;previewJob=scope.launch{
                            loading=true;notice=null
                            try {
                                val role=config.selectedCompanion()
                                val wav=container.ttsAdapter.synthesizeCachedWav("Hi, I'm ${role.displayName}. Take your time. I'd love to hear about your day.",role.voiceId,config.conversationSpeechSpeed())
                                ensureActive();container.voiceCoordinator.playLocalAudio(wav.path)
                            }catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "试听失败，请重试";ownsPreview=false}finally{loading=false}
                        }
                    }
                },modifier=Modifier.testTag("tts-preview")){Text(if(previewBusy)"停止试听" else "试听")}
                if(service!=TtsService.EDGE && hasKey)MessageActionButton(enabled=enabled,onClick={remove=true},modifier=Modifier.testTag("tts-key-remove")){Text("删除密钥")}
            }
            if(saving || loading)LinearProgressIndicator(Modifier.fillMaxWidth())
            notice?.let{Text(it,style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("tts-notice"))}
        }
    }
    if(remove)AlertDialog(onDismissRequest={remove=false},title={Text("删除 ${service.label} 密钥？")},
        text={Text("若正在使用该服务，将切回 Edge TTS。")},confirmButton={MessageActionButton(enabled=!saving,onClick={scope.launch{
            saving=true;try{container.ttsServiceSettings.removeKey(service);remove=false;keyDraft="";refresh++;notice="密钥已删除"}
            catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "删除失败";remove=false}finally{saving=false}
        }},modifier=Modifier.testTag("tts-key-remove-confirm")){Text("删除")}},
        dismissButton={MessageActionButton(enabled=!saving,onClick={remove=false}){Text("取消")}})
}
