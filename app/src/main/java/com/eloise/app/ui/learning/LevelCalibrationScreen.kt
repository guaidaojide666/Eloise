package com.eloise.app.ui.learning

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import com.eloise.app.ui.theme.GlassSurface as Surface
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import kotlinx.coroutines.*

private val comfortLabels=listOf("未评价","有点难","能跟上","很轻松")
private val draftSaver=listSaver<CalibrationDraft,Int>(save={it.saved()},restore={CalibrationDraft.restore(it)})

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable
fun LevelCalibrationScreen(container:EloiseAppContainer,onDismiss:()->Unit) {
    val current by container.liveConfig.collectAsState()
    var draft by rememberSaveable(stateSaver=draftSaver){mutableStateOf(CalibrationDraft(activeLevel=current.spokenLevel.coerceIn(1,6)))}
    var saving by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    var sources by rememberSaveable{mutableStateOf(false)}
    var loading by remember{mutableStateOf(false)}
    var ownsPreview by remember{mutableStateOf(false)}
    var previewJob by remember{mutableStateOf<Job?>(null)}
    val playing by container.voicePlayer.isBusy.collectAsState()
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current
    val uri=LocalUriHandler.current
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val dark=MaterialTheme.colorScheme.background.luminance()<.5f
    val accent=MaterialTheme.colorScheme.primary
    fun stopPreview() {
        previewJob?.cancel();loading=false
        if(ownsPreview) {ownsPreview=false;container.appScope.launch{container.voiceCoordinator.interruptActiveTurn("calibration_preview_stopped")}}
    }
    fun listen() {
        if(loading || ownsPreview && playing){stopPreview();return}
        val sample=CalibrationSamples.at(draft.activeLevel)
        ownsPreview=true
        previewJob=scope.launch {
            loading=true;notice=null
            try {
                container.voiceCoordinator.interruptActiveTurn("calibration_preview")
                val connection=container.liveConfig.value.primaryDeepSeekConnection()
                val wav=withTimeout(45_000){container.ttsAdapter.synthesizeCachedWav(sample.english,container.liveConfig.value.selectedCompanion().voiceId)}
                ensureActive();container.voiceCoordinator.playLocalAudio(wav.path)
            }catch(t:TimeoutCancellationException){notice="试听加载超时，可以继续阅读或重试。";ownsPreview=false}
            catch(c:CancellationException){throw c}
            catch(e:Exception){notice="试听暂不可用，可以继续阅读例句并选择体感。";ownsPreview=false}
            finally{loading=false}
        }
    }
    LaunchedEffect(Unit){focus.clearFocus();keyboard?.hide();container.realtimeChat.stop();container.wavRecorder.cancelRecording()}
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)stopPreview()}
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer);stopPreview()}
    }
    val proposal=draft.proposal()
    val finalLevel=draft.overrideLevel.takeIf{it>0} ?: proposal.level
    BackHandler{if(!saving)onDismiss()}
        com.eloise.app.ui.scene.GlassScene(current.selectedCompanion(),current.photoBackgroundEnabled) {
            Box(Modifier.fillMaxSize()) {
                Scaffold(containerColor=Color.Transparent,topBar={TopAppBar(colors=TopAppBarDefaults.topAppBarColors(containerColor=Color.Transparent),
                    title={Text("练习难度")},navigationIcon={TextButton(enabled=!saving,onClick=onDismiss){Text("关闭")}},
                    actions={TextButton(onClick={sources=true}){Text("来源")}})},bottomBar={
                    Surface(color=MaterialTheme.colorScheme.surface.copy(alpha=.9f)) {
                        Column(Modifier.navigationBarsPadding().padding(horizontal=20.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            when(draft.step) {
                                0->Button(enabled=draft.background>=0,onClick={draft=draft.copy(step=1)},modifier=Modifier.fillMaxWidth().testTag("calibration-next")){Text("下一步：感受例句")}
                                1->{Text(if(proposal.ready)"已比较相邻档位 · 可以查看建议" else "至少评价两个相邻档位",style=MaterialTheme.typography.labelMedium)
                                    Button(enabled=proposal.ready,onClick={stopPreview();draft=draft.copy(step=2)},modifier=Modifier.fillMaxWidth().testTag("calibration-result")){Text("查看练习建议")}}
                                else->Button(enabled=!saving,onClick={scope.launch {
                                    saving=true;notice=null;stopPreview()
                                    try{container.settingsStore.setPracticeLevel(draft.selectedLevel());onDismiss()}
                                    catch(c:CancellationException){throw c}catch(e:Exception){notice="难度未能保存，请重试。"}finally{saving=false}
                                }},modifier=Modifier.fillMaxWidth().testTag("calibration-apply")){Text(if(saving)"正在保存…" else "应用 ${EnglishPracticeLevel.cefr(finalLevel)} 到全局")}
                            }
                            if(draft.step>0)TextButton(enabled=!saving,onClick={stopPreview();draft=draft.copy(step=draft.step-1)}){Text("上一步")}
                        }
                    }
                }){padding->
                    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
                        Text(if(draft.step==0)"01 / 02 · 你的英语经历" else "02 / 02 · 你的阅读体感",style=MaterialTheme.typography.labelLarge,color=accent)
                        Text(when(draft.step){0->"从舒服的英语开始";1->"读起来，是什么感觉？";else->"先用这一档聊聊"},fontFamily=FontFamily.Serif,fontWeight=FontWeight.Medium,fontSize=28.sp,lineHeight=36.sp)
                        notice?.let{Text(it,Modifier.testTag("calibration-notice"),style=MaterialTheme.typography.bodySmall)}
                        when(draft.step) {
                            0->{Text("选一个接近的背景，作为第一段例句的起点。它不等于你的 CEFR 等级。")
                                EnglishBackground.entries.forEachIndexed{i,entry->
                                    GlassPanel(dark,selected=draft.background==i,onClick={draft=draft.copy(background=i,activeLevel=entry.startingLevel,overrideLevel=0)},tag="calibration-background-$i") {
                                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                            RadioButton(draft.background==i,onClick=null)
                                            Column{Text(entry.label,style=MaterialTheme.typography.titleMedium);Text(entry.detail,style=MaterialTheme.typography.bodySmall)}
                                        }
                                    }
                                }
                            }
                            1->{Text("点击柱子切换档位；先读英文，再按自己的感觉评价。柱高表示体感，不是测验分数。")
                                GlassPanel(dark) {
                                    Row(Modifier.fillMaxWidth().height(124.dp),horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.Bottom) {
                                        (1..6).forEach{level->
                                            val rating=draft.ratings[level-1]
                                            val height by animateDpAsState(listOf(12,30,58,84)[rating].dp,label="comfort-bar-$level")
                                            Column(Modifier.weight(1f).fillMaxHeight().selectable(draft.activeLevel==level,role=Role.Button,onClick={stopPreview();draft=draft.copy(activeLevel=level)})
                                                .testTag("calibration-bar-$level").semantics{contentDescription="${EnglishPracticeLevel.cefr(level)}，${comfortLabels[rating]}"},
                                                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Bottom) {
                                                Box(Modifier.width(28.dp).height(height).background(if(draft.activeLevel==level)accent else accent.copy(alpha=.35f),RoundedCornerShape(topStart=7.dp,topEnd=7.dp)))
                                                Text(EnglishPracticeLevel.cefr(level),Modifier.padding(top=8.dp),style=MaterialTheme.typography.labelLarge)
                                            }
                                        }
                                    }
                                }
                                val sample=CalibrationSamples.at(draft.activeLevel)
                                GlassPanel(dark) {
                                    Text("${EnglishPracticeLevel.cefr(sample.level)} · 参考片段",style=MaterialTheme.typography.labelLarge,color=accent)
                                    Row{TextButton(enabled=!saving,onClick={listen()},modifier=Modifier.testTag("calibration-listen")){
                                        Text(if(loading)"取消加载" else if(ownsPreview && playing)"停止试听" else "合成试听")}
                                        TextButton(onClick={draft=draft.reveal(sample.level)}){Text("中文导读")}}
                                    Text(sample.english,Modifier.testTag("calibration-english"),fontSize=18.sp,lineHeight=29.sp)
                                    Text(sample.focus,style=MaterialTheme.typography.bodySmall)
                                    if(draft.translated(sample.level))Text(sample.chinese,Modifier.testTag("calibration-chinese"))
                                    if(draft.translated(sample.level))Text("已看过中文，请按读英文时的感觉选择。",style=MaterialTheme.typography.bodySmall)
                                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                                        (1..3).forEach{rating->FilterChip(draft.ratings[sample.level-1]==rating,onClick={draft=draft.rate(sample.level,rating)},
                                            label={Text(comfortLabels[rating])},modifier=Modifier.testTag("calibration-rate-$rating"))}
                                    }
                                    if(!proposal.ready && draft.ratings.any{it>0})TextButton(onClick={stopPreview();draft=draft.copy(activeLevel=draft.nextComparison())}){
                                        Text("再比较 ${EnglishPracticeLevel.cefr(draft.nextComparison())}")}
                                }
                                Text("原文：Lewis Carroll《爱丽丝漫游奇境记》，1865。分档为应用内练习参考，未获官方 CEFR 标注。",style=MaterialTheme.typography.bodySmall)
                            }
                            else->{GlassPanel(dark) {
                                Text("建议练习起点",style=MaterialTheme.typography.labelLarge)
                                Text(EnglishPracticeLevel.cefr(proposal.level),fontSize=54.sp,fontWeight=FontWeight.Medium,fontFamily=FontFamily.Serif,color=accent)
                                Text(proposal.explanation)
                                Text("来自你的例句体感，不是正式英语测评成绩。",style=MaterialTheme.typography.bodySmall)
                                if(draft.translationMask!=0)Text("部分档位看过中文导读，请结合自己的开口感受调整。",style=MaterialTheme.typography.bodySmall)
                            }
                                Text("想更轻松或更有挑战？保存前可以改选。",style=MaterialTheme.typography.titleMedium)
                                FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                    (1..6).forEach{level->FilterChip(finalLevel==level,enabled=!saving,onClick={draft=draft.copy(overrideLevel=level)},
                                        label={Text(EnglishPracticeLevel.cefr(level))},modifier=Modifier.testTag("calibration-final-$level"))}
                                }
                                Text("当前选择：${EnglishPracticeLevel.labels[finalLevel-1]}",style=MaterialTheme.typography.labelLarge)
                                Text("保存后用于后续聊天、提示、表达建议及新课程；进行中的课程沿用开课时的难度。",style=MaterialTheme.typography.bodySmall)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
            if(sources)AlertDialog(onDismissRequest={sources=false},title={Text("例句与分档说明")},text={
                Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("英文摘自 Lewis Carroll 于 1865 年出版的《爱丽丝漫游奇境记》第一章，采用 Standard Ebooks 的公开版本。该版本贡献以 CC0 发布。中文导读由本应用编写。")
                    Text("CEFR 是 A1–C2 的六档能力框架。本向导的例句分档和自评规则由应用提供，不能据此认定完整的听、说、读、写水平。")
                    TextButton(onClick={runCatching{uri.openUri(CalibrationSamples.SOURCE)}}){Text("查看原文出处")}
                    TextButton(onClick={runCatching{uri.openUri(CalibrationSamples.CEFR)}}){Text("查看 CEFR 能力描述")}
                }
            },confirmButton={TextButton(onClick={sources=false}){Text("知道了")}})
        }
}

@Composable
private fun GlassPanel(dark:Boolean,selected:Boolean=false,onClick:(()->Unit)?=null,tag:String="",content:@Composable ColumnScope.()->Unit) {
    val shape=RoundedCornerShape(22.dp)
    val color=MaterialTheme.colorScheme.surface.copy(alpha=.38f)
    val border=BorderStroke(if(selected)2.dp else 1.dp,if(selected)MaterialTheme.colorScheme.primary else Color.White.copy(alpha=if(dark).14f else .8f))
    val modifier=Modifier.fillMaxWidth().testTag(tag)
    if(onClick==null)Surface(modifier,color=color,shape=shape,border=border){Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)}
    else Surface(onClick=onClick,modifier=modifier,color=color,shape=shape,border=border){Column(Modifier.padding(16.dp),content=content)}
}
