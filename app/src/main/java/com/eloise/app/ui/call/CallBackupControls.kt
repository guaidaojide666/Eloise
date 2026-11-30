package com.eloise.app.ui.call

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eloise.app.core.call.CallBackupRepository
import com.eloise.app.core.call.PreparedCallBackup
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import com.eloise.app.ui.theme.GlassDropdownMenu as DropdownMenu
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.*

@Composable
fun CallBackupControls(repository:CallBackupRepository,enabled:Boolean,hasReports:Boolean,onBusy:(Boolean)->Unit,
    settingsEnabled:Boolean=false,onSettings:()->Unit={}) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var menu by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf<PreparedCallBackup?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    val latestBusy by rememberUpdatedState(onBusy)
    val latestPreview by rememberUpdatedState(preview)
    DisposableEffect(Unit){onDispose{latestBusy(false);latestPreview?.close()}}
    fun perform(block:suspend()->Unit){scope.launch {
        busy=true;latestBusy(true)
        try{block()}catch(c:CancellationException){throw c}catch(_:Exception){notice="通话备份未完成，请检查文件完整性、大小和存储空间后重试。"}
        finally{busy=false;latestBusy(false)}
    }}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null)perform{withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use{repository.export(it)}};notice="通话备份已导出"}
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)perform {
            var pending:PreparedCallBackup?=null
            try{
                withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openInputStream(uri)).use{repository.prepare(it)}.also{pending=it}}
                preview?.close();preview=pending;pending=null
            }finally{pending?.close()}
        }
    }
    Box {
        IconButton(enabled=(enabled || settingsEnabled) && !busy,onClick={menu=true},modifier=Modifier.testTag("call-backup-menu")){
            if(busy)CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)
            else Icon(Icons.Default.MoreVert,contentDescription="通话记录选项")
        }
        DropdownMenu(menu,{menu=false}){
            if(settingsEnabled)DropdownMenuItem(text={Text("等待耐心")},onClick={menu=false;onSettings()})
            DropdownMenuItem(text={Column{Text("导出通话备份");Text("文字、原声、评分与复盘",style=MaterialTheme.typography.labelSmall)}},enabled=enabled && hasReports,onClick={menu=false;export.launch("Eloise-calls-${SimpleDateFormat("yyyyMMdd-HHmm",Locale.US).format(Date())}.zip")})
            DropdownMenuItem(text={Text("导入通话备份")},enabled=enabled,onClick={menu=false;import.launch(arrayOf("application/zip","application/octet-stream"))})
        }
    }
    preview?.let{prepared->
        AlertDialog(onDismissRequest={if(!busy){preview=null;prepared.close()}},title={Text("导入通话记录？")},text={Column {
            Text("${prepared.recordCount} 条通话 · ${prepared.recordingCount} 段原声 · ${String.format(Locale.ROOT,"%.1f",prepared.recordingBytes/1048576.0)} MB")
            Text("合并到本机，已有记录保留，相同标识的通话跳过。")
            if(prepared.missingRecordings>0)Text("${prepared.missingRecordings} 条发言未包含原声，文字和已有评分会保留。")
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        }},confirmButton={TextButton(enabled=!busy,onClick={perform{
            val count=repository.restore(prepared);preview=null;prepared.close();notice="已导入 $count 条通话，跳过 ${prepared.recordCount-count} 条已有记录"
        }}){Text("合并导入")}},dismissButton={TextButton(enabled=!busy,onClick={preview=null;prepared.close()}){Text("取消")}})
    }
    notice?.let{message->AlertDialog(onDismissRequest={notice=null},title={Text("通话备份")},text={Text(message)},confirmButton={TextButton(onClick={notice=null}){Text("确定")}})}
}
