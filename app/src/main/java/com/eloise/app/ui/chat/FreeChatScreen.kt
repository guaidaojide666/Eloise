package com.eloise.app.ui.chat

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoiseAware
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.ChatRole
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import com.eloise.app.ui.learning.MemoryManager
import androidx.compose.ui.text.font.FontFamily

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.eloise.app.ui.theme.GlassPanel
import com.eloise.app.ui.theme.glassMaterial
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreeChatScreen(
    container: EloiseAppContainer,
    modifier: Modifier = Modifier,
    title: String = "自由聊天",
    lessonMode: Boolean = false,
    inputEnabled: Boolean = true,
    header: @Composable () -> Unit = {},
    highlights: (String) -> List<IntRange> = { emptyList() },
    onCalibrate: (() -> Unit)? = null,
    onBackgroundVoice: (() -> Unit)? = null,
    immersive: Boolean = false,
    onToggleImmersive: (() -> Unit)? = null,
    additionalMenuItems: @Composable (()->Unit)->Unit = {}
) {
    val context = LocalContext.current
    val windowWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val sidePadding = if(windowWidth < 360.dp) 16.dp else 20.dp
    val scope = rememberCoroutineScope()
    val textFocus = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val session by container.voiceCoordinator.uiState.collectAsState()
    val uiSessionKey = "${session.sessionId}:${session.historyRevision}"
    val config by container.liveConfig.collectAsState()
    val speaking by container.voicePlayer.isSpeaking.collectAsState()
    val playbackBusy by container.voicePlayer.isBusy.collectAsState()
    val recording by container.wavRecorder.isRecording.collectAsState()
    val realtime by container.realtimeChat.state.collectAsState()
    val detection by container.realtimeChat.detection.collectAsState()
    val telemetry by container.telemetryTracker.recentTurns.collectAsState()
    var realtimeMode by rememberSaveable { mutableStateOf(false) }
    var textMode by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable(uiSessionKey) { mutableStateOf("") }
    var expandedMessage by remember(uiSessionKey){mutableStateOf<String?>(null)}
    var correctionId by rememberSaveable(uiSessionKey){mutableStateOf<String?>(null)}
    var menu by remember { mutableStateOf(false) }
    var preferences by remember { mutableStateOf(false) }
    var confirmNew by remember { mutableStateOf(false) }
    var sessionSettings by rememberSaveable(uiSessionKey) { mutableStateOf(false) }
    var memory by remember { mutableStateOf(false) }
    var longContext by rememberSaveable(uiSessionKey){mutableStateOf(false)}
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    var practiceTools by remember { mutableStateOf(false) }
    var practice by remember { mutableStateOf<PracticeDialogMode?>(null) }
    var wordPractice by remember { mutableStateOf<com.eloise.app.core.learning.WordPracticeTarget?>(null) }
    var meaningTarget by remember(uiSessionKey,lessonMode){mutableStateOf<com.eloise.app.core.learning.MessageMeaningTarget?>(null)}
    var permissionMessage by remember { mutableStateOf<String?>(null) }
    var recap by remember(uiSessionKey){mutableStateOf<com.eloise.app.core.learning.ChatRecap?>(null)}
    var manualPressJob by remember { mutableStateOf<Job?>(null) }
    val call by container.phoneCalls.state.collectAsState()
    val backupEnabled = !lessonMode && !session.isRestoring && !session.isUpdatingHistory && !session.contextBusy && !recording && !realtime.active &&
        !playbackBusy && !call.active && session.activeStatusText==null && session.bubbles.none{it.isStreaming || it.isAssessingPronunciation}
    val backup=rememberChatBackupActions(container.chatBackups,container.voiceCoordinator,backupEnabled)
    val history=rememberChatHistoryActions(container.chatHistory,container.historyBackups,container.voiceCoordinator,backupEnabled && !backup.busy,
        !session.restorationFailed && session.bubbles.any{it.text.isNotBlank()},container.sessionOverviews,config.selectedCompanion(),config.photoBackgroundEnabled)
    val canInput = inputEnabled && session.pendingVoice==null && !session.isRestoring && !session.restorationFailed && !session.isUpdatingHistory && !backup.busy && !history.busy
    LaunchedEffect(immersive) {
        if(immersive) {
            longContext=false
            recap=null
            meaningTarget=null
            focus.clearFocus(); keyboard?.hide(); menu=false
            withContext(NonCancellable) {
                container.realtimeChat.stopAndJoin()
                manualPressJob?.cancelAndJoin()
                container.voiceCoordinator.interruptActiveTurn("background_view")
                container.wavRecorder.cancelRecording()
            }
        }
    }
    LaunchedEffect(textMode,immersive) {
        if(textMode && !immersive) { textFocus.requestFocus(); keyboard?.show() }
        else { focus.clearFocus(); keyboard?.hide() }
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(uiSessionKey) { container.coaching.setSession(uiSessionKey) }
    LaunchedEffect(uiSessionKey){container.messageMeanings.setSession(uiSessionKey)}
    LaunchedEffect(call.active,call.ending){if(call.active || call.ending)meaningTarget=null}
    LaunchedEffect(call.active,call.ending){if(call.active || call.ending)recap=null}
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if(event==Lifecycle.Event.ON_STOP) {
            container.voiceCoordinator.cancelContextSummary()
            container.realtimeChat.stop(); manualPressJob?.cancel()
            container.appScope.launch {
                if((context as? android.app.Activity)?.isChangingConfigurations!=true)container.voiceCoordinator.discardVoiceDraft()
                container.voiceCoordinator.flushSession()
            }
        } }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); container.realtimeChat.stop(); manualPressJob?.cancel();container.voiceCoordinator.cancelContextSummary() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted && realtimeMode && !immersive) container.realtimeChat.start()
        permissionMessage = if(!granted) "需要麦克风权限才能发送语音。" else if(!realtimeMode) "请再次按住说话。" else null
    }
    val messages = session.bubbles.filter { it.text.isNotBlank() || it.isStreaming }
    val lastReply = session.bubbles.lastOrNull()?.takeIf { it.role == ChatRole.ASSISTANT }
    val canInterruptReply = lastReply != null && (lastReply.isStreaming || playbackBusy)
    val showInterrupt = if (realtime.active) canInterruptReply && !recording else playbackBusy || session.activeStatusText != null
    fun openPractice(mode: PracticeDialogMode) {
        menu=false; realtimeMode=false
        scope.launch { container.realtimeChat.stopAndJoin(); container.voiceCoordinator.interruptActiveTurn("practice_opened"); practice=mode }
    }
    Column(modifier.fillMaxSize().testTag("scene-home")) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start=sidePadding+4.dp,end=16.dp,top=8.dp,bottom=8.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if(lessonMode) title else config.selectedCompanion().displayName,
                    modifier=if(!lessonMode && onToggleImmersive!=null) Modifier.testTag("chat-character-name")
                        .clickable(role=androidx.compose.ui.semantics.Role.Button,
                            onClickLabel=if(immersive) "显示聊天界面" else "隐藏聊天界面",onClick=onToggleImmersive) else Modifier,
                    fontFamily=FontFamily.Serif,fontSize=30.sp,lineHeight=38.sp,letterSpacing=(-.8).sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                val status = when {
                    recording -> "正在听"
                    speaking -> "正在说话"
                    session.activeStatusText!=null -> session.activeStatusText
                    realtime.active -> realtime.status
                    !lessonMode && session.practiceSettings.teachingMode -> "教学模式"
                    else -> null
                }
                if(!immersive) status?.let { Text(it,style=MaterialTheme.typography.labelSmall) }
            }
            if(!immersive) {
            if (showInterrupt) {
                IconButton(onClick={
                    scope.launch {
                        if (realtime.active) {
                            lastReply?.let { container.voiceCoordinator.interruptReply(it.id) }
                        } else container.voiceCoordinator.interruptActiveTurn("manual_stop")
                    }
                },modifier=Modifier.testTag("chat-interrupt")) {
                    Icon(Icons.Default.Stop,contentDescription=if(realtime.active) "打断回复，继续收音" else "打断")
                }
            }
            if(!lessonMode) {
                ChatModeButton("chat-noise-toggle","降噪模式",Icons.Default.NoiseAware,config.noiseReductionEnabled,
                    enabled=canInput && !recording && !realtime.active && !call.active,
                    description="在手机本地压低环境噪声。设置可录入声音、开启“只听我”，并选用实验性重叠人声提取。无法确认时忽略录音，复杂环境仍可能误判。"){
                    scope.launch{container.settingsStore.update{it.copy(noiseReductionEnabled=!it.noiseReductionEnabled)}}
                }
                ChatModeButton("chat-teaching-toggle","教学模式",Icons.AutoMirrored.Filled.MenuBook,session.practiceSettings.teachingMode,
                    enabled=canInput && !session.isLessonSession && !call.active,
                    description="先弄清你想表达什么，再通过简单问答教你自然、准确的说法和用词。开启后以表达教学为主，暂时不继续顺着话题闲聊。"){
                    container.voiceCoordinator.updatePracticeSettings(session.practiceSettings.copy(teachingMode=!session.practiceSettings.teachingMode))
                }
                Spacer(Modifier.size(4.dp))
            }
            GlassPanel(Modifier.size(44.dp),radius=22) {
                Box {
                    IconButton(onClick={menu=true}) { Icon(Icons.Default.MoreVert,contentDescription="聊天选项") }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false},containerColor=Color.Transparent,
                        tonalElevation=0.dp,shadowElevation=0.dp,shape=RoundedCornerShape(24.dp),
                        modifier=Modifier.glassMaterial(24,MaterialTheme.colorScheme.surface.copy(alpha=.32f))) {
                        if(!lessonMode) DropdownMenuItem(text={Text(if(realtimeMode) "切换为按住说话" else "切换为实时聊天")},onClick={
                            menu=false; permissionMessage=null; container.realtimeChat.stop(); realtimeMode=!realtimeMode; textMode=false
                        },modifier=Modifier.testTag("chat-mode"))
                        additionalMenuItems{menu=false}
                        DropdownMenuItem(text={Text("会话设置")},onClick={menu=false;sessionSettings=true},enabled=!backup.busy)
                        DropdownMenuItem(text={Text("交流偏好")},onClick={menu=false;preferences=true})
                        DropdownMenuItem(text={Text("练习工具")},onClick={menu=false;practiceTools=true},enabled=canInput && !recording)
                        if(!lessonMode && onBackgroundVoice!=null) DropdownMenuItem(text={Text("角色")},onClick={menu=false;onBackgroundVoice()},modifier=Modifier.testTag("open-background-voice"))
                        if(!lessonMode) DropdownMenuItem(text={Column {
                            Text("长期记忆")
                            if(session.memoryCount>0) Text("本轮参考记忆 ${session.memoryCount} 条",style=MaterialTheme.typography.labelSmall)
                        }},onClick={menu=false;container.realtimeChat.stop();memory=true})
                        if(!lessonMode) DropdownMenuItem(text={Text("长聊天上下文")},onClick={menu=false;longContext=true},
                            enabled=!session.isRestoring && !session.isUpdatingHistory,modifier=Modifier.testTag("open-long-context"))
                        if(!lessonMode) DropdownMenuItem(text={Text("会话管理")},onClick={menu=false;history.open()},enabled=backupEnabled && !backup.busy && !history.busy)
                        if(!lessonMode) DropdownMenuItem(text={Text("本次聊天回顾")},onClick={menu=false;recap=com.eloise.app.core.learning.ChatRecap.capture(session.bubbles)},enabled=backupEnabled && !backup.busy && !history.busy && !session.restorationFailed,modifier=Modifier.testTag("open-chat-recap"))
                        if(!lessonMode) DropdownMenuItem(text={Text("导出聊天备份")},onClick={menu=false;backup.export()},enabled=backupEnabled && !backup.busy && !history.busy && !session.restorationFailed && messages.any{it.text.isNotBlank()})
                        if(!lessonMode) DropdownMenuItem(text={Text("导入聊天备份")},onClick={menu=false;backup.import()},enabled=backupEnabled && !backup.busy && !history.busy)
                        if(!lessonMode) DropdownMenuItem(text={Text("开始新对话")},onClick={menu=false;confirmNew=true},enabled=!recording && !realtime.active && !backup.busy && !history.busy && !session.isUpdatingHistory)
                        DropdownMenuItem(text={Text(if(diagnostics) "隐藏语音诊断" else "语音诊断")},onClick={menu=false;diagnostics=!diagnostics})
                    }
                }
            }
            }
        }
        if(!immersive) {
        header()
        if(diagnostics) telemetry.firstOrNull()?.let { t ->
            Text("ASR ${t.asrLatencyMs ?: "-"}ms · 首字 ${t.llmFirstTokenMs ?: "-"}ms · 播放提交 ${t.endToEndFirstVoiceMs ?: "-"}ms\n语音首包 ${t.ttsNetworkFirstAudioMs ?: "-"}ms · 首 PCM ${t.ttsFirstPcmMs ?: "-"}ms\n建连等待 ${t.ttsConnectionWaitMs ?: "-"}ms · 提交后首包 ${t.ttsSubmittedFirstAudioMs ?: "-"}ms",
                modifier=Modifier.padding(horizontal=24.dp,vertical=8.dp),style=MaterialTheme.typography.labelSmall,
                color=com.eloise.app.ui.theme.feedbackColor(com.eloise.app.ui.theme.FeedbackTone.INFO))
        }
        val banner = realtime.error ?: session.errorBanner ?: permissionMessage ?: session.memoryNotice ?: if(realtime.active) detection.fallbackReason else null
        if(!banner.isNullOrBlank()) GlassPanel(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=6.dp),radius=18) {
            Text(banner,Modifier.padding(14.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
        }
        session.inputNotice?.let{notice->Text(notice,Modifier.padding(horizontal=24.dp,vertical=6.dp),style=MaterialTheme.typography.bodySmall,
            color=MaterialTheme.colorScheme.onSurfaceVariant)}
        }
        ChatTimeline(uiSessionKey,messages,modifier=Modifier.weight(1f).fillMaxWidth(),visible=!immersive,actionsExpanded=expandedMessage!=null) { bubble ->
                ChatBubbleItem(bubble,container.voiceCoordinator::replayUserRecording,
                    { container.voiceCoordinator.requestPronunciation(bubble.id,it) },
                    { LearningMessageActions(container,bubble,session.sessionId) },session.practiceSettings.listeningMode,highlights,
                    speakerName=if(bubble.role==ChatRole.USER)"你" else config.selectedCompanion().displayName,
                    actions=expandedMessage==bubble.id,onActionsChange={expandedMessage=if(it)bubble.id else null},
                    strongerGlass=config.selectedCompanion().id=="ursula" || !config.selectedCompanion().builtIn,
                    onMeaning=if(!lessonMode && !session.isRestoring && !session.isUpdatingHistory && !call.active && !call.ending)({
                        meaningTarget=runCatching{com.eloise.app.core.learning.MessageMeaningTarget.capture(session.bubbles,bubble.id)}.getOrNull()
                    }) else null,
                    onPracticeWord=if(canInput && !recording && !realtime.active && !call.active && !playbackBusy &&
                        session.activeStatusText==null && session.bubbles.none{it.isStreaming || it.isAssessingPronunciation})({wordPractice=it}) else null,
                    onCorrect=if(!lessonMode && canInput && !recording && !realtime.active && !call.active && !playbackBusy &&
                        session.activeStatusText==null && session.bubbles.none{it.isStreaming || it.isAssessingPronunciation} &&
                        bubble.role==ChatRole.USER && bubble.speechTranscript?.correctionOf==null &&
                        (bubble.localUserAudioPath!=null || bubble.audioUnavailable || bubble.speechTranscript!=null))({correctionId=bubble.id})else null)
        }
        if(!immersive) {
        GlassPanel(Modifier.fillMaxWidth().padding(horizontal=sidePadding,vertical=8.dp).testTag("glass-composer"),radius=30,
            tint=MaterialTheme.colorScheme.surface.copy(alpha=.12f)) {
            Row(Modifier.fillMaxWidth().heightIn(min=60.dp).padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
                IconButton(enabled=!recording && !realtime.active,onClick={textMode=!textMode},modifier=Modifier.size(48.dp)) {
                    Icon(if(textMode) Icons.Outlined.Mic else Icons.Outlined.Keyboard,contentDescription=if(textMode) "语音输入" else "文字输入",modifier=Modifier.size(22.dp))
                }
                if(textMode) {
                    BasicTextField(value=text,onValueChange={text=it},enabled=canInput && !realtime.active,
                        textStyle=MaterialTheme.typography.bodyLarge.copy(color=MaterialTheme.colorScheme.onSurface),
                        modifier=Modifier.weight(1f).padding(vertical=18.dp).testTag("chat-text").focusRequester(textFocus),maxLines=4,
                        decorationBox={ inner -> Box { if(text.isEmpty()) Text("发消息…",color=MaterialTheme.colorScheme.onSurfaceVariant); inner() } })
                    IconButton(enabled=canInput && text.isNotBlank() && !realtime.active,onClick={
                        val input=text;text="";container.voiceCoordinator.submitTextTurn(input)
                    }) { Icon(Icons.AutoMirrored.Filled.Send,contentDescription="发送",modifier=Modifier.size(21.dp)) }
                } else if(realtimeMode && !lessonMode) {
                    TextButton(enabled=canInput,onClick={
                        permissionMessage=null
                        if(realtime.active) container.realtimeChat.stop() else if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) container.realtimeChat.start()
                        else permission.launch(Manifest.permission.RECORD_AUDIO)
                    },modifier=Modifier.weight(1f).height(60.dp).testTag("chat-realtime")) {
                        Text(if(realtime.active) "结束实时聊天" else "开始实时聊天",color=MaterialTheme.colorScheme.onSurface)
                    }
                } else {
                    Box(Modifier.weight(1f).height(60.dp).testTag("chat-ptt").pointerInput(session.sessionId,canInput) {
                        detectTapGestures(onPress={
                            if(!canInput) return@detectTapGestures
                            if(ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
                                permission.launch(Manifest.permission.RECORD_AUDIO);return@detectTapGestures
                            }
                            permissionMessage=null
                            val pressJob=currentCoroutineContext().job;manualPressJob=pressJob
                            try {
                                container.voiceCoordinator.interruptActiveTurn("ptt_barge_in")
                                val started=container.wavRecorder.startRecording(session.sessionId,"utt_${UUID.randomUUID().toString().take(8)}")
                                started.exceptionOrNull()?.let { permissionMessage=it.message ?: "麦克风不可用";return@detectTapGestures }
                                if(tryAwaitRelease()) container.wavRecorder.stopRecording()
                                    .onSuccess { container.voiceCoordinator.submitRecordedTurn(it.wavFile) }.onFailure { permissionMessage=it.message }
                            } catch(c:CancellationException) { throw c }
                            finally {
                                withContext(NonCancellable) { container.wavRecorder.cancelRecording() }
                                if(manualPressJob===pressJob) manualPressJob=null
                            }
                        })
                    },contentAlignment=Alignment.Center) {
                        Text(if(session.isRestoring || session.isUpdatingHistory || backup.busy) "正在处理" else if(session.restorationFailed) "请开始新对话" else if(!inputEnabled) "正在结算" else if(recording) "松开发送" else if(!lessonMode && canInterruptReply) "按住插话" else "按住说话",style=MaterialTheme.typography.titleMedium)
                    }
                }
                if(!textMode) Icon(Icons.Outlined.Mic,contentDescription=null,modifier=Modifier.padding(horizontal=16.dp).size(21.dp))
            }
        }
        }
    }
    if(practiceTools) AlertDialog(onDismissRequest={practiceTools=false},title={Text("练习工具")},text={
        Column {
            TextButton(onClick={practiceTools=false;openPractice(PracticeDialogMode.HINT)}){Text("英文提示")}
            TextButton(onClick={practiceTools=false;openPractice(PracticeDialogMode.CHINESE)}){Text("中译英跟读")}
            if(!lessonMode && onCalibrate!=null)TextButton(onClick={practiceTools=false;onCalibrate()}){Text("练习难度向导")}
        }
    },confirmButton={TextButton(onClick={practiceTools=false}){Text("关闭")}})
    if(confirmNew) AlertDialog(onDismissRequest={confirmNew=false},title={Text("开始新对话？")},
        text={Text("已有聊天历史会保留。已删除的记录不会自动恢复。")},
        confirmButton={TextButton(onClick={confirmNew=false;permissionMessage=null;scope.launch{container.voiceCoordinator.startNewConversation()}}){Text("开始新对话")}},
        dismissButton={TextButton(onClick={confirmNew=false}){Text("取消")}})
    if(sessionSettings) SessionPracticeDialog(session.practiceSettings,{sessionSettings=false}) { container.voiceCoordinator.updatePracticeSettings(it);sessionSettings=false }
    if(!immersive && !lessonMode && !call.active && !call.ending){
        session.pendingVoice?.let{draft->SpeechTranscriptDialog(draft.id,"确认识别文字",draft.text,draft.recognizedText,
            "请按实际说出的英文修改，保留原声用于评分。",false,
            error=session.errorBanner,
            onCancel={scope.launch{container.voiceCoordinator.discardVoiceDraft(draft.id)}},
            onSend={container.voiceCoordinator.confirmVoiceDraft(draft.id,it)})}
        correctionId?.let{id->session.bubbles.firstOrNull{it.id==id}?.let{source->
            SpeechTranscriptDialog("$uiSessionKey:$id","纠正识别并重新回复",source.text,source.speechTranscript?.recognizedText ?: source.text,
                "保留原对话和原评分，追加文字修订并重新回复；不新增开口记录。",true,
                onCancel={correctionId=null},onSend={text->
                    container.voiceCoordinator.correctVoiceTranscript(session.sessionId,id,source.text,text);correctionId=null;expandedMessage=null
                })
        }}
    }
    if(preferences) AlertDialog(onDismissRequest={preferences=false},title={Text("交流偏好")},text={
        Column {
            val prefs=config.communicationPreferences
            listOf("禁止句尾反问" to prefs.noTrailingQuestions,"简短回复" to prefs.conciseReplies,"简单词汇" to prefs.simpleVocabulary).forEachIndexed { index,(label,checked) ->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(label,Modifier.weight(1f))
                    Switch(checked,{ value -> scope.launch { container.settingsStore.update { cur -> cur.copy(communicationPreferences=when(index) {
                        0->cur.communicationPreferences.copy(noTrailingQuestions=value)
                        1->cur.communicationPreferences.copy(conciseReplies=value)
                        else->cur.communicationPreferences.copy(simpleVocabulary=value)
                    }) } } })
                }
            }
        }
    },confirmButton={TextButton(onClick={preferences=false}){Text("完成")}})
    practice?.let { mode -> ConversationPracticeDialog(container,mode){practice=null} }
    if(memory) MemoryManager(container){memory=false}
    if(longContext && !immersive && !lessonMode && !call.active && !call.ending)LongChatContextDialog(container){longContext=false}
    recap?.takeIf{!immersive && !lessonMode && !call.active && !call.ending}?.let{ChatRecapDialog(it,container.recapAdvice){recap=null}}
    wordPractice?.let{target->WordPracticeDialog(container,target){wordPractice=null}}
    meaningTarget?.takeIf{!immersive && !lessonMode && !call.active && !call.ending &&
        runCatching{com.eloise.app.core.learning.MessageMeaningTarget.capture(session.bubbles,it.messageId)}.getOrNull()==it}?.let{target->
        MessageMeaningDialog(container.messageMeanings,uiSessionKey,target){meaningTarget=null}
    }
}

@Composable
private fun ChatBubbleItem(
    bubble: ConversationBubble,
    onReplayUserVoice: (String) -> Unit,
    onAssessPronunciation: (String) -> Unit,
    learningActions: @Composable () -> Unit,
    listeningMode: Boolean,
    highlights: (String) -> List<IntRange>,
    speakerName:String,
    actions:Boolean,onActionsChange:(Boolean)->Unit,
    strongerGlass: Boolean = false,
    onMeaning:(()->Unit)?=null,
    onPracticeWord:((com.eloise.app.core.learning.WordPracticeTarget)->Unit)?=null,
    onCorrect:(()->Unit)?=null
) {
    val isUser = bubble.role == ChatRole.USER
    var revealed by remember(bubble.id,listeningMode){mutableStateOf(false)}
    val hidden = !isUser && listeningMode && !revealed
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if(isUser) Spacer(Modifier.width(24.dp))
        GlassPanel(modifier=Modifier.weight(1f,fill=false).widthIn(max=310.dp).testTag("message-panel-${bubble.id}"),radius=22,
            tint=if(strongerGlass) MaterialTheme.colorScheme.surface.copy(alpha=.55f)
                else MaterialTheme.colorScheme.surface.copy(alpha=.34f)) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(speakerName,style=MaterialTheme.typography.labelMedium,
                    color=MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier=Modifier.fillMaxWidth().padding(bottom=6.dp).testTag("speaker-${bubble.id}"))
                bubble.speechTranscript?.let{transcript->
                    if(transcript.correctionOf!=null || transcript.recognizedText!=bubble.text)
                        Text(if(transcript.correctionOf!=null){if(bubble.audioUnavailable)"文字修订 · 原声不可用"else "文字修订 · 沿用原声"}else "已校对识别",style=MaterialTheme.typography.labelSmall,
                            modifier=Modifier.testTag("transcript-label-${bubble.id}"))
                }
                if(hidden) com.eloise.app.ui.theme.MessageActionButton(onClick={revealed=true},modifier=Modifier.testTag("hidden-subtitle-${bubble.id}")){Text("显示字幕")}
                else {
                Text(
                    text = androidx.compose.ui.text.buildAnnotatedString {
                        append(bubble.text.ifEmpty { if(bubble.isStreaming) "..." else "" })
                        highlights(bubble.text).forEach { range ->
                            if(range.first>=0 && range.last<length) addStyle(androidx.compose.ui.text.SpanStyle(
                                fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,
                                background=MaterialTheme.colorScheme.tertiaryContainer),range.first,range.last+1)
                        }
                    },
                    modifier = Modifier.testTag("chat-message-text-${bubble.id}"),
                    style = MaterialTheme.typography.bodyLarge.copy(lineBreak=if(bubble.text.length<=240)
                        androidx.compose.ui.text.style.LineBreak.Heading else androidx.compose.ui.text.style.LineBreak.Paragraph),
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (bubble.replyInterrupted) Text("回复未完成", style=MaterialTheme.typography.labelSmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                    IconButton(onClick={onActionsChange(!actions)},modifier=Modifier.size(32.dp).testTag("message-actions-${bubble.id}")) {
                        Icon(Icons.Outlined.MoreHoriz,contentDescription="消息操作",modifier=Modifier.size(18.dp))
                    }
                }
                if(actions) {
                Column(Modifier.testTag("message-actions-panel-${bubble.id}"),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(onCorrect!=null)com.eloise.app.ui.theme.MessageActionButton(onClick=onCorrect,modifier=Modifier.testTag("correct-transcript-${bubble.id}")){Text("纠正识别并重新回复")}
                bubble.speechTranscript?.takeIf{it.recognizedText!=bubble.text}?.let{Text("原始识别：${it.recognizedText}",style=MaterialTheme.typography.bodySmall)}
                if(bubble.audioUnavailable) Text("原声文件不可用",style=MaterialTheme.typography.labelSmall)
                if (bubble.localUserAudioPath != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    AssistChip(
                        onClick = { onReplayUserVoice(bubble.localUserAudioPath) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "回放我的原声",
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text("我的原声", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                bubble.phonemes?.let { phonemes ->
                    Text("最近 8 秒音素 · $phonemes", style = MaterialTheme.typography.bodySmall)
                }
                if (bubble.localUserAudioPath != null || bubble.pronunciation != null) {
                    PronunciationFeedback(bubble,onPractice=onPracticeWord,onAssess=onAssessPronunciation)
                }
                if(!bubble.isStreaming && bubble.text.isNotBlank()) learningActions()
                if(onMeaning!=null && !bubble.isStreaming && !bubble.replyInterrupted && com.eloise.app.core.learning.MessageMeaningTarget.eligible(bubble.text))
                    com.eloise.app.ui.theme.MessageActionButton(onClick=onMeaning,modifier=Modifier.testTag("meaning-${bubble.id}")){Text("中文释义")}
                if(!isUser && listeningMode) com.eloise.app.ui.theme.MessageActionButton(onClick={revealed=false}){Text("再次隐藏字幕")}
                if(bubble.assistedRead) Text("辅助朗读",style=MaterialTheme.typography.labelSmall)
                }
                }
                }
            }
        }
        if(!isUser) Spacer(Modifier.width(24.dp))
    }
}
