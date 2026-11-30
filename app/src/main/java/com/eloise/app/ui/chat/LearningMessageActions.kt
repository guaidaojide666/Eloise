package com.eloise.app.ui.chat

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import com.eloise.app.ui.theme.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.pipeline.ConversationBubble
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.learning.CoachingState
import com.eloise.app.ui.learning.SaveWordDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LearningMessageActions(container: EloiseAppContainer, bubble: ConversationBubble, sessionId: String) {
    var showWords by remember { mutableStateOf(false) }
    var showCoaching by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val allCoaching by container.coaching.state.collectAsState()
    val coaching = allCoaching[bubble.id] ?: CoachingState()
    val scope = rememberCoroutineScope()
    val session by container.voiceCoordinator.uiState.collectAsState()
    val recording by container.wavRecorder.isRecording.collectAsState()
    val realtime by container.realtimeChat.state.collectAsState()
    val call by container.phoneCalls.state.collectAsState()
    val replayEnabled=!recording && !realtime.active && !call.active && !session.isRestoring && !session.isUpdatingHistory && session.activeStatusText==null && session.bubbles.none{it.isStreaming}
    fun save(text:String) { scope.launch {
        try { container.learningRepository.saveSentence(text); notice="已收藏到学习页" }
        catch(c:CancellationException){throw c} catch(e:Exception){notice=e.message}
    } }
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        MessageActionButton(onClick={save(bubble.text)}){Text("收藏句")}
        MessageActionButton(onClick={showWords=true}){Text("收词")}
    }
    if(bubble.role==ChatRole.ASSISTANT) FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        MessageActionButton(enabled=replayEnabled,onClick={container.voiceCoordinator.replayAssistantReply(bubble.id)},modifier=Modifier.testTag("replay-normal-${bubble.id}")){Text("重听")}
        MessageActionButton(enabled=replayEnabled,onClick={container.voiceCoordinator.replayAssistantReply(bubble.id,slow=true)},modifier=Modifier.testTag("replay-slow-${bubble.id}")){Text("慢速重听")}
    }
    if(bubble.role==ChatRole.USER) MessageActionButton(onClick={
        showCoaching=true
        if(coaching.result==null && !coaching.loading) container.coaching.request(bubble.id,bubble.text)
    }) {Text("表达建议")}
    notice?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
    if(showWords) SaveWordDialog(container.learningRepository,bubble.text,sessionId){showWords=false}
    if(showCoaching) {
        val contentHeight=(LocalConfiguration.current.screenHeightDp.dp * .5f).coerceAtMost(360.dp)
        LaunchedEffect(coaching.result) { if(coaching.result!=null) container.coaching.markReferenceShown() }
        AlertDialog(modifier=Modifier.navigationBarsPadding(),onDismissRequest={showCoaching=false},title={Text("表达建议")},text={
            Column(Modifier.heightIn(max=contentHeight).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("AI 根据文本给出的参考意见，不是发音评分。",style=MaterialTheme.typography.bodySmall)
                if(coaching.loading){LinearProgressIndicator(Modifier.fillMaxWidth());Text("正在分析表达…")}
                coaching.error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                coaching.result?.let { result ->
                    Text("语法 ${result.grammarScore}/100 · 自然度 ${result.naturalnessScore}/100",style=MaterialTheme.typography.titleSmall,color=feedbackColor(FeedbackTone.INFO))
                    Text(result.explanation)
                    Text("可能想表达",style=MaterialTheme.typography.labelLarge,color=feedbackColor(FeedbackTone.CAUTION));Text(result.intendedEnglish)
                    Text("日常口语",style=MaterialTheme.typography.titleSmall,color=feedbackColor(FeedbackTone.POSITIVE));Text(result.casual.text);Text(result.casual.reason)
                    MessageActionButton(onClick={save(result.casual.text)}){Text("收藏口语改写")}
                    Text("进阶表达",style=MaterialTheme.typography.titleSmall,color=feedbackColor(FeedbackTone.ALTERNATIVE));Text(result.advanced.text);Text(result.advanced.reason)
                    MessageActionButton(onClick={save(result.advanced.text)}){Text("收藏进阶改写")}
                }
            }
        },confirmButton={MessageActionButton(onClick={showCoaching=false}){Text("关闭")}},dismissButton={
            if(!coaching.loading) MessageActionButton(onClick={container.coaching.request(bubble.id,bubble.text)}){Text("重新分析")}
        })
    }
}
