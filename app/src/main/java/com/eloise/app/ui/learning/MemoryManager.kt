package com.eloise.app.ui.learning

import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassCard as OutlinedCard
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassButton as OutlinedButton
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.learning.*
import com.eloise.app.core.provider.ChatMessage
import com.eloise.app.core.provider.ChatRole
import com.eloise.app.core.storage.MemoryEntryEntity
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

private data class MemoryEdit(val id:String?=null,val content:String="",val tier:MemoryTier=MemoryTier.HYPOTHESIS,
    val sourceQuote:String?=null,val candidateContent:String?=null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryManager(container:EloiseAppContainer,onDismiss:()->Unit) {
    val repository=container.memoryRepository
    val entries by repository.entries.collectAsState(initial=emptyList())
    val config by container.liveConfig.collectAsState()
    val session by container.voiceCoordinator.uiState.collectAsState()
    val lesson by container.guidedLesson.active.collectAsState()
    val scope=rememberCoroutineScope()
    var tier by remember{mutableStateOf<MemoryTier?>(null)}
    var edit by remember{mutableStateOf<MemoryEdit?>(null)}
    var remove by remember{mutableStateOf<MemoryEntryEntity?>(null)}
    var clear by remember{mutableStateOf(false)}
    var candidates by remember{mutableStateOf(emptyList<MemorySuggestion>())}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    var extraction by remember{mutableStateOf<Job?>(null)}
    fun perform(block:suspend()->Unit):Job=scope.launch {
        busy=true;notice=null
        try{block()}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "记忆操作失败，请重试"}finally{busy=false}
    }
    val userMessages=session.bubbles.filter{it.role==ChatRole.USER && !it.isStreaming && it.text.isNotBlank()}
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        com.eloise.app.ui.scene.GlassScene(config.selectedCompanion(),config.photoBackgroundEnabled) {
Scaffold(containerColor=androidx.compose.ui.graphics.Color.Transparent,modifier=Modifier.fillMaxSize(),topBar={TopAppBar(title={Text("${config.selectedCompanion().displayName} 的记忆")},
            navigationIcon={TextButton(onClick=onDismiss){Text("关闭")}},actions={
                TextButton(enabled=!busy && entries.isNotEmpty(),onClick={clear=true}){Text("清空")}
            })}) { padding->
            Column(Modifier.fillMaxSize().padding(padding).navigationBarsPadding()) {
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(modifier=Modifier.weight(1f).testTag("memory-list"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    item {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text("用于后续自由聊天",style=MaterialTheme.typography.titleMedium)
                                Text("只保存你确认的内容，课程角色对话不读取个人记忆。",style=MaterialTheme.typography.bodySmall)
                            }
                            Switch(config.memoryEnabled,enabled=!busy,onCheckedChange={enabled->perform{
                                container.settingsStore.update{it.copy(memoryEnabled=enabled)}
                            }},modifier=Modifier.testTag("memory-enabled"))
                        }
                        Text("关闭后仍可能参考当前聊天里的内容；开始新对话可清空当前聊天。",style=MaterialTheme.typography.bodySmall)
                    }
                    item {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(enabled=!busy,onClick={notice=null;edit=MemoryEdit()}){Text("添加记忆")}
                            OutlinedButton(enabled=!busy && userMessages.isNotEmpty() && lesson==null,onClick={
                                val snapshot=userMessages.map{ChatMessage(it.role,it.text)}
                                extraction=perform {
                                    candidates=container.memoryExtractor.suggest(snapshot)
                                    notice=if(candidates.isEmpty())"本次没有适合保存的候选记忆" else "请逐条核对，候选尚未保存"
                                }
                            }){Text("从本次聊天提取")}
                        }
                        if(extraction?.isActive==true)TextButton(onClick={extraction?.cancel();notice="已取消提取"}){Text("取消提取")}
                        if(lesson!=null)Text("课程角色对话不用于提取个人记忆。",style=MaterialTheme.typography.bodySmall)
                        else if(userMessages.isEmpty())Text("先在自由聊天里说几句，再提取候选。",style=MaterialTheme.typography.bodySmall)
                    }
                    notice?.let{message->item{Text(message,Modifier.testTag("memory-notice"),style=MaterialTheme.typography.bodySmall)}}
                    if(candidates.isNotEmpty())item{Text("待确认候选 · ${candidates.size}",style=MaterialTheme.typography.titleMedium)}
                    items(candidates,key={MemoryPolicy.normalized(it.content)}){candidate->OutlinedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text(candidate.content,style=MaterialTheme.typography.bodyLarge)
                            Text("来源原话：${candidate.sourceQuote}",style=MaterialTheme.typography.bodySmall)
                            Row {
                                TextButton(enabled=!busy,onClick={notice=null;edit=MemoryEdit(content=candidate.content,tier=candidate.tier,
                                    sourceQuote=candidate.sourceQuote,candidateContent=candidate.content)}){Text("核对并保存")}
                                TextButton(enabled=!busy,onClick={candidates=candidates-candidate}){Text("忽略")}
                            }
                        }
                    }}
                    item {
                        Text("已保存记忆",style=MaterialTheme.typography.titleLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            FilterChip(tier==null,onClick={tier=null},label={Text("全部 ${entries.size}")})
                            MemoryTier.entries.forEach{type->FilterChip(tier==type,onClick={tier=type},label={
                                Text("${type.label} ${entries.count{it.memoryTier==type.name}}")
                            })}
                        }
                    }
                    val filtered=entries.filter{tier==null || it.memoryTier==tier?.name}
                    if(filtered.isEmpty())item{Text("这里还没有记忆。可以手动添加，或核对聊天中的候选。")}
                    items(filtered,key={it.memoryId}){entry->Card(Modifier.fillMaxWidth().testTag("memory-${entry.memoryId}")){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            val type=MemoryTier.entries.firstOrNull{it.name==entry.memoryTier}
                            Text(type?.label ?: "待分类",style=MaterialTheme.typography.labelLarge)
                            Text(entry.content,style=MaterialTheme.typography.bodyLarge)
                            Text(type?.description ?: "编辑分类后才会用于聊天",style=MaterialTheme.typography.bodySmall)
                            Text(SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(Date(entry.updatedAtEpochMs)),style=MaterialTheme.typography.labelSmall)
                            Row {
                                TextButton(enabled=!busy,onClick={notice=null;edit=MemoryEdit(entry.memoryId,entry.content,type ?: MemoryTier.HYPOTHESIS)}){Text("纠正")}
                                TextButton(enabled=!busy,onClick={remove=entry}){Text("删除")}
                            }
                        }
                    }}
                    item{Text("记忆保存在本机，并随学习数据备份导出。聊天会参考各类最近保存的 4 条记忆（最多 12 条），这些内容会随自由聊天请求发送给当前模型。",style=MaterialTheme.typography.bodySmall)}
                }
            }
        }
    }
    }
    edit?.let{seed->MemoryEditor(seed,busy,notice,onDismiss={edit=null;notice=null}){content,type->perform{
        repository.save(content,type,seed.id)
        seed.candidateContent?.let{original->candidates=candidates.filterNot{it.content==original}}
        edit=null;notice="记忆已保存，将用于后续自由聊天"
    }}}
    remove?.let{entry->AlertDialog(onDismissRequest={remove=null},title={Text("删除这条记忆？")},
        text={Text("移除已保存的内容。当前聊天中已有的相关信息仍可能被引用。")},
        confirmButton={TextButton(enabled=!busy,onClick={remove=null;perform{repository.remove(entry.memoryId);notice="记忆已删除"}}){Text("确认删除")}},
        dismissButton={TextButton(onClick={remove=null}){Text("取消")}})}
    if(clear)AlertDialog(onDismissRequest={clear=false},title={Text("清空所有长期记忆？")},
        text={Text("将删除全部 ${entries.size} 条已保存记忆，单词本、评分和课程记录会继续保留。")},
        confirmButton={TextButton(enabled=!busy,onClick={clear=false;perform{repository.clear();notice="长期记忆已清空"}}){Text("确认清空")}},
        dismissButton={TextButton(onClick={clear=false}){Text("取消")}})
}

@Composable
private fun MemoryEditor(seed:MemoryEdit,busy:Boolean,notice:String?,onDismiss:()->Unit,onSave:(String,MemoryTier)->Unit) {
    val keyboard=LocalSoftwareKeyboardController.current
    val focus=LocalFocusManager.current
    var content by remember(seed){mutableStateOf(seed.content)}
    var tier by remember(seed){mutableStateOf(seed.tier)}
    AlertDialog(onDismissRequest={if(!busy)onDismiss()},title={Text(if(seed.id==null)"确认新记忆" else "纠正记忆")},text={
        Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(content,onValueChange={content=it},label={Text("记忆内容")},supportingText={Text("${content.length} / 500")},
                minLines=2,enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("memory-content"))
            MemoryTier.entries.forEach{type->
                FilterChip(tier==type,enabled=!busy,onClick={tier=type},label={Text(type.label)},modifier=Modifier.testTag("memory-tier-${type.name}"))
            }
            Text(tier.description,style=MaterialTheme.typography.bodySmall)
            if(seed.sourceQuote!=null) {
                Text("来源原话：${seed.sourceQuote}")
                Text("模型候选需由你核对；选为事实表示你已确认内容。",style=MaterialTheme.typography.bodySmall)
            }
            notice?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("memory-edit-notice"))}
        }
    },confirmButton={TextButton(enabled=!busy && content.isNotBlank() && content.trim().length<=MemoryPolicy.MAX_CONTENT,
        onClick={focus.clearFocus();keyboard?.hide();onSave(content,tier)}){Text(if(tier==MemoryTier.VERIFIED_FACT)"确认为事实并保存" else "保存记忆")}},
        dismissButton={TextButton(enabled=!busy,onClick={focus.clearFocus();keyboard?.hide();onDismiss()}){Text("取消")}})
}
