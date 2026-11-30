package com.eloise.app.ui.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.eloise.app.core.storage.*
import com.eloise.app.ui.theme.GlassAlertDialog as AlertDialog
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.*

class HistoryBackupActions(val busy:Boolean,val overlay:Boolean,val export:()->Unit,val import:()->Unit)

@Composable
fun rememberHistoryBackupActions(repository:ChatHistoryBackupRepository,enabled:Boolean,onImported:suspend()->Unit):HistoryBackupActions {
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    val latestEnabled by rememberUpdatedState(enabled)
    val latestOnImported by rememberUpdatedState(onImported)
    var busy by remember{mutableStateOf(false)}
    var preview by remember{mutableStateOf<PreparedHistoryBackup?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    val latestPreview by rememberUpdatedState(preview)
    DisposableEffect(repository){onDispose{latestPreview?.close()}}
    fun perform(block:suspend()->Unit){scope.launch {
        busy=true
        try{check(latestEnabled);block()}
        catch(c:CancellationException){throw c}
        catch(error:Exception){preview?.close();preview=null
            notice=if(error is IllegalArgumentException && error.message?.contains("上限")==true)error.message
                else "历史备份未完成，请检查文件或存储空间后重试。当前聊天和已有记录保留。"}
        finally{busy=false}
    }}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null)perform{
            withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use{repository.export(it)}}
            notice="历史备份已导出"
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)perform{
            var prepared:PreparedHistoryBackup?=null
            try {
                withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openInputStream(uri)).use{repository.prepare(it)}.also{prepared=it}}
                preview?.close();preview=checkNotNull(prepared);prepared=null
            }finally{prepared?.close()}
        }
    }
    preview?.let{prepared->AlertDialog(onDismissRequest={if(!busy){preview=null;prepared.close()}},title={Text("合并聊天历史？")},text={Column {
        Text("${prepared.conversationCount} 个保存版本 · ${prepared.messageCount} 条消息 · ${prepared.recordingCount} 段原声")
        Text("保留当前聊天和已有历史。重复来源或已导入的内容会跳过。")
        if(prepared.missingRecordings>0)Text("${prepared.missingRecordings} 条消息缺少原声，文字和已有评分保留。")
        if(busy)LinearProgressIndicator()
    }},confirmButton={TextButton(enabled=!busy && enabled,onClick={perform{
        val result=repository.restore(prepared)
        latestOnImported();preview=null;prepared.close()
        notice="已加入 ${result.added} 个保存版本，跳过 ${result.skipped} 个重复或已删除版本"
    }}){Text("合并历史")}},dismissButton={TextButton(enabled=!busy,onClick={preview=null;prepared.close()}){Text("取消")}})}
    notice?.let{message->AlertDialog(onDismissRequest={notice=null},title={Text("历史备份")},text={Text(message)},
        confirmButton={TextButton(onClick={notice=null}){Text("确定")}})}
    return HistoryBackupActions(busy,preview!=null || notice!=null,
        {if(enabled && !busy)export.launch("Eloise-history-${SimpleDateFormat("yyyyMMdd-HHmm",Locale.US).format(Date())}.zip")},
        {if(enabled && !busy)import.launch(arrayOf("application/zip","application/octet-stream"))})
}
