package com.eloise.app.ui.learning

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.eloise.app.core.learning.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import com.eloise.app.ui.theme.MessageActionButton
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

class LessonProgressActions(val busy:Boolean,val canExport:Boolean,val canImport:Boolean,val export:()->Unit,val import:()->Unit)

@Composable
fun rememberLessonProgressActions(repository:LessonProgressBackupRepository,controller:GuidedLessonController,
    enabled:Boolean,canExport:Boolean,canImport:Boolean):LessonProgressActions {
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    val currentEnabled by rememberUpdatedState(enabled)
    var busy by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf<Pair<PreparedLessonProgress,ActiveLesson?>?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    val currentPreview by rememberUpdatedState(preview)
    DisposableEffect(repository){onDispose{currentPreview?.first?.close()}}
    fun perform(block:suspend()->Unit){scope.launch{busy=true
        try{check(currentEnabled){"请先结束当前语音"};block()}
        catch(c:CancellationException){throw c}
        catch(e:Exception){preview?.first?.close();preview=null;notice=e.message ?: "课程进度备份未完成，请重试"}
        finally{busy=false}
    }}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null)perform{
            withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use{repository.export(it)}}
            notice="课程进度已导出"
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)perform{
            var prepared:PreparedLessonProgress?=null
            try {
                val expected=controller.pendingImportSnapshot()
                val value=withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openInputStream(uri)).use{repository.prepare(it)}}.also{prepared=it}
                preview?.first?.close();preview=value to expected;prepared=null
            }finally{prepared?.close()}
        }
    }
    preview?.let{(value,expected)->
        var confirmRole by remember(value){mutableStateOf(false)}
        AlertDialog(onDismissRequest={if(!busy){preview=null;value.close()}},
        modifier=Modifier.testTag("lesson-progress-preview"),title={Text("导入课程进度？")},text={
            Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(value.title);Text("${EnglishPracticeLevel.cefr(value.level)} · ${value.turnCount} / 15 轮 · ${value.recordingCount} 段原声")
                if(value.requiresRoleReassignment){
                    Text("来源：${value.sourceCompanionName}",modifier=Modifier.testTag("lesson-progress-source-role"))
                    Text("转入：${value.targetCompanionName}",modifier=Modifier.testTag("lesson-progress-target-role"))
                    Text("请核对角色。只转入这份课程，聊天、通话和记忆不会迁移。",style=MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth().toggleable(value=confirmRole,enabled=!busy,role=Role.Checkbox,
                        onValueChange={confirmRole=it}).padding(vertical=8.dp).testTag("lesson-progress-role-consent")){
                        Checkbox(checked=confirmRole,onCheckedChange=null,enabled=!busy)
                        Text("确认转入当前自定义角色",modifier=Modifier.weight(1f).padding(start=8.dp))
                    }
                }else Text("角色：${value.targetCompanionName}")
                Text(if(expected==null)"导入后放入待继续课程，手动继续后才进入对话。" else "将替换当前待继续课程，原聊天和已保存的学习记录保留。")
                if(value.missingRecordings>0)Text("${value.missingRecordings} 段原声缺失，文字和已有结果仍保留。")
                Text("作为独立课程继续；原每日安排不自动关联。",style=MaterialTheme.typography.bodySmall)
                if(busy)LinearProgressIndicator()
            }
        },confirmButton={MessageActionButton(enabled=!busy && enabled && (!value.requiresRoleReassignment || confirmRole),onClick={perform{
            repository.restore(value,expected,confirmRoleReassignment=confirmRole);preview=null;value.close();notice="课程进度已导入，请到课程页手动继续"
        }},modifier=Modifier.testTag("lesson-progress-confirm")){Text(if(expected==null)"导入进度" else "替换待继续课程")}},
        dismissButton={MessageActionButton(enabled=!busy,onClick={preview=null;value.close()},modifier=Modifier.testTag("lesson-progress-cancel")){Text("取消")}})}
    notice?.let{message->AlertDialog(onDismissRequest={notice=null},title={Text("课程进度备份")},text={Text(message)},
        confirmButton={MessageActionButton(onClick={notice=null}){Text("确定")}})}
    return LessonProgressActions(busy,enabled && canExport && !busy,enabled && canImport && !busy,
        {if(enabled && canExport && !busy)export.launch("Eloise-lesson-${SimpleDateFormat("yyyyMMdd-HHmm",Locale.US).format(Date())}.zip")},
        {if(enabled && canImport && !busy)import.launch(arrayOf("application/zip","application/octet-stream"))})
}

@Composable
fun LessonProgressMenuItems(actions:LessonProgressActions,onDismiss:()->Unit={}) {
    DropdownMenuItem(text={Text("导出课程进度")},enabled=actions.canExport,onClick={onDismiss();actions.export()},modifier=Modifier.testTag("lesson-progress-export"))
    DropdownMenuItem(text={Text("导入课程进度")},enabled=actions.canImport,onClick={onDismiss();actions.import()},modifier=Modifier.testTag("lesson-progress-import"))
}

@Composable
fun LessonProgressMenu(actions:LessonProgressActions) {
    var open by remember{mutableStateOf(false)}
    Box{
        IconButton(onClick={open=true},modifier=Modifier.testTag("lesson-progress-menu")){Icon(Icons.Default.MoreVert,contentDescription="课程选项")}
        DropdownMenu(expanded=open,onDismissRequest={open=false}){LessonProgressMenuItems(actions){open=false}}
    }
}
