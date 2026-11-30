package com.eloise.app.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.eloise.app.core.character.CompanionProfile
import com.eloise.app.ui.scene.GlassScene
import com.eloise.app.core.context.*
import com.eloise.app.core.learning.ChatRecap
import com.eloise.app.core.pipeline.VoiceConversationCoordinator
import com.eloise.app.core.storage.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import com.eloise.app.ui.theme.GlassCard as Card
import com.eloise.app.ui.theme.GlassFilterChip as FilterChip
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassPanel
import com.eloise.app.ui.theme.MessageActionButton
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

class ChatHistoryActions(val busy:Boolean,val open:()->Unit)
private data class HistorySelection(val details:ChatHistoryDetails,val expected:SavedChatSession)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberChatHistoryActions(repository:ChatHistoryRepository,backupRepository:ChatHistoryBackupRepository,conversation:VoiceConversationCoordinator,
    enabled:Boolean,hasCurrent:Boolean,overviewService:SessionOverviewService,profile:CompanionProfile,backgroundEnabled:Boolean):ChatHistoryActions {
    val roleName=profile.displayName
    val scope=rememberCoroutineScope();val latestEnabled by rememberUpdatedState(enabled)
    val current by conversation.uiState.collectAsState()
    var visible by rememberSaveable{mutableStateOf(false)}
    var detailId by rememberSaveable{mutableStateOf<String?>(null)}
    var query by rememberSaveable{mutableStateOf("")}
    var pinnedOnly by rememberSaveable{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var generating by remember{mutableStateOf(false)}
    var operation by remember{mutableStateOf<Job?>(null)}
    var entries by remember(repository){mutableStateOf(emptyList<ChatHistoryEntry>())}
    var selected by remember(repository){mutableStateOf<HistorySelection?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    var rename by remember{mutableStateOf<ChatHistoryEntry?>(null)}
    var title by remember{mutableStateOf("")}
    var deleting by remember{mutableStateOf<ConversationGroup?>(null)}
    var deletingVersion by remember{mutableStateOf<ChatHistoryEntry?>(null)}
    var confirmContinue by remember{mutableStateOf(false)}
    var confirmNew by remember{mutableStateOf(false)}
    var source by remember{mutableStateOf<Pair<String,String>?>(null)}
    val backups=rememberHistoryBackupActions(backupRepository,enabled && !busy){entries=repository.list();query="";detailId=null;selected=null}
    val working=busy || backups.busy
    val groups=remember(entries){groupConversations(entries)}
    val locale=androidx.compose.ui.platform.LocalLocale.current.platformLocale
    fun date(value:Long)=SimpleDateFormat("yyyy-MM-dd HH:mm",locale).format(Date(value))
    fun perform(block:suspend()->Unit){if(busy)return
        operation=scope.launch{busy=true;notice=null
            try{check(latestEnabled){"请先结束语音、评分或上下文整理"};block()}
            catch(c:CancellationException){throw c}
            catch(e:Exception){notice=e.message?.takeIf{it.length<=180 && !it.contains("sk-")} ?: "会话操作未完成，原资料已保留，请重试。"}
            finally{busy=false;generating=false}
        }
    }
    fun openDetail(id:String){detailId=id;selected=null}
    fun close(){if(!working){visible=false;detailId=null;selected=null}}
    LaunchedEffect(visible,detailId,repository){
        if(!visible)return@LaunchedEffect
        busy=true
        try{entries=repository.list();detailId?.let{id->selected=HistorySelection(repository.details(id),conversation.snapshotForBackup(allowFailedRestore=true))}}
        catch(c:CancellationException){throw c}
        catch(_:Exception){notice="会话暂时无法读取，原记录已保留。";detailId=null;selected=null}
        finally{busy=false}
    }
    DisposableEffect(repository){onDispose{operation?.cancel()}}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle){val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
        if(event==androidx.lifecycle.Lifecycle.Event.ON_STOP && generating)operation?.cancel()
    };lifecycle.lifecycle.addObserver(observer);onDispose{lifecycle.lifecycle.removeObserver(observer)}}
    if(visible)Dialog(onDismissRequest={if(detailId!=null && !working){detailId=null;selected=null}else close()},
        properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        val dialogView=LocalView.current
        val lightBars=MaterialTheme.colorScheme.background.luminance()>.5f
        SideEffect{(dialogView.parent as? DialogWindowProvider)?.window?.let{window->
            androidx.core.view.WindowCompat.getInsetsController(window,dialogView).apply{
                isAppearanceLightStatusBars=lightBars;isAppearanceLightNavigationBars=lightBars
            }
        }}
        GlassScene(profile,backgroundEnabled){
        GlassPanel(Modifier.fillMaxSize().testTag("session-manager"),radius=0,tint=MaterialTheme.colorScheme.surface.copy(alpha=.78f)){
            Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()){
                TopAppBar(title={Text(if(detailId==null)"会话管理"else "会话详情")},navigationIcon={TextButton(enabled=!working,onClick={
                    if(detailId==null)close()else{detailId=null;selected=null}
                },modifier=Modifier.testTag("session-manager-back")){Text(if(detailId==null)"关闭"else "返回")}},actions={
                    var menu by remember{mutableStateOf(false)}
                    Box{IconButton(enabled=!working && enabled,onClick={menu=true}){Icon(Icons.Default.MoreVert,contentDescription="会话选项")}
                        DropdownMenu(menu,{menu=false}){
                            if(detailId==null){
                                DropdownMenuItem(text={Text("新建会话")},onClick={menu=false;confirmNew=true})
                                DropdownMenuItem(text={Text("保存当前")},enabled=hasCurrent,onClick={menu=false;perform{
                                    val id=repository.archive(conversation.snapshotForBackup(),restoreDeleted=true);entries=repository.list();if(id!=null)openDetail(id)
                                }})
                                DropdownMenuItem(text={Text("导出历史备份")},enabled=entries.isNotEmpty(),onClick={menu=false;backups.export()})
                                DropdownMenuItem(text={Text("导入历史备份")},onClick={menu=false;backups.import()})
                            }else selected?.let{choice->
                                val group=groups.firstOrNull{it.latest.sessionId==choice.details.session.sessionId}
                                val primary=group?.latest ?: choice.details.entry
                                DropdownMenuItem(text={Text("重命名")},onClick={menu=false;rename=primary;title=primary.title})
                                DropdownMenuItem(text={Text(if(primary.pinned)"取消置顶"else "置顶会话")},onClick={menu=false;perform{
                                    repository.setPinned(primary.id,!primary.pinned);entries=repository.list()
                                }})
                                if(group!=null)DropdownMenuItem(text={Text("删除会话")},onClick={menu=false;deleting=group})
                                DropdownMenuItem(text={Text("删除此保存版本")},onClick={menu=false;deletingVersion=choice.details.entry})
                            }
                        }
                    }
                })
                if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(detailId==null){
                    Column(Modifier.padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        Text("$roleName · ${groups.size} 段已保存会话",style=MaterialTheme.typography.labelMedium)
                        OutlinedTextField(value=query,onValueChange={query=it},placeholder={Text("搜索标题、摘要或最近内容")},singleLine=true,modifier=Modifier.fillMaxWidth().testTag("history-search"))
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            FilterChip(!pinnedOnly,{pinnedOnly=false},label={Text("全部")},modifier=Modifier.testTag("sessions-all"))
                            FilterChip(pinnedOnly,{pinnedOnly=true},label={Text("置顶")},modifier=Modifier.testTag("sessions-pinned"))
                        }
                    }
                    val filtered=groups.filter{g->(!pinnedOnly || g.latest.pinned) && g.versions.any{v->listOf(v.title,v.summaryPreview,v.preview).any{it.contains(query,ignoreCase=true)}}}
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("history-list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        if(query.isBlank() && !pinnedOnly)item(key="current"){
                            Card(Modifier.testTag("session-current-card")){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                Text("当前会话",style=MaterialTheme.typography.titleMedium)
                                Text(current.bubbles.lastOrNull{it.text.isNotBlank()}?.text ?: "还没有消息",maxLines=2,overflow=TextOverflow.Ellipsis)
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    MessageActionButton(enabled=!working,onClick=::close){Text("返回聊天")}
                                    MessageActionButton(enabled=!working && enabled && hasCurrent,onClick={perform{
                                        val id=repository.archive(conversation.snapshotForBackup(),restoreDeleted=true);entries=repository.list();if(id!=null)openDetail(id)
                                    }},modifier=Modifier.testTag("sessions-save-current")){Text("保存并查看")}
                                }
                            }}
                        }
                        if(filtered.isEmpty())item{Text(if(groups.isEmpty())"还没有已保存的会话"else "没有匹配的会话")}
                        items(filtered,key={it.latest.id}){group->val entry=group.latest
                            Card(Modifier.testTag("history-entry-${entry.id}"),onClick={if(!working && enabled && !entry.unavailable)openDetail(entry.id)}){
                                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                    Row{
                                        Text(entry.title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                                        var menu by remember(entry.id){mutableStateOf(false)}
                                        Box{IconButton(enabled=!working,onClick={menu=true},modifier=Modifier.size(40.dp).testTag("history-options-${entry.id}")){Icon(Icons.Default.MoreVert,contentDescription="会话操作")}
                                            DropdownMenu(menu,{menu=false}){
                                                if(!entry.unavailable){
                                                    DropdownMenuItem(text={Text("重命名")},onClick={menu=false;rename=entry;title=entry.title})
                                                    DropdownMenuItem(text={Text(if(entry.pinned)"取消置顶"else "置顶会话")},onClick={menu=false;perform{repository.setPinned(entry.id,!entry.pinned);entries=repository.list()}})
                                                }
                                                DropdownMenuItem(text={Text("删除会话")},onClick={menu=false;if(entry.unavailable)deletingVersion=entry else deleting=group})
                                            }
                                        }
                                    }
                                    Text(if(entry.unavailable)"记录不可用"else listOfNotNull(if(entry.pinned)"置顶"else null,if(entry.sessionId==current.sessionId)"当前"else null,
                                        date(entry.savedAt),"${entry.messageCount} 条消息","${group.versions.size} 个保存版本").joinToString(" · "),style=MaterialTheme.typography.labelSmall)
                                    if(entry.summaryPreview.isNotBlank())Text(entry.summaryPreview,maxLines=2,overflow=TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }else selected?.let{choice->
                    val details=choice.details;val group=groups.firstOrNull{it.latest.sessionId==details.session.sessionId}
                    val summary=remember(details){SessionDetails.summary(details.session,details.overview)}
                    val recap=remember(details){ChatRecap.capture(details.session.bubbles)}
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("session-details-list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                        item{
                            Text(group?.latest?.title ?: details.entry.title,style=MaterialTheme.typography.headlineSmall,modifier=Modifier.testTag("session-detail-title"))
                            Text("$roleName · 保存于 ${date(details.entry.savedAt)}",style=MaterialTheme.typography.labelMedium)
                            Text("你的发言 ${recap.userTurns} · 完整回复 ${recap.assistantReplies} · 原声 ${details.session.bubbles.count{it.localUserAudioPath!=null}} 段",style=MaterialTheme.typography.bodySmall)
                            MessageActionButton(enabled=!working && enabled,onClick={confirmContinue=true},modifier=Modifier.testTag("session-detail-continue")){Text("继续对话")}
                        }
                        item{Card(Modifier.testTag("session-summary")){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                            Text("会话摘要",style=MaterialTheme.typography.titleLarge)
                            Text(summary.heading,style=MaterialTheme.typography.labelMedium)
                            Text(summary.text,modifier=Modifier.testTag("session-summary-text"))
                            Text(when(summary.heading){"AI 中文摘要"->"AI 参考了 ${summary.sampled} / ${summary.total} 条有效消息的文字片段，可能有遗漏。"
                                "已有上下文摘要"->"最近最多 3 段已有摘要，可能未覆盖整段会话。";else->"开头和最近的原话；尚未生成 AI 摘要。"},style=MaterialTheme.typography.bodySmall)
                            Text("生成会发送最多 24 条文字片段至当前聊天 API。",style=MaterialTheme.typography.bodySmall)
                            if(generating)MessageActionButton(onClick={operation?.cancel()},modifier=Modifier.testTag("session-summary-cancel")){Text("停止生成")}
                            else MessageActionButton(enabled=!working && enabled,onClick={perform{
                                generating=true;val generated=overviewService.generate(details.session)
                                repository.saveOverview(details.entry.id,details.session,generated)
                                entries=repository.list();selected=choice.copy(details=repository.details(details.entry.id))
                            }},modifier=Modifier.testTag("session-summary-generate")){Text(if(details.overview==null)"生成中文摘要"else "更新中文摘要")}
                            summary.sources.forEachIndexed{i,anchor->MessageActionButton(enabled=!working,onClick={
                                details.session.bubbles.firstOrNull{it.id==anchor.messageId}?.let{b->source=(if(b.role==com.eloise.app.core.provider.ChatRole.USER)"你的原话"else "$roleName 的原话") to b.text}
                            },modifier=Modifier.testTag("session-summary-source-$i")){Text("核对原话 ${i+1}")}}
                        }}}
                        if(group!=null && group.versions.size>1){
                            item{Text("保存版本",style=MaterialTheme.typography.titleLarge)}
                            items(group.versions,key={"version-${it.id}"}){version->MessageActionButton(enabled=!working && version.id!=details.entry.id,onClick={openDetail(version.id)},modifier=Modifier.testTag("session-version-${version.id}")){
                                Text("${date(version.savedAt)} · ${version.messageCount} 条${if(version.id==group.latest.id)" · 最新"else ""}")
                            }}
                        }
                    }
                }
            }
        }
        }
    }
    rename?.let{entry->AlertDialog(onDismissRequest={if(!busy)rename=null},title={Text("重命名会话")},text={OutlinedTextField(value=title,onValueChange={if(it.length<=80)title=it},singleLine=true,modifier=Modifier.testTag("history-title"))},
        confirmButton={MessageActionButton(enabled=!busy && title.isNotBlank(),onClick={perform{repository.rename(entry.id,title);entries=repository.list();rename=null}}){Text("保存")}},dismissButton={MessageActionButton(enabled=!busy,onClick={rename=null}){Text("取消")}})}
    deleting?.let{group->AlertDialog(onDismissRequest={if(!busy)deleting=null},title={Text("删除这段会话？")},text={Text("删除全部 ${group.versions.size} 个保存版本。当前聊天、学习记录和原声文件保留。")},
        confirmButton={MessageActionButton(enabled=!busy,onClick={perform{repository.deleteConversation(checkNotNull(group.latest.sessionId),group.versions.map{it.id}.toSet());entries=repository.list();deleting=null
            if(selected?.details?.session?.sessionId==group.latest.sessionId){selected=null;detailId=null}}},modifier=Modifier.testTag("session-delete-confirm")){Text("删除会话")}},dismissButton={MessageActionButton(enabled=!busy,onClick={deleting=null}){Text("取消")}})}
    deletingVersion?.let{entry->AlertDialog(onDismissRequest={if(!busy)deletingVersion=null},title={Text("删除这个保存版本？")},text={Text("其他版本、当前聊天和原声文件保留。")},
        confirmButton={MessageActionButton(enabled=!busy,onClick={perform{repository.delete(entry.id);entries=repository.list();deletingVersion=null;if(detailId==entry.id){detailId=null;selected=null}}}){Text("删除版本")}},dismissButton={MessageActionButton(enabled=!busy,onClick={deletingVersion=null}){Text("取消")}})}
    if(confirmContinue)selected?.let{choice->AlertDialog(onDismissRequest={if(!busy)confirmContinue=false},title={Text("继续这段对话？")},text={Text("切换到这个保存版本。当前聊天会先保存，未发送草稿不会保留。")},
        confirmButton={MessageActionButton(enabled=!busy && enabled,onClick={perform{check(repository.load(choice.details.entry.id)==choice.details.session){"保存版本已变化，请重新打开详情"}
            conversation.replaceFromBackup(choice.expected,choice.details.session);confirmContinue=false;detailId=null;selected=null;visible=false}},modifier=Modifier.testTag("session-continue-confirm")){Text("继续对话")}},dismissButton={MessageActionButton(enabled=!busy,onClick={confirmContinue=false}){Text("取消")}})}
    if(confirmNew)AlertDialog(onDismissRequest={if(!busy)confirmNew=false},title={Text("新建会话？")},text={Text("当前聊天会先保存到此角色的会话列表，未发送草稿不会保留。")},
        confirmButton={MessageActionButton(enabled=!busy && enabled,onClick={perform{check(conversation.startNewConversation()){"当前会话未能保存"};entries=repository.list();confirmNew=false;visible=false}}){Text("新建会话")}},dismissButton={MessageActionButton(enabled=!busy,onClick={confirmNew=false}){Text("取消")}})
    source?.let{(heading,text)->AlertDialog(onDismissRequest={source=null},title={Text(heading)},text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){Text(text,modifier=Modifier.testTag("session-original-text"))}},confirmButton={MessageActionButton(onClick={source=null},modifier=Modifier.testTag("session-source-close")){Text("返回")}})}
    notice?.let{message->AlertDialog(onDismissRequest={notice=null},title={Text("会话管理")},text={Text(message)},confirmButton={MessageActionButton(onClick={notice=null}){Text("确定")}})}
    return ChatHistoryActions(working,{if(enabled && !working){visible=true;detailId=null;selected=null;query=""}})
}
