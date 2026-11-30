package com.eloise.app.ui.scene

import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as Button
import com.eloise.app.ui.theme.GlassButton as OutlinedButton
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.character.CompanionProfile
import com.eloise.app.ui.theme.GlassPanel
import com.eloise.app.ui.theme.LocalGlassSource
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackgroundVoiceScreen(container:EloiseAppContainer,onDismiss:()->Unit) {
    val config by container.liveConfig.collectAsState()
    var companionId by rememberSaveable{mutableStateOf(config.selectedCompanion().id)}
    val profile=CompanionProfile.resolve(companionId,config.customCharacters)
    val profiles=CompanionProfile.entries+config.customCharacters.mapNotNull{runCatching{it.validate().profile()}.getOrNull()}
    var editorId by rememberSaveable{mutableStateOf<String?>(null)}
    var menu by remember{mutableStateOf(false)}
    var deleting by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(false)}
    var ownsPreview by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)}
    var job by remember{mutableStateOf<Job?>(null)}
    var exportId by rememberSaveable{mutableStateOf<String?>(null)}
    val speaking by container.voicePlayer.isSpeaking.collectAsState()
    val playing by container.voicePlayer.isBusy.collectAsState()
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current
    val haze=rememberHazeState()
    val avatars=rememberLazyListState()
    LaunchedEffect(profile.id,profiles.size){val index=profiles.indexOfFirst{it.id==profile.id};avatars.animateScrollToItem(if(index>=2)index else 0)}
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    fun stop(){job?.cancel();loading=false;ownsPreview=false;container.voicePlayer.interruptAsync()}
    fun close(){if(!busy){stop();onDismiss()}}
    fun perform(block:suspend()->Unit){scope.launch{busy=true;notice=null;try{block()}
        catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "操作失败，请重试"}finally{busy=false}}}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->if(uri!=null)perform{
        withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openOutputStream(uri,"wt")){"无法打开导出文件"}.use{container.characters.export(it,exportId?.let{setOf(it)})}}
        notice="自定义角色已导出"
    }}
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)perform{
        val count=withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openInputStream(uri)){"无法读取角色包"}.use{container.characters.import(it)}}
        notice="已导入 $count 个自定义角色"
    }}
    fun preview(){
        if(loading || ownsPreview && playing){stop();return}
        ownsPreview=true;job=scope.launch{loading=true;notice=null;try{
            container.voiceCoordinator.interruptActiveTurn("character_preview")
            val wav=withTimeout(45000){container.ttsAdapter.synthesizeCachedWav("Hi, I'm ${profile.displayName}. Take your time. I'd love to hear about your day.",profile.voiceId)}
            ensureActive();container.voiceCoordinator.playLocalAudio(wav.path)
        }catch(c:TimeoutCancellationException){notice="试听超时，请重试";ownsPreview=false}
        catch(c:CancellationException){throw c}catch(e:Exception){notice="试听失败，请稍后重试";ownsPreview=false}finally{loading=false}}
    }
    LaunchedEffect(Unit){focus.clearFocus();keyboard?.hide();container.realtimeChat.stopAndJoin();container.wavRecorder.cancelRecording();container.voiceCoordinator.interruptActiveTurn("character_settings_open")}
    DisposableEffect(lifecycle){val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)stop()}
        lifecycle.lifecycle.addObserver(observer);onDispose{lifecycle.lifecycle.removeObserver(observer);stop()}}
    BackHandler{close()}
    if(editorId!=null){
        key(editorId){CustomCharacterEditor(container,config.customCharacters.firstOrNull{it.id==editorId},onClose={editorId=null},onSaved={companionId=it;editorId=null})}
        return
    }
    CompositionLocalProvider(LocalGlassSource provides haze){
    Box(Modifier.fillMaxSize()){
        SceneBackdrop(true,Modifier.fillMaxSize().hazeSource(haze).testTag("companion-preview"),profile=profile)
        Scaffold(containerColor=Color.Transparent,topBar={TopAppBar(colors=TopAppBarDefaults.topAppBarColors(containerColor=Color.Transparent),title={Text("角色")},
            navigationIcon={TextButton(enabled=!busy,onClick={close()}){Text("关闭")}},actions={
                Box {
                    IconButton(enabled=!busy,onClick={menu=true}){Icon(Icons.Default.MoreVert,contentDescription="角色管理")}
                    DropdownMenu(menu,{menu=false}){
                        DropdownMenuItem(text={Text("导入自定义角色")},onClick={menu=false;stop();import.launch(arrayOf("application/zip","application/octet-stream","*/*"))})
                        DropdownMenuItem(text={Text("导出全部自定义角色")},enabled=config.customCharacters.isNotEmpty(),onClick={menu=false;stop();exportId=null;export.launch("Eloise-characters.zip")})
                        if(!profile.builtIn)DropdownMenuItem(text={Text("导出当前角色")},onClick={menu=false;stop();exportId=profile.id;export.launch("Eloise-character.zip")})
                    }
                }
                TextButton(enabled=!busy,onClick={stop();perform{container.settingsStore.update{it.copy(selectedCompanionId=profile.id,photoBackgroundEnabled=true)};onDismiss()}},modifier=Modifier.testTag("scene-save")){Text(if(busy)"处理中…" else "应用")}
            })}){insets->
            Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
                GlassPanel(Modifier.fillMaxWidth().testTag("companion-picker"),tint=MaterialTheme.colorScheme.surface.copy(alpha=.48f)){
                    LazyRow(Modifier.fillMaxWidth().selectableGroup().padding(12.dp).testTag("companion-list"),state=avatars,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        items(profiles,key={it.id}){choice->
                            val selected=choice.id==profile.id
                            Column(Modifier.width(132.dp).clip(RoundedCornerShape(20.dp)).selectable(selected,role=Role.RadioButton,enabled=!busy,onClick={stop();companionId=choice.id})
                                .testTag("companion-choice-${choice.id}").padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(8.dp)){
                                Box(Modifier.size(82.dp).border(if(selected)2.dp else 0.dp,if(selected)MaterialTheme.colorScheme.primary else Color.Transparent,CircleShape).padding(5.dp)){
                                    CompanionAvatar(choice.id,Modifier.fillMaxSize().clip(CircleShape),profile=choice)
                                }
                                Text(choice.displayName,maxLines=2,style=if(selected)MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
                GlassPanel(Modifier.fillMaxWidth(),tint=MaterialTheme.colorScheme.surface.copy(alpha=.75f)){
                    Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Text(profile.displayName,style=MaterialTheme.typography.titleLarge)
                        if(profile.description.isNotBlank())Text(profile.description,modifier=Modifier.testTag("companion-description"))
                        if(!profile.builtIn){
                            Text("音色",style=MaterialTheme.typography.labelLarge);Text(profile.voiceId,modifier=Modifier.testTag("custom-role-voice"))
                            Text("设定",style=MaterialTheme.typography.labelLarge);Text(profile.setting,modifier=Modifier.testTag("custom-role-setting"))
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                OutlinedButton(enabled=!busy,onClick={stop();editorId=profile.id},modifier=Modifier.testTag("character-edit")){Text("编辑")}
                                TextButton(enabled=!busy,onClick={stop();deleting=true},modifier=Modifier.testTag("character-delete")){Text("删除")}
                            }
                        }
                        Button(enabled=!busy,onClick={preview()},modifier=Modifier.fillMaxWidth().testTag("voice-preview")){Text(if(loading)"取消加载" else if(ownsPreview && playing)"停止试听" else "试听")}
                        Text(if(ownsPreview && speaking)"正在播放" else if(loading)"正在准备试听…" else "已停止",modifier=Modifier.testTag("voice-preview-status"),style=MaterialTheme.typography.bodySmall)
                        notice?.let{Text(it,modifier=Modifier.testTag("voice-notice"),color=MaterialTheme.colorScheme.error)}
                    }
                }
                GlassPanel(Modifier.fillMaxWidth(),tint=MaterialTheme.colorScheme.surface.copy(alpha=.75f)){
                    TextButton(enabled=!busy,onClick={stop();editorId="new"},modifier=Modifier.fillMaxWidth().testTag("character-create")){Text("添加自定义角色")}
                }
            }
        }
    }}
    if(deleting)AlertDialog(onDismissRequest={deleting=false},title={Text("删除 ${profile.displayName}？")},
        confirmButton={TextButton(onClick={deleting=false;perform{container.characters.delete(profile.id);companionId="eloise"}}){Text("删除角色")}},
        dismissButton={TextButton(onClick={deleting=false}){Text("取消")}})
}
