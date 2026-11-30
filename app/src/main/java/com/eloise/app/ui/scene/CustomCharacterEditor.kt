package com.eloise.app.ui.scene

import com.eloise.app.ui.theme.GlassTopAppBar as TopAppBar
import com.eloise.app.ui.theme.GlassButton as OutlinedButton
import com.eloise.app.ui.theme.GlassSurface as Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import com.eloise.app.EloiseAppContainer
import com.eloise.app.core.character.*
import com.eloise.app.core.serialization.EloiseJson
import com.eloise.app.ui.theme.GlassPanel
import com.eloise.app.ui.theme.LocalGlassSource
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable data class EdgeVoice(val id:String,val label:String,val locale:String,val gender:String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomCharacterEditor(container:EloiseAppContainer,original:CustomCharacter?,onClose:()->Unit,onSaved:(String)->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var name by rememberSaveable{mutableStateOf(original?.name.orEmpty())}
    var description by rememberSaveable{mutableStateOf(original?.description.orEmpty())}
    var setting by rememberSaveable{mutableStateOf(original?.setting.orEmpty())}
    var voice by rememberSaveable{mutableStateOf(original?.voiceId ?: "en-US-AvaNeural")}
    var avatarDraft by rememberSaveable{mutableStateOf<String?>(null)}
    var backgroundDraft by rememberSaveable{mutableStateOf<String?>(null)}
    var picker by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var previewJob by remember{mutableStateOf<Job?>(null)}
    var previewing by remember{mutableStateOf(false)}
    val active by container.voicePlayer.isBusy.collectAsState()
    val haze=rememberHazeState()
    val role=CompanionProfile(original?.id ?: "draft",name.ifBlank{"自定义"},description,setting,voice,false,original?.avatarFile,original?.backgroundFile)
    fun draft(path:String?)=path?.let{File(context.cacheDir,"character_drafts/$it")}
    fun stop(){previewJob?.cancel();previewing=false;container.voicePlayer.interruptAsync()}
    fun cleanup(){listOfNotNull(draft(avatarDraft),draft(backgroundDraft)).forEach{it.delete()}}
    fun close(){if(!busy){stop();cleanup();onClose()}}
    suspend fun upload(uri:android.net.Uri,avatar:Boolean){
        busy=true;error=null
        try {
            val file=withContext(Dispatchers.IO){
                val bytes=requireNotNull(context.contentResolver.openInputStream(uri)){"无法打开图片"}.use{CharacterImages.read(it)}
                val normalized=CharacterImages.normalize(bytes,avatar)
                val folder=File(context.cacheDir,"character_drafts").apply{mkdirs()}
                File(folder,"${UUID.randomUUID()}.jpg").apply{writeBytes(normalized)}
            }
            if(avatar){draft(avatarDraft)?.delete();avatarDraft=file.name}else{draft(backgroundDraft)?.delete();backgroundDraft=file.name}
        }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message ?: "图片读取失败"}finally{busy=false}
    }
    val avatarPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)scope.launch{upload(uri,true)}}
    val backgroundPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)scope.launch{upload(uri,false)}}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle){val observer=androidx.lifecycle.LifecycleEventObserver{_,event->if(event==androidx.lifecycle.Lifecycle.Event.ON_STOP)stop()}
        lifecycle.lifecycle.addObserver(observer);onDispose{lifecycle.lifecycle.removeObserver(observer);stop()}}
    BackHandler{close()}
    CompositionLocalProvider(LocalGlassSource provides haze){
    Box(Modifier.fillMaxSize()) {
        SceneBackdrop(true,Modifier.fillMaxSize().hazeSource(haze),profile=role,fileOverride=draft(backgroundDraft))
        Scaffold(containerColor=Color.Transparent,topBar={TopAppBar(colors=TopAppBarDefaults.topAppBarColors(containerColor=Color.Transparent),
            title={Text(if(original==null)"自定义角色" else "编辑角色")},navigationIcon={TextButton(enabled=!busy,onClick={close()}){Text("取消")}},
            actions={TextButton(enabled=!busy,onClick={
                stop();busy=true;error=null
                scope.launch{try{
                    val saved=container.characters.save(original?.id,name,description,setting,voice,
                        withContext(Dispatchers.IO){draft(avatarDraft)?.readBytes()},withContext(Dispatchers.IO){draft(backgroundDraft)?.readBytes()})
                    cleanup();onSaved(saved.id)
                }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message ?: "角色未保存，请重试"}finally{busy=false}}
            },modifier=Modifier.testTag("character-save")){Text(if(busy)"处理中…" else "保存角色")}})}){insets->
            Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
                    CompanionAvatar(role.id,Modifier.size(76.dp).clip(CircleShape),profile=role,fileOverride=draft(avatarDraft))
                    OutlinedButton(enabled=!busy,onClick={avatarPicker.launch(arrayOf("image/*"))},modifier=Modifier.testTag("character-pick-avatar")){Text("上传头像")}
                    OutlinedButton(enabled=!busy,onClick={backgroundPicker.launch(arrayOf("image/*"))},modifier=Modifier.testTag("character-pick-background")){Text("上传背景")}
                }
                GlassPanel(Modifier.fillMaxWidth(),tint=MaterialTheme.colorScheme.surface.copy(alpha=.85f)) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        OutlinedTextField(name,{if(it.length<=60)name=it},label={Text("名字")},enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("character-name"))
                        OutlinedTextField(description,{if(it.length<=1000)description=it},label={Text("描述")},minLines=2,maxLines=5,enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("character-description"))
                        OutlinedTextField(setting,{if(it.length<=16000)setting=it},label={Text("设定")},minLines=4,maxLines=10,enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("character-setting"))
                        Text("音色",style=MaterialTheme.typography.labelLarge)
                        Text(voice,modifier=Modifier.testTag("character-voice"))
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled=!busy,onClick={stop();picker=true}){Text("选择音色")}
                            OutlinedButton(enabled=!busy,onClick={
                                if(previewing && (previewJob?.isActive==true || active))stop() else {
                                    stop();previewing=true;previewJob=scope.launch{try{
                                        val wav=withTimeout(45000){container.ttsAdapter.synthesizeCachedWav("Hello. Take your time. I'm happy to talk with you.",voice)}
                                        container.voiceCoordinator.playLocalAudio(wav.path)
                                    }catch(c:CancellationException){throw c}catch(e:Exception){error=e.message ?: "试听失败";previewing=false}}
                                }
                            }){Text(if(previewing && (previewJob?.isActive==true || active))"停止试听" else "试听")}
                        }
                        error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("character-error"))}
                    }
                }
            }
        }
    }}
    if(picker)EdgeVoicePicker(voice,{picker=false}){voice=it;picker=false}
}

@Composable
fun EdgeVoicePicker(selected:String,onClose:()->Unit,onSelect:(String)->Unit){
    val context=LocalContext.current
    var query by rememberSaveable{mutableStateOf("")}
    val voices by produceState<List<EdgeVoice>>(emptyList()){
        value=withContext(Dispatchers.IO){context.assets.open("edge/voices.json").bufferedReader().use{EloiseJson.instance.decodeFromString(it.readText())}}
    }
    androidx.compose.ui.window.Dialog(onDismissRequest=onClose,properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.85f).padding(16.dp),shape=MaterialTheme.shapes.extraLarge){
            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("选择音色",style=MaterialTheme.typography.titleLarge)
                OutlinedTextField(query,{query=it},label={Text("搜索名字或语言")},modifier=Modifier.fillMaxWidth().testTag("edge-voice-search"))
                val list=remember(voices,query){voices.filter{
                    val language=java.util.Locale.forLanguageTag(it.locale).getDisplayName(java.util.Locale.SIMPLIFIED_CHINESE)
                    "$language ${it.id} ${it.label}".contains(query,true)
                }}
                LazyColumn(Modifier.weight(1f)){
                    items(list,key={it.id}){voice->
                        ListItem(headlineContent={Text(voice.id)},supportingContent={Text(java.util.Locale.forLanguageTag(voice.locale).getDisplayName(java.util.Locale.SIMPLIFIED_CHINESE)+" · "+if(voice.gender=="Female")"女声" else "男声")},
                            colors=ListItemDefaults.colors(containerColor=Color.Transparent),leadingContent={RadioButton(voice.id==selected,onClick=null)},modifier=Modifier.fillMaxWidth().clickable{onSelect(voice.id)}.testTag("edge-voice-${voice.id}"))
                    }
                }
                TextButton(onClick=onClose,modifier=Modifier.align(Alignment.End)){Text("关闭")}
            }
        }
    }
}
