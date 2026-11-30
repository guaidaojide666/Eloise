package com.eloise.app.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.context.*
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import com.eloise.app.ui.theme.MessageActionButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun LongChatContextDialog(container:EloiseAppContainer,onDismiss:()->Unit) {
    val coordinator=container.voiceCoordinator
    val state by coordinator.uiState.collectAsState()
    val config by container.liveConfig.collectAsState()
    val recording by container.wavRecorder.isRecording.collectAsState()
    val realtime by container.realtimeChat.state.collectAsState()
    val call by container.phoneCalls.state.collectAsState()
    val settings=state.practiceSettings
    val owner=state.companionId ?: config.selectedCompanion().id
    val sources=remember(state.bubbles){ContextHistory.sources(state.bubbles)}
    val archive by produceState<ChatContextArchive?>(null,state.contextArchive,sources,owner,state.sessionId){
        value=withContext(Dispatchers.Default){ContextHistory.normalize(state.contextArchive,owner,state.sessionId,state.bubbles,sources)}
    }
    var clearing by remember{mutableStateOf(false)}
    var editing by remember{mutableStateOf<ContextNote?>(null)}
    var sourceText by remember{mutableStateOf<Pair<String,String>?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    val canManage=!recording && !realtime.active && !call.active && !call.ending && !state.isRestoring && !state.isUpdatingHistory && !state.isLessonSession && state.activeStatusText==null && state.pendingVoice==null
    fun original(id:String){state.bubbles.firstOrNull{it.id==id}?.let{bubble->
        sourceText=(if(bubble.role==ChatRole.USER)"你的原话"else "${config.selectedCompanion().displayName} 当时的原话") to bubble.text
    }}
    AlertDialog(onDismissRequest=onDismiss,modifier=Modifier.testTag("long-context-dialog"),title={Text("长聊天上下文")},text={
        Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()).testTag("long-context-scroll"),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("摘要与旧话召回",Modifier.weight(1f));Switch(settings.longContextEnabled,{coordinator.updatePracticeSettings(settings.copy(longContextEnabled=it))},modifier=Modifier.testTag("context-enabled"))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("回复后自动整理",Modifier.weight(1f));Switch(settings.autoContextSummary,{coordinator.updatePracticeSettings(settings.copy(autoContextSummary=it))},enabled=settings.longContextEnabled,modifier=Modifier.testTag("context-auto-summary"))
            }
            Text("摘要使用当前聊天 API，会增加请求；每次最多 3 次。检索在本机完成。",style=MaterialTheme.typography.bodySmall)
            Text("请求文本预算",style=MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf(24,48,96).forEach{size->FilterChip(selected=settings.contextTextKiB==size,
                    onClick={coordinator.updatePracticeSettings(settings.copy(contextTextKiB=size))},label={Text("$size KB")},modifier=Modifier.testTag("context-budget-$size"))}
            }
            Text("按 UTF-8 文本及格式预留计算，并非供应商精确 Token。系统规则和当前发言完整保留。",style=MaterialTheme.typography.bodySmall)
            state.contextInspection?.let{trace->
                HorizontalDivider();Text("上次实际参考",style=MaterialTheme.typography.titleSmall)
                Text("近期原文 ${trace.recent.size} 条 · 召回 ${trace.recalled.size} 段 · 摘要 ${trace.summaries.size} 段",modifier=Modifier.testTag("context-last-usage"))
                Text("请求文本 ${trace.byteCost} / ${trace.byteLimit} 字节（含格式预留）",style=MaterialTheme.typography.bodySmall)
                trace.recalled.forEachIndexed{i,p->
                    Text("较早的${if(p.source.role==ChatRole.USER)"你"else config.selectedCompanion().displayName}：${p.text.take(240)}",style=MaterialTheme.typography.bodySmall)
                    MessageActionButton(onClick={original(p.source.id)},modifier=Modifier.testTag("context-recall-source-$i")){Text("查看原话")}
                }
            }
            HorizontalDivider()
            Text("本次会话摘要 ${archive?.notes?.size ?: 0} 段",style=MaterialTheme.typography.titleSmall,modifier=Modifier.testTag("context-note-count"))
            Text("模型生成，可能遗漏或出错；不等同于已确认的长期记忆。",style=MaterialTheme.typography.bodySmall)
            if(state.contextBusy)LinearProgressIndicator(Modifier.fillMaxWidth().testTag("context-summary-busy"))
            state.contextNotice?.let{Text(it,style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("context-summary-notice"))}
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            if(state.contextBusy)MessageActionButton(onClick=coordinator::cancelContextSummary,modifier=Modifier.testTag("context-summary-cancel")){Text("停止整理")}
            else MessageActionButton(enabled=canManage && settings.longContextEnabled,onClick={coordinator.refreshContextSummary()},modifier=Modifier.testTag("context-summary-refresh")){Text("整理较早消息")}
            MessageActionButton(enabled=canManage && !state.contextBusy && archive?.notes?.isNotEmpty()==true,onClick={clearing=true},modifier=Modifier.testTag("context-summary-clear")){Text("清除摘要")}
            archive?.notes.orEmpty().forEachIndexed{i,note->
                HorizontalDivider();Text("${if(note.level==0)"片段"else "第 ${note.level+1} 层"} · ${note.count} 条原文${if(note.edited)" · 已手动修改"else ""}",style=MaterialTheme.typography.labelMedium)
                Text(note.summary,modifier=Modifier.testTag("context-note-$i"))
                MessageActionButton(enabled=canManage,onClick={editing=note},modifier=Modifier.testTag("context-edit-$i")){Text("修改摘要")}
                note.anchors.forEachIndexed{j,anchor->MessageActionButton(onClick={original(anchor.messageId)},modifier=Modifier.testTag("context-note-source-$i-$j")){Text("核对原话 ${j+1}")}}
            }
        }
    },confirmButton={MessageActionButton(onClick=onDismiss,modifier=Modifier.testTag("context-close")){Text("关闭")}})
    if(clearing)AlertDialog(onDismissRequest={clearing=false},title={Text("清除本次会话摘要？")},text={Text("原始聊天保留。自动整理将从后续新消息开始；如不希望召回旧话，可关闭“摘要与旧话召回”。")},
        confirmButton={MessageActionButton(onClick={runCatching{coordinator.clearContextSummary(state.sessionId)}.onFailure{error=it.message};clearing=false},modifier=Modifier.testTag("context-clear-confirm")){Text("清除摘要")}},
        dismissButton={MessageActionButton(onClick={clearing=false}){Text("取消")}})
    editing?.let{note->
        var draft by rememberSaveable(note.firstId,note.digest,note.summary){mutableStateOf(note.summary)}
        AlertDialog(onDismissRequest={editing=null},title={Text("修改会话摘要")},text={OutlinedTextField(value=draft,onValueChange={if(it.length<=1400)draft=it},minLines=3,maxLines=8,modifier=Modifier.testTag("context-edit-text"))},
            confirmButton={MessageActionButton(enabled=draft.isNotBlank(),onClick={runCatching{coordinator.editContextSummary(state.sessionId,note,draft)}.onFailure{error=it.message};editing=null},modifier=Modifier.testTag("context-edit-save")){Text("保存")}},
            dismissButton={MessageActionButton(onClick={editing=null}){Text("取消")}})
    }
    sourceText?.let{(title,text)->AlertDialog(onDismissRequest={sourceText=null},title={Text(title)},text={
        Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){Text(text,modifier=Modifier.testTag("context-original-text"))}
    },confirmButton={MessageActionButton(onClick={sourceText=null}){Text("返回")}})}
}
