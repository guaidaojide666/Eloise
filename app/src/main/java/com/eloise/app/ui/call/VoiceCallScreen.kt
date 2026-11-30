package com.eloise.app.ui.call

import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassButton as OutlinedButton
import com.eloise.app.ui.theme.GlassIconButton as FilledIconButton
import com.eloise.app.ui.theme.GlassIconButton as FilledTonalIconButton
import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.call.*
import com.eloise.app.core.model.AccentStandard
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.*
import com.eloise.app.ui.scene.SceneBackdrop
import com.eloise.app.ui.chat.PronunciationFeedback
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

private fun duration(ms: Long): String { val seconds=ms.coerceAtLeast(0)/1000; return "%02d:%02d".format(Locale.ROOT,seconds/60,seconds%60) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceCallScreen(container: EloiseAppContainer, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    val call by container.phoneCalls.state.collectAsState()
    val realtime by container.callRealtime.state.collectAsState()
    val routes by container.callRoutes.state.collectAsState()
    val proximity by container.callProximity.state.collectAsState()
    val detection by container.callRealtime.detection.collectAsState()
    val config by container.liveConfig.collectAsState()
    val reportStore=container.callReports
    val backupStore=container.callBackups
    val reports by reportStore.reports.collectAsState()
    val speaking by container.voicePlayer.isSpeaking.collectAsState()
    val playing by container.voicePlayer.isBusy.collectAsState()
    val amplitude by container.voicePlayer.speakingAmplitude.collectAsState()
    val recording by container.wavRecorder.isRecording.collectAsState()
    val mic by container.wavRecorder.micAmplitude.collectAsState()
    var selected by rememberSaveable { mutableStateOf(call.reportId) }
    var confirmEnd by remember { mutableStateOf(false) }
    var chooseRoute by remember { mutableStateOf(false) }
    var pendingRoute by rememberSaveable { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    var reviewJob by remember { mutableStateOf<Job?>(null) }
    var loading by remember { mutableStateOf(false) }
    var scoring by remember { mutableStateOf<String?>(null) }
    var replayingId by remember { mutableStateOf<String?>(null) }
    var archiveBusy by remember { mutableStateOf(false) }
    var patienceSettings by rememberSaveable { mutableStateOf(false) }
    var wordPractice by remember{mutableStateOf<com.eloise.app.core.learning.WordPracticeTarget?>(null)}
    wordPractice?.let{target->com.eloise.app.ui.chat.WordPracticeDialog(container,target,phone=true){wordPractice=null}}
    val callSession by container.callConversation.uiState.collectAsState()
    if(patienceSettings && call.active && !call.ending)com.eloise.app.ui.chat.TurnPatienceDialog(
        callSession.practiceSettings.turnPatience,onDismiss={patienceSettings=false},onApply={
            container.callConversation.updatePracticeSettings(callSession.practiceSettings.copy(turnPatience=it));patienceSettings=false
        })
    LaunchedEffect(call.active){if(!call.active)patienceSettings=false}
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) { selected = null; container.phoneCalls.start() } else notice = "需要麦克风权限才能开始语音通话。"
    }
    val bluetoothPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) container.callRoutes.select(pendingRoute) else notice = "未获得蓝牙权限，可选择听筒或扬声器。"
    }
    fun start() {
        notice = null; reviewJob?.cancel(); container.voicePlayer.interruptAsync()
        if(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) {
            selected = null; container.phoneCalls.start()
        } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun close() { if(call.active) confirmEnd = true else onDismiss() }
    LaunchedEffect(call.reportId) { if(call.reportId != null) selected = call.reportId }
    LaunchedEffect(Unit) { keyboard?.hide(); focus.clearFocus(); reportStore.refresh() }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if(event==Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations!=true) {
            container.phoneCalls.hangUp("应用进入后台"); container.voicePlayer.interruptAsync(); reviewJob?.cancel()
        } }
        lifecycle.lifecycle.addObserver(observer)
        onDispose {
            lifecycle.lifecycle.removeObserver(observer)
            if(activity?.isChangingConfigurations!=true) { container.phoneCalls.hangUp("离开通话界面"); container.voicePlayer.interruptAsync() }
            reviewJob?.cancel()
        }
    }
    DisposableEffect(call.active, activity) {
        val previous = activity?.volumeControlStream
        if(call.active) { activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); activity?.volumeControlStream = AudioManager.STREAM_VOICE_CALL }
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); previous?.let { activity?.volumeControlStream = it } }
    }
    val dark=MaterialTheme.colorScheme.background.luminance()<.5f
    DisposableEffect(activity,dark) {
        val bars=activity?.window?.let{WindowCompat.getInsetsController(it,it.decorView)}
        val lightStatus=bars?.isAppearanceLightStatusBars
        val lightNavigation=bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars=!dark;bars?.isAppearanceLightNavigationBars=!dark
        onDispose {
            lightStatus?.let{bars?.isAppearanceLightStatusBars=it}
            lightNavigation?.let{bars?.isAppearanceLightNavigationBars=it}
        }
    }
    BackHandler { close() }
    val accent = MaterialTheme.colorScheme.primary
    com.eloise.app.ui.scene.GlassScene(config.selectedCompanion(),config.photoBackgroundEnabled) {
        Scaffold(containerColor=Color.Transparent, topBar={TopAppBar(
            colors=TopAppBarDefaults.topAppBarColors(containerColor=Color.Transparent), title={Text(if(call.active)"语音通话" else "${config.selectedCompanion().displayName} · 语音练习")},
            navigationIcon={TextButton(enabled=!call.ending && !archiveBusy,onClick={close()}){Text(if(call.active)"返回" else "关闭")}},
            actions={CallBackupControls(backupStore,!call.active && !call.ending && !loading && scoring==null && !container.phoneCalls.hasUnsavedReport,reports.isNotEmpty(),
                onBusy={archiveBusy=it},settingsEnabled=call.active && !call.ending,onSettings={patienceSettings=true})})}) { insets ->
            Box(Modifier.fillMaxSize()) {
            if(call.active) {
                val haloScale by animateFloatAsState(1f+when {speaking->amplitude*.15f;recording->mic*.10f;else->0f},label="call-audio-halo")
                Column(Modifier.fillMaxSize().padding(insets)
                    .verticalScroll(rememberScrollState()).padding(24.dp).testTag("phone-active"),
                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(20.dp)) {
                    Text(config.selectedCompanion().displayName,fontFamily=FontFamily.Serif,fontSize=40.sp,lineHeight=48.sp)
                    Text(duration(call.elapsedMs),style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("phone-duration"))
                    Spacer(Modifier.height(160.dp))
                    Box(Modifier.size(72.dp),contentAlignment=Alignment.Center) {
                        Box(Modifier.matchParentSize().scale(haloScale).background(accent.copy(alpha=.08f),CircleShape))
                        Icon(if(speaking) Icons.Default.VolumeUp else if(realtime.muted) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription=null,tint=accent,modifier=Modifier.size(30.dp))
                    }
                    Text(when { call.ending->"正在结束通话…";call.connecting->"正在连接…";speaking->"${config.selectedCompanion().displayName} 正在说话";realtime.muted->"麦克风已关闭";recording->"正在听你说";else->"正在准备回复" },
                        style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("phone-status"))
                    if(proximity.armed)Text("贴耳时自动熄屏",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("phone-proximity-armed"))
                    proximity.notice?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
                    detection.fallbackReason?.let { Text(it,style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("phone-vad-fallback")) }
                    routes.notice?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                        Column(horizontalAlignment=Alignment.CenterHorizontally) {
                            FilledTonalIconButton(onClick={container.phoneCalls.setMuted(!realtime.muted)},enabled=!call.ending,
                                modifier=Modifier.size(64.dp).testTag("phone-mute")) { Icon(if(realtime.muted)Icons.Default.MicOff else Icons.Default.Mic,contentDescription=if(realtime.muted)"开启麦克风" else "关闭麦克风") }
                            Text(if(realtime.muted)"已静音" else "麦克风")
                        }
                        Column(horizontalAlignment=Alignment.CenterHorizontally) {
                            FilledTonalIconButton(onClick={chooseRoute=true},enabled=!call.ending,modifier=Modifier.size(64.dp).testTag("phone-route")) {
                                Icon(Icons.Default.VolumeUp,contentDescription="切换音频输出") }
                            Text(routes.label)
                        }
                        Column(horizontalAlignment=Alignment.CenterHorizontally) {
                            FilledIconButton(onClick={container.phoneCalls.hangUp()},enabled=!call.ending,
                                colors=IconButtonDefaults.filledIconButtonColors(containerColor=Color(0xFFC65F58),contentColor=Color.White),
                                modifier=Modifier.size(64.dp).testTag("phone-hangup")) { Icon(Icons.Default.CallEnd,contentDescription="挂断") }
                            Text("挂断")
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(horizontal=24.dp),
                    verticalArrangement=Arrangement.spacedBy(18.dp)) {
                    call.error?.let { Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("phone-error")) }
                    notice?.let { Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("phone-notice")) }
                    if(container.phoneCalls.hasUnsavedReport)Button(onClick={container.phoneCalls.retrySave()}){Text("重试保存通话记录")}
                    Button(onClick={start()},enabled=!archiveBusy && !container.phoneCalls.hasUnsavedReport,modifier=Modifier.fillMaxWidth().height(54.dp).testTag("phone-start")) {
                        Icon(Icons.Default.Call,contentDescription=null);Spacer(Modifier.width(10.dp));Text("开始语音通话")
                    }
                    val report = reports.firstOrNull { it.id==selected }
                    if(report==null) {
                        Spacer(Modifier.height(200.dp))
                    } else {
                        Text("通话记录",style=MaterialTheme.typography.headlineSmall,modifier=Modifier.testTag("phone-report"))
                        Text("${duration(report.durationMs)} · ${report.spokenTurns} 次开口 · ${report.reason}")
                        if(report.lines.isEmpty())Text("这次通话没有已识别的发言。")
                        else {
                            OutlinedButton(enabled=scoring==null,onClick={
                                if(loading) {reviewJob?.cancel();return@OutlinedButton}
                                reviewJob=scope.launch {
                                    loading=true;notice=null
                                    try { val recap=container.callRecap.generate(report);reportStore.update(report.id){it.copy(recap=recap)} }
                                    catch(c:CancellationException){if(c is TimeoutCancellationException)notice="复盘生成超时，请重试。" else throw c}
                                    catch(e:Exception){notice="复盘暂未生成，请检查连接后重试。原文和原声已保留。"}
                                    finally{loading=false}
                                }
                            },modifier=Modifier.testTag("phone-recap")){Text(if(loading)"取消生成" else if(report.recap==null)"生成双语复盘" else "重新生成双语复盘")}
                            Text("AI 复盘供练习参考；最多翻译最近 40 条、共 16000 字符以内的对话。",style=MaterialTheme.typography.bodySmall)
                            report.recap?.let { recap ->
                                Card { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Text(recap.summaryZh,modifier=Modifier.testTag("phone-summary"));Text("下次可以练习",style=MaterialTheme.typography.labelLarge)
                                    Text(recap.practiceEn);Text(recap.practiceZh)
                                } }
                            }
                            report.lines.forEach { line ->
                                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                    Text(if(line.role==ChatRole.USER)"你" else if(line.interrupted)"对方 · 回复未完成" else "对方",style=MaterialTheme.typography.labelLarge)
                                    Text(line.text,modifier=Modifier.testTag("phone-line-${line.id}"))
                                    if(line.audioUnavailable)Text("原声未包含在备份中",style=MaterialTheme.typography.bodySmall)
                                    report.recap?.translations?.firstOrNull{it.id==line.id}?.let { Text(it.chinese,color=accent) }
                                    if(line.role==ChatRole.USER && line.audioPath!=null) {
                                        TextButton(enabled=!loading && scoring==null,onClick={
                                            if(replayingId==line.id && playing) {
                                                reviewJob?.cancel();container.voicePlayer.interruptAsync();replayingId=null;return@TextButton
                                            }
                                            reviewJob?.cancel();reviewJob=scope.launch {
                                                try {
                                                    val wav=File(line.audioPath)
                                                    require(wav.canonicalPath.startsWith(context.filesDir.canonicalPath+File.separator) && wav.isFile)
                                                    replayingId=line.id;container.callConversation.playLocalAudio(wav.path)
                                                }catch(c:CancellationException){throw c}catch(e:Exception){notice="原声文件不可用。"}
                                            }
                                        }) { Text(if(replayingId==line.id && playing)"停止原声" else "播放原声") }
                                        val result = line.pronunciation ?: line.scoreUnavailable?.let{PronunciationAssessmentResult.Unavailable(it)}
                                        PronunciationFeedback(ConversationBubble(line.id,line.role,line.text,pronunciation=result,
                                            localUserAudioPath=line.audioPath,pronunciationReference=line.scoreReference,isAssessingPronunciation=scoring==line.id),
                                            onPractice=if(!call.active && !call.ending && !loading && scoring==null && !playing && !archiveBusy)({wordPractice=it}) else null) { reference ->
                                            if(scoring==null && !loading)reviewJob=scope.launch {
                                                scoring=line.id;notice=null
                                                try {
                                                    val wav=File(line.audioPath)
                                                    require(wav.canonicalPath.startsWith(context.filesDir.canonicalPath+File.separator) && wav.isFile)
                                                    val scored=container.pronunciationEvaluator.evaluate(wav,reference,AccentStandard.US)
                                                    reportStore.update(report.id) { it.copy(lines=it.lines.map{old->if(old.id==line.id)old.copy(
                                                        pronunciation=scored as? PronunciationAssessmentResult.Scored,scoreReference=reference,
                                                        scoreUnavailable=(scored as? PronunciationAssessmentResult.Unavailable)?.reason) else old}) }
                                                }catch(c:CancellationException){throw c}catch(e:Exception){notice="评分暂不可用，原声已保留。"}finally{scoring=null}
                                            }
                                        }
                                    }
                                } }
                            }
                        }
                        TextButton(onClick={deleteId=report.id},enabled=!loading && scoring==null){Text("删除这条记录")}
                    }
                    HorizontalDivider()
                    Text("往期通话",style=MaterialTheme.typography.titleLarge)
                    if(reports.isEmpty())Text("结束第一通电话后，记录会出现在这里。")
                    reports.forEach { old ->
                        OutlinedButton(onClick={reviewJob?.cancel();container.voicePlayer.interruptAsync();selected=old.id;notice=null},
                            enabled=scoring==null,modifier=Modifier.fillMaxWidth().testTag("phone-report-${old.id}")) {
                            Text("${SimpleDateFormat("MM-dd HH:mm",androidx.compose.ui.platform.LocalConfiguration.current.locales[0]).format(Date(old.startedAt))} · ${duration(old.durationMs)} · ${old.spokenTurns} 次开口")
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
        }
        if(confirmEnd)AlertDialog(onDismissRequest={confirmEnd=false},title={Text("结束本次通话？")},text={Text("挂断后可以查看本次记录和复盘。")},
            confirmButton={TextButton(onClick={confirmEnd=false;container.phoneCalls.hangUp()}){Text("挂断并查看记录")}},dismissButton={TextButton(onClick={confirmEnd=false}){Text("继续通话")}})
        if(chooseRoute)AlertDialog(onDismissRequest={chooseRoute=false},title={Text("音频输出")},text={Column {
            routes.routes.forEach { route -> TextButton(modifier=Modifier.testTag("phone-device-${route.type}"),onClick={
                chooseRoute=false
                val bluetooth=route.type==AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT>=31 && route.type==AudioDeviceInfo.TYPE_BLE_HEADSET)
                if(Build.VERSION.SDK_INT>=31 && bluetooth && ContextCompat.checkSelfPermission(context,Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED) {
                    pendingRoute=route.id;bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }else container.callRoutes.select(route.id)
            }){Text(route.label+if(route.id==routes.currentId)" · 当前" else "")} }
            if(routes.routes.isEmpty())Text("设备暂未提供可切换的输出。")
        }},confirmButton={TextButton(onClick={chooseRoute=false}){Text("关闭")}})
        deleteId?.let { id -> AlertDialog(onDismissRequest={deleteId=null},title={Text("删除这条通话记录？")},text={Text("删除文字与复盘；学习数据和原始录音保留。")},
            confirmButton={TextButton(onClick={deleteId=null;scope.launch{
                try { reportStore.delete(id);if(selected==id)selected=null }
                catch(c:CancellationException){throw c}catch(e:Exception){notice="删除未完成，请重试。"}
            }}){Text("删除")}},dismissButton={TextButton(onClick={deleteId=null}){Text("取消")}}) }
    }
}
